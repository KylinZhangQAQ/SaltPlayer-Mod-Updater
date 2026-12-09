package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** Orchestrates scanning, checking, downloading and installing. */
public final class UpdateService implements AutoCloseable {
    public interface Listener {
        default void onRowChanged(ModRow row) {
        }

        default void onProgress(ModRow row, Downloader.Progress progress) {
        }

        default void onStatus(String status) {
        }
    }

    private final AppPaths paths;
    private final Settings settings;
    private final RepoStore repos;
    private final GitHubClient github;
    private final Downloader downloader;
    private final PackageValidator validator = new PackageValidator();
    private final InstallService installer;
    private final BackupStore backups;
    private final IgnoreStore ignoreStore;
    private final java.util.Set<String> activeInstalls = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ModScanner scanner;
    private final ScheduledExecutorService pool;
    private final List<ModRow> rows = new CopyOnWriteArrayList<>();
    private final Map<String, Downloader.CancelToken> cancels = new ConcurrentHashMap<>();
    private final Map<ModRow, Downloader.CancelToken> directCancels = new ConcurrentHashMap<>();
    private final List<InstallService.InstallResult> lastResults = new CopyOnWriteArrayList<>();
    private volatile boolean closed;
    private ScheduledFuture<?> dailyTask;

    public UpdateService(AppPaths paths, Settings settings, RepoStore repos) {
        this.paths = paths;
        this.settings = settings;
        this.repos = repos;
        this.github = new GitHubClient(settings);
        this.downloader = new Downloader(settings);
        this.installer = new InstallService(paths, settings);
        this.backups = new BackupStore(paths);
        this.ignoreStore = IgnoreStore.load(paths.ignoreFile);
        this.scanner = new ModScanner(paths);
        this.pool = Executors.newScheduledThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "spw-mod-updater");
            thread.setDaemon(true);
            return thread;
        });
    }

    public List<ModRow> rows() {
        return List.copyOf(rows);
    }

    public List<InstallService.InstallResult> lastResults() {
        return List.copyOf(lastResults);
    }

    public List<String> scannerWarnings() {
        return scanner.warnings();
    }

    public Settings settings() {
        return settings;
    }

    public RepoStore repos() {
        return repos;
    }

    public AppPaths paths() {
        return paths;
    }

    public InstallService.BackupStats backupStats() {
        return installer.backupStats();
    }

    public int clearBackups() {
        return installer.clearBackups();
    }

    public void refresh() {
        List<ModInfo> scanned = scanner.scan();
        Map<String, ModRow> previous = new LinkedHashMap<>();
        for (ModRow row : rows) {
            previous.put(row.mod.id, row);
        }
        List<ModRow> next = new ArrayList<>();
        for (ModInfo info : scanned) {
            ModRow old = previous.get(info.id);
            ModRow row;
            if (old != null && old.mod.version.equals(info.version)) {
                row = old;
            } else {
                row = new ModRow(info);
                if (old != null) {
                    row.repoUrl = old.repoUrl;
                    row.repo = old.repo;
                    row.release = old.release;
                    row.status = old.status;
                    row.message = old.message;
                    row.checkedAt = old.checkedAt;
                }
            }
            if (row.repoUrl == null || row.repoUrl.isBlank()) {
                String raw = repos.override(info.id);
                if (raw == null || raw.isBlank()) {
                    raw = info.repoCandidate();
                }
                RepoStore.GitHubRepo repo = RepoStore.normalize(raw);
                if (repo != null) {
                    row.repo = repo;
                    row.repoUrl = repo.htmlUrl();
                }
            }
            next.add(row);
        }
        rows.clear();
        rows.addAll(next);
    }

    public CompletableFuture<Void> checkOne(ModRow row, Listener listener) {
        return CompletableFuture.runAsync(() -> checkInternal(row, listener), pool);
    }

    public CompletableFuture<Void> checkAll(Listener listener, boolean userInitiated) {
        refresh();
        List<ModRow> targets = new ArrayList<>(rows);
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (targets.isEmpty()) {
            notifyStatus(listener, "没有找到已安装的模组");
            done.complete(null);
            return done;
        }
        notifyStatus(listener, "正在检查 " + targets.size() + " 个模组…");
        Semaphore semaphore = new Semaphore(3);
        AtomicInteger remaining = new AtomicInteger(targets.size());
        for (ModRow row : targets) {
            pool.execute(() -> {
                try {
                    semaphore.acquire();
                    try {
                        checkInternal(row, listener);
                    } finally {
                        semaphore.release();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        long updates = rows.stream().filter(ModRow::hasUpdate).filter(r -> !r.ignored).count();
                        notifyStatus(listener, "检查完成：" + updates + " 个可更新");
                        done.complete(null);
                    }
                }
            });
        }
        return done;
    }

    public CompletableFuture<Void> download(ModRow row, Listener listener) {
        return CompletableFuture.runAsync(() -> downloadInternal(row, listener), pool);
    }

    public List<BackupEntry> backupEntries() {
        return backups.list();
    }

    public CompletableFuture<InstallService.InstallOutcome> restoreBackup(
            BackupEntry entry, Listener listener) {
        if (entry == null || !entry.restorable() || entry.packageFile() == null) {
            return CompletableFuture.failedFuture(new IOException(
                    entry == null ? "没有选择备份" : entry.reason()));
        }
        ModRow row = rows.stream()
                .filter(candidate -> candidate.mod.id.equals(entry.pluginId()))
                .findFirst().orElse(null);
        if (row == null) {
            return CompletableFuture.failedFuture(new IOException("当前没有安装该插件，不能恢复备份"));
        }
        if (entry.oldVersion().isBlank() || entry.oldVersion().equals(row.mod.version)) {
            return CompletableFuture.failedFuture(new IOException("当前版本与备份版本相同，无需恢复"));
        }
        ReleaseInfo release = new ReleaseInfo(
                "restore-" + entry.oldVersion(), "恢复 " + entry.oldVersion(),
                "", "", false, "", Version.parse(entry.oldVersion()), List.of());
        return CompletableFuture.supplyAsync(() -> {
            activeInstalls.add(row.mod.id);
            try {
                row.status = ModRow.Status.INSTALLING;
                row.message = "正在恢复 " + entry.oldVersion() + "…";
                notifyRow(listener, row);
                InstallService.InstallOutcome outcome = installer.install(
                        row.mod, entry.packageFile(), release, true);
                switch (outcome.status()) {
                    case DIRECT -> {
                        row.status = ModRow.Status.INSTALLED;
                        row.message = outcome.message();
                        row.installedVersion = entry.oldVersion();
                        Host.toast(row.mod.displayName() + " 已恢复到 " + entry.oldVersion(),
                                Host.ToastType.SUCCESS);
                    }
                    case DEFERRED -> {
                        row.status = ModRow.Status.DEFERRED;
                        row.message = outcome.message();
                        Host.toast(row.mod.displayName() + " 的恢复任务已排队",
                                Host.ToastType.SUCCESS);
                    }
                    case FAILED -> {
                        row.status = ModRow.Status.ERROR;
                        row.error = outcome.error();
                        row.message = outcome.message();
                        Host.toast("恢复失败：" + outcome.message(), Host.ToastType.ERROR);
                    }
                }
                notifyRow(listener, row);
                return outcome;
            } finally {
                activeInstalls.remove(row.mod.id);
            }
        }, pool);
    }

    public CompletableFuture<Void> install(ModRow row, Listener listener) {
        return CompletableFuture.runAsync(() -> installInternal(row, listener), pool);
    }

    private void checkInternal(ModRow row, Listener listener) {
        if (closed) {
            return;
        }
        row.status = ModRow.Status.CHECKING;
        row.message = "正在读取 GitHub Release…";
        row.error = null;
        row.release = null;
        row.asset = null;
        row.ignored = false;
        row.percent = -1;
        notifyRow(listener, row);
        try {
            String raw = repos.override(row.mod.id);
            if (raw.isBlank()) {
                raw = row.mod.repoCandidate();
            }
            if (raw.isBlank()) {
                row.repoUrl = "";
                row.status = ModRow.Status.NO_REPO;
                row.message = "未设置 GitHub 仓库地址";
                row.checkedAt = System.currentTimeMillis();
                notifyRow(listener, row);
                return;
            }
            RepoStore.GitHubRepo repo = RepoStore.normalize(raw);
            if (repo == null) {
                throw UpdateError.of("REPO-INVALID",
                        "仓库地址无法识别: " + raw,
                        "填写 https://github.com/作者/仓库 这种地址，或 作者/仓库。");
            }
            row.repo = repo;
            row.repoUrl = repo.htmlUrl();
            Log.info("检查 " + row.mod.id + " -> " + repo.slug());
            ReleaseInfo release = github.latestRelease(row.mod, repo);
            Version current = row.mod.parsedVersion();
            if (current == null) {
                throw UpdateError.of("VER-INVALID",
                        "当前插件版本无法比较: " + row.mod.version,
                        "请让插件作者使用 v1.2.3 这类版本号。");
            }
            row.release = release;
            row.checkedAt = System.currentTimeMillis();
            if (release.version() != null && release.version().compareTo(current) > 0) {
                row.status = ModRow.Status.UPDATE_AVAILABLE;
                row.ignored = ignoreStore.ignored(row.mod.id, release.displayVersion());
                row.message = "发现新版本 " + release.displayVersion()
                        + (row.ignored ? "（已忽略）" : "");
            } else {
                row.status = ModRow.Status.UP_TO_DATE;
                row.message = "已是最新版本（" + current.display() + "）";
            }
        } catch (UpdateError error) {
            row.status = ModRow.Status.ERROR;
            row.error = error;
            row.message = error.userMessage();
            row.checkedAt = System.currentTimeMillis();
            Log.warn("检查失败 " + row.mod.id + ": " + error.copyText());
        } catch (Throwable failure) {
            row.status = ModRow.Status.ERROR;
            row.error = UpdateError.of("CHECK-UNEXPECTED", "检查更新时发生异常: " + failure.getMessage(),
                    "查看日志并重试。", failure);
            row.message = row.error.userMessage();
            row.checkedAt = System.currentTimeMillis();
            Log.error("检查异常 " + row.mod.id, failure);
        }
        notifyRow(listener, row);
    }

    private void downloadInternal(ModRow row, Listener listener) {
        if (closed) {
            return;
        }
        if (row.release == null) {
            checkInternal(row, listener);
        }
        if (row.release == null || row.error != null
                || row.status == ModRow.Status.ERROR || row.status == ModRow.Status.NO_REPO) {
            return;
        }
        if (row.downloaded != null && Files.isRegularFile(row.downloaded)) {
            try {
                validator.validate(row.downloaded, row.mod, row.release);
                row.status = ModRow.Status.DOWNLOADED;
                row.message = "安装包已存在，等待确认安装";
                notifyRow(listener, row);
                return;
            } catch (UpdateError ignored) {
                // Re-download.
            }
        }
        // After an app restart the in-memory path is gone; reuse a validated
        // package from the persistent downloads directory before networking.
        Path existing = paths.downloadsDir.resolve(fileName(row));
        if (Files.isRegularFile(existing)) {
            try {
                validator.validate(existing, row.mod, row.release);
                row.downloaded = existing;
                row.status = ModRow.Status.DOWNLOADED;
                row.percent = 100;
                row.done = 0;
                row.total = 0;
                row.message = "复用已下载安装包，无需重新下载";
                notifyRow(listener, row);
                Log.info("复用已下载安装包: " + existing);
                return;
            } catch (UpdateError invalid) {
                Log.warn("已有下载包无效，重新下载: " + invalid.copyText());
            }
        }
        Downloader.CancelToken cancel = new Downloader.CancelToken();
        cancels.put(row.mod.id, cancel);
        try {
            AssetInfo asset = github.selectAsset(row.release, row.mod);
            row.asset = asset;
            Path target = paths.downloadsDir.resolve(fileName(row));
            row.status = ModRow.Status.DOWNLOADING;
            row.message = "正在下载 " + asset.name();
            row.percent = 0;
            row.done = 0;
            row.total = asset.size();
            notifyRow(listener, row);
            Log.info("开始下载 " + asset.name() + " -> " + target);
            Path downloaded = downloader.download(asset, target, progress -> {
                row.percent = progress.percent();
                row.done = progress.done();
                row.total = progress.total();
                row.bytesPerSecond = progress.bytesPerSecond();
                row.message = "正在下载 " + progress.humanBytes() + " / " + progress.humanTotal();
                notifyProgress(listener, row, progress);
            }, cancel);
            validator.validate(downloaded, row.mod, row.release);
            row.downloaded = downloaded;
            row.percent = 100;
            row.done = Files.size(downloaded);
            row.total = row.done;
            row.status = ModRow.Status.DOWNLOADED;
            row.message = "下载完成（" + human(row.done) + "），等待确认安装";
            notifyRow(listener, row);
        } catch (UpdateError error) {
            if (cancel.isCancelled() || "DL-CANCELLED".equals(error.code())) {
                row.status = ModRow.Status.CANCELLED;
                row.message = "下载已取消";
                row.error = null;
            } else {
                row.status = ModRow.Status.ERROR;
                row.error = error;
                row.message = error.userMessage();
                Log.warn("下载失败 " + row.mod.id + ": " + error.copyText());
            }
            notifyRow(listener, row);
        } catch (Throwable failure) {
            row.status = ModRow.Status.ERROR;
            row.error = UpdateError.of("DL-UNEXPECTED", "下载时发生异常: " + failure.getMessage(),
                    "查看日志并重试。", failure);
            row.message = row.error.userMessage();
            notifyRow(listener, row);
            Log.error("下载异常 " + row.mod.id, failure);
        } finally {
            cancels.remove(row.mod.id);
        }
    }

    public record MarketInstallResult(String pluginId, String name, String version,
                                      InstallService.InstallOutcome outcome) {
    }

    /** Downloads a repository release and installs it, either as an update or as a new plugin. */
    public boolean restartAfterExit() throws IOException {
        return installer.restartAfterExit();
    }

    public boolean hasWorkInProgress() {
        return !activeInstalls.isEmpty() || installer.hasPendingInstalls();
    }

    public CompletableFuture<MarketInstallResult> installFromRepo(GitHubRepoItem item, Listener listener) {
        return installFromRepo(item, null, listener);
    }

    public CompletableFuture<MarketInstallResult> installFromRepo(GitHubRepoItem item,
                                                                  ReleaseInfo selectedRelease,
                                                                  Listener listener) {
        return CompletableFuture.supplyAsync(() -> {
            ModRow progressRow = null;
            try {
                ModInfo probe = new ModInfo("market." + item.name(), item.name(), "0.0.0",
                        item.owner(), "", item.htmlUrl(), item.name() + "-market", null, null, true, false);
                progressRow = new ModRow(probe);
                progressRow.status = ModRow.Status.DOWNLOADING;
                progressRow.message = "准备下载…";
                listener.onProgress(progressRow, new Downloader.Progress(0, 0, 0, 0));
                listener.onStatus("正在读取 " + item.fullName() + " 的 Release…");
                ReleaseInfo release = selectedRelease != null
                        ? selectedRelease : github.latestRelease(probe, item.repo());
                AssetInfo asset = github.selectAsset(release, probe);
                ModInfo progressInfo = new ModInfo("market." + item.name(), item.name(),
                        release.displayVersion(), item.owner(), "", item.htmlUrl(),
                        item.name() + "-market", null, null, true, false);
                progressRow = new ModRow(progressInfo);
                progressRow.status = ModRow.Status.DOWNLOADING;
                progressRow.message = "准备下载…";
                listener.onProgress(progressRow, new Downloader.Progress(0, 0, 0, 0));
                String extension = asset.name().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")
                        ? ".zip" : ".spmod";
                Path target = paths.downloadsDir.resolve(
                        ("market-" + item.owner() + "-" + item.name() + "-" + release.displayVersion() + extension)
                                .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_"));
                listener.onStatus("正在下载 " + item.fullName() + " " + release.displayVersion() + "…");
                final ModRow activeProgressRow = progressRow;
                Downloader.CancelToken marketToken = new Downloader.CancelToken();
                directCancels.put(activeProgressRow, marketToken);
                Path downloaded = target;
                if (Files.isRegularFile(target)) {
                    try {
                        validator.inspectNew(target, release);
                        listener.onStatus("复用已下载安装包 " + target.getFileName());
                        Log.info("市场安装复用已下载安装包: " + target);
                    } catch (UpdateError invalid) {
                        Log.warn("市场已有下载包无效，重新下载: " + invalid.copyText());
                        downloaded = downloader.download(asset, target, progress -> {
                            listener.onProgress(activeProgressRow, progress);
                            if (progress.percent() >= 0) {
                                listener.onStatus("下载中 " + progress.percent() + "% · " + progress.humanSpeed());
                            } else {
                                listener.onStatus("下载中 · " + progress.humanBytes());
                            }
                        }, marketToken);
                    }
                } else {
                    downloaded = downloader.download(asset, target, progress -> {
                        listener.onProgress(activeProgressRow, progress);
                        if (progress.percent() >= 0) {
                            listener.onStatus("下载中 " + progress.percent() + "% · " + progress.humanSpeed());
                        } else {
                            listener.onStatus("下载中 · " + progress.humanBytes());
                        }
                    }, marketToken);
                }
                directCancels.remove(activeProgressRow);
                progressRow.status = ModRow.Status.INSTALLING;
                progressRow.message = "正在安装…";
                listener.onRowChanged(progressRow);
                PackageValidator.PackageInfo info = validator.inspectNew(downloaded, release);
                listener.onStatus("正在安装 " + info.name() + " " + info.version() + "…");
                ModRow existing = rows.stream()
                        .filter(row -> row.mod.id.equals(info.id()))
                        .findFirst().orElse(null);
                activeInstalls.add(info.id());
                InstallService.InstallOutcome outcome;
                try {
                    outcome = existing == null
                            ? installer.installNew(info, downloaded, release, true)
                            : installer.install(existing.mod, downloaded, release, true);
                } finally {
                    activeInstalls.remove(info.id());
                }
                if (outcome.ok()) {
                    String htmlUrl = item.htmlUrl();
                    if (htmlUrl == null || htmlUrl.isBlank()) {
                        htmlUrl = "https://github.com/" + item.fullName();
                    }
                    repos.put(info.id(), htmlUrl);
                }
                progressRow.status = ModRow.Status.INSTALLED;
                progressRow.message = "已安装";
                if (outcome.status() == InstallService.Status.DIRECT) {
                    try {
                        Files.deleteIfExists(downloaded);
                        Log.info("市场安装成功，已清理下载包: " + downloaded);
                    } catch (IOException failure) {
                        Log.warn("市场安装成功但无法清理下载包: " + downloaded);
                    }
                }
                listener.onRowChanged(progressRow);
                return new MarketInstallResult(info.id(), info.name(), info.version(), outcome);
            } catch (UpdateError error) {
                if (progressRow != null) {
                    progressRow.status = "DL-CANCELLED".equals(error.code())
                            ? ModRow.Status.CANCELLED : ModRow.Status.ERROR;
                    progressRow.error = error;
                    listener.onRowChanged(progressRow);
                }
                throw new java.util.concurrent.CompletionException(error);
            } catch (Throwable failure) {
                if (progressRow != null) {
                    progressRow.status = ModRow.Status.ERROR;
                    listener.onRowChanged(progressRow);
                }
                throw new java.util.concurrent.CompletionException(
                        UpdateError.of("MARKET-INSTALL", "市场安装失败: " + failure.getMessage(),
                                "查看日志并重试。", failure));
            }
        }, pool);
    }

    /** Installs a package already present in the downloads directory. */
    public CompletableFuture<InstallService.InstallOutcome> installCachedPackage(Path packageFile) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                PackageValidator.PackageInfo info = validator.inspectNew(packageFile, null);
                InstallService.InstallOutcome outcome = installer.installNew(info, packageFile, null, true);
                if (outcome.ok()) {
                    try {
                        Files.deleteIfExists(packageFile);
                        Log.info("缓存包安装成功，已清理: " + packageFile);
                    } catch (IOException failure) {
                        Log.warn("缓存包安装成功但无法清理: " + packageFile + " " + failure.getMessage());
                    }
                }
                return outcome;
            } catch (UpdateError error) {
                return new InstallService.InstallOutcome(InstallService.Status.FAILED,
                        error.userMessage(), error, null, "");
            }
        }, pool);
    }

    private void installInternal(ModRow row, Listener listener) {
        if (closed) {
            return;
        }
        if (row.downloaded == null || !Files.isRegularFile(row.downloaded)) {
            row.status = ModRow.Status.ERROR;
            row.error = UpdateError.of("INS-NO-FILE", "还没有下载好的安装包", "先点击“下载更新”。");
            row.message = row.error.userMessage();
            notifyRow(listener, row);
            return;
        }
        activeInstalls.add(row.mod.id);
        try {
        row.status = ModRow.Status.INSTALLING;
        InstallService.InstallOutcome outcome;
        if (paths.isSelf(row.mod.id)) {
            row.message = "正在准备自更新安装包…";
            notifyRow(listener, row);
            int[] lastPercent = {-1};
            outcome = installer.deferForSelf(row.mod, row.downloaded, row.release, (done, total) -> {
                int percent = total <= 0 ? 0 : Math.min(100, done * 100 / total);
                if (percent != lastPercent[0]) {
                    lastPercent[0] = percent;
                    row.message = "正在准备自更新安装包 " + percent + "%…";
                    notifyRow(listener, row);
                }
            });
        } else {
            row.message = "正在安装…";
            notifyRow(listener, row);
            outcome = installer.install(row.mod, row.downloaded, row.release, true);
        }
        switch (outcome.status()) {
            case DIRECT -> {
                row.status = ModRow.Status.INSTALLED;
                row.message = outcome.message();
                row.installedVersion = row.release == null ? "" : row.release.displayVersion();
                Path installedPackage = row.downloaded;
                row.downloaded = null;
                if (installedPackage != null) {
                    try {
                        Files.deleteIfExists(installedPackage);
                        Log.info("安装成功，已清理下载包: " + installedPackage);
                    } catch (IOException failure) {
                        Log.warn("安装成功但无法清理下载包: " + installedPackage + " " + failure.getMessage());
                    }
                }
                Host.toast(row.mod.displayName() + " 已更新到 " + row.installedVersion,
                        Host.ToastType.SUCCESS);
            }
            case DEFERRED -> {
                row.status = ModRow.Status.DEFERRED;
                row.message = outcome.message();
                Host.toast(row.mod.displayName() + " 已加入安装队列，关闭 Salt Player 后安装",
                        Host.ToastType.SUCCESS);
            }
            case FAILED -> {
                row.status = ModRow.Status.ERROR;
                row.error = outcome.error();
                row.message = outcome.message();
                Host.toast("安装失败：" + outcome.message(), Host.ToastType.ERROR);
            }
        }
        notifyRow(listener, row);
        } finally {
            activeInstalls.remove(row.mod.id);
        }
    }

    public void cancel(ModRow row) {
        Downloader.CancelToken token = cancels.get(row.mod.id);
        if (token == null) {
            token = directCancels.get(row);
        }
        if (token != null) {
            token.cancel();
        }
    }

    public IgnoreStore ignores() {
        return ignoreStore;
    }

    public void ignoreThisVersion(ModRow row) {
        if (row == null || row.release == null) {
            return;
        }
        ignoreStore.ignoreVersion(row.mod.id, row.release.displayVersion());
        row.ignored = true;
        row.message = "已忽略 " + row.release.displayVersion() + " 的更新提示";
    }

    public void ignorePermanently(ModRow row) {
        if (row == null) {
            return;
        }
        ignoreStore.ignorePermanently(row.mod.id);
        row.ignored = true;
        row.message = "已永久忽略该插件的更新提示";
    }

    public void restoreIgnore(ModRow row) {
        if (row == null) {
            return;
        }
        ignoreStore.clear(row.mod.id);
        row.ignored = false;
        row.message = "已恢复该插件的更新提示";
    }

    public void autoCheckIfDue() {
        if (closed || settings.autoCheckMode == Settings.AutoCheckMode.MANUAL) {
            return;
        }
        long interval = settings.autoCheckMode == Settings.AutoCheckMode.DAILY
                ? 24L * 60 * 60 * 1000
                : 6L * 60 * 60 * 1000;
        long last = readLastAutoCheck();
        long now = System.currentTimeMillis();
        if (last > 0 && now - last < interval) {
            return;
        }
        writeLastAutoCheck(now);
        pool.execute(() -> {
            try {
                checkAll(NONE, false).whenComplete((unused, failure) -> {
                    if (failure != null) {
                        Log.warn("自动检查失败: " + failure);
                        return;
                    }
                    long updates = rows.stream().filter(ModRow::hasUpdate).filter(r -> !r.ignored).count();
                    if (updates > 0) {
                        Host.toast("模组更新中心：发现 " + updates + " 个可更新模组", Host.ToastType.SUCCESS);
                    }
                    Log.info("自动检查完成，可更新 " + updates + " 个");
                });
            } catch (Throwable failure) {
                Log.warn("自动检查失败: " + failure);
            }
        });
    }

    public void settingsChanged() {
        ProxySupport.clearCache();
        synchronized (this) {
            if (dailyTask != null) {
                dailyTask.cancel(false);
                dailyTask = null;
            }
            if (settings.autoCheckMode == Settings.AutoCheckMode.DAILY) {
                dailyTask = pool.scheduleWithFixedDelay(this::autoCheckIfDue, 1, 1, TimeUnit.HOURS);
            }
        }
    }

    public void notifyPendingResults() {
        List<InstallService.InstallResult> results = installer.collectResults();
        if (results.isEmpty()) {
            return;
        }
        lastResults.addAll(results);
        for (InstallService.InstallResult result : results) {
            if (result.ok()) {
                Host.toast(result.pluginName() + " 已更新到 " + result.newVersion(), Host.ToastType.SUCCESS);
            } else {
                Host.toast(result.pluginName() + " 安装失败：" + result.message(), Host.ToastType.ERROR);
            }
        }
    }

    private long readLastAutoCheck() {
        try {
            if (!Files.isRegularFile(paths.stateFile)) {
                return 0;
            }
            Object root = Json.parse(Files.readString(paths.stateFile, StandardCharsets.UTF_8));
            return Json.number(Json.get(root, "lastAutoCheck"), 0);
        } catch (Exception failure) {
            return 0;
        }
    }

    private void writeLastAutoCheck(long timestamp) {
        try {
            Map<String, Object> state = Json.object("lastAutoCheck", timestamp);
            Files.writeString(paths.stateFile, Json.write(state), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            Log.warn("保存自动检查时间失败: " + failure);
        }
    }

    private String fileName(ModRow row) {
        String version = row.release == null ? "unknown" : row.release.displayVersion();
        String name = row.mod.id + "-" + version + ".spmod";
        return name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
    }

    private static String human(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        return String.format(mb >= 10 ? "%.0f MB" : "%.1f MB", mb);
    }

    private static void notifyRow(Listener listener, ModRow row) {
        try {
            listener.onRowChanged(row);
        } catch (RuntimeException failure) {
            Log.warn("UI 回调失败: " + failure);
        }
    }

    private static void notifyProgress(Listener listener, ModRow row, Downloader.Progress progress) {
        try {
            listener.onProgress(row, progress);
        } catch (RuntimeException failure) {
            Log.warn("进度回调失败: " + failure);
        }
    }

    private static void notifyStatus(Listener listener, String status) {
        try {
            listener.onStatus(status);
        } catch (RuntimeException failure) {
            Log.warn("状态回调失败: " + failure);
        }
    }

    @Override
    public void close() {
        closed = true;
        for (Downloader.CancelToken token : cancels.values()) {
            token.cancel();
        }
        cancels.clear();
        synchronized (this) {
            if (dailyTask != null) {
                dailyTask.cancel(false);
                dailyTask = null;
            }
        }
        pool.shutdownNow();
    }

    private static final Listener NONE = new Listener() {
    };
}
