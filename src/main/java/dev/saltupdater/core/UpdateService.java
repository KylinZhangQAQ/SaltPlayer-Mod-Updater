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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/** Orchestrates scanning, checking, downloading and installing. */
public final class UpdateService implements AutoCloseable {
    public enum CheckSource {
        AUTO_OPEN,
        AUTO_SCHEDULE,
        MANUAL
    }

    public enum CheckState {
        IDLE,
        CHECKING,
        SUCCESS,
        FAILED,
        TIMEOUT,
        CANCELLED
    }

    public static final long DEFAULT_CHECK_TIMEOUT_MS = 45_000L;
    public static final long DEFAULT_SLEEP_JUMP_THRESHOLD_MS = 30_000L;
    public static final long DEFAULT_INSTALL_LOCK_TIMEOUT_MS = 30_000L;

    private static final class ActiveCheck {
        final String taskId;
        final CheckSource source;
        final long startedAtMs;
        final long startedAtNanos;
        final GitHubClient.RequestCancelToken cancelToken = new GitHubClient.RequestCancelToken();
        final CompletableFuture<Void> done = new CompletableFuture<>();
        final AtomicBoolean finished = new AtomicBoolean(false);
        final List<ModRow> targets;
        volatile ScheduledFuture<?> watchdog;

        ActiveCheck(String taskId, CheckSource source, List<ModRow> targets) {
            this.taskId = taskId;
            this.source = source;
            this.startedAtMs = System.currentTimeMillis();
            this.startedAtNanos = System.nanoTime();
            this.targets = targets;
        }
    }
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
    private final GitHubTokenStateManager tokenStateManager;
    private final GitHubClient github;
    private final Downloader downloader;
    private final PackageValidator validator = new PackageValidator();
    private final InstallService installer;
    private final BackupStore backups;
    private final IgnoreStore ignoreStore;
    private final PendingRestartStore pendingRestartStore;
    private final PendingImportStore pendingImportStore;
    public static final int MAX_CONCURRENT_DOWNLOADS = Settings.DEFAULT_MAX_CONCURRENT_DOWNLOADS;

    /**
     * Unified dynamic download concurrency gate shared by all download entry points
     * (single update, batch update, and market install). Supports runtime limit updates
     * (1..10), immediate wakeup on cancellation or shutdown, and zero leaked slots.
     */
    private static final class DownloadConcurrencyGate {
        private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock(true);
        private final java.util.concurrent.locks.Condition available = lock.newCondition();
        private int limit;
        private int inUse = 0;
        private int waiting = 0;
        private boolean closed = false;

        DownloadConcurrencyGate(int initialLimit) {
            this.limit = Settings.downloadConcurrencyClamp(initialLimit);
        }

        int limit() {
            lock.lock();
            try {
                return limit;
            } finally {
                lock.unlock();
            }
        }

        int inUse() {
            lock.lock();
            try {
                return inUse;
            } finally {
                lock.unlock();
            }
        }

        int waitingCount() {
            lock.lock();
            try {
                return waiting;
            } finally {
                lock.unlock();
            }
        }

        void setLimit(int newLimit) {
            int clamped = Settings.downloadConcurrencyClamp(newLimit);
            lock.lock();
            try {
                this.limit = clamped;
                available.signalAll();
            } finally {
                lock.unlock();
            }
        }

        boolean acquire(Downloader.CancelToken cancel) throws InterruptedException {
            lock.lock();
            try {
                while (inUse >= limit && !closed && (cancel == null || !cancel.isCancelled())) {
                    waiting++;
                    try {
                        available.await();
                    } finally {
                        waiting--;
                    }
                }
                if (closed || (cancel != null && cancel.isCancelled())) {
                    return false;
                }
                inUse++;
                return true;
            } finally {
                lock.unlock();
            }
        }

        void release() {
            lock.lock();
            try {
                if (inUse > 0) {
                    inUse--;
                }
                available.signalAll();
            } finally {
                lock.unlock();
            }
        }

        void signalAll() {
            lock.lock();
            try {
                available.signalAll();
            } finally {
                lock.unlock();
            }
        }

        void shutdown() {
            lock.lock();
            try {
                closed = true;
                available.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private final Map<String, Object> activeInstalls = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> activeDownloads = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> activeUpdates = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<MarketInstallResult>> activeMarketInstalls = new ConcurrentHashMap<>();
    private final Map<String, UpdateTaskStateMachine> activeTaskMachines = new ConcurrentHashMap<>();
    private final Map<String, UpdateTaskStateMachine.Snapshot> lastTaskSnapshots = new ConcurrentHashMap<>();
    private final DownloadConcurrencyGate downloadGate;
    private final java.util.concurrent.locks.ReentrantLock installLock = new java.util.concurrent.locks.ReentrantLock(true);
    private volatile long installLockTimeoutMs = DEFAULT_INSTALL_LOCK_TIMEOUT_MS;
    private final ModScanner scanner;
    private final ScheduledExecutorService pool;
    private final ExecutorService checkPool;
    private final ExecutorService downloadPool;
    private final List<ModRow> rows = new CopyOnWriteArrayList<>();
    private final Map<String, Downloader.CancelToken> cancels = new ConcurrentHashMap<>();
    private final Map<ModRow, Downloader.CancelToken> directCancels = new ConcurrentHashMap<>();
    private final List<InstallService.InstallResult> lastResults = new CopyOnWriteArrayList<>();
    private final Object checkLock = new Object();
    private final AtomicLong checkTaskSeq = new AtomicLong(0L);
    private volatile ActiveCheck activeCheck;
    private volatile CheckState lastCheckState = CheckState.IDLE;
    private volatile String lastCheckTaskId = "";
    private volatile long checkTaskTimeoutMs = DEFAULT_CHECK_TIMEOUT_MS;
    private volatile long lastClockWallMs = System.currentTimeMillis();
    private volatile long lastClockMonoNanos = System.nanoTime();
    private volatile boolean closed;
    private ScheduledFuture<?> dailyTask;

    public UpdateService(AppPaths paths, Settings settings, RepoStore repos) {
        this.paths = paths;
        this.settings = settings;
        this.repos = repos;
        this.tokenStateManager = new GitHubTokenStateManager(settings);
        this.github = new GitHubClient(settings, tokenStateManager);
        this.downloader = new Downloader(settings, tokenStateManager);
        this.installer = new InstallService(paths, settings);
        this.backups = new BackupStore(paths);
        this.ignoreStore = IgnoreStore.load(paths.ignoreFile);
        this.pendingRestartStore = PendingRestartStore.load(paths.pendingRestartFile);
        this.pendingImportStore = PendingImportStore.load(paths.pendingImportsFile, paths.importsDir);
        this.scanner = new ModScanner(paths);
        this.pool = Executors.newScheduledThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "spw-mod-updater");
            thread.setDaemon(true);
            return thread;
        });
        AtomicInteger checkThreadSeq = new AtomicInteger(0);
        this.checkPool = Executors.newFixedThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "spw-mod-checker-" + checkThreadSeq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.downloadGate = new DownloadConcurrencyGate(
                settings != null ? settings.maxConcurrentDownloads : Settings.DEFAULT_MAX_CONCURRENT_DOWNLOADS);
        AtomicInteger dlThreadSeq = new AtomicInteger(0);
        java.util.concurrent.ThreadPoolExecutor dlExecutor = new java.util.concurrent.ThreadPoolExecutor(
                Settings.MAX_CONCURRENT_DOWNLOADS_LIMIT,
                Settings.MAX_CONCURRENT_DOWNLOADS_LIMIT,
                30L,
                TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "spw-mod-downloader-" + dlThreadSeq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        dlExecutor.allowCoreThreadTimeOut(true);
        this.downloadPool = dlExecutor;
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

    public GitHubTokenStateManager tokenStateManager() {
        return tokenStateManager;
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

    /** One read-only catalog snapshot shared by the restore window and settings statistics. */
    public BackupStore.ScanResult backupScan() {
        return backups.scan();
    }

    public int clearBackups() {
        return installer.clearBackups();
    }

    public List<PendingRestartStore.Entry> pendingRestarts() {
        return pendingRestartStore.entries();
    }

    public int pendingRestartCount() {
        return pendingRestartStore.count();
    }

    public PendingRestartStore pendingRestartStore() {
        return pendingRestartStore;
    }

    public PendingImportStore pendingImportStore() {
        return pendingImportStore;
    }

    public boolean confirmNativeImportCompleted(String pluginId) {
        boolean removed = pendingImportStore.confirmImportedAndCleanup(pluginId);
        refresh();
        return removed;
    }

    public record PreparedNativeImport(
            String pluginId,
            String name,
            String version,
            String sha256,
            long sizeBytes,
            Path logicalFile,
            Path physicalFile,
            boolean reusedExisting,
            boolean alreadyInstalledLocally,
            String repoUrl) {

        public PreparedNativeImport(
                String pluginId,
                String name,
                String version,
                String sha256,
                long sizeBytes,
                Path logicalFile,
                Path physicalFile,
                boolean reusedExisting,
                boolean alreadyInstalledLocally) {
            this(pluginId, name, version, sha256, sizeBytes, logicalFile, physicalFile,
                    reusedExisting, alreadyInstalledLocally, "");
        }

        public PreparedNativeImport withRepoUrl(String url) {
            return new PreparedNativeImport(pluginId, name, version, sha256, sizeBytes,
                    logicalFile, physicalFile, reusedExisting, alreadyInstalledLocally,
                    url == null ? "" : url.trim());
        }
    }

    /**
     * Validates a downloaded {@code .spmod} package and stages it atomically into
     * {@code paths.importsDir} for Salt Player's native local import dialog.
     *
     * <p>Strictly mutually exclusive with {@link InstallService#installNew}: never writes
     * to {@code pluginsRoot} and never adds an entry to {@link PendingRestartStore}.</p>
     */
    public PreparedNativeImport prepareNativeImportPackage(Path downloadedPackage, ReleaseInfo release) throws UpdateError {
        if (downloadedPackage == null || !Files.isRegularFile(downloadedPackage)) {
            throw UpdateError.of("IMPORT-MISSING", "下载的安装包不存在，无法准备原生导入", "请重新下载后再试。");
        }
        PackageValidator.PackageInfo info = validator.inspectNew(downloadedPackage, release);
        if (info.id() == null || info.id().isBlank() || info.version() == null || info.version().isBlank()) {
            throw UpdateError.of("IMPORT-MANIFEST", "安装包清单缺少有效的 Plugin-Id 或 Plugin-Version", "请联系作者检查安装包清单。");
        }
        long sizeBytes;
        String sha256;
        try {
            sizeBytes = Files.size(downloadedPackage);
            if (sizeBytes < 128L) {
                throw UpdateError.of("IMPORT-EMPTY", "安装包文件过小或不完整（" + sizeBytes + " 字节）", "请重新下载后再试。");
            }
            sha256 = computeSha256Hex(downloadedPackage);
            Files.createDirectories(paths.importsDir);
        } catch (UpdateError err) {
            throw err;
        } catch (IOException io) {
            throw UpdateError.of("IMPORT-IO", "准备原生导入目录或读取安装包失败: " + io.getMessage(),
                    "检查磁盘空间或数据目录权限。", io);
        }

        String safeBase = (info.id() + "-" + info.version()).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        Path primaryTarget = paths.importsDir.resolve(safeBase + ".spmod");
        Path finalLogical = primaryTarget;
        boolean reusedExisting = false;

        try {
            if (Files.isRegularFile(primaryTarget)) {
                String existingSha = "";
                try {
                    existingSha = computeSha256Hex(primaryTarget);
                } catch (IOException ignored) {
                    // Existing file may be locked by an ongoing import; allocate a unique filename instead.
                }
                if (sha256.equalsIgnoreCase(existingSha)) {
                    reusedExisting = true;
                } else {
                    String shortSha = sha256.length() >= 8 ? sha256.substring(0, 8) : Long.toString(System.currentTimeMillis());
                    Path alt = paths.importsDir.resolve(safeBase + "-" + shortSha + ".spmod");
                    if (Files.isRegularFile(alt)) {
                        String altSha = "";
                        try {
                            altSha = computeSha256Hex(alt);
                        } catch (IOException ignored) {
                        }
                        if (sha256.equalsIgnoreCase(altSha)) {
                            finalLogical = alt;
                            reusedExisting = true;
                        } else {
                            finalLogical = paths.importsDir.resolve(safeBase + "-" + System.currentTimeMillis() + ".spmod");
                        }
                    } else {
                        finalLogical = alt;
                    }
                }
            }

            if (!reusedExisting) {
                Path temp = paths.importsDir.resolve(".importing-" + java.util.UUID.randomUUID() + ".tmp");
                try {
                    Files.copy(downloadedPackage, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    try {
                        Files.move(temp, finalLogical, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException atomicFallback) {
                        Files.move(temp, finalLogical, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException io) {
            throw UpdateError.of("IMPORT-STAGE-FAILED", "写入原生导入暂存文件失败: " + io.getMessage(),
                    "检查磁盘空间或文件权限后重试。", io);
        }

        Path finalPhysical = paths.physicalImportsDir.resolve(finalLogical.getFileName());
        boolean alreadyInstalled = rows.stream().anyMatch(r -> r.mod != null && info.id().equals(r.mod.id));
        pendingImportStore.record(new PendingImportStore.Entry(
                info.id(),
                info.name(),
                info.version(),
                sha256,
                finalLogical.toAbsolutePath().normalize().toString(),
                finalPhysical.toAbsolutePath().normalize().toString(),
                System.currentTimeMillis()
        ));
        Log.info("[NativeImport] 已准备原生导入文件: id=" + info.id() + " ver=" + info.version()
                + " size=" + sizeBytes + " sha256=" + sha256.substring(0, Math.min(12, sha256.length()))
                + " reused=" + reusedExisting + " physical=" + finalPhysical);
        return new PreparedNativeImport(
                info.id(),
                info.name(),
                info.version(),
                sha256,
                sizeBytes,
                finalLogical.toAbsolutePath().normalize(),
                finalPhysical.toAbsolutePath().normalize(),
                reusedExisting,
                alreadyInstalled
        );
    }

    private static String computeSha256Hex(Path file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16 * 1024];
            try (java.io.InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buf)) > 0) {
                    digest.update(buf, 0, read);
                }
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(Locale.ROOT, "%02X", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }

    /**
     * Downloads and validates a market plugin into {@code physicalImportsDir} for Salt Player's
     * native local import flow (mutually exclusive with {@link #installFromRepo}).
     */
    public CompletableFuture<PreparedNativeImport> downloadForNativeImport(GitHubRepoItem item,
                                                                           ReleaseInfo selectedRelease,
                                                                           Listener listener) {
        if (closed || item == null) {
            return CompletableFuture.failedFuture(UpdateError.of("MARKET-CLOSED", "更新服务已关闭", ""));
        }
        CompletableFuture<PreparedNativeImport> created = new CompletableFuture<>();
        try {
            downloadPool.execute(() -> {
                ModRow progressRow = null;
                Downloader.CancelToken marketToken = null;
                ModRow activeProgressRowRef = null;
                try {
                    ModInfo probe = new ModInfo("market." + item.name(), item.name(), "0.0.0",
                            item.owner(), "", item.htmlUrl(), item.name() + "-market", null, null, true, false);
                    progressRow = new ModRow(probe);
                    progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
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
                    progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    progressRow.status = ModRow.Status.DOWNLOADING;
                    progressRow.message = "准备下载…";
                    listener.onProgress(progressRow, new Downloader.Progress(0, 0, 0, 0));
                    String extension = asset.name().toLowerCase(Locale.ROOT).endsWith(".zip")
                            ? ".zip" : ".spmod";
                    Path target = paths.downloadsDir.resolve(
                            ("market-" + item.owner() + "-" + item.name() + "-" + release.displayVersion() + extension)
                                    .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_"));
                    listener.onStatus("正在下载 " + item.fullName() + " " + release.displayVersion() + "…");
                    final ModRow activeProgressRow = progressRow;
                    activeProgressRowRef = activeProgressRow;
                    marketToken = new Downloader.CancelToken();
                    directCancels.put(activeProgressRow, marketToken);
                    cancels.put(activeProgressRow.mod.id, marketToken);
                    Path downloaded = target;
                    boolean needNetworkDownload = true;
                    if (Files.isRegularFile(target)) {
                        try {
                            validator.inspectNew(target, release);
                            listener.onStatus("复用已下载安装包 " + target.getFileName());
                            needNetworkDownload = false;
                        } catch (UpdateError invalid) {
                            Log.warn("原生导入已有下载包无效，重新下载: " + invalid.copyText());
                        }
                    }
                    if (needNetworkDownload) {
                        if (downloadGate.inUse() >= downloadGate.limit()) {
                            activeProgressRow.message = "排队等待下载…";
                            listener.onRowChanged(activeProgressRow);
                            listener.onStatus("排队等待下载 " + item.fullName() + "…");
                        }
                        boolean marketSlot = downloadGate.acquire(marketToken);
                        if (!marketSlot) {
                            throw UpdateError.of("DL-CANCELLED", "下载已取消", "");
                        }
                        try {
                            downloaded = downloader.download(asset, target, progress -> {
                                activeProgressRow.mutate(r -> {
                                    r.percent = progress.percent();
                                    r.done = progress.done();
                                    r.total = progress.total();
                                    r.bytesPerSecond = progress.bytesPerSecond();
                                    r.message = "正在下载 " + progress.humanBytes() + " / " + progress.humanTotal();
                                });
                                listener.onProgress(activeProgressRow, progress);
                                if (progress.percent() >= 0) {
                                    listener.onStatus("下载中 " + progress.percent() + "% · " + progress.humanSpeed());
                                } else {
                                    listener.onStatus("下载中 · " + progress.humanBytes());
                                }
                            }, marketToken);
                        } finally {
                            downloadGate.release();
                        }
                    }
                    directCancels.remove(activeProgressRow, marketToken);
                    cancels.remove(activeProgressRow.mod.id, marketToken);
                    progressRow.mutate(r -> {
                        r.status = ModRow.Status.DOWNLOADED;
                        r.bytesPerSecond = 0;
                        r.message = "正在校验并准备原生导入文件…";
                    });
                    listener.onRowChanged(progressRow);
                    PreparedNativeImport prepared = prepareNativeImportPackage(downloaded, release);
                    try {
                        Files.deleteIfExists(downloaded);
                    } catch (IOException ignored) {
                    }
                    String htmlUrl = item.htmlUrl();
                    if (htmlUrl == null || htmlUrl.isBlank()) {
                        htmlUrl = "https://github.com/" + item.fullName();
                    }
                    repos.put(prepared.pluginId(), htmlUrl);
                    prepared = prepared.withRepoUrl(htmlUrl);
                    progressRow.mutate(r -> {
                        r.status = ModRow.Status.INSTALLING;
                        r.bytesPerSecond = 0;
                        r.message = "下载完成，正在执行自动热导入…";
                    });
                    listener.onRowChanged(progressRow);
                    created.complete(prepared);
                } catch (UpdateError error) {
                    if (progressRow != null) {
                        progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                        progressRow.status = "DL-CANCELLED".equals(error.code())
                                ? ModRow.Status.CANCELLED : ModRow.Status.ERROR;
                        progressRow.bytesPerSecond = 0;
                        progressRow.error = error;
                        listener.onRowChanged(progressRow);
                    }
                    created.completeExceptionally(error);
                } catch (Throwable failure) {
                    if (failure instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    UpdateError wrapped = UpdateError.of("IMPORT-DOWNLOAD",
                            "准备原生导入失败: " + failure.getMessage(), "查看日志并重试。", failure);
                    if (progressRow != null) {
                        progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                        progressRow.status = ModRow.Status.ERROR;
                        progressRow.bytesPerSecond = 0;
                        progressRow.error = wrapped;
                        listener.onRowChanged(progressRow);
                    }
                    created.completeExceptionally(wrapped);
                } finally {
                    if (activeProgressRowRef != null && marketToken != null) {
                        directCancels.remove(activeProgressRowRef, marketToken);
                    }
                    if (activeProgressRowRef != null && marketToken != null) {
                        cancels.remove(activeProgressRowRef.mod.id, marketToken);
                    }
                }
            });
        } catch (Throwable rejected) {
            created.completeExceptionally(UpdateError.of("IMPORT-REJECTED",
                    "下载任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected));
        }
        return created;
    }

    public List<PendingRestartStore.ReconciledEntry> reconcilePendingRestartsOnStartup() {
        return pendingRestartStore.reconcileOnStartup(
                ProcessHandle.current().pid(),
                PendingRestartStore.currentHostStartTimeMs(),
                scanner.scan());
    }

    private final Object refreshLock = new Object();

    public void refresh() {
        synchronized (refreshLock) {
            List<ModInfo> scanned = scanner.scan();
            Map<String, ModRow> previous = new LinkedHashMap<>();
            for (ModRow row : rows) {
                previous.put(row.mod.id, row);
            }
            List<ModRow> next = new ArrayList<>();
            for (ModInfo info : scanned) {
                ModRow old = previous.get(info.id);
                ModRow row;
                if (old != null && old.mod.version.equals(info.version) && old.mod.enabled == info.enabled) {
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
    }

    public CompletableFuture<Void> checkOne(ModRow row, Listener listener) {
        if (closed || row == null) {
            return CompletableFuture.completedFuture(null);
        }
        String taskId = "CHK-ONE-" + checkTaskSeq.incrementAndGet();
        GitHubClient.RequestCancelToken token = new GitHubClient.RequestCancelToken();
        CompletableFuture<Void> done = new CompletableFuture<>();
        ScheduledFuture<?> watchdog = pool.schedule(() -> {
            if (!done.isDone()) {
                token.cancel("single-check-timeout");
                Log.warn("[CHECK] taskId=" + taskId + " plugin=" + (row.mod != null ? row.mod.id : "?")
                        + " state=TIMEOUT reason=single-check-timeout");
                done.complete(null);
            }
        }, Math.max(500L, Math.min(checkTaskTimeoutMs, 25_000L)), TimeUnit.MILLISECONDS);
        try {
            checkPool.execute(() -> {
                try {
                    checkInternal(row, listener, taskId, token);
                } finally {
                    watchdog.cancel(false);
                    done.complete(null);
                }
            });
        } catch (Throwable rejected) {
            watchdog.cancel(false);
            Log.warn("[CHECK] taskId=" + taskId + " state=FAILED reason=" + rejected.getClass().getSimpleName());
            done.complete(null);
        }
        return done;
    }

    public CompletableFuture<Void> checkAll(Listener listener, boolean userInitiated) {
        return checkAll(listener, userInitiated ? CheckSource.MANUAL : CheckSource.AUTO_SCHEDULE);
    }

    public CompletableFuture<Void> checkAll(Listener listener, CheckSource source) {
        CheckSource effectiveSource = source != null ? source : CheckSource.MANUAL;
        if (closed) {
            return CompletableFuture.completedFuture(null);
        }
        detectSleepResumeJumpMs();

        ActiveCheck existingToCancel = null;
        ActiveCheck task;
        synchronized (checkLock) {
            ActiveCheck current = activeCheck;
            if (current != null && !current.finished.get()) {
                long elapsedMs = (System.nanoTime() - current.startedAtNanos) / 1_000_000L;
                boolean stale = elapsedMs >= checkTaskTimeoutMs;
                if (effectiveSource == CheckSource.AUTO_OPEN && !stale) {
                    Log.info("[CHECK] taskId=" + current.taskId + " source=" + effectiveSource
                            + " action=REUSE_ACTIVE elapsedMs=" + elapsedMs);
                    return current.done;
                }
                existingToCancel = current;
            }
        }
        if (existingToCancel != null) {
            finishCheckTask(existingToCancel, CheckState.CANCELLED, listener,
                    "superseded-by-" + effectiveSource);
        }

        refresh();
        List<ModRow> targets = new ArrayList<>(rows);
        String taskId = "CHK-" + checkTaskSeq.incrementAndGet();
        task = new ActiveCheck(taskId, effectiveSource, targets);
        synchronized (checkLock) {
            activeCheck = task;
            lastCheckTaskId = taskId;
            lastCheckState = CheckState.CHECKING;
        }
        Log.info("[CHECK] taskId=" + taskId + " source=" + effectiveSource + " state=START targets="
                + targets.size() + " thread=" + Thread.currentThread().getName());

        if (targets.isEmpty()) {
            notifyStatus(listener, "没有找到已安装的模组");
            finishCheckTask(task, CheckState.SUCCESS, listener, "empty-targets");
            return task.done;
        }
        notifyStatus(listener, "正在检查 " + targets.size() + " 个模组…");

        long timeoutMs = Math.max(200L, checkTaskTimeoutMs);
        try {
            task.watchdog = pool.schedule(() -> {
                if (!task.finished.get()) {
                    finishCheckTask(task, CheckState.TIMEOUT, listener,
                            "watchdog-timeout-" + timeoutMs + "ms");
                }
            }, timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable scheduleFailed) {
            Log.warn("[CHECK] taskId=" + taskId + " watchdog-schedule-failed=" + scheduleFailed.getMessage());
        }

        AtomicInteger remaining = new AtomicInteger(targets.size());
        AtomicInteger errorCount = new AtomicInteger(0);
        for (ModRow row : targets) {
            try {
                checkPool.execute(() -> {
                    try {
                        if (!task.cancelToken.isCancelled() && !task.finished.get()) {
                            checkInternal(row, listener, taskId, task.cancelToken);
                            if (row.status == ModRow.Status.ERROR) {
                                errorCount.incrementAndGet();
                            }
                        }
                    } catch (Throwable unexpected) {
                        errorCount.incrementAndGet();
                        Log.warn("[CHECK] taskId=" + taskId + " plugin=" + (row.mod != null ? row.mod.id : "?")
                                + " unexpected=" + unexpected.getClass().getSimpleName());
                    } finally {
                        if (remaining.decrementAndGet() == 0) {
                            CheckState finalState = task.cancelToken.isCancelled()
                                    ? CheckState.CANCELLED
                                    : (errorCount.get() == targets.size() ? CheckState.FAILED : CheckState.SUCCESS);
                            finishCheckTask(task, finalState, listener,
                                    finalState == CheckState.FAILED ? "all-targets-failed" : "all-targets-done");
                        }
                    }
                });
            } catch (Throwable rejected) {
                errorCount.incrementAndGet();
                Log.warn("[CHECK] taskId=" + taskId + " submit-rejected=" + rejected.getClass().getSimpleName());
                if (remaining.decrementAndGet() == 0) {
                    finishCheckTask(task, CheckState.FAILED, listener, "executor-rejected");
                }
            }
        }
        return task.done;
    }

    private void finishCheckTask(ActiveCheck task, CheckState terminalState, Listener listener, String reason) {
        if (task == null || !task.finished.compareAndSet(false, true)) {
            return;
        }
        ScheduledFuture<?> wd = task.watchdog;
        if (wd != null) {
            wd.cancel(false);
        }
        if (terminalState == CheckState.TIMEOUT || terminalState == CheckState.CANCELLED) {
            task.cancelToken.cancel(reason);
            boolean sleepResumeCancel = terminalState == CheckState.CANCELLED
                    && reason != null && reason.startsWith("system-sleep-resume");
            // Reset any rows still stuck in CHECKING so UI never shows eternal CHECKING state
            for (ModRow row : task.targets) {
                if (row != null && row.status == ModRow.Status.CHECKING) {
                    if (sleepResumeCancel) {
                        row.mutate(r -> {
                            r.lastActivity = ModRow.ActivitySource.CHECK;
                            r.status = ModRow.Status.UNKNOWN;
                            r.error = null;
                            r.message = "休眠恢复后已重置检查状态，请重新检查";
                            r.checkedAt = System.currentTimeMillis();
                        });
                    } else {
                        UpdateError err = terminalState == CheckState.TIMEOUT
                                ? UpdateError.of("NET-TIMEOUT", "检查更新超时（网络或系统休眠中断）", "请检查网络连接或代理后重新点击检查更新。")
                                : UpdateError.of("CHECK-CANCELLED", "检查已取消", "可以随时重新点击检查更新。");
                        row.mutate(r -> {
                            r.lastActivity = ModRow.ActivitySource.CHECK;
                            r.status = ModRow.Status.ERROR;
                            r.error = err;
                            r.message = err.userMessage();
                            r.checkedAt = System.currentTimeMillis();
                        });
                    }
                    notifyRow(listener, row);
                }
            }
        }
        long elapsedMs = (System.nanoTime() - task.startedAtNanos) / 1_000_000L;
        synchronized (checkLock) {
            if (activeCheck == task) {
                activeCheck = null;
            }
            lastCheckState = terminalState;
        }
        long updates = rows.stream().filter(ModRow::hasUpdate).filter(r -> !r.ignored).count();
        if (terminalState == CheckState.TIMEOUT) {
            notifyStatus(listener, "检查超时，已自动释放状态（可重新检查）");
        } else if (terminalState == CheckState.CANCELLED) {
            notifyStatus(listener, "检查已取消");
        } else {
            notifyStatus(listener, "检查完成：" + updates + " 个可更新");
        }
        Log.info("[CHECK] taskId=" + task.taskId + " source=" + task.source + " state=" + terminalState
                + " reason=" + reason + " elapsedMs=" + elapsedMs + " updates=" + updates
                + " resetAt=" + System.currentTimeMillis() + " thread=" + Thread.currentThread().getName());
        task.done.complete(null);
    }

    /**
     * Cancels any currently running check-all task immediately, disconnecting its
     * in-flight HTTP connections and completing its future cleanly.
     */
    public boolean cancelActiveCheck(String reason) {
        ActiveCheck current = activeCheck;
        if (current == null || current.finished.get()) {
            return false;
        }
        finishCheckTask(current, CheckState.CANCELLED, NONE,
                (reason == null || reason.isBlank()) ? "manual-cancel" : reason);
        return true;
    }

    /**
     * Detects Windows sleep/hibernate resume via wall-clock vs monotonic-clock divergence.
     * When a jump exceeds {@link #DEFAULT_SLEEP_JUMP_THRESHOLD_MS}, clears cached proxy
     * state and cancels any stale pre-sleep check task so post-resume UI never stays stuck.
     *
     * @return detected jump in ms (> 0 if sleep/resume detected), or 0 otherwise.
     */
    public long detectSleepResumeJumpMs() {
        return detectSleepResumeJumpMs(System.currentTimeMillis(), System.nanoTime());
    }

    /** Package/test hook allowing deterministic sleep-resume clock-jump simulation. */
    public long detectSleepResumeJumpMs(long nowWallMs, long nowMonoNanos) {
        long wallDelta = nowWallMs - lastClockWallMs;
        long monoDelta = (nowMonoNanos - lastClockMonoNanos) / 1_000_000L;
        lastClockWallMs = nowWallMs;
        lastClockMonoNanos = nowMonoNanos;
        long jumpMs = wallDelta - monoDelta;
        if (jumpMs > DEFAULT_SLEEP_JUMP_THRESHOLD_MS) {
            ProxySupport.clearCache();
            ActiveCheck stale = activeCheck;
            String staleId = stale != null ? stale.taskId : "none";
            Log.warn("[CHECK] detected system sleep/resume clockJump=" + jumpMs
                    + "ms staleTaskId=" + staleId + " -> clearing proxy cache & recovering stale check");
            if (stale != null && !stale.finished.get()) {
                finishCheckTask(stale, CheckState.CANCELLED, NONE, "system-sleep-resume-" + jumpMs + "ms");
            }
            return jumpMs;
        }
        return 0L;
    }

    public boolean isCheckInFlight() {
        ActiveCheck current = activeCheck;
        return current != null && !current.finished.get();
    }

    public String activeCheckTaskId() {
        ActiveCheck current = activeCheck;
        return (current != null && !current.finished.get()) ? current.taskId : "";
    }

    public CheckState lastCheckState() {
        return lastCheckState;
    }

    public String lastCheckTaskId() {
        return lastCheckTaskId;
    }

    public void setCheckTaskTimeoutMsForTest(long timeoutMs) {
        this.checkTaskTimeoutMs = Math.max(100L, timeoutMs);
    }

    public boolean isCheckPoolShutdown() {
        return checkPool.isShutdown();
    }

    /**
     * Downloads a plugin package on the dedicated bounded {@code downloadPool} (up to
     * {@link #MAX_CONCURRENT_DOWNLOADS} simultaneous plugin downloads), deduplicating
     * concurrent triggers for the same plugin ID while allowing different plugins to
     * download truly in parallel.
     */
    public CompletableFuture<Void> download(ModRow row, Listener listener) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.completedFuture(null);
        }
        String pluginId = row.mod.id;
        CompletableFuture<Void> created = new CompletableFuture<>();
        CompletableFuture<Void> existing = activeDownloads.putIfAbsent(pluginId, created);
        if (existing != null) {
            return existing;
        }
        UpdateTaskStateMachine sm = beginTask(pluginId);
        try {
            downloadPool.execute(() -> {
                try {
                    downloadInternal(row, listener, sm);
                } catch (Throwable unexpected) {
                    UpdateError err = UpdateError.of("DL-UNEXPECTED",
                            "下载任务异常: " + unexpected.getMessage(), "请重试或查看日志。", unexpected);
                    sm.transition(UpdateTaskStateMachine.Stage.FAILED, "DOWNLOAD_FAILED", err.userMessage(), err, unexpected);
                    row.mutate(r -> {
                        r.status = ModRow.Status.ERROR;
                        r.error = err;
                        r.message = err.userMessage();
                    });
                    notifyRow(listener, row);
                } finally {
                    activeDownloads.remove(pluginId, created);
                    finishTask(pluginId, sm);
                    created.complete(null);
                }
            });
        } catch (Throwable rejected) {
            UpdateError err = UpdateError.of("DL-REJECTED",
                    "下载任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected);
            sm.transition(UpdateTaskStateMachine.Stage.FAILED, "DOWNLOAD_FAILED", err.userMessage(), err, rejected);
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = err;
                r.message = err.userMessage();
            });
            notifyRow(listener, row);
            activeDownloads.remove(pluginId, created);
            finishTask(pluginId, sm);
            created.complete(null);
        }
        return created;
    }

    public int maxConcurrentDownloads() {
        return downloadGate.limit();
    }

    public void setMaxConcurrentDownloads(int limit) {
        int clamped = Settings.downloadConcurrencyClamp(limit);
        if (settings != null) {
            settings.maxConcurrentDownloads = clamped;
        }
        downloadGate.setLimit(clamped);
    }

    public int inFlightNetworkDownloads() {
        return downloadGate.inUse();
    }

    public int queuedDownloadCount() {
        return downloadGate.waitingCount();
    }

    public int activeDownloadCount() {
        return activeDownloads.size() + activeUpdates.size() + activeMarketInstalls.size();
    }

    public int activeUpdateCount() {
        return activeUpdates.size();
    }

    public int activeInstallCount() {
        return activeInstalls.size();
    }

    public boolean isAnyUpdateOrDownloadActive() {
        return !activeDownloads.isEmpty() || !activeUpdates.isEmpty()
                || !activeMarketInstalls.isEmpty() || !activeInstalls.isEmpty();
    }

    public boolean isInstallLockHeld() {
        return installLock.isLocked();
    }

    public void setInstallLockTimeoutMsForTest(long timeoutMs) {
        this.installLockTimeoutMs = Math.max(50L, timeoutMs);
    }

    /** Test hook: runs {@code action} while legitimately holding the install lock on the caller thread. */
    public void runWithInstallLockForTest(Runnable action) {
        installLock.lock();
        try {
            if (action != null) {
                action.run();
            }
        } finally {
            installLock.unlock();
        }
    }

    public UpdateTaskStateMachine.Snapshot taskSnapshot(String pluginId) {
        if (pluginId == null) return null;
        UpdateTaskStateMachine live = activeTaskMachines.get(pluginId);
        if (live != null) {
            return live.snapshot();
        }
        return lastTaskSnapshots.get(pluginId);
    }

    public boolean isTaskActive(String pluginId) {
        return pluginId != null && activeTaskMachines.containsKey(pluginId);
    }

    private UpdateTaskStateMachine beginTask(String pluginId) {
        UpdateTaskStateMachine sm = new UpdateTaskStateMachine(pluginId);
        activeTaskMachines.put(pluginId, sm);
        lastTaskSnapshots.put(pluginId, sm.snapshot());
        return sm;
    }

    private void finishTask(String pluginId, UpdateTaskStateMachine sm) {
        if (sm == null) return;
        sm.recordEvent("UPDATE_CLEANED", "cleanup-complete stage=" + sm.stage(), null);
        lastTaskSnapshots.put(pluginId, sm.snapshot());
        activeTaskMachines.remove(pluginId, sm);
    }

    /**
     * Unified download -> validate -> install pipeline for single-plugin and batch updates.
     *
     * <p>Deduplicates concurrent requests for the same plugin ID, strictly gates installation on
     * {@link ModRow.Status#DOWNLOADED} with an existing validated package file (never overwriting
     * download failures with {@code INS-NO-FILE}), and serializes the final install phase via
     * timed {@link java.util.concurrent.locks.ReentrantLock} so concurrent batch downloads install
     * safely one by one without risking permanent deadlock.</p>
     */
    public CompletableFuture<Void> downloadAndInstall(ModRow row, Listener listener) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.completedFuture(null);
        }
        String pluginId = row.mod.id;
        CompletableFuture<Void> created = new CompletableFuture<>();
        CompletableFuture<Void> existing = activeUpdates.putIfAbsent(pluginId, created);
        if (existing != null) {
            return existing;
        }
        UpdateTaskStateMachine sm = beginTask(pluginId);
        try {
            downloadPool.execute(() -> {
                try {
                    if (closed) {
                        sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "service-closed");
                        return;
                    }
                    // Clear stale error from any previous attempt before starting download
                    row.mutate(r -> r.error = null);
                    downloadInternal(row, listener, sm);
                    if (closed) {
                        sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "service-closed");
                        return;
                    }
                    // Strict gate: never enter install if download failed, was cancelled, or did not reach DOWNLOADED
                    if (row.status != ModRow.Status.DOWNLOADED) {
                        return;
                    }
                    Path pkg = row.downloaded;
                    if (pkg == null || !Files.isRegularFile(pkg)) {
                        UpdateError missing = UpdateError.of(
                                "INS-NO-FILE",
                                "下载已完成但安装包文件不存在",
                                "请检查下载目录权限或杀毒软件隔离记录后重试。"
                        );
                        sm.transition(UpdateTaskStateMachine.Stage.FAILED, "INSTALL_FAILED", missing.userMessage(), missing, null);
                        row.mutate(r -> {
                            r.status = ModRow.Status.ERROR;
                            r.error = missing;
                            r.message = missing.userMessage();
                        });
                        notifyRow(listener, row);
                        return;
                    }
                    installInternal(row, listener, sm);
                } catch (Throwable unexpected) {
                    UpdateError err = UpdateError.of("UPD-UNEXPECTED",
                            "更新流程异常: " + unexpected.getMessage(), "查看日志并重试。", unexpected);
                    sm.transition(UpdateTaskStateMachine.Stage.FAILED, "UPDATE_FAILED", err.userMessage(), err, unexpected);
                    row.mutate(r -> {
                        r.status = ModRow.Status.ERROR;
                        r.error = err;
                        r.message = err.userMessage();
                    });
                    notifyRow(listener, row);
                } finally {
                    activeUpdates.remove(pluginId, created);
                    finishTask(pluginId, sm);
                    created.complete(null);
                }
            });
        } catch (Throwable rejected) {
            UpdateError err = UpdateError.of("UPD-REJECTED",
                    "更新任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected);
            sm.transition(UpdateTaskStateMachine.Stage.FAILED, "UPDATE_FAILED", err.userMessage(), err, rejected);
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = err;
                r.message = err.userMessage();
            });
            notifyRow(listener, row);
            activeUpdates.remove(pluginId, created);
            finishTask(pluginId, sm);
            created.complete(null);
        }
        return created;
    }

    public boolean isUpdateInFlight(String pluginId) {
        return pluginId != null && activeUpdates.containsKey(pluginId);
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
            Object installToken = new Object();
            boolean lockAcquired = false;
            try {
                lockAcquired = installLock.tryLock(installLockTimeoutMs, TimeUnit.MILLISECONDS);
                if (!lockAcquired) {
                    UpdateError timeoutErr = UpdateError.of("INS-LOCK-TIMEOUT",
                            "等待安装锁超时，无法执行恢复备份", "请稍后重试。");
                    row.mutate(r -> {
                        r.status = ModRow.Status.ERROR;
                        r.error = timeoutErr;
                        r.message = timeoutErr.userMessage();
                    });
                    notifyRow(listener, row);
                    return new InstallService.InstallOutcome(InstallService.Status.FAILED,
                            timeoutErr.userMessage(), timeoutErr, null, "");
                }
                activeInstalls.put(row.mod.id, installToken);
                // Guard backups are re-verified immediately before restore (metadata identity,
                // path containment, SUCCEEDED state, non-empty package, declared size and SHA-256).
                if (backups.isGuardEntry(entry)) {
                    String guardFailure = backups.verifyGuardBackupForRestore(entry);
                    if (!guardFailure.isBlank()) {
                        UpdateError verifyErr = UpdateError.of(
                                "GUARD-BACKUP-INVALID",
                                "热更新守护备份校验失败: " + guardFailure,
                                "备份文件或元数据可能已变化，请刷新备份列表后重试。");
                        row.mutate(r -> {
                            r.status = ModRow.Status.ERROR;
                            r.error = verifyErr;
                            r.message = verifyErr.userMessage();
                        });
                        notifyRow(listener, row);
                        return new InstallService.InstallOutcome(InstallService.Status.FAILED,
                                verifyErr.userMessage(), verifyErr, null, "");
                    }
                }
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
                        pendingRestartStore.recordDirect(
                                row.mod.id, row.mod.displayName(), row.mod.version, entry.oldVersion(),
                                PendingRestartStore.OperationType.UPDATE);
                        Host.toast(row.mod.displayName() + " 已恢复到 " + entry.oldVersion() + "，重启 Salt Player 后生效",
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
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                UpdateError err = UpdateError.of("INS-CANCELLED", "恢复备份已取消", "");
                return new InstallService.InstallOutcome(InstallService.Status.FAILED, err.userMessage(), err, null, "");
            } finally {
                activeInstalls.remove(row.mod.id, installToken);
                if (lockAcquired) {
                    installLock.unlock();
                }
            }
        }, pool);
    }

    public CompletableFuture<Void> install(ModRow row, Listener listener) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.completedFuture(null);
        }
        String pluginId = row.mod.id;
        CompletableFuture<Void> created = new CompletableFuture<>();
        CompletableFuture<Void> existing = activeUpdates.putIfAbsent(pluginId, created);
        if (existing != null) {
            return existing;
        }
        UpdateTaskStateMachine sm = beginTask(pluginId);
        try {
            pool.execute(() -> {
                try {
                    installInternal(row, listener, sm);
                } finally {
                    activeUpdates.remove(pluginId, created);
                    finishTask(pluginId, sm);
                    created.complete(null);
                }
            });
        } catch (Throwable rejected) {
            UpdateError err = UpdateError.of("INS-REJECTED",
                    "安装任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected);
            sm.transition(UpdateTaskStateMachine.Stage.FAILED, "INSTALL_FAILED", err.userMessage(), err, rejected);
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = err;
                r.message = err.userMessage();
            });
            notifyRow(listener, row);
            activeUpdates.remove(pluginId, created);
            finishTask(pluginId, sm);
            created.complete(null);
        }
        return created;
    }

    private void checkInternal(ModRow row, Listener listener) {
        checkInternal(row, listener, "CHK-DIRECT", null);
    }

    private void checkInternal(ModRow row, Listener listener, String taskId,
                               GitHubClient.RequestCancelToken cancelToken) {
        if (closed || (cancelToken != null && cancelToken.isCancelled())) {
            return;
        }
        long reqStartNanos = System.nanoTime();
        row.lastActivity = ModRow.ActivitySource.CHECK;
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
            Log.info("[CHECK] taskId=" + taskId + " plugin=" + row.mod.id + " repo=" + repo.slug()
                    + " state=HTTP_START thread=" + Thread.currentThread().getName());
            ReleaseInfo release = github.latestRelease(row.mod, repo, cancelToken);
            long reqElapsedMs = (System.nanoTime() - reqStartNanos) / 1_000_000L;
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
            Log.info("[CHECK] taskId=" + taskId + " plugin=" + row.mod.id + " state=HTTP_DONE elapsedMs="
                    + reqElapsedMs + " result=" + row.status);
        } catch (UpdateError error) {
            long reqElapsedMs = (System.nanoTime() - reqStartNanos) / 1_000_000L;
            row.lastActivity = ModRow.ActivitySource.CHECK;
            row.status = ModRow.Status.ERROR;
            row.error = error;
            row.message = error.userMessage();
            row.checkedAt = System.currentTimeMillis();
            Log.warn("[CHECK] taskId=" + taskId + " plugin=" + row.mod.id + " state=HTTP_ERROR code="
                    + error.code() + " elapsedMs=" + reqElapsedMs + " msg=" + error.userMessage());
        } catch (Throwable failure) {
            long reqElapsedMs = (System.nanoTime() - reqStartNanos) / 1_000_000L;
            row.lastActivity = ModRow.ActivitySource.CHECK;
            row.status = ModRow.Status.ERROR;
            row.error = UpdateError.of("CHECK-UNEXPECTED", "检查更新时发生异常: " + failure.getMessage(),
                    "查看日志并重试。", failure);
            row.message = row.error.userMessage();
            row.checkedAt = System.currentTimeMillis();
            Log.error("[CHECK] taskId=" + taskId + " plugin=" + row.mod.id + " state=UNEXPECTED elapsedMs="
                    + reqElapsedMs, failure);
        }
        notifyRow(listener, row);
    }

    private void downloadInternal(ModRow row, Listener listener, UpdateTaskStateMachine sm) {
        if (closed) {
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "service-closed");
            }
            return;
        }
        if (row.release == null) {
            checkInternal(row, listener);
            if (row.release == null || row.error != null
                    || row.status == ModRow.Status.ERROR || row.status == ModRow.Status.NO_REPO) {
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.FAILED, "DOWNLOAD_FAILED",
                            row.message != null ? row.message : "check-failed", row.error, null);
                }
                return;
            }
        } else {
            // Retrying download for a row whose release is already known: clear any stale ERROR
            // from a prior failed download/install so the retry is never silently aborted.
            row.mutate(r -> r.error = null);
        }
        if (row.downloaded != null && Files.isRegularFile(row.downloaded)) {
            try {
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.VERIFYING, "PACKAGE_VERIFYING", "reusing-memory-package");
                }
                validator.validate(row.downloaded, row.mod, row.release);
                row.status = ModRow.Status.DOWNLOADED;
                row.message = "安装包已存在，等待确认安装";
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.READY_TO_INSTALL, "PACKAGE_VERIFIED", row.downloaded.getFileName().toString());
                }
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
                if (sm != null && sm.stage() == UpdateTaskStateMachine.Stage.IDLE) {
                    sm.transition(UpdateTaskStateMachine.Stage.VERIFYING, "PACKAGE_VERIFYING", "reusing-cached-package");
                }
                validator.validate(existing, row.mod, row.release);
                row.downloaded = existing;
                row.status = ModRow.Status.DOWNLOADED;
                row.percent = 100;
                row.done = 0;
                row.total = 0;
                row.message = "复用已下载安装包，无需重新下载";
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.READY_TO_INSTALL, "PACKAGE_VERIFIED", existing.getFileName().toString());
                }
                notifyRow(listener, row);
                Log.info("复用已下载安装包: " + existing);
                return;
            } catch (UpdateError invalid) {
                Log.warn("已有下载包无效，重新下载: " + invalid.copyText());
            }
        }
        Downloader.CancelToken cancel = new Downloader.CancelToken();
        cancels.put(row.mod.id, cancel);
        boolean slotAcquired = false;
        try {
            AssetInfo asset = github.selectAsset(row.release, row.mod);
            row.asset = asset;
            Path target = paths.downloadsDir.resolve(fileName(row));
            if (downloadGate.inUse() >= downloadGate.limit()) {
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.QUEUED, "UPDATE_QUEUED", "waiting-for-download-slot");
                }
                row.mutate(r -> {
                    r.status = ModRow.Status.DOWNLOADING;
                    r.message = "排队等待下载…";
                    r.percent = 0;
                    r.done = 0;
                    r.total = asset.size();
                });
                notifyRow(listener, row);
            }
            slotAcquired = downloadGate.acquire(cancel);
            if (!slotAcquired) {
                if (cancel.isCancelled()) {
                    throw UpdateError.of("DL-CANCELLED", "下载已取消", "");
                }
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "gate-closed");
                }
                return;
            }
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.DOWNLOADING, "DOWNLOAD_STARTED", asset.name());
            }
            row.mutate(r -> {
                r.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                r.status = ModRow.Status.DOWNLOADING;
                r.message = "正在下载 " + asset.name();
                r.percent = 0;
                r.done = 0;
                r.total = asset.size();
            });
            notifyRow(listener, row);
            Log.info("开始下载 " + asset.name() + " -> " + target);
            Path downloaded;
            try {
                downloaded = downloader.download(asset, target, progress -> {
                    row.mutate(r -> {
                        r.percent = progress.percent();
                        r.done = progress.done();
                        r.total = progress.total();
                        r.bytesPerSecond = progress.bytesPerSecond();
                        r.message = "正在下载 " + progress.humanBytes() + " / " + progress.humanTotal();
                    });
                    notifyProgress(listener, row, progress);
                }, cancel);
            } finally {
                if (slotAcquired) {
                    downloadGate.release();
                    slotAcquired = false;
                }
            }
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.VERIFYING, "DOWNLOAD_COMPLETED", downloaded.getFileName().toString());
            }
            validator.validate(downloaded, row.mod, row.release);
            long downloadedSize = Files.size(downloaded);
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.READY_TO_INSTALL, "PACKAGE_VERIFIED",
                        downloaded.getFileName() + " (" + downloadedSize + "B)");
            }
            row.mutate(r -> {
                r.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                r.downloaded = downloaded;
                r.percent = 100;
                r.done = downloadedSize;
                r.total = downloadedSize;
                r.bytesPerSecond = 0;
                r.status = ModRow.Status.DOWNLOADED;
                r.message = "下载完成（" + human(downloadedSize) + "），等待确认安装";
            });
            notifyRow(listener, row);
        } catch (UpdateError error) {
            if (cancel.isCancelled() || "DL-CANCELLED".equals(error.code())) {
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", error.userMessage());
                }
                row.mutate(r -> {
                    r.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    r.status = ModRow.Status.CANCELLED;
                    r.bytesPerSecond = 0;
                    r.message = "下载已取消";
                    r.error = null;
                });
            } else {
                boolean isTimeout = error.code() != null && error.code().contains("TIMEOUT");
                if (sm != null) {
                    sm.transition(isTimeout ? UpdateTaskStateMachine.Stage.TIMED_OUT : UpdateTaskStateMachine.Stage.FAILED,
                            isTimeout ? "UPDATE_TIMEOUT" : "DOWNLOAD_FAILED",
                            error.code() + ": " + error.userMessage(), error, null);
                }
                row.mutate(r -> {
                    r.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    r.status = ModRow.Status.ERROR;
                    r.bytesPerSecond = 0;
                    r.error = error;
                    r.message = error.userMessage();
                });
                Log.warn("下载失败 " + row.mod.id + ": " + error.copyText());
            }
            notifyRow(listener, row);
        } catch (Throwable failure) {
            if (slotAcquired) {
                downloadGate.release();
                slotAcquired = false;
            }
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "interrupted");
                }
                row.mutate(r -> {
                    r.status = ModRow.Status.CANCELLED;
                    r.message = "下载已取消";
                    r.error = null;
                });
                notifyRow(listener, row);
                return;
            }
            UpdateError unexpected = UpdateError.of("DL-UNEXPECTED", "下载时发生异常: " + failure.getMessage(),
                    "查看日志并重试。", failure);
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.FAILED, "DOWNLOAD_FAILED", unexpected.userMessage(), unexpected, failure);
            }
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = unexpected;
                r.message = unexpected.userMessage();
            });
            notifyRow(listener, row);
            Log.error("下载异常 " + row.mod.id, failure);
        } finally {
            // Instance-bound removal: never delete a newer download's cancel token
            cancels.remove(row.mod.id, cancel);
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
        if (closed || item == null) {
            return CompletableFuture.failedFuture(UpdateError.of("MARKET-CLOSED", "更新服务已关闭", ""));
        }
        String marketKey = (item.fullName() != null ? item.fullName() : item.name()).toLowerCase(java.util.Locale.ROOT);
        CompletableFuture<MarketInstallResult> created = new CompletableFuture<>();
        CompletableFuture<MarketInstallResult> existingFuture = activeMarketInstalls.putIfAbsent(marketKey, created);
        if (existingFuture != null) {
            return existingFuture;
        }
        try {
            downloadPool.execute(() -> {
            ModRow progressRow = null;
            Downloader.CancelToken marketToken = null;
            ModRow activeProgressRowRef = null;
            try {
                ModInfo probe = new ModInfo("market." + item.name(), item.name(), "0.0.0",
                        item.owner(), "", item.htmlUrl(), item.name() + "-market", null, null, true, false);
                progressRow = new ModRow(probe);
                progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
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
                progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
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
                activeProgressRowRef = activeProgressRow;
                marketToken = new Downloader.CancelToken();
                directCancels.put(activeProgressRow, marketToken);
                cancels.put(activeProgressRow.mod.id, marketToken);
                Path downloaded = target;
                boolean needNetworkDownload = true;
                if (Files.isRegularFile(target)) {
                    try {
                        validator.inspectNew(target, release);
                        listener.onStatus("复用已下载安装包 " + target.getFileName());
                        Log.info("市场安装复用已下载安装包: " + target);
                        needNetworkDownload = false;
                    } catch (UpdateError invalid) {
                        Log.warn("市场已有下载包无效，重新下载: " + invalid.copyText());
                    }
                }
                if (needNetworkDownload) {
                    if (downloadGate.inUse() >= downloadGate.limit()) {
                        activeProgressRow.message = "排队等待下载…";
                        listener.onRowChanged(activeProgressRow);
                        listener.onStatus("排队等待下载 " + item.fullName() + "…");
                    }
                    boolean marketSlot = downloadGate.acquire(marketToken);
                    if (!marketSlot) {
                        throw UpdateError.of("DL-CANCELLED", "下载已取消", "");
                    }
                    try {
                        downloaded = downloader.download(asset, target, progress -> {
                            activeProgressRow.mutate(r -> {
                                r.percent = progress.percent();
                                r.done = progress.done();
                                r.total = progress.total();
                                r.bytesPerSecond = progress.bytesPerSecond();
                                r.message = "正在下载 " + progress.humanBytes() + " / " + progress.humanTotal();
                            });
                            listener.onProgress(activeProgressRow, progress);
                            if (progress.percent() >= 0) {
                                listener.onStatus("下载中 " + progress.percent() + "% · " + progress.humanSpeed());
                            } else {
                                listener.onStatus("下载中 · " + progress.humanBytes());
                            }
                        }, marketToken);
                    } finally {
                        downloadGate.release();
                    }
                }
                directCancels.remove(activeProgressRow, marketToken);
                cancels.remove(activeProgressRow.mod.id, marketToken);
                progressRow.mutate(r -> {
                    r.status = ModRow.Status.INSTALLING;
                    r.bytesPerSecond = 0;
                    r.message = "正在安装…";
                });
                listener.onRowChanged(progressRow);
                PackageValidator.PackageInfo info = validator.inspectNew(downloaded, release);
                listener.onStatus("正在安装 " + info.name() + " " + info.version() + "…");
                ModRow existing = rows.stream()
                        .filter(row -> row.mod.id.equals(info.id()))
                        .findFirst().orElse(null);
                Object installToken = new Object();
                boolean lockAcquired = false;
                InstallService.InstallOutcome outcome;
                try {
                    lockAcquired = installLock.tryLock(installLockTimeoutMs, TimeUnit.MILLISECONDS);
                    if (!lockAcquired) {
                        throw UpdateError.of("INS-LOCK-TIMEOUT", "等待安装锁超时，请稍后重试", "等待当前安装完成后重试。");
                    }
                    activeInstalls.put(info.id(), installToken);
                    outcome = existing == null
                            ? installer.installNew(info, downloaded, release, true)
                            : (paths.isSelf(existing.mod.id)
                                    ? installer.deferForSelf(existing.mod, downloaded, release, null)
                                    : installer.install(existing.mod, downloaded, release, true));
                } finally {
                    activeInstalls.remove(info.id(), installToken);
                    if (lockAcquired) {
                        installLock.unlock();
                    }
                }
                if (outcome.ok()) {
                    String htmlUrl = item.htmlUrl();
                    if (htmlUrl == null || htmlUrl.isBlank()) {
                        htmlUrl = "https://github.com/" + item.fullName();
                    }
                    repos.put(info.id(), htmlUrl);
                }
                if (outcome.status() == InstallService.Status.DEFERRED) {
                    progressRow.mutate(r -> {
                        r.status = ModRow.Status.DEFERRED;
                        r.bytesPerSecond = 0;
                        r.message = outcome.message();
                    });
                } else if (outcome.status() == InstallService.Status.FAILED) {
                    progressRow.mutate(r -> {
                        r.status = ModRow.Status.ERROR;
                        r.bytesPerSecond = 0;
                        r.error = outcome.error();
                        r.message = outcome.message();
                    });
                } else {
                    pendingRestartStore.recordDirect(
                            info.id(),
                            info.name(),
                            existing == null ? "" : existing.mod.version,
                            info.version(),
                            existing == null
                                    ? PendingRestartStore.OperationType.INSTALL
                                    : PendingRestartStore.OperationType.UPDATE);
                    progressRow.mutate(r -> {
                        r.status = ModRow.Status.INSTALLED;
                        r.bytesPerSecond = 0;
                        r.message = "已安装，等待重启生效";
                    });
                }
                if (outcome.status() == InstallService.Status.DIRECT) {
                    try {
                        Files.deleteIfExists(downloaded);
                        Log.info("市场安装成功，已清理下载包: " + downloaded);
                    } catch (IOException failure) {
                        Log.warn("市场安装成功但无法清理下载包: " + downloaded);
                    }
                }
                listener.onRowChanged(progressRow);
                created.complete(new MarketInstallResult(info.id(), info.name(), info.version(), outcome));
            } catch (UpdateError error) {
                if (progressRow != null) {
                    progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    progressRow.status = "DL-CANCELLED".equals(error.code())
                            ? ModRow.Status.CANCELLED : ModRow.Status.ERROR;
                    progressRow.bytesPerSecond = 0;
                    progressRow.error = error;
                    listener.onRowChanged(progressRow);
                }
                created.completeExceptionally(error);
            } catch (Throwable failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (progressRow != null) {
                    progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    progressRow.status = ModRow.Status.ERROR;
                    progressRow.bytesPerSecond = 0;
                    listener.onRowChanged(progressRow);
                }
                created.completeExceptionally(
                        UpdateError.of("MARKET-INSTALL", "市场安装失败: " + failure.getMessage(),
                                "查看日志并重试。", failure));
            } finally {
                if (activeProgressRowRef != null && marketToken != null) {
                    directCancels.remove(activeProgressRowRef, marketToken);
                    cancels.remove(activeProgressRowRef.mod.id, marketToken);
                }
                activeMarketInstalls.remove(marketKey, created);
            }
            });
        } catch (Throwable rejected) {
            activeMarketInstalls.remove(marketKey, created);
            created.completeExceptionally(UpdateError.of("MARKET-REJECTED",
                    "市场安装任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected));
        }
        return created;
    }

    /**
     * Fetches the historical Release list for a GitHub repository using the
     * existing {@link GitHubClient#releases(RepoStore.GitHubRepo, int)} API.
     */
    public CompletableFuture<List<ReleaseInfo>> fetchReleases(RepoStore.GitHubRepo repo) {
        if (closed) {
            return CompletableFuture.failedFuture(UpdateError.of("SERVICE-CLOSED", "更新服务已关闭", ""));
        }
        if (repo == null) {
            return CompletableFuture.failedFuture(UpdateError.of("NO-REPO", "未配置 GitHub 仓库地址", "请先为该插件设置 GitHub 仓库。"));
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return github.releases(repo, 100);
            } catch (UpdateError error) {
                throw new java.util.concurrent.CompletionException(error);
            }
        }, pool);
    }

    /**
     * Downloads and installs a specific historical (or user-selected) Release for an
     * already-installed plugin without mutating {@code row.release} (so a historical
     * version is never mislabeled as the latest release).
     */
    public CompletableFuture<MarketInstallResult> installReleaseForMod(ModRow row,
                                                                       ReleaseInfo selectedRelease,
                                                                       Listener listener) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.failedFuture(UpdateError.of("RELEASE-INSTALL-CLOSED", "更新服务已关闭或插件信息无效", ""));
        }
        if (selectedRelease == null) {
            return CompletableFuture.failedFuture(UpdateError.of("RELEASE-MISSING", "未选择要安装的目标版本", "请重新展开版本列表选择有效版本。"));
        }
        String pluginId = row.mod.id;
        CompletableFuture<Void> updateGuard = new CompletableFuture<>();
        if (activeUpdates.putIfAbsent(pluginId, updateGuard) != null) {
            return CompletableFuture.failedFuture(UpdateError.of("UPDATE-IN-FLIGHT",
                    row.mod.displayName() + " 正在下载或安装中", "请等待当前任务完成后再切换版本。"));
        }
        CompletableFuture<MarketInstallResult> created = new CompletableFuture<>();
        try {
            downloadPool.execute(() -> {
                ModRow progressRow = null;
                Downloader.CancelToken token = null;
                try {
                    ModInfo progressInfo = new ModInfo(
                            row.mod.id,
                            row.mod.name,
                            selectedRelease.displayVersion(),
                            row.mod.provider,
                            row.mod.description,
                            row.mod.openSourceUrl,
                            row.mod.dirName,
                            row.mod.installDir,
                            row.mod.packageFile,
                            row.mod.enabled,
                            row.mod.packageOnly
                    );
                    progressRow = new ModRow(progressInfo);
                    progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                    progressRow.status = ModRow.Status.DOWNLOADING;
                    progressRow.message = "准备下载 " + selectedRelease.displayVersion() + "…";
                    listener.onProgress(progressRow, new Downloader.Progress(0, 0, 0, 0));

                    AssetInfo asset = github.selectAsset(selectedRelease, row.mod);
                    String extension = asset.name().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")
                            ? ".zip" : ".spmod";
                    Path target = paths.downloadsDir.resolve(
                            ("release-" + row.mod.id + "-" + selectedRelease.displayVersion() + extension)
                                    .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_"));
                    listener.onStatus("正在下载 " + row.mod.displayName() + " " + selectedRelease.displayVersion() + "…");

                    final ModRow activeProgressRow = progressRow;
                    token = new Downloader.CancelToken();
                    directCancels.put(activeProgressRow, token);
                    cancels.put(pluginId, token);

                    Path downloaded = target;
                    boolean needNetworkDownload = true;
                    if (Files.isRegularFile(target)) {
                        try {
                            validator.validate(target, row.mod, selectedRelease);
                            listener.onStatus("复用已下载安装包 " + target.getFileName());
                            Log.info("历史版本安装复用已下载安装包: " + target);
                            needNetworkDownload = false;
                        } catch (UpdateError invalid) {
                            Log.warn("历史版本已有下载包无效，重新下载: " + invalid.copyText());
                        }
                    }
                    if (needNetworkDownload) {
                        if (downloadGate.inUse() >= downloadGate.limit()) {
                            activeProgressRow.message = "排队等待下载…";
                            listener.onRowChanged(activeProgressRow);
                            listener.onStatus("排队等待下载 " + row.mod.displayName() + "…");
                        }
                        boolean slot = downloadGate.acquire(token);
                        if (!slot) {
                            throw UpdateError.of("DL-CANCELLED", "下载已取消", "");
                        }
                        try {
                            downloaded = downloader.download(asset, target, progress -> {
                                activeProgressRow.mutate(r -> {
                                    r.percent = progress.percent();
                                    r.done = progress.done();
                                    r.total = progress.total();
                                    r.bytesPerSecond = progress.bytesPerSecond();
                                    r.message = "正在下载 " + progress.humanBytes() + " / " + progress.humanTotal();
                                });
                                listener.onProgress(activeProgressRow, progress);
                                if (progress.percent() >= 0) {
                                    listener.onStatus("下载中 " + progress.percent() + "% · " + progress.humanSpeed());
                                } else {
                                    listener.onStatus("下载中 · " + progress.humanBytes());
                                }
                            }, token);
                        } finally {
                            downloadGate.release();
                        }
                    }

                    directCancels.remove(activeProgressRow, token);
                    cancels.remove(pluginId, token);

                    progressRow.mutate(r -> {
                        r.lastActivity = ModRow.ActivitySource.INSTALL;
                        r.status = ModRow.Status.INSTALLING;
                        r.bytesPerSecond = 0;
                        r.message = "正在安装 " + selectedRelease.displayVersion() + "…";
                    });
                    listener.onRowChanged(progressRow);

                    PackageValidator.PackageInfo info = validator.validate(downloaded, row.mod, selectedRelease);
                    listener.onStatus("正在安装 " + info.name() + " " + info.version() + "…");

                    Object installToken = new Object();
                    boolean lockAcquired = false;
                    InstallService.InstallOutcome outcome;
                    try {
                        lockAcquired = installLock.tryLock(installLockTimeoutMs, TimeUnit.MILLISECONDS);
                        if (!lockAcquired) {
                            throw UpdateError.of("INS-LOCK-TIMEOUT", "等待安装锁超时，请稍后重试", "等待当前安装完成后重试。");
                        }
                        activeInstalls.put(pluginId, installToken);
                        outcome = paths.isSelf(row.mod.id)
                                ? installer.deferForSelf(row.mod, downloaded, selectedRelease, null)
                                : installer.install(row.mod, downloaded, selectedRelease, true);
                    } finally {
                        activeInstalls.remove(pluginId, installToken);
                        if (lockAcquired) {
                            installLock.unlock();
                        }
                    }

                    if (outcome.status() == InstallService.Status.DEFERRED) {
                        progressRow.mutate(r -> {
                            r.status = ModRow.Status.DEFERRED;
                            r.bytesPerSecond = 0;
                            r.message = outcome.message();
                        });
                    } else if (outcome.status() == InstallService.Status.FAILED) {
                        progressRow.mutate(r -> {
                            r.status = ModRow.Status.ERROR;
                            r.bytesPerSecond = 0;
                            r.error = outcome.error();
                            r.message = outcome.message();
                        });
                    } else {
                        pendingRestartStore.recordDirect(
                                info.id(), info.name(), row.mod.version, info.version(),
                                PendingRestartStore.OperationType.UPDATE);
                        progressRow.mutate(r -> {
                            r.status = ModRow.Status.INSTALLED;
                            r.bytesPerSecond = 0;
                            r.message = "已安装 " + info.version() + "，等待重启生效";
                        });
                    }
                    if (outcome.status() == InstallService.Status.DIRECT) {
                        try {
                            Files.deleteIfExists(downloaded);
                            Log.info("历史版本安装成功，已清理下载包: " + downloaded);
                        } catch (IOException failure) {
                            Log.warn("历史版本安装成功但无法清理下载包: " + downloaded);
                        }
                    }
                    listener.onRowChanged(progressRow);
                    created.complete(new MarketInstallResult(info.id(), info.name(), info.version(), outcome));
                } catch (UpdateError error) {
                    if (progressRow != null) {
                        progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                        progressRow.status = "DL-CANCELLED".equals(error.code())
                                ? ModRow.Status.CANCELLED : ModRow.Status.ERROR;
                        progressRow.bytesPerSecond = 0;
                        progressRow.error = error;
                        progressRow.message = error.userMessage();
                        listener.onRowChanged(progressRow);
                    }
                    created.completeExceptionally(error);
                } catch (Throwable failure) {
                    if (failure instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    UpdateError wrapped = UpdateError.of("RELEASE-INSTALL",
                            "历史版本安装失败: " + failure.getMessage(), "查看日志并重试。", failure);
                    if (progressRow != null) {
                        progressRow.lastActivity = ModRow.ActivitySource.DOWNLOAD;
                        progressRow.status = ModRow.Status.ERROR;
                        progressRow.bytesPerSecond = 0;
                        progressRow.error = wrapped;
                        progressRow.message = wrapped.userMessage();
                        listener.onRowChanged(progressRow);
                    }
                    created.completeExceptionally(wrapped);
                } finally {
                    if (progressRow != null && token != null) {
                        directCancels.remove(progressRow, token);
                    }
                    if (token != null) {
                        cancels.remove(pluginId, token);
                    }
                    activeUpdates.remove(pluginId, updateGuard);
                    updateGuard.complete(null);
                }
            });
        } catch (Throwable rejected) {
            activeUpdates.remove(pluginId, updateGuard);
            updateGuard.complete(null);
            created.completeExceptionally(UpdateError.of("RELEASE-REJECTED",
                    "历史版本安装任务提交失败: " + rejected.getMessage(), "请稍后重试。", rejected));
        }
        return created;
    }

    /** Installs a package already present in the downloads directory. */
    public CompletableFuture<InstallService.InstallOutcome> installCachedPackage(Path packageFile) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                PackageValidator.PackageInfo info = validator.inspectNew(packageFile, null);
                InstallService.InstallOutcome outcome = installer.installNew(info, packageFile, null, true);
                if (outcome.status() == InstallService.Status.DIRECT) {
                    pendingRestartStore.recordDirect(
                            info.id(), info.name(), "", info.version(),
                            PendingRestartStore.OperationType.INSTALL);
                }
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

    private void installInternal(ModRow row, Listener listener, UpdateTaskStateMachine sm) {
        if (closed) {
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "service-closed");
            }
            return;
        }
        if (row.downloaded == null || !Files.isRegularFile(row.downloaded)) {
            UpdateError missing = UpdateError.of("INS-NO-FILE", "还没有下载好的安装包", "先点击“下载更新”。");
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.FAILED, "INSTALL_FAILED", missing.userMessage(), missing, null);
            }
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = missing;
                r.message = missing.userMessage();
            });
            notifyRow(listener, row);
            return;
        }
        boolean lockAcquired = false;
        Object installToken = new Object();
        try {
            lockAcquired = installLock.tryLock(installLockTimeoutMs, TimeUnit.MILLISECONDS);
            if (!lockAcquired) {
                UpdateError timeoutErr = UpdateError.of(
                        "INS-LOCK-TIMEOUT",
                        "等待安装锁超时（" + installLockTimeoutMs + "ms），请稍后重试",
                        "另一个安装任务耗时过长，已安全中止本次等待，您可以稍后重试。"
                );
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.TIMED_OUT, "UPDATE_TIMEOUT", timeoutErr.userMessage(), timeoutErr, null);
                }
                row.mutate(r -> {
                    r.status = ModRow.Status.ERROR;
                    r.error = timeoutErr;
                    r.message = timeoutErr.userMessage();
                });
                notifyRow(listener, row);
                return;
            }
            if (closed) {
                if (sm != null) {
                    sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "service-closed");
                }
                return;
            }
            if (sm != null) {
                sm.recordEvent("INSTALL_LOCK_ACQUIRED", "serial-install-lock", null);
                sm.transition(UpdateTaskStateMachine.Stage.INSTALLING, "INSTALL_STARTED", row.downloaded.getFileName().toString());
            }
            activeInstalls.put(row.mod.id, installToken);
            row.mutate(r -> {
                r.lastActivity = ModRow.ActivitySource.INSTALL;
                r.status = ModRow.Status.INSTALLING;
            });
            InstallService.InstallOutcome outcome;
            if (paths.isSelf(row.mod.id)) {
                row.mutate(r -> r.message = "正在准备自更新安装包…");
                notifyRow(listener, row);
                int[] lastPercent = {-1};
                outcome = installer.deferForSelf(row.mod, row.downloaded, row.release, (done, total) -> {
                    int percent = total <= 0 ? 0 : Math.min(100, done * 100 / total);
                    if (percent != lastPercent[0]) {
                        lastPercent[0] = percent;
                        row.mutate(r -> r.message = "正在准备自更新安装包 " + percent + "%…");
                        notifyRow(listener, row);
                    }
                });
            } else {
                row.mutate(r -> r.message = "正在安装…");
                notifyRow(listener, row);
                outcome = installer.install(row.mod, row.downloaded, row.release, true);
            }
            switch (outcome.status()) {
                case DIRECT -> {
                    Path installedPackage = row.downloaded;
                    String newVer = row.release == null ? "" : row.release.displayVersion();
                    pendingRestartStore.recordDirect(
                            row.mod.id, row.mod.displayName(), row.mod.version, newVer,
                            PendingRestartStore.OperationType.UPDATE);
                    row.mutate(r -> {
                        r.status = ModRow.Status.INSTALLED;
                        r.message = outcome.message();
                        r.installedVersion = newVer;
                        r.downloaded = null;
                        r.error = null;
                    });
                    if (installedPackage != null) {
                        try {
                            Files.deleteIfExists(installedPackage);
                            Log.info("安装成功，已清理下载包: " + installedPackage);
                        } catch (IOException failure) {
                            Log.warn("安装成功但无法清理下载包: " + installedPackage + " " + failure.getMessage());
                        }
                    }
                    if (sm != null) {
                        sm.transition(UpdateTaskStateMachine.Stage.COMPLETED, "INSTALL_COMPLETED", "direct->" + newVer);
                    }
                    Host.toast(row.mod.displayName() + " 已更新到 " + row.installedVersion + "，重启 Salt Player 后生效",
                            Host.ToastType.SUCCESS);
                }
                case DEFERRED -> {
                    row.mutate(r -> {
                        r.status = ModRow.Status.DEFERRED;
                        r.message = outcome.message();
                        r.error = null;
                    });
                    if (sm != null) {
                        sm.transition(UpdateTaskStateMachine.Stage.WAITING_FOR_RESTART, "INSTALL_COMPLETED",
                                "deferred jobId=" + outcome.jobId());
                    }
                    Host.toast(row.mod.displayName() + " 已加入安装队列，关闭 Salt Player 后安装",
                            Host.ToastType.SUCCESS);
                }
                case FAILED -> {
                    row.mutate(r -> {
                        r.status = ModRow.Status.ERROR;
                        r.error = outcome.error();
                        r.message = outcome.message();
                    });
                    if (sm != null) {
                        sm.transition(UpdateTaskStateMachine.Stage.FAILED, "INSTALL_FAILED",
                                outcome.message(), outcome.error(), null);
                    }
                    Host.toast("安装失败：" + outcome.message(), Host.ToastType.ERROR);
                }
            }
            notifyRow(listener, row);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.CANCELLED, "UPDATE_CANCELLED", "install-interrupted");
            }
            row.mutate(r -> {
                r.status = ModRow.Status.CANCELLED;
                r.message = "安装已取消";
                r.error = null;
            });
            notifyRow(listener, row);
        } catch (Throwable unexpected) {
            UpdateError err = UpdateError.of("INS-UNEXPECTED",
                    "安装过程中发生未预期异常: " + unexpected.getMessage(),
                    "请查看日志并重试安装。", unexpected);
            if (sm != null) {
                sm.transition(UpdateTaskStateMachine.Stage.FAILED, "INSTALL_FAILED", err.userMessage(), err, unexpected);
            }
            row.mutate(r -> {
                r.status = ModRow.Status.ERROR;
                r.error = err;
                r.message = err.userMessage();
            });
            notifyRow(listener, row);
            Host.toast("安装异常：" + err.userMessage(), Host.ToastType.ERROR);
        } finally {
            activeInstalls.remove(row.mod.id, installToken);
            if (lockAcquired) {
                installLock.unlock();
            }
        }
    }

    public void cancel(ModRow row) {
        Downloader.CancelToken token = cancels.get(row.mod.id);
        if (token == null) {
            token = directCancels.get(row);
        }
        if (token != null) {
            token.cancel();
            downloadGate.signalAll();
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
        row.mutate(r -> {
            r.ignored = true;
            r.message = "已忽略 " + r.release.displayVersion() + " 的更新提示";
        });
    }

    public void ignorePermanently(ModRow row) {
        if (row == null) {
            return;
        }
        ignoreStore.ignorePermanently(row.mod.id);
        row.mutate(r -> {
            r.ignored = true;
            r.message = "已永久忽略该插件的更新提示";
        });
    }

    public void restoreIgnore(ModRow row) {
        if (row == null) {
            return;
        }
        ignoreStore.clear(row.mod.id);
        row.mutate(r -> {
            r.ignored = false;
            r.message = "已恢复该插件的更新提示";
        });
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
        if (tokenStateManager != null && settings != null) {
            tokenStateManager.onTokenUpdated(settings.githubToken, null);
        }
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
        pendingImportStore.cleanupExpired(PendingImportStore.DEFAULT_MAX_AGE_MS, System.currentTimeMillis());
        List<PendingRestartStore.ReconciledEntry> reconciled = reconcilePendingRestartsOnStartup();
        String notice = PendingRestartStore.formatReconcileNotice(reconciled);
        if (!notice.isBlank()) {
            Host.toast(notice, Host.ToastType.SUCCESS);
        }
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
        if (row != null) {
            row.publishSnapshot();
        }
        try {
            listener.onRowChanged(row);
        } catch (RuntimeException failure) {
            Log.warn("UI 回调失败: " + failure);
        }
    }

    private static void notifyProgress(Listener listener, ModRow row, Downloader.Progress progress) {
        if (row != null) {
            row.publishSnapshot();
        }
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

    public boolean isDownloadPoolShutdown() {
        return downloadPool.isShutdown();
    }

    @Override
    public void close() {
        closed = true;
        downloadGate.shutdown();
        cancelActiveCheck("service-closed");
        for (Downloader.CancelToken token : cancels.values()) {
            token.cancel();
        }
        cancels.clear();
        for (Downloader.CancelToken token : directCancels.values()) {
            token.cancel();
        }
        directCancels.clear();
        activeDownloads.clear();
        activeUpdates.clear();
        activeMarketInstalls.clear();
        activeInstalls.clear();
        activeTaskMachines.clear();
        synchronized (this) {
            if (dailyTask != null) {
                dailyTask.cancel(false);
                dailyTask = null;
            }
        }
        checkPool.shutdownNow();
        downloadPool.shutdownNow();
        pool.shutdownNow();
    }

    private static final Listener NONE = new Listener() {
    };
}
