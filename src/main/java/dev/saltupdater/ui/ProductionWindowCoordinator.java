package dev.saltupdater.ui;

import dev.saltupdater.core.DesktopUtil;
import dev.saltupdater.core.DownloadSpeedTracker;
import dev.saltupdater.core.Downloader;
import dev.saltupdater.core.FileExplorerService;
import dev.saltupdater.core.CacheClearResult;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.GitHubTokenStateManager;
import dev.saltupdater.core.Host;
import dev.saltupdater.core.HttpMediaRepository;
import dev.saltupdater.core.HttpReadmeRepository;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.MediaByteCache;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReadmeRepository;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.ScrollSpeedSpec;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.SteamItem;
import dev.saltupdater.core.SteamWorkshopClient;
import dev.saltupdater.core.UiDispatcher;
import dev.saltupdater.core.UpdateService;
import dev.saltupdater.core.festival.FestivalDefinition;
import dev.saltupdater.core.festival.FestivalManager;
import dev.saltupdater.core.festival.FestivalShownStore;
import dev.saltupdater.core.solarterm.SolarTermDefinition;
import dev.saltupdater.core.solarterm.SolarTermManager;
import dev.saltupdater.core.solarterm.SolarTermShownStore;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Unified production UI coordinator owned by {@code MainPlugin}.
 *
 * <p>Wires all production user entrypoints (titlebar button, hotkey, config actions,
 * and in-window navigation) through the 7 official {@code *WindowRouter}s using a
 * single shared set of Phase 3–6 Controllers, a single {@link UpdateService}, and
 * a single {@link ImageCache}/{@link dev.saltupdater.core.MediaByteCache}. Preserves
 * complete Swing fallback via {@code -Dsaltupdater.ui.swing=true} or runtime fallback
 * without duplicating services, thread pools, or windows.</p>
 */
public final class ProductionWindowCoordinator implements AutoCloseable {
    private final UpdateService service;
    private final Theme theme;
    private final MediaByteCache sharedMediaCache;
    private final ExecutorService cacheClearExecutor;
    private final AtomicBoolean cacheClearInFlight = new AtomicBoolean(false);
    private final GitHubClient githubClient;
    private final SteamWorkshopClient steamClient;
    private final ReadmeRepository readmeRepository;
    private final UiDispatcher uiDispatcher;

    private final List<ModRow> downloadTasks = new CopyOnWriteArrayList<>();
    private final Map<ModRow, String> downloadDetails = new ConcurrentHashMap<>();
    private final Map<String, Long> downloadStartedAt = new ConcurrentHashMap<>();

    private final DownloadManagerController downloadController;
    private final SettingsController settingsController;
    private final PluginDetailController detailController;
    private final MarketController marketController;
    private final InstalledListController installedController;
    private final MainWindowController mainController;
    private final FestivalManager festivalManager;
    private final SolarTermManager solarTermManager;

    private final UpdateService.Listener serviceListener;
    private final java.util.function.Consumer<Long> tokenRecoveryListener;
    private final UserActionPrompter prompter;
    private final AtomicBoolean marketLoadedOnce = new AtomicBoolean(false);
    private final AtomicBoolean batchUpdateRunning = new AtomicBoolean(false);
    private final Map<String, AtomicInteger> routerCalls = new ConcurrentHashMap<>();
    private final Map<String, Window> lastOpenedWindows = new ConcurrentHashMap<>();

    private static final long RESUME_AUTO_CHECK_DELAY_MS = 1_800L;

    private volatile Window mainWindow;
    private volatile Window festivalAttachedWindow;
    private volatile javax.swing.Timer pendingResumeAutoCheck;
    private volatile boolean closed;

    private static UiDispatcher edtDispatcher() {
        return task -> {
            if (SwingUtilities.isEventDispatchThread()) {
                task.run();
            } else {
                SwingUtilities.invokeLater(task);
            }
        };
    }

    public ProductionWindowCoordinator(UpdateService service) {
        this(service, null, edtDispatcher(), null);
    }

    public ProductionWindowCoordinator(UpdateService service, Theme themeOverride, UiDispatcher uiDispatcher) {
        this(service, themeOverride, uiDispatcher, null);
    }

    public ProductionWindowCoordinator(
            UpdateService service,
            Theme themeOverride,
            UiDispatcher uiDispatcher,
            UserActionPrompter prompterOverride
    ) {
        this.service = Objects.requireNonNull(service, "service");
        String spwVer = (service.paths() != null && service.paths().context != null)
                ? service.paths().context.getSpwVersion() : "";
        this.defaultNativeImportAdapter = new dev.saltupdater.host.NativePluginImportAdapter(spwVer);
        this.defaultNativeUpdateAdapter = new dev.saltupdater.host.NativePluginUpdateAdapter(spwVer);
        this.defaultHotUpdateGuardStore = (service.paths() != null && service.paths().backupsDir != null)
                ? new dev.saltupdater.host.HotUpdateGuardStore(
                        service.paths().backupsDir,
                        dev.saltupdater.host.HotUpdateGuardStore.DEFAULT_MAX_SUCCEEDED_BACKUPS,
                        dev.saltupdater.host.HotUpdateGuardStore.DEFAULT_SUCCEEDED_RETENTION_MS,
                        spwVer)
                : null;
        Settings settings = service.settings();
        this.theme = themeOverride != null
                ? themeOverride
                : new Theme(settings != null ? settings.fontFamily : "", settings != null ? settings.fontScale : 100);
        MediaByteCache mediaCache = new MediaByteCache(new HttpMediaRepository(settings));
        if (service.paths() != null && service.paths().dataDir != null) {
            mediaCache.withDiskCache(service.paths().dataDir.resolve("media-cache"));
        }
        this.sharedMediaCache = mediaCache;
        this.cacheClearExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "spw-cache-clear");
            thread.setDaemon(true);
            return thread;
        });
        GitHubTokenStateManager tokenStateManager = service.tokenStateManager();
        this.githubClient = new GitHubClient(settings, tokenStateManager);
        this.steamClient = new SteamWorkshopClient(settings);
        this.readmeRepository = new HttpReadmeRepository(settings, tokenStateManager);
        this.uiDispatcher = uiDispatcher != null ? uiDispatcher : edtDispatcher();
        this.prompter = prompterOverride != null ? prompterOverride : UserActionPrompter.createDefault(this.theme);

        this.serviceListener = new UpdateService.Listener() {
            @Override
            public void onRowChanged(ModRow row) {
                handleRowChanged(row);
            }

            @Override
            public void onProgress(ModRow row, Downloader.Progress progress) {
                handleProgress(row, progress);
            }

            @Override
            public void onStatus(String status) {
                if (status != null && !status.isBlank()) {
                    mainController.showNotice(status);
                }
            }
        };

        this.downloadController = new DownloadManagerController(
                downloadTasks,
                downloadDetails,
                downloadStartedAt,
                service,
                this.uiDispatcher
        );
        this.downloadController.setAuthorizeAction((taskId, pluginId) ->
                triggerPermissionAuthorization(taskId, pluginId, false));
        this.downloadController.setRuntimeStateQuery(pluginId ->
                activeNativeImportAdapter().queryPluginRuntime(pluginId));
        this.downloadController.setEnableLoadedPluginAction(pluginId ->
                activeNativeImportAdapter().tryEnableLoadedPlugin(pluginId));

        this.settingsController = new SettingsController(
                settings,
                new SettingsController.Persistence() {
                    @Override
                    public boolean persist(SettingsSnapshot snapshot) {
                        snapshot.applyTo(service.settings());
                        boolean ok = service.settings().save(Host.config());
                        service.settingsChanged();
                        if (ok) {
                            Host.toast("设置已保存", Host.ToastType.SUCCESS);
                        } else {
                            Host.toast("设置已在本次运行生效，但写入配置文件失败", Host.ToastType.WARNING);
                        }
                        return ok;
                    }

                    @Override
                    public void onRestoreBackups() {
                        openBackupManager();
                    }

                    @Override
                    public int backupCount() {
                        InstallService.BackupStats stats = service.backupStats();
                        return stats != null ? stats.entries() : 0;
                    }

                    @Override
                    public long backupBytes() {
                        InstallService.BackupStats stats = service.backupStats();
                        return stats != null ? stats.bytes() : 0L;
                    }

                    @Override
                    public String backupError() {
                        InstallService.BackupStats stats = service.backupStats();
                        return stats != null ? stats.error() : "备份目录扫描未返回结果";
                    }

                    @Override
                    public SettingsController.BackupSummary backupSummary() {
                        InstallService.BackupStats stats = service.backupStats();
                        return stats != null
                                ? new SettingsController.BackupSummary(stats.entries(), stats.bytes(), stats.error())
                                : new SettingsController.BackupSummary(0, 0L, "备份目录扫描未返回结果");
                    }

                    @Override
                    public int clearBackups() {
                        return service.clearBackups();
                    }

                    @Override
                    public void onOpenBackupsFolder() {
                        if (service.paths() == null) {
                            Host.toast("备份目录尚未就绪，无法打开", Host.ToastType.ERROR);
                            return;
                        }
                        FileExplorerService.openPluginManaged(
                                service.paths().openableBackupsDir(),
                                service.paths(),
                                "备份文件夹");
                    }

                    @Override
                    public void onOpenTokenGuide() {
                        openTokenGuideWindow();
                    }

                    @Override
                    public void onReturnToSettings() {
                        openSettings();
                    }

                    @Override
                    public CompletableFuture<GitHubClient.TokenVerificationResult> verifyGitHubToken(String candidateToken) {
                        return CompletableFuture.supplyAsync(() -> githubClient.verifyToken(candidateToken));
                    }

                    @Override
                    public void onResetMainWindowSize() {
                        try {
                            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeMainWindow");
                            cls.getMethod("resetWindowToDefaultBounds").invoke(null);
                        } catch (Throwable ex) {
                            Log.warn("恢复默认窗口大小失败: " + ex.getMessage());
                        }
                    }

                    @Override
                    public void onOpenEasterEggSettings() {
                        openEasterEggSettingsWindow();
                    }

                    @Override
                    public void onOpenFestivalCatalog() {
                        openFestivalCatalogWindow();
                    }

                    @Override
                    public void onOpenSolarTermCatalog() {
                        openSolarTermCatalogWindow();
                    }

                    @Override
                    public CompletableFuture<CacheClearResult> clearAllCaches() {
                        return ProductionWindowCoordinator.this.clearAllCaches();
                    }

                    @Override
                    public void onApplied(SettingsSnapshot snapshot) {
                        if (snapshot != null) {
                            service.setMaxConcurrentDownloads(snapshot.maxConcurrentDownloads);
                            ScrollSpeedSpec.setSpeed(snapshot.scrollSpeed);
                            boolean effDark = snapshot.themeMode == Settings.ThemeMode.DARK
                                    || (snapshot.themeMode == Settings.ThemeMode.SYSTEM && Theme.detectSystemDark());
                            mainController.setTheme(effDark, snapshot.fontScale);
                            applyGlobalComposeSettings(snapshot.themeMode, snapshot.fontFamily, snapshot.fontScale, snapshot.scrollSpeed);
                            if (festivalManager != null) {
                                festivalManager.onSettingsChanged();
                            }
                            if (solarTermManager != null) {
                                solarTermManager.onSettingsChanged();
                            }
                        }
                    }
                },
                this.uiDispatcher,
                tokenStateManager
        );

        this.detailController = new PluginDetailController(
                downloadController,
                new PluginDetailController.Actions() {
                    @Override
                    public CompletableFuture<?> onCheck(ModRow row) {
                        return service.checkOne(row, serviceListener)
                                .thenCompose(unused -> {
                                    syncAllFromService();
                                    if (row != null && row.status == ModRow.Status.NO_REPO) {
                                        return editRepoWithPrompt(row);
                                    }
                                    if (row != null && row.error != null) {
                                        return prompter.showError(ownerFrame(), "检查更新失败", row.error);
                                    }
                                    return CompletableFuture.completedFuture(null);
                                });
                    }

                    @Override
                    public CompletableFuture<?> onUpdate(ModRow row) {
                        return updateSingleRow(row);
                    }

                    @Override
                    public CompletableFuture<List<dev.saltupdater.core.ReleaseInfo>> fetchReleases(ModRow row) {
                        if (closed || row == null) {
                            return CompletableFuture.completedFuture(List.of());
                        }
                        dev.saltupdater.core.RepoStore.GitHubRepo repo = row.repo != null
                                ? row.repo
                                : dev.saltupdater.core.RepoStore.normalize(row.repoUrl);
                        return service.fetchReleases(repo);
                    }

                    @Override
                    public CompletableFuture<?> onInstallRelease(ModRow row, dev.saltupdater.core.ReleaseInfo release) {
                        return installModReleaseWithPrompts(row, release);
                    }

                    @Override
                    public CompletableFuture<?> onEditRepo(ModRow row) {
                        return editRepoWithPrompt(row);
                    }

                    @Override
                    public void onOpenPlugin(ModRow row) {
                        openPlugin(row);
                    }

                    @Override
                    public void onUninstall(ModRow row) {
                        uninstallPlugin(row);
                    }

                    @Override
                    public void onOpenRelease(ModRow row, String url) {
                        if (url != null && !url.isBlank()) {
                            DesktopUtil.open(url);
                        }
                    }

                    @Override
                    public void onOpenReadme(ModRow row, String repoUrl) {
                        String title = (row != null && row.mod != null) ? row.mod.displayName() : "README";
                        String slug = (row != null && row.repo != null) ? row.repo.slug() : extractRepoSlug(repoUrl);
                        openReadme(title, slug, repoUrl, null);
                    }

                    @Override
                    public void onOpenChangelog(ModRow row) {
                        openChangelog(row);
                    }

                    @Override
                    public void onCancelDownload(String pluginId) {
                        downloadController.cancelTask(pluginId);
                    }
                },
                this.uiDispatcher
        );

        this.marketController = new MarketController(
                downloadController,
                new MarketController.Actions() {
                    @Override
                    public CompletableFuture<List<GitHubRepoItem>> fetchGitHub(String query) {
                        return CompletableFuture.supplyAsync(() -> {
                            try {
                                return githubClient.searchTopic(query == null ? "" : query, 1);
                            } catch (Throwable failure) {
                                Log.warn("市场 GitHub 搜索失败: " + failure.getMessage());
                                return List.of();
                            }
                        });
                    }

                    @Override
                    public CompletableFuture<List<SteamItem>> fetchSteam(String query) {
                        return CompletableFuture.supplyAsync(() -> {
                            try {
                                return steamClient.search(query == null ? "" : query, 1);
                            } catch (Throwable failure) {
                                Log.warn("市场 Steam 搜索失败: " + failure.getMessage());
                                return List.of();
                            }
                        });
                    }

                    @Override
                    public void onInstallGitHub(GitHubRepoItem item) {
                        if (item == null || closed) return;
                        installMarketRepoWithPrompts(item, null);
                    }

                    @Override
                    public CompletableFuture<List<dev.saltupdater.core.ReleaseInfo>> fetchReleases(GitHubRepoItem item) {
                        if (closed || item == null) {
                            return CompletableFuture.completedFuture(List.of());
                        }
                        return service.fetchReleases(item.repo());
                    }

                    @Override
                    public void onInstallGitHubRelease(GitHubRepoItem item, dev.saltupdater.core.ReleaseInfo release) {
                        if (item == null || closed) return;
                        installMarketRepoWithPrompts(item, release);
                    }

                    @Override
                    public void onOpenSteam(SteamItem item) {
                        if (item != null && item.url() != null && !item.url().isBlank()) {
                            DesktopUtil.open(item.url());
                        }
                    }

                    @Override
                    public void onOpenDetail(MarketItemSnapshot snapshot) {
                        if (snapshot == null) return;
                        ModRow matched = findInstalledRowForMarket(snapshot);
                        if (matched != null) {
                            openPluginDetail(matched);
                        } else if (snapshot.url != null && !snapshot.url.isBlank()) {
                            DesktopUtil.open(snapshot.url);
                        }
                    }

                    @Override
                    public void onOpenReadme(MarketItemSnapshot snapshot) {
                        if (snapshot == null) return;
                        String repoHtml = snapshot.readmeRepoHtmlUrl();
                        openReadme(snapshot.title, snapshot.repoSlug, repoHtml, null);
                    }
                },
                this.uiDispatcher
        );

        this.installedController = new InstalledListController(
                downloadController,
                marketController,
                detailController,
                new InstalledListController.Actions() {
                    @Override
                    public void onRefreshAll() {
                        refreshRowsFromService();
                    }

                    @Override
                    public void onCheckAll() {
                        cancelPendingResumeAutoCheck();
                        service.checkAll(serviceListener, true)
                                .whenComplete((v, err) -> syncAllFromService());
                    }

                    @Override
                    public void onOpenDetail(ModRow row) {
                        openPluginDetail(row);
                    }

                    @Override
                    public void onUpdate(ModRow row) {
                        updateSingleRow(row);
                    }

                    @Override
                    public void onUninstall(ModRow row) {
                        uninstallPlugin(row);
                    }

                    @Override
                    public void onIgnoreThis(ModRow row) {
                        service.ignoreThisVersion(row);
                        syncAllFromService();
                    }

                    @Override
                    public void onIgnorePermanent(ModRow row) {
                        service.ignorePermanently(row);
                        syncAllFromService();
                    }

                    @Override
                    public void onRestoreIgnore(ModRow row) {
                        service.restoreIgnore(row);
                        syncAllFromService();
                    }
                },
                this.uiDispatcher
        );

        this.mainController = new MainWindowController(
                installedController,
                marketController,
                detailController,
                downloadController,
                settingsController,
                new MainWindowController.Actions() {
                    @Override
                    public CompletableFuture<?> onRefreshAll() {
                        return CompletableFuture.runAsync(() -> {
                            refreshRowsFromService();
                            marketController.refresh();
                        });
                    }

                    @Override
                    public CompletableFuture<?> onCheckAll() {
                        cancelPendingResumeAutoCheck();
                        return service.checkAll(serviceListener, UpdateService.CheckSource.MANUAL)
                                .whenComplete((v, err) -> syncAllFromService());
                    }

                    @Override
                    public CompletableFuture<?> onAutoCheckAll() {
                        return service.checkAll(serviceListener, UpdateService.CheckSource.AUTO_OPEN)
                                .whenComplete((v, err) -> syncAllFromService());
                    }

                    @Override
                    public CompletableFuture<?> onUpdateAll() {
                        return updateAllWithPrompts();
                    }

                    @Override
                    public void onOpenSettings() {
                        openSettings();
                    }

                    @Override
                    public void onOpenDownloadManager() {
                        openDownloadManager();
                    }

                    @Override
                    public void onOpenReadme(String title, String repoUrl) {
                        openReadme(title, extractRepoSlug(repoUrl), repoUrl, null);
                    }

                    @Override
                    public void onOpenPluginDetailWindow(String pluginId) {
                        openPluginDetailById(pluginId);
                    }

                    @Override
                    public CompletableFuture<?> onRestartHostNow() {
                        int count = service.pendingRestartCount();
                        String msg = count > 0
                                ? "正在重启 Salt Player，使 " + count + " 个插件生效..."
                                : "正在重启 Salt Player...";
                        return restartApplication(msg);
                    }
                },
                this.uiDispatcher,
                settings != null && (settings.themeMode == Settings.ThemeMode.DARK
                        || (settings.themeMode == Settings.ThemeMode.SYSTEM && Theme.detectSystemDark())),
                settings != null ? settings.fontScale : 100
        );
        if (settings != null) {
            ScrollSpeedSpec.apply(settings);
            applyGlobalComposeSettings(settings.themeMode, settings.fontFamily, settings.fontScale, settings.scrollSpeed);
        }
        this.mainController.setPendingRestarts(service.pendingRestarts());

        // Lazy-load market data the first time the user navigates to the Market tab.
        this.mainController.subscribe(state -> {
            if (state != null
                    && state.snapshot.activePage == MainWindowSnapshot.Page.MARKET
                    && marketLoadedOnce.compareAndSet(false, true)) {
                marketController.search("");
            }
        });

        Path festivalStoreFile = (service.paths() != null && service.paths().dataDir != null)
                ? service.paths().dataDir.resolve("festival-shown.json")
                : null;
        Path solarTermStoreFile = (service.paths() != null && service.paths().dataDir != null)
                ? service.paths().dataDir.resolve("solar-term-shown.json")
                : null;
        this.festivalManager = new FestivalManager(
                new FestivalShownStore(festivalStoreFile),
                () -> {
                    Settings s = service.settings();
                    return s == null || (s.easterEggsMasterEnabled && s.festivalEasterEggsEnabled);
                },
                (owner, festival, date, onDismissed) -> showComposeFestivalCard(owner, festival, date, onDismissed)
        );
        this.solarTermManager = new SolarTermManager(
                new SolarTermShownStore(solarTermStoreFile),
                () -> {
                    Settings s = service.settings();
                    return s == null || (s.easterEggsMasterEnabled && s.solarTermsEnabled);
                },
                (owner, solarTerm, beijingDate, beijingDateTime, onDismissed) ->
                        showComposeSolarTermCard(owner, solarTerm, beijingDate, beijingDateTime, onDismissed),
                this.festivalManager::isShowingCard
        );
        this.festivalManager.setSmallYearRegionSupplier(() -> {
            Settings s = service.settings();
            return (s != null && s.smallYearRegion != null) ? s.smallYearRegion : Settings.SmallYearRegion.SOUTHERN;
        });
        this.festivalManager.setExternalCardShowingSupplier(this.solarTermManager::isShowingCard);
        this.festivalManager.setOnQueueIdleCallback(this.solarTermManager::onExternalCardIdle);
        this.festivalManager.setOnSharedScheduleTickHook(() -> this.solarTermManager.checkDateAndTrigger("shared-schedule-tick"));
        this.solarTermManager.setOnQueueIdleCallback(this.festivalManager::onExternalCardIdle);
        this.solarTermManager.setQingmingCoveredByFestivalPredicate(beijingDate -> {
            Settings s = service.settings();
            return s == null || (s.easterEggsMasterEnabled && s.festivalEasterEggsEnabled);
        });

        this.tokenRecoveryListener = newGen -> {
            if (closed) return;
            this.uiDispatcher.dispatch(() -> {
                if (closed) return;
                try {
                    MarketState ms = marketController.state();
                    if (ms != null && ((ms.errorText != null && !ms.errorText.isBlank()) || (marketLoadedOnce.get() && ms.githubTotalCount == 0))) {
                        Log.info("[GitHubToken] 检测到新 Token 已生效 (gen=" + newGen + ")，自动刷新先前失败的插件市场列表");
                        marketController.refresh();
                    }
                } catch (Throwable ignored) {
                }
            });
        };
        if (tokenStateManager != null) {
            tokenStateManager.addRecoveryListener(this.tokenRecoveryListener);
        }
    }

    public MainWindowController mainController() { return mainController; }
    public InstalledListController installedController() { return installedController; }
    public MarketController marketController() { return marketController; }
    public PluginDetailController detailController() { return detailController; }
    public DownloadManagerController downloadController() { return downloadController; }
    public SettingsController settingsController() { return settingsController; }
    public MediaByteCache sharedMediaCache() { return sharedMediaCache; }
    public ReadmeRepository readmeRepository() { return readmeRepository; }
    public GitHubTokenStateManager tokenStateManager() { return service.tokenStateManager(); }
    public Theme theme() { return theme; }

    /**
     * Unified user-triggered full cache clear: image-byte L1/disk/failure
     * indexes, decoded-image L2, README preview content cache, market catalog
     * cache and README in-flight dedup index. Runs on a dedicated daemon worker
     * and leaves the shared cache instance, executors and HTTP infrastructure alive.
     */
    public CompletableFuture<CacheClearResult> clearAllCaches() {
        if (closed) {
            return CompletableFuture.completedFuture(CacheClearResult.failure("插件已关闭，无法清理缓存"));
        }
        if (!cacheClearInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(CacheClearResult.inProgress());
        }
        CompletableFuture<CacheClearResult> result = new CompletableFuture<>();
        try {
            cacheClearExecutor.execute(() -> {
                CacheClearResult finalResult;
                try {
                    Path dataDir = service.paths() != null ? service.paths().dataDir : null;
                    MediaByteCache.ClearReport mediaReport = sharedMediaCache.clearAllCaches(dataDir);

                    boolean readmeIndexOk = true;
                    String readmeIndexError = "";
                    try {
                        readmeRepository.clearCache();
                    } catch (Throwable ex) {
                        readmeIndexOk = false;
                        readmeIndexError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    }

                    boolean decodedOk = true;
                    int decodedRemoved = 0;
                    String decodedError = "";
                    try {
                        Class<?> loaderClass = Class.forName("dev.saltupdater.ui.compose.ComposeMediaLoader");
                        Object removed = loaderClass.getMethod("clearDecodedCache").invoke(null);
                        if (removed instanceof Number) decodedRemoved = Math.max(0, ((Number) removed).intValue());
                    } catch (Throwable ex) {
                        Throwable cause = ex instanceof java.lang.reflect.InvocationTargetException
                                && ((java.lang.reflect.InvocationTargetException) ex).getCause() != null
                                ? ((java.lang.reflect.InvocationTargetException) ex).getCause() : ex;
                        decodedOk = false;
                        decodedError = cause.getClass().getSimpleName() + ": " + cause.getMessage();
                    }

                    boolean contentOk = true;
                    int contentRemoved = 0;
                    String contentError = "";
                    try {
                        contentRemoved = ReadmePreviewCache.clear();
                    } catch (Throwable ex) {
                        contentOk = false;
                        contentError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    }

                    boolean marketOk = true;
                    String marketError = "";
                    try {
                        if (marketLoadedOnce.get()) {
                            marketController.clearCatalogCacheAndRefresh();
                        } else {
                            marketController.clearCatalogCache();
                        }
                    } catch (Throwable ex) {
                        marketOk = false;
                        marketError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    }

                    boolean success = mediaReport.success() && readmeIndexOk && decodedOk && contentOk && marketOk;
                    if (success) {
                        finalResult = CacheClearResult.success(
                                mediaReport.deletedFiles(),
                                mediaReport.memoryEntriesCleared(),
                                decodedRemoved,
                                contentRemoved
                        );
                        Log.info("[CACHE] 用户清理缓存完成: memory=" + mediaReport.memoryEntriesCleared()
                                + " diskDeleted=" + mediaReport.deletedFiles()
                                + " decoded=" + decodedRemoved
                                + " content=" + contentRemoved);
                    } else {
                        StringBuilder detail = new StringBuilder(mediaReport.detail());
                        if (!readmeIndexOk) detail.append("; README in-flight index: ").append(readmeIndexError);
                        if (!decodedOk) detail.append("; 图片解码缓存: ").append(decodedError);
                        if (!contentOk) detail.append("; README 内容缓存: ").append(contentError);
                        if (!marketOk) detail.append("; 市场列表缓存: ").append(marketError);
                        finalResult = CacheClearResult.failed(
                                detail.toString(),
                                mediaReport.deletedFiles(),
                                mediaReport.failedFiles() + mediaReport.skippedEntries(),
                                mediaReport.memoryEntriesCleared(),
                                decodedRemoved,
                                contentRemoved
                        );
                        Log.warn("[CACHE] 用户清理缓存未完全完成: " + detail);
                    }
                } catch (Throwable ex) {
                    finalResult = CacheClearResult.failure(
                            "缓存清理异常: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                    Log.warn("[CACHE] 用户清理缓存异常: " + ex);
                } finally {
                    cacheClearInFlight.set(false);
                }
                result.complete(finalResult);
            });
        } catch (RuntimeException rejected) {
            cacheClearInFlight.set(false);
            result.complete(CacheClearResult.failure("缓存清理线程不可用: " + rejected.getMessage()));
        }
        return result;
    }

    public int routerInvocationCount(String key) {
        AtomicInteger counter = routerCalls.get(key);
        return counter != null ? counter.get() : 0;
    }

    public Window lastOpenedWindow(String key) {
        return lastOpenedWindows.get(key);
    }

    /** Primary production entrypoint: opens or focuses the Update Center via MainWindowRouter. */
    public Window openMainWindow(boolean checkNow) {
        return openMainWindow(checkNow, true);
    }

    /**
     * Opens or focuses the Update Center. When {@code userInitiated} is {@code false}
     * (e.g. Salt Player startup {@code openOnStart}), attaches window listeners without
     * immediately firing automatic festival/solar-term greeting popups on player startup.
     */
    public Window openMainWindow(boolean checkNow, boolean userInitiated) {
        if (closed) return null;
        long sleepJumpMs = service.detectSleepResumeJumpMs();
        if (sleepJumpMs > 0L) {
            mainController.recoverStaleCheckOnResume(
                    "sleep-resume-" + sleepJumpMs + "ms",
                    () -> service.cancelActiveCheck("sleep-resume")
            );
        }
        mainController.recoverStaleBatchIfBackendIdle(
                "window-reopen",
                () -> service.isCheckInFlight() || service.isAnyUpdateOrDownloadActive() || batchUpdateRunning.get()
        );
        refreshRowsFromService();
        MainWindowRouter.Mode mode = MainWindowRouter.defaultMode();
        recordRouterCall("main");
        Log.info("ProductionWindowCoordinator.openMainWindow -> MainWindowRouter mode=" + mode
                + " checkNow=" + checkNow + " userInitiated=" + userInitiated + " sleepJumpMs=" + sleepJumpMs
                + " activeBatch=" + mainController.activeBatchKind()
                + "(UI-" + mainController.activeBatchTaskId() + ")");
        if (userInitiated) {
            userEnteredPluginCenter = true;
        }
        Window opened = MainWindowRouter.open(
                theme,
                mainController,
                sharedMediaCache,
                () -> {
                    Window closing = mainWindow;
                    mainController.setWindowVisible(false);
                    mainWindow = null;
                    userEnteredPluginCenter = false;
                    cancelPendingGreetingRecheck();
                    festivalManager.onMainWindowClosed(closing);
                    solarTermManager.onMainWindowClosed(closing);
                },
                err -> Log.warn("MainWindowRouter 打开 Compose 主窗口失败: " + err)
        );
        mainWindow = opened;
        if (opened != null) {
            lastOpenedWindows.put("main", opened);
            attachAndNotifyFestivalManager(opened, userInitiated);
        }
        if (checkNow) {
            if (sleepJumpMs > 0L) {
                scheduleDelayedResumeAutoCheck(sleepJumpMs);
            } else {
                cancelPendingResumeAutoCheck();
                mainController.triggerAutoCheckAll();
            }
        }
        return opened;
    }

    private void scheduleDelayedResumeAutoCheck(long sleepJumpMs) {
        cancelPendingResumeAutoCheck();
        Log.info("[CHECK] post-resume delayed auto-check scheduled delayMs=" + RESUME_AUTO_CHECK_DELAY_MS
                + " sleepJumpMs=" + sleepJumpMs);
        javax.swing.Timer timer = new javax.swing.Timer((int) RESUME_AUTO_CHECK_DELAY_MS, evt -> {
            pendingResumeAutoCheck = null;
            if (!closed && mainWindow != null && !service.isCheckInFlight()) {
                Log.info("[CHECK] firing post-resume delayed auto-check");
                mainController.triggerAutoCheckAll();
            }
        });
        timer.setRepeats(false);
        pendingResumeAutoCheck = timer;
        timer.start();
    }

    private void cancelPendingResumeAutoCheck() {
        javax.swing.Timer existing = pendingResumeAutoCheck;
        pendingResumeAutoCheck = null;
        if (existing != null) {
            existing.stop();
        }
    }

    /** Production entrypoint for opening directly to the Market tab via MainWindowRouter. */
    public Window openMarket() {
        if (closed) return null;
        refreshRowsFromService();
        mainController.navigate(MainWindowSnapshot.Page.MARKET);
        if (marketLoadedOnce.compareAndSet(false, true)) {
            marketController.search("");
        }
        MainWindowRouter.Mode mode = MainWindowRouter.defaultMode();
        recordRouterCall("main");
        Log.info("ProductionWindowCoordinator.openMarket -> MainWindowRouter mode=" + mode);
        Window opened = MainWindowRouter.open(
                theme,
                mainController,
                sharedMediaCache,
                () -> {
                    Window closing = mainWindow;
                    mainController.setWindowVisible(false);
                    mainWindow = null;
                    festivalManager.onMainWindowClosed(closing);
                    solarTermManager.onMainWindowClosed(closing);
                },
                err -> Log.warn("MainWindowRouter(Market) 打开 Compose 失败: " + err)
        );
        mainWindow = opened;
        if (opened != null) {
            attachAndNotifyFestivalManager(opened, true);
        }
        if (opened != null) {
            lastOpenedWindows.put("main", opened);
        }
        return opened;
    }

    /** Standalone Market window entrypoint routed through MarketWindowRouter. */
    public Window openStandaloneMarket() {
        if (closed) return null;
        refreshRowsFromService();
        if (marketLoadedOnce.compareAndSet(false, true)) {
            marketController.search("");
        }
        MarketWindowRouter.Mode mode = MarketWindowRouter.defaultMode();
        recordRouterCall("market");
        Log.info("ProductionWindowCoordinator.openStandaloneMarket -> MarketWindowRouter mode=" + mode);
        Window opened = MarketWindowRouter.open(
                ownerFrame(),
                theme,
                marketController,
                sharedMediaCache,
                () -> mainController.markSubWindowClosed("market"),
                err -> Log.warn("MarketWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("market", opened);
        }
        return opened;
    }

    /** Standalone Installed Plugins List entrypoint routed through InstalledListWindowRouter. */
    public Window openStandaloneInstalledList() {
        if (closed) return null;
        refreshRowsFromService();
        InstalledListWindowRouter.Mode mode = InstalledListWindowRouter.defaultMode();
        recordRouterCall("installed");
        Log.info("ProductionWindowCoordinator.openStandaloneInstalledList -> InstalledListWindowRouter mode=" + mode);
        Window opened = InstalledListWindowRouter.open(
                ownerFrame(),
                theme,
                installedController,
                sharedMediaCache,
                () -> mainController.markSubWindowClosed("installed"),
                err -> Log.warn("InstalledListWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("installed", opened);
        }
        return opened;
    }

    /** Production entrypoint for Settings routed through SettingsWindowRouter. */
    public Window openSettings() {
        if (closed) return null;
        if (mainWindow != null) {
            userEnteredPluginCenter = true;
        }
        // Refresh backup count/size before showing the window. This only touches backup
        // statistics and never rewrites the user's uncommitted settings draft.
        settingsController.refreshBackupStats();
        SettingsWindowRouter.Mode mode = SettingsWindowRouter.defaultMode();
        recordRouterCall("settings");
        Log.info("ProductionWindowCoordinator.openSettings -> SettingsWindowRouter mode=" + mode);
        Window opened = SettingsWindowRouter.open(
                ownerFrame(),
                theme,
                settingsController,
                () -> {
                    mainController.markSubWindowClosed("settings");
                    onSettingsSubWindowClosed("settings");
                },
                err -> Log.warn("SettingsWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("settings", opened);
        }
        return opened;
    }

    /** Production entrypoint for Download Manager routed through DownloadWindowRouter. */
    public Window openDownloadManager() {
        if (closed) return null;
        reconcilePendingPermissionTasks();
        DownloadWindowRouter.Mode mode = DownloadWindowRouter.defaultMode();
        recordRouterCall("download");
        Log.info("ProductionWindowCoordinator.openDownloadManager -> DownloadWindowRouter mode=" + mode
                + " sharedControllerTasks=" + downloadController.state().totalCount());
        Window opened = DownloadWindowRouter.openWithController(
                ownerFrame(),
                theme,
                downloadController,
                () -> mainController.markSubWindowClosed("download-manager"),
                err -> Log.warn("DownloadWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("download", opened);
        }
        return opened;
    }

    /** Production entrypoint for Plugin Detail routed through PluginDetailWindowRouter. */
    public Window openPluginDetail(ModRow row) {
        if (closed) return null;
        ModRow target = row;
        if (target == null) {
            List<ModRow> rows = service.rows();
            if (!rows.isEmpty()) target = rows.get(0);
        }
        String keyId = (target != null && target.mod != null) ? target.mod.id : "unknown";
        PluginDetailWindowRouter.Mode mode = PluginDetailWindowRouter.defaultMode();
        recordRouterCall("detail");
        Log.info("ProductionWindowCoordinator.openPluginDetail -> PluginDetailWindowRouter mode=" + mode + " pluginId=" + keyId);
        Window opened = PluginDetailWindowRouter.open(
                ownerFrame(),
                theme,
                target,
                detailController,
                sharedMediaCache,
                () -> mainController.markSubWindowClosed("detail:" + keyId),
                err -> Log.warn("PluginDetailWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("detail", opened);
        }
        return opened;
    }

    public Window openPluginDetailById(String pluginId) {
        ModRow matched = null;
        if (pluginId != null && !pluginId.isBlank()) {
            for (ModRow row : service.rows()) {
                if (row.mod != null && pluginId.equalsIgnoreCase(row.mod.id)) {
                    matched = row;
                    break;
                }
            }
        }
        return openPluginDetail(matched);
    }

    /** Production entrypoint for README reader routed through ReadmeWindowRouter. */
    public Window openReadme(String pluginName, String repoFullName, String repoHtmlUrl, MarkdownDocument document) {
        if (closed) return null;
        String safeTitle = (pluginName != null && !pluginName.isBlank()) ? pluginName : "README";
        String safeSlug = repoFullName != null ? repoFullName : "";
        String safeUrl = repoHtmlUrl != null ? repoHtmlUrl : "";
        ReadmeWindowRouter.Mode mode = ReadmeWindowRouter.defaultMode();
        recordRouterCall("readme");
        Log.info("ProductionWindowCoordinator.openReadme -> ReadmeWindowRouter mode=" + mode + " repo=" + safeSlug);
        Window opened = ReadmeWindowRouter.open(
                mainWindow,
                theme,
                sharedMediaCache,
                service.settings(),
                readmeRepository,
                safeTitle,
                safeSlug,
                safeUrl,
                document,
                err -> Log.warn("ReadmeWindowRouter 打开 Compose 失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("readme", opened);
        }
        return opened;
    }

    /**
     * Opens an installed plugin's release notes / changelog via the unified
     * {@link ReadmeWindowRouter} / {@code ComposeReadmeWindow} reader.
     */
    public Window openChangelog(ModRow row) {
        if (closed || row == null || row.mod == null) return null;
        ModRow.StateSnapshot snap = row.liveSnapshot();
        String pluginId = row.mod.id != null ? row.mod.id : "";
        String pluginName = row.mod.displayName() != null && !row.mod.displayName().isBlank()
                ? row.mod.displayName() : pluginId;
        String version = snap.release() != null ? snap.release().displayVersion()
                : (row.mod.version != null ? row.mod.version : "");
        String repoUrl = snap.repoUrl() != null ? snap.repoUrl() : "";
        String repoSlug = snap.repo() != null ? snap.repo().slug() : extractRepoSlug(repoUrl);
        String releaseUrl = (snap.release() != null && snap.release().htmlUrl() != null && !snap.release().htmlUrl().isBlank())
                ? snap.release().htmlUrl() : repoUrl;
        String markdown = (snap.release() != null && snap.release().body() != null)
                ? snap.release().body() : "";
        recordRouterCall("changelog");
        Log.info("ProductionWindowCoordinator.openChangelog -> ReadmeWindowRouter plugin=" + pluginId
                + " version=" + version + " len=" + markdown.length());
        Window opened = ReadmeWindowRouter.openChangelog(
                mainWindow,
                theme,
                sharedMediaCache,
                service.settings(),
                readmeRepository,
                pluginId,
                pluginName,
                version,
                repoSlug,
                repoUrl,
                releaseUrl,
                markdown,
                err -> Log.warn("ReadmeWindowRouter 打开更新日志阅读器失败: " + err)
        );
        if (opened != null) {
            lastOpenedWindows.put("changelog:" + pluginId, opened);
        }
        return opened;
    }

    public void openTokenGuide() {
        openTokenGuideWindow();
    }

    public void openTokenGuideWindow() {
        if (closed) return;
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeTokenGuideWindow");
            cls.getMethod("open", Window.class, Theme.class, SettingsController.class)
                    .invoke(null, ownerFrame(), theme, settingsController);
        } catch (Throwable ex) {
            Log.warn("打开 ComposeTokenGuideWindow 失败: " + ex.getMessage());
        }
    }

    public void refreshRowsFromService() {
        long gen = marketController.nextInstalledSyncGeneration();
        try {
            service.refresh();
        } catch (Throwable failure) {
            Log.warn("刷新本地模组列表失败: " + failure.getMessage());
        }
        try {
            if (settingsController != null) {
                settingsController.refreshBackupStats();
            }
        } catch (Throwable failure) {
            Log.warn("刷新备份统计失败: " + failure.getMessage());
        }
        syncAllFromService(gen);
    }

    private void syncAllFromService() {
        syncAllFromService(marketController.nextInstalledSyncGeneration());
    }

    private void syncAllFromService(long syncGeneration) {
        List<ModRow> rows = service.rows();
        Map<String, dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo> hostRuntime =
                activeNativeImportAdapter().queryAllLoadedPlugins();
        installedController.setRows(rows, false);
        marketController.syncInstalledRows(rows, hostRuntime, syncGeneration);
        if (detailController.state().plugin == null && !rows.isEmpty()) {
            detailController.selectRow(rows.get(0));
        } else {
            detailController.refreshSelected();
        }
        downloadController.onStructuralOrTerminalChange();
        mainController.setPendingRestarts(service.pendingRestarts());
    }

    private String updateMarketDownloadTaskTerminalState(
            UpdateService.PreparedNativeImport prepared,
            ModRow.Status terminalStatus,
            String message,
            dev.saltupdater.core.UpdateError error) {
        if (prepared == null) return "";
        String slugName = "";
        if (prepared.repoUrl() != null && !prepared.repoUrl().isBlank()) {
            String slug = extractRepoSlug(prepared.repoUrl());
            int slash = slug.indexOf('/');
            slugName = slash >= 0 ? slug.substring(slash + 1) : slug;
        }
        String matchedTaskId = "";
        for (ModRow task : downloadTasks) {
            if (task == null || task.mod == null) continue;
            boolean matches = prepared.pluginId().equalsIgnoreCase(task.mod.id)
                    || ("market." + prepared.name()).equalsIgnoreCase(task.mod.id)
                    || (!slugName.isEmpty() && ("market." + slugName).equalsIgnoreCase(task.mod.id));
            if (matches) {
                task.mutate(r -> {
                    r.lastActivity = ModRow.ActivitySource.INSTALL;
                    r.status = terminalStatus;
                    if (terminalStatus == ModRow.Status.INSTALLED) {
                        r.percent = 100;
                    }
                    r.bytesPerSecond = 0;
                    r.message = message;
                    r.error = error;
                });
                downloadDetails.put(task, message);
                matchedTaskId = task.mod.id;
            }
        }
        return matchedTaskId;
    }

    /**
     * Triggers host native permission authorization navigation ({@code ScreenRoute.EnableMod})
     * for an already-imported plugin without ever re-downloading or re-importing it.
     */
    public void triggerPermissionAuthorization(String taskId, String pluginId, boolean autoTriggered) {
        if (closed || pluginId == null || pluginId.isBlank()) {
            return;
        }
        String effectiveTaskId = (taskId != null && !taskId.isBlank()) ? taskId : pluginId;
        // Re-check live PF4J state first: if already STARTED, reconcile immediately instead of re-opening UI
        dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo live =
                activeNativeImportAdapter().queryPluginRuntime(pluginId);
        if (live != null && live.state() == org.pf4j.PluginState.STARTED) {
            reconcilePendingPermissionTasks();
            return;
        }

        downloadController.markAuthorizing(effectiveTaskId, pluginId, "正在打开 Salt Player 权限授权页面…");
        dev.saltupdater.host.HostNavigationBridge bridge = resolveNativeImportBridge();
        if (bridge == null) {
            String reason = "宿主原生导航桥接未就绪（请在 Salt Player「设置 -> 模组管理」中手动启用该插件）";
            Log.warn("[NativeImport] 权限页跳转失败 (" + (autoTriggered ? "auto" : "manual")
                    + "): pluginId=" + pluginId + " reason=" + reason);
            downloadController.markAuthorizationNavigationFailed(effectiveTaskId, reason);
            mainController.showNotice("无法自动打开授权页面：" + reason);
            if (!autoTriggered) {
                Host.toast("无法打开宿主授权页面：" + reason, Host.ToastType.WARNING);
            }
            return;
        }

        bridge.openEnableModOrFallback(
                pluginId,
                () -> {
                    dismissDetailPopupIfOpen();
                    downloadController.markAuthorizing(
                            effectiveTaskId, pluginId,
                            "已打开 Salt Player 权限页面，请在宿主中完成授权；授权后返回插件中心将自动同步状态");
                    Log.info("[NativeImport] 已打开宿主权限授权页 (" + (autoTriggered ? "auto" : "manual")
                            + "): pluginId=" + pluginId);
                },
                reason -> {
                    String safeReason = (reason == null || reason.isBlank()) ? "未知原因" : reason;
                    Log.warn("[NativeImport] 权限页跳转回退 (" + (autoTriggered ? "auto" : "manual")
                            + "): pluginId=" + pluginId + " reason=" + safeReason);
                    downloadController.markAuthorizationNavigationFailed(effectiveTaskId, safeReason);
                    mainController.showNotice("自动跳转授权页失败：" + safeReason + "，可在下载管理点击「前往授权」重试");
                    Host.toast("打开授权页失败：" + safeReason, Host.ToastType.WARNING);
                }
        );
    }

    /**
     * Re-queries real host PF4J PluginState for all tasks waiting/authorizing permission
     * (attempting safe enable if permissions were granted while plugin remained DISABLED)
     * and refreshes Installed + Market + Download Manager snapshots when any task changes.
     */
    public int reconcilePendingPermissionTasks() {
        if (closed) return 0;
        int changed = downloadController.reconcilePermissionStates(true);
        if (changed > 0) {
            try {
                service.refresh();
            } catch (Throwable ignored) {
            }
            syncAllFromService();
        }
        return changed;
    }

    private void handleRowChanged(ModRow row) {
        if (row != null && isDownloadTask(row)) {
            trackDownload(row, row.message);
        }
        syncAllFromService();
    }

    private void handleProgress(ModRow row, Downloader.Progress progress) {
        if (row == null || progress == null) return;
        String formattedDetail = DownloadSpeedTracker.formatProgressDetail(
                progress.done(),
                progress.total(),
                progress.bytesPerSecond(),
                progress.bytesPerSecond() > 0.0
        );
        trackDownload(row, formattedDetail);
        downloadController.onProgressUpdate(
                row.mod != null ? row.mod.id : "",
                progress.percent(),
                progress.done(),
                progress.total(),
                progress.bytesPerSecond(),
                formattedDetail
        );
    }

    private void openPlugin(ModRow row) {
        if (row == null || row.mod == null) {
            return;
        }
        String pluginId = row.mod.id;
        dev.saltupdater.host.HostNavigationBridge.OpenTarget target =
                dev.saltupdater.host.HostNavigationBridge.selectOpenTarget(row.mod);
        String targetRoute = target == dev.saltupdater.host.HostNavigationBridge.OpenTarget.MOD_CONFIG
                ? "ScreenRoute.ModConfigContent(" + pluginId + ")"
                : "ScreenRoute.ModManagement";
        Log.info("[HostNav] 打开插件导航决策: pluginId=" + pluginId
                + " enabled=" + row.mod.enabled
                + " hasConfig=" + row.mod.hasConfig
                + " target=" + targetRoute);
        dev.saltupdater.MainPlugin plugin = dev.saltupdater.MainPlugin.get();
        dev.saltupdater.host.HostNavigationBridge bridge = plugin != null ? plugin.hostNavigationBridge() : null;
        if (bridge == null) {
            fallbackOpenModFolder(row, "宿主导航桥接未就绪");
            return;
        }
        Runnable onSuccess = () -> {
            Window detailWin = lastOpenedWindows.get("detail");
            if (detailWin != null && detailWin.isDisplayable() && detailWin.isVisible()) {
                try {
                    detailWin.dispose();
                } catch (Throwable ignored) {
                    // Best-effort hide detail popup so host window is unobstructed.
                }
            }
        };
        if (target == dev.saltupdater.host.HostNavigationBridge.OpenTarget.MOD_CONFIG) {
            bridge.openPluginConfigOrFallback(
                    pluginId,
                    onSuccess,
                    reason -> fallbackOpenModFolder(row, reason)
            );
        } else {
            bridge.openModManagementOrFallback(
                    onSuccess,
                    reason -> fallbackOpenModFolder(row, reason)
            );
        }
    }

    private void fallbackOpenModFolder(ModRow row, String reason) {
        Log.info("[HostNav] 打开插件回退至目录: pluginId=" + (row.mod != null ? row.mod.id : "null")
                + " reason=" + reason);
        FileExplorerService.OpenResult res = openModFolder(row);
        if (res != null && res.success()) {
            Host.toast("当前环境无法直接打开宿主原生页面，已打开插件安装目录", Host.ToastType.WARNING);
        }
    }

    private FileExplorerService.OpenResult openModFolder(ModRow row) {
        if (row == null || row.mod == null) {
            return FileExplorerService.OpenResult.fail(
                    FileExplorerService.Outcome.INVALID_PATH, null, "插件目录信息缺失", null);
        }
        Path target = row.mod.installDir != null
                ? row.mod.installDir
                : (row.mod.packageFile != null ? row.mod.packageFile.getParent() : null);
        return FileExplorerService.openExisting(target, service.paths(), "插件安装目录");
    }

    private void trackDownload(ModRow row, String detail) {
        if (row == null || row.mod == null) return;
        downloadStartedAt.putIfAbsent(row.mod.id, System.currentTimeMillis());
        downloadTasks.removeIf(existing -> existing != row && existing.mod != null && existing.mod.id.equals(row.mod.id));
        boolean added = false;
        if (!downloadTasks.contains(row)) {
            downloadTasks.add(0, row);
            added = true;
        }
        if (detail != null) {
            downloadDetails.put(row, detail);
        }
        if (added || row.status == ModRow.Status.ERROR || row.status == ModRow.Status.CANCELLED) {
            Log.info("[DL-TRACK] taskId=" + row.mod.id + " source=" + row.lastActivity
                    + " status=" + row.status + " added=" + added
                    + (row.error != null ? " errCode=" + row.error.code() : ""));
        }
        downloadController.onStructuralOrTerminalChange();
        mainController.setPendingRestarts(service.pendingRestarts());
    }

    /**
     * Market GitHub installation workflow (latest or selected historical Release):
     * - For brand-new plugins when native host navigation is available: downloads & validates into
     *   physical imports dir, copies full path to clipboard, opens native ModManagement (mutually
     *   exclusive with InstallService.installNew and never writes PendingRestartStore).
     * - Otherwise (updates or host navigation unavailable): runs existing 2.1.5 disk install flow.
     */
    public CompletableFuture<Void> installMarketRepoWithPrompts(GitHubRepoItem item) {
        return installMarketRepoWithPrompts(item, null);
    }

    public void setNativeImportCollaboratorsForTest(
            dev.saltupdater.host.HostNavigationBridge bridgeOverride,
            java.util.function.Function<java.nio.file.Path, DesktopUtil.ClipboardResult> clipboardCopier) {
        this.nativeImportBridgeOverride = bridgeOverride;
        this.nativeImportClipboardCopier = clipboardCopier != null ? clipboardCopier : DesktopUtil::copyPathToClipboard;
    }

    public void setNativeImportAdapterForTest(dev.saltupdater.host.NativePluginImportAdapter adapterOverride) {
        this.nativeImportAdapterOverride = adapterOverride;
    }

    public void setNativeUpdateAdapterForTest(dev.saltupdater.host.NativePluginUpdateAdapter adapterOverride) {
        this.nativeUpdateAdapterOverride = adapterOverride;
    }

    public void setHotUpdateGuardStoreForTest(dev.saltupdater.host.HotUpdateGuardStore guardStoreOverride) {
        this.hotUpdateGuardStoreOverride = guardStoreOverride;
    }

    private dev.saltupdater.host.HotUpdateGuardStore activeHotUpdateGuardStore() {
        dev.saltupdater.host.HotUpdateGuardStore override = hotUpdateGuardStoreOverride;
        return override != null ? override : defaultHotUpdateGuardStore;
    }

    private dev.saltupdater.host.NativePluginImportAdapter activeNativeImportAdapter() {
        dev.saltupdater.host.NativePluginImportAdapter override = nativeImportAdapterOverride;
        return override != null ? override : defaultNativeImportAdapter;
    }

    private dev.saltupdater.host.NativePluginUpdateAdapter activeNativeUpdateAdapter() {
        dev.saltupdater.host.NativePluginUpdateAdapter override = nativeUpdateAdapterOverride;
        return override != null ? override : defaultNativeUpdateAdapter;
    }

    /**
     * State-based update policy for an already-downloaded {@link ModRow}:
     * <ol>
     *   <li>{@code dev.saltupdater} self-update: ALWAYS delegates to existing {@code service.install} ({@code deferForSelf}).</li>
     *   <li>Unloaded plugin: safe disk replace via {@code service.install} (DIRECT).</li>
     *   <li>Loaded plugin (STARTED or DISABLED): attempts {@link dev.saltupdater.host.NativePluginUpdateAdapter}
     *       with preserved backup; falls back cleanly to {@code service.install} (DEFERRED/DIRECT) if
     *       unsupported, file-locked, or has dependent plugins.</li>
     * </ol>
     */
    public CompletableFuture<dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome> executeStateBasedUpdate(ModRow row) {
        if (closed || row == null || row.mod == null || row.downloaded == null) {
            return CompletableFuture.completedFuture(null);
        }
        String pluginId = row.mod.id;
        // Policy 5: dev.saltupdater self-update ALWAYS uses existing deferForSelf()
        if (service.paths() != null && service.paths().isSelf(pluginId)) {
            return service.install(row, serviceListener).thenApply(v -> null);
        }
        dev.saltupdater.host.NativePluginUpdateAdapter adapter = activeNativeUpdateAdapter();
        if (!adapter.isSupported() || !adapter.isPluginLoaded(pluginId)) {
            // Policy 1 (not loaded) or Policy 4 (unsupported host) -> existing disk / DEFERRED flow
            return service.install(row, serviceListener).thenApply(v -> null);
        }

        // F-06: Plugin-level hot-update mutex BEFORE creating any guard backup so duplicate clicks
        // never create redundant backups or false ROLLBACK_FAILED entries.
        if (!activeHotUpdatePluginIds.add(pluginId)) {
            Log.warn("[HotUpdate] 忽略同一插件并发重复热更新请求（未创建冗余备份）: pluginId=" + pluginId);
            return CompletableFuture.completedFuture(new dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome(
                    dev.saltupdater.host.NativePluginUpdateAdapter.Status.CONCURRENT_IN_PROGRESS,
                    pluginId,
                    row.mod.version == null ? "" : row.mod.version,
                    row.mod.version == null ? "" : row.mod.version,
                    adapter.queryPluginState(pluginId),
                    false,
                    "该插件正在执行热更新，请稍候",
                    null));
        }

        // P1: Strictly require a verified rollback backup (BackupStatus.CREATED) BEFORE invoking host hot-update.
        // Regardless of STARTED or DISABLED state, if old package record is missing, file is missing,
        // path is invalid, or backup copy fails, refuse hot-update and fall back to service.install().
        String oldVer = row.mod.version == null ? "" : row.mod.version;
        String targetVer = row.release != null ? row.release.displayVersion() : "";
        String taskId = "hu-" + System.currentTimeMillis() + "-" + java.util.UUID.randomUUID().toString().substring(0, 6);
        activeHotUpdateTaskIds.add(taskId);
        dev.saltupdater.host.HotUpdateGuardStore guardStore = activeHotUpdateGuardStore();
        dev.saltupdater.host.HotUpdateGuardStore.BackupResult backupRes;
        try {
            backupRes = preserveOldPackageBackupForHotUpdate(row, targetVer, guardStore, taskId);
        } catch (Throwable prepErr) {
            activeHotUpdateTaskIds.remove(taskId);
            activeHotUpdatePluginIds.remove(pluginId);
            throw prepErr;
        }
        if (!backupRes.allowsHotUpdate()) {
            activeHotUpdateTaskIds.remove(taskId);
            activeHotUpdatePluginIds.remove(pluginId);
            Log.warn("[HotUpdate] 拒绝无旧版回滚备份的热更新，转入传统/延迟安装: taskId=" + taskId
                    + " pluginId=" + pluginId
                    + " oldVer=" + oldVer + " targetVer=" + targetVer
                    + " backupStatus=" + backupRes.status() + " detail=" + backupRes.detail());
            return service.install(row, serviceListener).thenApply(v -> null);
        }
        Path oldBackup = backupRes.backupFile();
        row.mutate(r -> {
            r.lastActivity = ModRow.ActivitySource.INSTALL;
            r.status = ModRow.Status.INSTALLING;
            r.message = "正在执行原生热更新…";
            r.error = null;
        });
        syncAllFromService();

        java.util.function.Consumer<dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome> lateCompletion =
                lateOutcome -> {
                    try {
                        persistHotUpdateGuardState(guardStore, backupRes, pluginId, oldVer, targetVer, lateOutcome, true);
                    } finally {
                        // A-01: Release BOTH taskId and plugin-level mutex only after background task truly finishes!
                        activeHotUpdateTaskIds.remove(taskId);
                        activeHotUpdatePluginIds.remove(pluginId);
                    }
                };

        return CompletableFuture.supplyAsync(() ->
                        adapter.hotUpdate(pluginId, row.downloaded, targetVer, oldBackup, lateCompletion))
                .handle((outcome, asyncErr) -> {
                    if (asyncErr != null) {
                        Throwable root = asyncErr.getCause() != null ? asyncErr.getCause() : asyncErr;
                        return new dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome(
                                dev.saltupdater.host.NativePluginUpdateAdapter.Status.UPDATE_FAILED,
                                pluginId, oldVer, oldVer, null, false,
                                "热更新执行异常: " + root.getMessage(), root);
                    }
                    return outcome;
                })
                .thenCompose(outcome -> {
                    boolean timedOut = outcome != null
                            && outcome.status() == dev.saltupdater.host.NativePluginUpdateAdapter.Status.TIMEOUT;
                    try {
                        // F-04 & F-03: ALWAYS persist guard state INDEPENDENT of UI window `closed` state!
                        // For TIMEOUT, keep IN_PROGRESS protected (never mark SUCCEEDED, never cleanupSafe).
                        persistHotUpdateGuardState(guardStore, backupRes, pluginId, oldVer, targetVer, outcome, false);
                    } finally {
                        if (!timedOut) {
                            activeHotUpdateTaskIds.remove(taskId);
                            activeHotUpdatePluginIds.remove(pluginId);
                        }
                        // A-01: When timedOut == true, keep activeHotUpdatePluginIds and activeHotUpdateTaskIds
                        // held until lateCompletion fires on real background task exit!
                    }
                    if (closed || outcome == null) {
                        return CompletableFuture.completedFuture(outcome);
                    }
                    if (outcome.shouldFallbackToDiskOrDeferred()) {
                        Log.info("[HotUpdate] 回退至传统磁盘/延迟安装流程: pluginId=" + pluginId
                                + " status=" + outcome.status() + " detail=" + outcome.detail());
                        return service.install(row, serviceListener).thenApply(v -> outcome);
                    }
                    switch (outcome.status()) {
                        case UPDATED_AND_STARTED -> {
                            if (service.pendingRestartStore() != null) {
                                service.pendingRestartStore().remove(pluginId);
                            }
                            row.mutate(r -> {
                                r.lastActivity = ModRow.ActivitySource.INSTALL;
                                r.status = ModRow.Status.INSTALLED;
                                r.message = "已热更新至 " + outcome.currentVersion() + " 并自动启用";
                                r.error = null;
                            });
                            service.refresh();
                            long gen = marketController.recordHostInstallOutcome(
                                    row.repoUrl, row.mod.displayName(), outcome.currentVersion(),
                                    MarketItemSnapshot.InstallStatus.INSTALLED_STARTED, "");
                            syncAllFromService(gen);
                            String notice = row.mod.displayName() + " 已热更新至 " + outcome.currentVersion() + "，无需重启 Salt Player";
                            mainController.showNotice(notice);
                            Host.toast(notice, Host.ToastType.SUCCESS);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case UPDATED_DISABLED -> {
                            if (service.pendingRestartStore() != null) {
                                service.pendingRestartStore().remove(pluginId);
                            }
                            row.mutate(r -> {
                                r.lastActivity = ModRow.ActivitySource.INSTALL;
                                r.status = ModRow.Status.INSTALLED;
                                r.message = "已热更新至 " + outcome.currentVersion() + "（保持未启用状态）";
                                r.error = null;
                            });
                            service.refresh();
                            long gen = marketController.recordHostInstallOutcome(
                                    row.repoUrl, row.mod.displayName(), outcome.currentVersion(),
                                    MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED, "");
                            syncAllFromService(gen);
                            String notice = row.mod.displayName() + " 已热更新至 " + outcome.currentVersion() + "（未启用）";
                            mainController.showNotice(notice);
                            Host.toast(notice, Host.ToastType.SUCCESS);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case UPDATED_REQUIRES_PERMISSION -> {
                            if (service.pendingRestartStore() != null) {
                                service.pendingRestartStore().remove(pluginId);
                            }
                            row.mutate(r -> {
                                r.lastActivity = ModRow.ActivitySource.INSTALL;
                                r.status = ModRow.Status.INSTALLED;
                                r.percent = 100;
                                r.message = "已更新至 " + outcome.currentVersion() + "，等待宿主权限授权";
                                r.error = null;
                            });
                            trackDownload(row, "已更新至 " + outcome.currentVersion() + "，等待宿主权限授权");
                            downloadController.markWaitingPermission(
                                    row.mod.id, pluginId, "已更新至 " + outcome.currentVersion() + "，等待宿主权限授权");
                            service.refresh();
                            long gen = marketController.recordHostInstallOutcome(
                                    row.repoUrl, row.mod.displayName(), outcome.currentVersion(),
                                    MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED, "等待宿主权限授权");
                            syncAllFromService(gen);
                            String notice = row.mod.displayName() + " 已更新，请完成宿主权限授权。";
                            mainController.showNotice(notice);
                            Host.toast(notice, Host.ToastType.WARNING);
                            triggerPermissionAuthorization(row.mod.id, pluginId, true);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case TIMEOUT -> {
                            dev.saltupdater.core.UpdateError err = dev.saltupdater.core.UpdateError.of(
                                    "HOT-UPDATE-TIMEOUT",
                                    outcome.detail(),
                                    "后台更新任务可能仍在执行，已永久保留旧版本备份（IN_PROGRESS），请勿手动删除备份目录。",
                                    outcome.cause());
                            row.mutate(r -> {
                                r.lastActivity = ModRow.ActivitySource.INSTALL;
                                r.status = ModRow.Status.ERROR;
                                r.message = outcome.detail();
                                r.error = err;
                            });
                            service.refresh();
                            syncAllFromService();
                            return CompletableFuture.completedFuture(outcome);
                        }
                        default -> {
                            // UPDATE_FAILED_ROLLED_BACK / START_FAILED_ROLLED_BACK / UPDATE_FAILED / START_FAILED / STEAM_MANAGED / CONCURRENT
                            dev.saltupdater.core.UpdateError err = dev.saltupdater.core.UpdateError.of(
                                    "HOT-UPDATE-" + outcome.status().name(),
                                    outcome.detail(),
                                    outcome.rolledBack()
                                            ? "已自动回滚并保留旧版本备份，请检查新版本兼容性后再试。"
                                            : "已永久保留旧版本备份，请勿手动删除备份目录，可稍后重试或改用重启更新。",
                                    outcome.cause());
                            row.mutate(r -> {
                                r.lastActivity = ModRow.ActivitySource.INSTALL;
                                r.status = ModRow.Status.ERROR;
                                r.message = outcome.detail();
                                r.error = err;
                            });
                            service.refresh();
                            syncAllFromService();
                            return CompletableFuture.completedFuture(outcome);
                        }
                    }
                });
    }

    /**
     * Read-only diagnostic scan of {@code backups/hot-update-guard/} for orphaned or failed backups,
     * fusing on-disk versions with live PF4J runtime version and {@code STARTED} state (A-03).
     */
    public java.util.List<dev.saltupdater.host.HotUpdateGuardStore.BackupDiagnosis> diagnoseHotUpdateGuardBackups() {
        dev.saltupdater.host.HotUpdateGuardStore guardStore = activeHotUpdateGuardStore();
        if (guardStore == null) {
            return java.util.List.of();
        }
        java.util.Map<String, String> diskVersions = new java.util.HashMap<>();
        java.util.Set<String> candidateIds = new java.util.HashSet<>();
        for (ModRow r : service.rows()) {
            if (r != null && r.mod != null && r.mod.id != null) {
                candidateIds.add(r.mod.id);
                if (r.mod.version != null) {
                    diskVersions.put(r.mod.id, r.mod.version);
                }
            }
        }
        for (dev.saltupdater.host.HotUpdateGuardStore.GuardEntry ge : guardStore.listEntries()) {
            if (ge != null && ge.pluginId() != null && !ge.pluginId().isBlank()) {
                candidateIds.add(ge.pluginId());
            }
        }
        java.util.Map<String, dev.saltupdater.host.HotUpdateGuardStore.RuntimePluginStatus> runtimeStatuses =
                new java.util.HashMap<>();
        dev.saltupdater.host.NativePluginUpdateAdapter adapter = activeNativeUpdateAdapter();
        if (adapter != null) {
            for (String id : candidateIds) {
                try {
                    org.pf4j.PluginState st = adapter.queryPluginState(id);
                    String rtVer = adapter.queryPluginVersion(id);
                    if (st != null || (rtVer != null && !rtVer.isBlank())) {
                        runtimeStatuses.put(id, new dev.saltupdater.host.HotUpdateGuardStore.RuntimePluginStatus(
                                rtVer, st == org.pf4j.PluginState.STARTED));
                    }
                } catch (Throwable ignored) {
                    // A-03: Degrade safely on PF4J query error -> unknown runtime state -> conservative diagnosis.
                }
            }
        }
        return guardStore.diagnoseBackups(
                ProcessHandle.current().pid(),
                dev.saltupdater.core.PendingRestartStore.currentHostStartTimeMs(),
                java.util.Set.copyOf(activeHotUpdateTaskIds),
                diskVersions,
                runtimeStatuses);
    }

    /**
     * Persists {@link dev.saltupdater.host.HotUpdateGuardStore.GuardState} independently of UI window
     * lifecycle. Strictly protects {@code TIMEOUT} as {@code IN_PROGRESS} without triggering cleanup.
     */
    private static void persistHotUpdateGuardState(
            dev.saltupdater.host.HotUpdateGuardStore guardStore,
            dev.saltupdater.host.HotUpdateGuardStore.BackupResult backupRes,
            String pluginId,
            String oldVersion,
            String targetVersion,
            dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome outcome,
            boolean fromLateCompletion) {
        if (guardStore == null || backupRes == null || backupRes.backupFile() == null) {
            return;
        }
        if (outcome == null) {
            guardStore.updateState(backupRes, pluginId, oldVersion, targetVersion,
                    dev.saltupdater.host.HotUpdateGuardStore.GuardState.ROLLBACK_FAILED);
            return;
        }
        switch (outcome.status()) {
            case TIMEOUT -> {
                // F-03: NEVER mark TIMEOUT as SUCCEEDED and NEVER run cleanupSafe()!
                // Keep IN_PROGRESS so the backup remains protected while background state is unknown.
                Log.warn("[HotUpdate] 热更新超时，保持守护备份 IN_PROGRESS 保护状态，不触发清理: pluginId=" + pluginId);
            }
            case UPDATED_AND_STARTED, UPDATED_DISABLED, UPDATED_REQUIRES_PERMISSION -> {
                guardStore.updateState(backupRes, pluginId, oldVersion, targetVersion,
                        dev.saltupdater.host.HotUpdateGuardStore.GuardState.SUCCEEDED);
                guardStore.cleanupSafe(System.currentTimeMillis());
                if (fromLateCompletion) {
                    Log.info("[HotUpdate] 超时后后台任务最终成功，已将守护备份更新为 SUCCEEDED: pluginId=" + pluginId);
                }
            }
            case SELF_UPDATE_PROTECTED, NOT_LOADED, HAS_DEPENDENTS, NATIVE_DLL_DEFERRED,
                    FILE_LOCKED_OR_RESTART_REQUIRED, UNSUPPORTED_HOST, SIGNATURE_MISMATCH,
                    MANAGER_UNAVAILABLE, STEAM_MANAGED, CONCURRENT_IN_PROGRESS -> {
                guardStore.updateState(backupRes, pluginId, oldVersion, targetVersion,
                        dev.saltupdater.host.HotUpdateGuardStore.GuardState.SUCCEEDED);
                guardStore.cleanupSafe(System.currentTimeMillis());
            }
            default -> {
                dev.saltupdater.host.HotUpdateGuardStore.GuardState finalGuardState =
                        outcome.rolledBack()
                                ? dev.saltupdater.host.HotUpdateGuardStore.GuardState.ROLLED_BACK
                                : dev.saltupdater.host.HotUpdateGuardStore.GuardState.ROLLBACK_FAILED;
                guardStore.updateState(backupRes, pluginId, oldVersion, targetVersion, finalGuardState);
                if (fromLateCompletion) {
                    Log.warn("[HotUpdate] 超时后后台任务最终失败，已更新守护备份状态=" + finalGuardState
                            + " pluginId=" + pluginId);
                }
            }
        }
    }

    private dev.saltupdater.host.HotUpdateGuardStore.BackupResult preserveOldPackageBackupForHotUpdate(
            ModRow row,
            String targetVersion,
            dev.saltupdater.host.HotUpdateGuardStore guardStore,
            String taskId) {
        if (row == null || row.mod == null || row.mod.packageFile == null) {
            return new dev.saltupdater.host.HotUpdateGuardStore.BackupResult(
                    dev.saltupdater.host.HotUpdateGuardStore.BackupStatus.NO_OLD_PACKAGE_RECORD,
                    null, null, "当前已安装插件缺少旧版本 .spmod 记录", null);
        }
        if (guardStore == null) {
            return new dev.saltupdater.host.HotUpdateGuardStore.BackupResult(
                    dev.saltupdater.host.HotUpdateGuardStore.BackupStatus.BACKUP_FAILED,
                    null, null, "备份存储未初始化", null);
        }
        String hostVer = (service.paths() != null && service.paths().context != null)
                ? service.paths().context.getSpwVersion() : "";
        return guardStore.prepareBackup(row.mod.id, row.mod.version, targetVersion,
                row.mod.packageFile, taskId, hostVer);
    }

    /**
     * Executes automatic one-click hot import + load + enable via {@link dev.saltupdater.host.NativePluginImportAdapter}.
     * Falls back cleanly to traditional disk install when the host version/fingerprint is unsupported.
     */
    public CompletableFuture<dev.saltupdater.host.NativePluginImportAdapter.ImportOutcome> executeAutoNativeImport(
            UpdateService.PreparedNativeImport prepared) {
        if (closed || prepared == null) {
            return CompletableFuture.completedFuture(new dev.saltupdater.host.NativePluginImportAdapter.ImportOutcome(
                    dev.saltupdater.host.NativePluginImportAdapter.Status.IMPORT_FAILED, "", null, "参数无效或窗口已关闭", null));
        }
        dev.saltupdater.host.NativePluginImportAdapter adapter = activeNativeImportAdapter();
        return CompletableFuture.supplyAsync(() -> adapter.importAndEnable(prepared.pluginId(), prepared.logicalFile()))
                .thenCompose(outcome -> {
                    if (closed || outcome == null) {
                        return CompletableFuture.completedFuture(outcome);
                    }
                    if (prepared.repoUrl() != null && !prepared.repoUrl().isBlank()
                            && prepared.pluginId() != null && !prepared.pluginId().isBlank()) {
                        service.repos().put(prepared.pluginId(), prepared.repoUrl());
                    }
                    switch (outcome.status()) {
                        case IMPORTED_AND_STARTED -> {
                            String matchedTaskId = updateMarketDownloadTaskTerminalState(
                                    prepared, ModRow.Status.INSTALLED, "安装成功，已自动启用", null);
                            if (!matchedTaskId.isEmpty()) {
                                downloadController.markPermissionStarted(
                                        matchedTaskId, prepared.pluginId(), "安装成功，已自动启用");
                            }
                            service.confirmNativeImportCompleted(prepared.pluginId());
                            long gen = marketController.recordHostInstallOutcome(
                                    prepared.repoUrl(), prepared.name(), prepared.version(),
                                    MarketItemSnapshot.InstallStatus.INSTALLED_STARTED, "");
                            syncAllFromService(gen);
                            String msg = prepared.name() + " " + prepared.version() + " 安装成功，已自动启用。";
                            mainController.showNotice("插件安装成功，已自动启用。");
                            Host.toast(msg, Host.ToastType.SUCCESS);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case REQUIRES_PERMISSION -> {
                            String matchedTaskId = updateMarketDownloadTaskTerminalState(
                                    prepared, ModRow.Status.INSTALLED, "已导入，等待宿主权限授权", null);
                            if (matchedTaskId.isEmpty()) {
                                dev.saltupdater.core.ModInfo trackedInfo = new dev.saltupdater.core.ModInfo(
                                        prepared.pluginId(), prepared.name(), prepared.version(),
                                        "", "", prepared.repoUrl(), prepared.pluginId(),
                                        null, prepared.logicalFile(), false, false);
                                ModRow permRow = new ModRow(trackedInfo);
                                permRow.lastActivity = ModRow.ActivitySource.INSTALL;
                                permRow.status = ModRow.Status.INSTALLED;
                                permRow.percent = 100;
                                permRow.message = "已导入，等待宿主权限授权";
                                trackDownload(permRow, "已导入，等待宿主权限授权");
                                matchedTaskId = prepared.pluginId();
                            }
                            downloadController.markWaitingPermission(
                                    matchedTaskId, prepared.pluginId(), "已导入，等待宿主权限授权");
                            service.confirmNativeImportCompleted(prepared.pluginId());
                            long gen = marketController.recordHostInstallOutcome(
                                    prepared.repoUrl(), prepared.name(), prepared.version(),
                                    MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED, "等待宿主权限授权");
                            syncAllFromService(gen);
                            String msg = "插件已导入，请完成宿主权限授权。";
                            mainController.showNotice(msg);
                            Host.toast(prepared.name() + " 已导入，请完成宿主权限授权。", Host.ToastType.WARNING);
                            triggerPermissionAuthorization(matchedTaskId, prepared.pluginId(), true);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case CONFLICT_ALREADY_LOADED -> {
                            updateMarketDownloadTaskTerminalState(prepared, ModRow.Status.INSTALLED,
                                    "已在宿主中加载", null);
                            service.confirmNativeImportCompleted(prepared.pluginId());
                            MarketItemSnapshot.InstallStatus conflictStatus =
                                    outcome.runtimeState() == org.pf4j.PluginState.STARTED
                                            ? MarketItemSnapshot.InstallStatus.INSTALLED_STARTED
                                            : MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED;
                            long gen = marketController.recordHostInstallOutcome(
                                    prepared.repoUrl(), prepared.name(), prepared.version(),
                                    conflictStatus, "");
                            syncAllFromService(gen);
                            String msg = prepared.name() + " 已在 Salt Player 中加载，无需重复导入。";
                            mainController.showNotice(msg);
                            Host.toast(msg, Host.ToastType.WARNING);
                            return CompletableFuture.completedFuture(outcome);
                        }
                        case UNSUPPORTED_HOST, SIGNATURE_MISMATCH, MANAGER_UNAVAILABLE -> {
                            String fallbackMsg = "当前宿主环境暂不支持自动安装，已提供传统安装方式。";
                            mainController.showNotice(fallbackMsg);
                            Host.toast(fallbackMsg, Host.ToastType.WARNING);
                            return service.installCachedPackage(prepared.logicalFile()).thenApply(diskOutcome -> {
                                if (diskOutcome != null && diskOutcome.status() == InstallService.Status.DIRECT) {
                                    updateMarketDownloadTaskTerminalState(prepared, ModRow.Status.INSTALLED,
                                            "已写入插件目录，等待重启生效", null);
                                    service.pendingImportStore().confirmImportedAndCleanup(prepared.pluginId());
                                    service.refresh();
                                    syncAllFromService();
                                    String notice = prepared.name() + " " + prepared.version() + " 已写入插件目录，等待重启 Salt Player 后生效";
                                    mainController.showNotice(notice);
                                } else if (diskOutcome != null && diskOutcome.status() == InstallService.Status.FAILED) {
                                    dev.saltupdater.core.UpdateError err = diskOutcome.error() != null
                                            ? diskOutcome.error()
                                            : dev.saltupdater.core.UpdateError.of("FALLBACK-INSTALL", "安装失败", "查看日志。");
                                    updateMarketDownloadTaskTerminalState(prepared, ModRow.Status.ERROR,
                                            err.getMessage(), err);
                                    long gen = marketController.recordHostInstallOutcome(
                                            prepared.repoUrl(), prepared.name(), prepared.version(),
                                            MarketItemSnapshot.InstallStatus.FAILED, err.getMessage());
                                    syncAllFromService(gen);
                                    prompter.showError(ownerFrame(), "传统安装失败", err);
                                }
                                return outcome;
                            });
                        }
                        default -> {
                            // IMPORT_FAILED / START_FAILED / TIMEOUT / CONCURRENT_IN_PROGRESS:
                            // Never mark installed, never write PendingRestartStore; preserve file for retry.
                            dev.saltupdater.core.UpdateError err = dev.saltupdater.core.UpdateError.of(
                                    "AUTO-IMPORT-" + outcome.status().name(),
                                    outcome.detail(),
                                    "已保留下载文件，可重试或在 Salt Player 模组管理中手动导入。",
                                    outcome.cause());
                            updateMarketDownloadTaskTerminalState(prepared, ModRow.Status.ERROR,
                                    outcome.detail(), err);
                            long gen = marketController.recordHostInstallOutcome(
                                    prepared.repoUrl(), prepared.name(), prepared.version(),
                                    MarketItemSnapshot.InstallStatus.FAILED, outcome.detail());
                            syncAllFromService(gen);
                            prompter.showError(ownerFrame(), "自动安装失败", err);
                            return CompletableFuture.completedFuture(outcome);
                        }
                    }
                });
    }

    private dev.saltupdater.host.HostNavigationBridge resolveNativeImportBridge() {
        dev.saltupdater.host.HostNavigationBridge override = nativeImportBridgeOverride;
        if (override != null) {
            return override;
        }
        dev.saltupdater.MainPlugin plugin = dev.saltupdater.MainPlugin.get();
        return plugin != null ? plugin.hostNavigationBridge() : null;
    }

    private boolean isRepoAlreadyInstalledLocally(GitHubRepoItem item) {
        if (item == null || item.repo() == null) {
            return false;
        }
        String targetSlug = item.repo().slug();
        if (targetSlug == null || targetSlug.isBlank()) {
            return false;
        }
        for (ModRow row : service.rows()) {
            if (row != null && row.repo != null && targetSlug.equalsIgnoreCase(row.repo.slug())) {
                return true;
            }
        }
        return false;
    }

    public CompletableFuture<Void> handoffPreparedNativeImport(UpdateService.PreparedNativeImport prepared) {
        if (closed || prepared == null) {
            return CompletableFuture.completedFuture(null);
        }
        dev.saltupdater.host.HostNavigationBridge bridge = resolveNativeImportBridge();
        DesktopUtil.ClipboardResult clip = nativeImportClipboardCopier.apply(prepared.physicalFile());
        String physicalPathStr = prepared.physicalFile().toAbsolutePath().normalize().toString();

        if (bridge == null) {
            return handleNativeImportNavigationFallback(prepared, clip, "宿主原生导航桥接不可用");
        }

        CompletableFuture<Void> done = new CompletableFuture<>();
        bridge.openModManagementOrFallback(
                () -> {
                    dismissDetailPopupIfOpen();
                    String subtitle = clip.success()
                            ? "插件文件已下载并复制到剪贴板。Salt Player 已打开模组管理页面，请点击「导入」，在文件选择器中粘贴文件路径并完成导入。"
                            : "插件文件已下载至本地目录（" + clip.detail() + "）。Salt Player 已打开模组管理页面，请点击「导入」并选择以下文件完成导入。";
                    String details = "导入成功后，在模组管理页面启用插件即可立即生效，无需重启。\n\n"
                            + "文件路径：" + physicalPathStr + "\n"
                            + "SHA-256：" + prepared.sha256();
                    mainController.showNotice("已准备好 " + prepared.name() + "，请在 Salt Player 模组管理中完成导入");
                    Host.toast(clip.success()
                            ? "已打开模组管理并复制路径，请点击「导入」后粘贴路径"
                            : "已打开模组管理，请点击「导入」并选择已下载的安装包", Host.ToastType.SUCCESS);
                    prompter.confirm(
                            ownerFrame(),
                            "已准备好插件，请完成导入",
                            prepared.name() + "  " + prepared.version(),
                            subtitle,
                            details,
                            "我已完成导入（清理临时文件）",
                            "稍后处理（保留文件）"
                    ).whenComplete((confirmed, err) -> {
                        if (Boolean.TRUE.equals(confirmed) && !closed) {
                            service.confirmNativeImportCompleted(prepared.pluginId());
                            syncAllFromService();
                            mainController.showNotice("已清理 " + prepared.name() + " 的临时导入文件");
                        } else if (!closed) {
                            mainController.showNotice("已保留 " + prepared.name() + " 的导入文件，可随时在模组管理中导入");
                        }
                        done.complete(null);
                    });
                },
                reason -> handleNativeImportNavigationFallback(prepared, clip, reason)
                        .whenComplete((v, err) -> done.complete(null))
        );
        return done;
    }

    private CompletableFuture<Void> handleNativeImportNavigationFallback(
            UpdateService.PreparedNativeImport prepared,
            DesktopUtil.ClipboardResult clip,
            String reason) {
        String physicalPathStr = prepared.physicalFile().toAbsolutePath().normalize().toString();
        String clipLine = clip.success()
                ? "完整文件路径已复制到剪贴板，您也可以手动打开 Salt Player 的「设置 -> 模组管理 -> 导入」粘贴路径。"
                : "剪贴板暂不可用（" + clip.detail() + "），请点击下方按钮打开目录手动导入，或改用传统磁盘安装。";
        String details = "自动跳转模组管理失败：" + (reason == null || reason.isBlank() ? "未知原因" : reason) + "\n\n"
                + clipLine + "\n文件路径：" + physicalPathStr;
        return prompter.confirm(
                ownerFrame(),
                "无法自动打开模组管理页面",
                prepared.name() + "  " + prepared.version(),
                "已保留下载好的安装包，未写入正式插件目录。您可以改用传统磁盘安装（重启 Salt Player 后生效），或打开所在目录手动导入。",
                details,
                "改用传统磁盘安装（重启生效）",
                "保留文件并打开目录"
        ).thenCompose(useLegacyDiskInstall -> {
            if (closed) {
                return CompletableFuture.completedFuture(null);
            }
            if (Boolean.TRUE.equals(useLegacyDiskInstall)) {
                return service.installCachedPackage(prepared.logicalFile()).thenAccept(outcome -> {
                    if (outcome != null && outcome.status() == InstallService.Status.DIRECT) {
                        service.pendingImportStore().confirmImportedAndCleanup(prepared.pluginId());
                        service.refresh();
                        syncAllFromService();
                        String notice = prepared.name() + " " + prepared.version() + " 已写入插件目录，等待重启 Salt Player 后生效";
                        mainController.showNotice(notice);
                        Host.toast(notice, Host.ToastType.SUCCESS);
                    } else if (outcome != null && outcome.status() == InstallService.Status.FAILED) {
                        prompter.showError(ownerFrame(), "磁盘安装失败",
                                outcome.error() != null ? outcome.error()
                                        : dev.saltupdater.core.UpdateError.of("FALLBACK-INSTALL", "安装失败", "请查看日志。"));
                    }
                });
            }
            if (service.paths() != null) {
                FileExplorerService.openPluginManaged(
                        service.paths().openableImportsDir(),
                        service.paths(),
                        "导入目录");
            }
            mainController.showNotice("已打开导入文件目录，请手动在 Salt Player 模组管理中导入");
            return CompletableFuture.completedFuture(null);
        });
    }

    public CompletableFuture<Void> installMarketRepoWithPrompts(GitHubRepoItem item,
                                                                dev.saltupdater.core.ReleaseInfo selectedRelease) {
        if (closed || item == null) {
            return CompletableFuture.completedFuture(null);
        }
        String targetLabel = selectedRelease != null ? selectedRelease.displayVersion() : "最新 Release";
        StringBuilder meta = new StringBuilder();
        meta.append("仓库：").append(item.htmlUrl()).append('\n');
        meta.append("目标版本：").append(targetLabel);
        if (selectedRelease != null) {
            String date = ReleaseHistoryFormatter.formatPublishedDate(selectedRelease.publishedAt());
            if (!date.isEmpty()) {
                meta.append("  ·  发布于 ").append(date);
            }
            if (selectedRelease.prerelease()) {
                meta.append("（预发布版本）");
            }
        }
        boolean preferAutoNativeImport = activeNativeImportAdapter().isSupported() && !isRepoAlreadyInstalledLocally(item);
        String dialogTitle = selectedRelease != null ? "安装指定版本" : "从 GitHub 安装插件";
        String dialogHeading = selectedRelease != null
                ? item.fullName() + "  " + selectedRelease.displayVersion()
                : item.fullName();
        String dialogSubtitle = selectedRelease != null
                ? "将下载该仓库的指定 Release（" + selectedRelease.displayVersion() + "）安装包；如为新插件将尝试一键免重启导入并启用。"
                : (preferAutoNativeImport
                        ? "将下载该仓库的最新 Release 安装包并自动完成导入、加载与启用（无需重启 Salt Player）。"
                        : "将通过该仓库的最新 Release 下载安装包并安装。Steam 源不参与这个操作。");

        java.util.concurrent.atomic.AtomicReference<dev.saltupdater.core.ReleaseInfo> resolvedLatest =
                new java.util.concurrent.atomic.AtomicReference<>(selectedRelease);
        java.util.function.Supplier<CompletableFuture<dev.saltupdater.core.ReleaseInfo>> loader =
                selectedRelease != null ? null : () -> service.fetchReleases(item.repo())
                        .thenApply(list -> {
                            dev.saltupdater.core.ReleaseInfo newest = GitHubClient.newestByPublished(list);
                            if (newest != null) {
                                resolvedLatest.set(newest);
                            }
                            return newest;
                        });

        return prompter.confirmWithReleaseNotes(
                ownerFrame(),
                dialogTitle,
                dialogHeading,
                dialogSubtitle,
                meta.toString(),
                ReleaseHistoryFormatter.normalizeReleaseNotes(selectedRelease),
                item.htmlUrl(),
                loader,
                "下载并安装",
                "取消"
        ).thenCompose(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || closed) {
                return CompletableFuture.completedFuture(null);
            }
            dev.saltupdater.core.ReleaseInfo targetRelease = resolvedLatest.get();
            String verSuffix = targetRelease != null ? " " + targetRelease.displayVersion() : "";
            if (preferAutoNativeImport) {
                mainController.showNotice("正在下载并自动安装 " + item.fullName() + verSuffix);
                return service.downloadForNativeImport(item, targetRelease, serviceListener)
                        .thenCompose(prepared -> {
                            if (closed || prepared == null) {
                                return CompletableFuture.completedFuture(null);
                            }
                            if (prepared.alreadyInstalledLocally()) {
                                service.pendingImportStore().confirmImportedAndCleanup(prepared.pluginId());
                                return runLegacyMarketDiskInstall(item, targetRelease);
                            }
                            return executeAutoNativeImport(prepared).thenApply(ignored -> null);
                        })
                        .exceptionally(failure -> {
                            dev.saltupdater.core.UpdateError err = toUpdateError(failure);
                            if (!"DL-CANCELLED".equals(err.code())) {
                                prompter.showError(ownerFrame(), "自动安装失败", err);
                            } else {
                                mainController.showNotice("下载已取消");
                            }
                            syncAllFromService();
                            return null;
                        });
            }
            mainController.showNotice("正在准备安装 " + item.fullName() + verSuffix);
            return runLegacyMarketDiskInstall(item, targetRelease);
        });
    }

    private CompletableFuture<Void> runLegacyMarketDiskInstall(GitHubRepoItem item,
                                                               dev.saltupdater.core.ReleaseInfo targetRelease) {
        return service.installFromRepo(item, targetRelease, serviceListener).handle((result, failure) -> {
            if (failure != null) {
                dev.saltupdater.core.UpdateError err = toUpdateError(failure);
                if (!"DL-CANCELLED".equals(err.code())) {
                    prompter.showError(ownerFrame(), "市场安装失败", err);
                } else {
                    mainController.showNotice("下载已取消");
                }
                syncAllFromService();
                return null;
            }
            if (result == null || result.outcome() == null) {
                syncAllFromService();
                return null;
            }
            if (result.pluginId() != null && !result.pluginId().isBlank()) {
                service.repos().put(result.pluginId(), item.htmlUrl());
            }
            InstallService.InstallOutcome outcome = result.outcome();
            switch (outcome.status()) {
                case DIRECT -> {
                    service.refresh();
                    syncAllFromService();
                    String notice = result.name() + " " + result.version() + " 已安装，等待重启 Salt Player 后生效";
                    mainController.showNotice(notice);
                    Host.toast(notice, Host.ToastType.SUCCESS);
                }
                case DEFERRED -> {
                    syncAllFromService();
                    promptDeferredInstall(result.name(), outcome.message());
                }
                case FAILED -> {
                    syncAllFromService();
                    prompter.showError(ownerFrame(), "安装失败",
                            outcome.error() != null ? outcome.error()
                                    : dev.saltupdater.core.UpdateError.of("MARKET-INSTALL", "安装失败", "查看日志并重试。"));
                }
            }
            return null;
        });
    }

    /**
     * Downloads and installs a specific historical Release for an already-installed plugin
     * (supports downgrade, reinstall, or version switch without marking it as latest).
     */
    public CompletableFuture<Void> installModReleaseWithPrompts(ModRow row,
                                                                dev.saltupdater.core.ReleaseInfo selectedRelease) {
        if (closed || row == null || row.mod == null || selectedRelease == null) {
            return CompletableFuture.completedFuture(null);
        }
        int cmp = ReleaseHistoryFormatter.compareToInstalled(row.mod.version, selectedRelease);
        String actionWord = cmp < 0 ? "降级" : (cmp == 0 ? "重装" : "切换");
        StringBuilder meta = new StringBuilder();
        meta.append("模组：").append(row.mod.displayName()).append(" (").append(row.mod.id).append(")\n");
        meta.append("版本：").append(row.mod.version).append("  ->  ").append(selectedRelease.displayVersion());
        String date = ReleaseHistoryFormatter.formatPublishedDate(selectedRelease.publishedAt());
        if (!date.isEmpty()) {
            meta.append("  ·  发布于 ").append(date);
        }
        if (selectedRelease.prerelease()) {
            meta.append("（预发布版本）");
        }
        String repoUrl = row.repo != null ? row.repo.htmlUrl() : (row.repoUrl != null ? row.repoUrl : "");
        return prompter.confirmWithReleaseNotes(
                ownerFrame(),
                "确认" + actionWord + "到指定版本",
                row.mod.displayName() + "  " + row.mod.version + " -> " + selectedRelease.displayVersion(),
                "将从 GitHub 下载指定历史版本安装包并替换当前插件；不会将该版本标记为最新版本。",
                meta.toString(),
                ReleaseHistoryFormatter.normalizeReleaseNotes(selectedRelease),
                repoUrl,
                null,
                "下载并" + actionWord,
                "取消"
        ).thenCompose(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || closed) {
                return CompletableFuture.completedFuture(null);
            }
            mainController.showNotice("正在准备" + actionWord + " " + row.mod.displayName() + " " + selectedRelease.displayVersion());
            return service.installReleaseForMod(row, selectedRelease, serviceListener).handle((result, failure) -> {
                if (failure != null) {
                    dev.saltupdater.core.UpdateError err = toUpdateError(failure);
                    if (!"DL-CANCELLED".equals(err.code())) {
                        prompter.showError(ownerFrame(), "历史版本安装失败", err);
                    } else {
                        mainController.showNotice("下载已取消");
                    }
                    syncAllFromService();
                    return null;
                }
                if (result == null || result.outcome() == null) {
                    syncAllFromService();
                    return null;
                }
                InstallService.InstallOutcome outcome = result.outcome();
                switch (outcome.status()) {
                    case DIRECT -> {
                        service.refresh();
                        syncAllFromService();
                        String notice = result.name() + " 已" + actionWord + "至 " + result.version() + "，等待重启 Salt Player 后生效";
                        mainController.showNotice(notice);
                        Host.toast(notice, Host.ToastType.SUCCESS);
                    }
                    case DEFERRED -> {
                        syncAllFromService();
                        promptDeferredInstall(result.name(), outcome.message());
                    }
                    case FAILED -> {
                        syncAllFromService();
                        prompter.showError(ownerFrame(), "历史版本安装失败",
                                outcome.error() != null ? outcome.error()
                                        : dev.saltupdater.core.UpdateError.of("RELEASE-INSTALL", "安装失败", "查看日志并重试。"));
                    }
                }
                return null;
            });
        });
    }

    /** Opens the native Compose Backup Manager. */
    public Window openBackupManager() {
        if (closed) return null;
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeBackupManagerDialog");
            Object handle = cls.getMethod(
                    "open", Window.class, Theme.class, UpdateService.class,
                    UserActionPrompter.class, Runnable.class
            ).invoke(null, ownerFrame(), theme, service, prompter, (Runnable) this::refreshRowsFromService);
            if (handle != null) {
                Window w = (Window) handle.getClass().getMethod("getWindow").invoke(handle);
                if (w != null) {
                    lastOpenedWindows.put("backup-manager", w);
                }
                return w;
            }
        } catch (Throwable ex) {
            Log.warn("打开 ComposeBackupManagerDialog 失败: " + ex.getMessage());
            Host.toast("无法打开备份管理窗口: " + ex.getMessage(), Host.ToastType.ERROR);
        }
        return null;
    }

    /**
     * Exact 1.8.1 NO_REPO / GitHub repository manual input flow:
     * promptInput -> RepoStore.normalize validation -> REPO-INVALID error on bad input ->
     * RepoStore.put + reset row state + automatic service.checkOne re-check.
     */
    public CompletableFuture<Void> editRepoWithPrompt(ModRow row) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.completedFuture(null);
        }
        String initial = (row.repoUrl != null && !row.repoUrl.isBlank())
                ? row.repoUrl
                : (row.mod.repoCandidate() != null ? row.mod.repoCandidate() : "");
        return prompter.promptInput(
                ownerFrame(),
                "设置 GitHub 仓库",
                row.mod.displayName() + " 的 GitHub 仓库地址",
                "填写 https://github.com/作者/仓库 或 作者/仓库；留空可清除自定义地址。",
                initial,
                "例如：https://github.com/owner/repo 或 owner/repo",
                "保存并检查",
                "取消"
        ).thenCompose(raw -> {
            if (raw == null || closed) {
                return CompletableFuture.completedFuture(null);
            }
            String trimmed = raw.trim();
            if (!trimmed.isEmpty() && RepoStore.normalize(trimmed) == null) {
                return prompter.showError(
                        ownerFrame(),
                        "仓库地址无效",
                        dev.saltupdater.core.UpdateError.of(
                                "REPO-INVALID",
                                "仓库地址无法识别: " + trimmed,
                                "填写 https://github.com/作者/仓库 这种地址，或 作者/仓库。"
                        )
                );
            }
            service.repos().put(row.mod.id, trimmed);
            row.mutate(r -> {
                r.repoUrl = trimmed;
                r.repo = trimmed.isEmpty() ? null : RepoStore.normalize(trimmed);
                r.status = ModRow.Status.UNKNOWN;
                r.error = null;
                r.message = trimmed.isEmpty() ? "已清除自定义仓库地址，正在重新检查..." : "已更新仓库地址，正在重新检查...";
            });
            syncAllFromService();
            mainController.showNotice("正在检查 " + row.mod.displayName() + "...");
            return service.checkOne(row, serviceListener).thenCompose(unused -> {
                syncAllFromService();
                if (row.error != null) {
                    return prompter.showError(ownerFrame(), "检查更新失败", row.error);
                }
                return CompletableFuture.completedFuture(null);
            });
        });
    }

    /**
     * Exact 1.8.1 Single-Plugin update workflow:
     * checkOne (if needed) -> confirm("确认下载更新") -> service.download ->
     * confirm("下载完成，是否确认安装？") -> askRestart -> service.install ->
     * INSTALLED(restartApplication) / DEFERRED(exitForDeferredInstall or info) / ERROR(showError).
     */
    public CompletableFuture<Void> updateSingleRow(ModRow row) {
        if (closed || row == null || row.mod == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (row.status == ModRow.Status.DOWNLOADED
                && row.downloaded != null
                && java.nio.file.Files.isRegularFile(row.downloaded)) {
            return confirmInstallAndRun(row);
        }
        if (row.status == ModRow.Status.NO_REPO) {
            return editRepoWithPrompt(row);
        }
        if (row.release == null || row.status != ModRow.Status.UPDATE_AVAILABLE) {
            mainController.showNotice("正在检查 " + row.mod.displayName() + "...");
            return service.checkOne(row, serviceListener).thenCompose(unused -> {
                syncAllFromService();
                if (row.status == ModRow.Status.UPDATE_AVAILABLE) {
                    return confirmDownloadThenInstall(row);
                }
                if (row.status == ModRow.Status.NO_REPO) {
                    return editRepoWithPrompt(row);
                }
                if (row.error != null) {
                    return prompter.showError(ownerFrame(), "检查更新失败", row.error);
                }
                Host.toast(row.mod.displayName() + " 已经是最新版本", Host.ToastType.SUCCESS);
                return CompletableFuture.completedFuture(null);
            });
        }
        return confirmDownloadThenInstall(row);
    }

    private CompletableFuture<Void> confirmDownloadThenInstall(ModRow row) {
        if (closed || row == null || row.release == null) {
            return CompletableFuture.completedFuture(null);
        }
        String repoUrl = row.repo == null ? (row.repoUrl != null ? row.repoUrl : "") : row.repo.htmlUrl();
        StringBuilder meta = new StringBuilder();
        meta.append("仓库：").append(repoUrl).append('\n');
        meta.append("版本：").append(row.mod.version).append("  ->  ").append(row.release.displayVersion());
        String date = ReleaseHistoryFormatter.formatPublishedDate(row.release.publishedAt());
        if (!date.isEmpty()) {
            meta.append("  ·  发布于 ").append(date);
        }
        if (row.release.prerelease()) {
            meta.append("（预发布版本）");
        }
        if (row.release.assets().isEmpty()) {
            meta.append("\n注意：Release 中没有可下载资产。");
        }
        return prompter.confirmWithReleaseNotes(
                ownerFrame(),
                "确认下载更新",
                row.mod.displayName() + "  " + row.mod.version + " -> " + row.release.displayVersion(),
                "将从 GitHub 下载最新 .spmod，下载完成后还会再次确认是否安装。",
                meta.toString(),
                ReleaseHistoryFormatter.normalizeReleaseNotes(row.release),
                repoUrl,
                null,
                "下载更新",
                "取消"
        ).thenCompose(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || closed) {
                return CompletableFuture.completedFuture(null);
            }
            trackDownload(row, "准备下载…");
            row.mutate(r -> r.error = null);
            return service.download(row, serviceListener).thenCompose(unused -> {
                syncAllFromService();
                if (row.status == ModRow.Status.DOWNLOADED
                        && row.downloaded != null
                        && java.nio.file.Files.isRegularFile(row.downloaded)) {
                    return confirmInstallAndRun(row);
                }
                if (row.status == ModRow.Status.ERROR && row.error != null) {
                    return prompter.showError(ownerFrame(), "下载失败", row.error);
                }
                if (row.status == ModRow.Status.CANCELLED) {
                    mainController.showNotice("下载已取消");
                }
                return CompletableFuture.completedFuture(null);
            });
        });
    }

    private CompletableFuture<Void> confirmInstallAndRun(ModRow row) {
        if (closed || row == null) {
            return CompletableFuture.completedFuture(null);
        }
        StringBuilder details = new StringBuilder();
        details.append("模组：").append(row.mod.displayName()).append(" (").append(row.mod.id).append(")\n");
        details.append("版本：").append(row.mod.version).append("  ->  ")
                .append(row.release == null ? "?" : row.release.displayVersion()).append('\n');
        if (row.downloaded != null) {
            details.append("安装包：").append(row.downloaded.getFileName()).append('\n');
            try {
                details.append("大小：").append(DesktopUtil.formatBytes(java.nio.file.Files.size(row.downloaded))).append('\n');
            } catch (Exception ignored) {
            }
        }
        if (row.asset != null && row.asset.digest() != null && !row.asset.digest().isBlank()) {
            details.append("SHA-256：").append(row.asset.digest()).append('\n');
        }
        details.append("\n点击“确认安装”后，插件会先尝试直接替换文件；如果文件被 Salt Player 占用，会自动转为关闭播放器后安装。\n");

        return prompter.confirm(
                ownerFrame(),
                "下载完成，是否确认安装？",
                row.mod.displayName() + " 已下载完成",
                "安装包已通过 ZIP 与插件 ID 校验。",
                details.toString(),
                "确认安装",
                "稍后安装"
        ).thenCompose(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || closed) {
                mainController.showNotice("已保留下载文件，稍后可再次点击更新直接安装");
                return CompletableFuture.completedFuture(null);
            }
            return executeStateBasedUpdate(row)
                    .thenCompose(hotOutcome -> {
                        if (hotOutcome != null && (hotOutcome.isSuccess() || hotOutcome.requiresPermission())) {
                            return CompletableFuture.completedFuture(null);
                        }
                        service.refresh();
                        syncAllFromService();
                        if (row.status == ModRow.Status.INSTALLED) {
                            mainController.showNotice(row.mod.displayName() + " 已更新，等待重启 Salt Player 后生效");
                            return CompletableFuture.completedFuture(null);
                        }
                        if (row.status == ModRow.Status.DEFERRED) {
                            return promptDeferredInstall(row.mod.displayName(), row.message);
                        }
                        if (row.status == ModRow.Status.ERROR && row.error != null) {
                            return prompter.showError(ownerFrame(), "安装失败", row.error);
                        }
                        return CompletableFuture.completedFuture(null);
                    });
        });
    }

    /**
     * Exact 1.8.1 Batch Update All workflow:
     * confirm("全部更新") -> download all targets -> confirm("批量下载完成") ->
     * askRestart -> install sequentially -> exitForDeferredInstall / restartApplication / showBatchResult.
     */
    public CompletableFuture<Void> updateAllWithPrompts() {
        if (closed) {
            return CompletableFuture.completedFuture(null);
        }
        List<ModRow> targets = new ArrayList<>();
        for (ModRow row : service.rows()) {
            if (isEligibleForBatchUpdate(row)) {
                targets.add(row);
            }
        }
        if (targets.isEmpty()) {
            Host.toast("没有可更新的模组，请先点击“检查全部”", Host.ToastType.WARNING);
            return CompletableFuture.completedFuture(null);
        }
        if (!batchUpdateRunning.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(null);
        }
        StringBuilder summary = new StringBuilder();
        for (ModRow r : targets) {
            summary.append("- ").append(r.mod.displayName()).append("  ").append(r.mod.version)
                    .append(" -> ").append(r.release == null ? "?" : r.release.displayVersion()).append('\n');
        }
        return prompter.confirm(
                ownerFrame(),
                "全部更新",
                "准备处理 " + targets.size() + " 个模组",
                "将依次下载所有可用更新，下载完成后统一确认安装。",
                summary.toString(),
                "开始下载",
                "取消"
        ).thenCompose(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || closed) {
                batchUpdateRunning.set(false);
                return CompletableFuture.completedFuture(null);
            }
            // Launch ALL downloads concurrently (bounded by UpdateService.MAX_CONCURRENT_DOWNLOADS=3);
            // each plugin failure or cancel is isolated so other downloads continue unaffected.
            List<CompletableFuture<Void>> downloadFutures = new ArrayList<>();
            for (ModRow row : targets) {
                if (closed) break;
                if (row.status == ModRow.Status.DOWNLOADED
                        && row.downloaded != null
                        && java.nio.file.Files.isRegularFile(row.downloaded)) {
                    continue;
                }
                trackDownload(row, "准备下载…");
                row.mutate(r -> r.error = null);
                downloadFutures.add(
                        service.download(row, serviceListener)
                                .exceptionally(ex -> {
                                    Log.warn("批量下载异常 (" + row.mod.id + "): " + ex.getMessage());
                                    return null;
                                })
                );
            }
            return CompletableFuture.allOf(downloadFutures.toArray(new CompletableFuture<?>[0]))
                    .thenApply(ignored -> {
                        List<ModRow> ready = new ArrayList<>();
                        for (ModRow row : targets) {
                            if (row.status == ModRow.Status.DOWNLOADED
                                    && row.downloaded != null
                                    && java.nio.file.Files.isRegularFile(row.downloaded)) {
                                ready.add(row);
                            }
                        }
                        return ready;
                    })
                    .thenCompose(ready -> {
                syncAllFromService();
                if (ready.isEmpty()) {
                    batchUpdateRunning.set(false);
                    return showBatchResult(targets);
                }
                StringBuilder readyText = new StringBuilder();
                for (ModRow r : ready) {
                    readyText.append("- ").append(r.mod.displayName()).append("  ").append(r.mod.version)
                            .append(" -> ").append(r.release == null ? "?" : r.release.displayVersion()).append('\n');
                }
                return prompter.confirm(
                        ownerFrame(),
                        "批量下载完成",
                        ready.size() + " 个安装包已下载",
                        "是否现在安装这些更新？",
                        readyText.toString(),
                        "全部安装",
                        "稍后安装"
                ).thenCompose(installOk -> {
                    if (!Boolean.TRUE.equals(installOk) || closed) {
                        batchUpdateRunning.set(false);
                        mainController.showNotice("安装包已保留，可逐个点击更新确认安装");
                        return CompletableFuture.completedFuture(null);
                    }
                    // Non-blocking sequential CompletableFuture chain preserving each item's
                    // authoritative UpdateOutcome so hot-updated plugins are NEVER misclassified
                    // as pending-restart plugins in the batch summary.
                    Map<ModRow, dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome> batchOutcomes =
                            new ConcurrentHashMap<>();
                    CompletableFuture<Void> installChain = CompletableFuture.completedFuture(null);
                    for (ModRow row : ready) {
                        installChain = installChain.thenCompose(ignored -> {
                            if (closed) {
                                return CompletableFuture.completedFuture(null);
                            }
                            return executeStateBasedUpdate(row)
                                    .thenApply(hotOutcome -> {
                                        if (hotOutcome != null) {
                                            batchOutcomes.put(row, hotOutcome);
                                        }
                                        return (Void) null;
                                    })
                                    .exceptionally(ex -> {
                                        Log.warn("批量安装异常 (" + row.mod.id + "): " + ex.getMessage());
                                        return null;
                                    });
                        });
                    }
                    return installChain
                            .thenCompose(v -> {
                                batchUpdateRunning.set(false);
                                service.refresh();
                                syncAllFromService();
                                BatchUpdateSummary summaryCounts = summarizeBatchOutcomes(ready, batchOutcomes);
                                if (summaryCounts.deferredCount() > 0) {
                                    String summaryMsg = summaryCounts.formatDeferredDialogMessage();
                                    return promptDeferredInstall("批量更新任务", summaryMsg);
                                }
                                if (summaryCounts.failedCount() > 0) {
                                    return showBatchResult(ready);
                                }
                                String batchNotice = summaryCounts.formatCompletionNotice();
                                if (!batchNotice.isEmpty()) {
                                    mainController.showNotice(batchNotice);
                                    Host.toast(batchNotice, Host.ToastType.SUCCESS);
                                }
                                return CompletableFuture.completedFuture(null);
                            });
                });
            });
        }).whenComplete((v, err) -> batchUpdateRunning.set(false));
    }

    /**
     * Authoritative per-item final disposition derived from the single update transaction's
     * {@link dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome} and {@link ModRow.Status}.
     */
    public enum UpdateDisposition {
        HOT_UPDATED,
        WAITING_PERMISSION,
        PENDING_RESTART,
        DEFERRED,
        FAILED
    }

    public record BatchUpdateSummary(
            int totalCount,
            int hotUpdatedCount,
            int waitingPermissionCount,
            int pendingRestartCount,
            int deferredCount,
            int failedCount) {

        public String formatDeferredDialogMessage() {
            List<String> parts = new ArrayList<>();
            if (hotUpdatedCount > 0) parts.add(hotUpdatedCount + " 个已热更新生效（无需重启）");
            if (waitingPermissionCount > 0) parts.add(waitingPermissionCount + " 个等待宿主权限授权");
            if (pendingRestartCount > 0) parts.add(pendingRestartCount + " 个已完成文件替换（待重启生效）");
            if (deferredCount > 0) parts.add(deferredCount + " 个因文件被占用或自更新需在退出 Salt Player 后替换");
            if (failedCount > 0) parts.add(failedCount + " 个失败");
            return "共处理 " + totalCount + " 个插件：" + String.join("，", parts) + "。";
        }

        /**
         * Returns the single non-contradictory batch completion notice (empty when a single
         * hot-updated or permission-waiting plugin already emitted its exact per-item notice).
         */
        public String formatCompletionNotice() {
            if (deferredCount > 0 || failedCount > 0) {
                return "";
            }
            if (pendingRestartCount > 0) {
                List<String> parts = new ArrayList<>();
                if (hotUpdatedCount > 0) {
                    parts.add(hotUpdatedCount + " 个插件已热更新生效");
                }
                if (waitingPermissionCount > 0) {
                    parts.add(waitingPermissionCount + " 个插件等待宿主权限授权");
                }
                parts.add(pendingRestartCount + " 个插件更新已完成，等待重启 Salt Player 后生效");
                return String.join("，", parts);
            }
            if (hotUpdatedCount > 0 && waitingPermissionCount > 0) {
                return hotUpdatedCount + " 个插件已热更新生效，" + waitingPermissionCount + " 个插件等待宿主权限授权";
            }
            if (hotUpdatedCount > 1 && waitingPermissionCount == 0) {
                return hotUpdatedCount + " 个插件已热更新生效，无需重启 Salt Player";
            }
            // Single hot-updated or permission-waiting plugin already received its exact
            // per-plugin notice inside executeStateBasedUpdate(); never emit a contradictory toast.
            return "";
        }
    }

    public static UpdateDisposition classifyUpdateDisposition(
            ModRow.Status rowStatus,
            dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome outcome) {
        if (outcome != null && outcome.isSuccess()) {
            return UpdateDisposition.HOT_UPDATED;
        }
        if (outcome != null && outcome.requiresPermission()) {
            return UpdateDisposition.WAITING_PERMISSION;
        }
        if (rowStatus == ModRow.Status.DEFERRED) {
            return UpdateDisposition.DEFERRED;
        }
        if (rowStatus == ModRow.Status.ERROR) {
            return UpdateDisposition.FAILED;
        }
        if (rowStatus == ModRow.Status.INSTALLED) {
            return UpdateDisposition.PENDING_RESTART;
        }
        return UpdateDisposition.FAILED;
    }

    public static BatchUpdateSummary summarizeBatchOutcomes(
            List<ModRow> rows,
            Map<ModRow, dev.saltupdater.host.NativePluginUpdateAdapter.UpdateOutcome> outcomes) {
        int hot = 0;
        int perm = 0;
        int pendingRestart = 0;
        int deferred = 0;
        int failed = 0;
        if (rows != null) {
            for (ModRow row : rows) {
                if (row == null) continue;
                var outcome = outcomes != null ? outcomes.get(row) : null;
                switch (classifyUpdateDisposition(row.status, outcome)) {
                    case HOT_UPDATED -> hot++;
                    case WAITING_PERMISSION -> perm++;
                    case PENDING_RESTART -> pendingRestart++;
                    case DEFERRED -> deferred++;
                    case FAILED -> failed++;
                }
            }
        }
        return new BatchUpdateSummary(rows == null ? 0 : rows.size(), hot, perm, pendingRestart, deferred, failed);
    }

    private CompletableFuture<Void> promptDeferredInstall(String targetName, String detailMessage) {
        String title = "需要退出 Salt Player 完成替换";
        String heading = targetName + " 已加入退出后安装队列";
        String subtitle = "目标插件文件当前被 Salt Player 占用（或为插件中心自更新），文件替换将在退出 Salt Player 后自动执行，当前尚未完成安装。";
        String details = (detailMessage == null || detailMessage.isBlank())
                ? "点击「立即退出并安装」将退出 Salt Player 并由后台安装助手完成替换；选择「稍后手动关闭」则可继续使用，待您手动退出 Salt Player 后自动完成替换。"
                : detailMessage + "\n\n点击「立即退出并安装」将退出 Salt Player 并由后台安装助手完成替换；选择「稍后手动关闭」则可继续使用，待您手动退出后自动完成。";
        return prompter.confirm(
                ownerFrame(),
                title,
                heading,
                subtitle,
                details,
                "立即退出并安装",
                "稍后手动关闭"
        ).thenCompose(exitNow -> {
            if (Boolean.TRUE.equals(exitNow) && !closed) {
                return exitForDeferredInstall();
            }
            mainController.showNotice(targetName + " 将在关闭 Salt Player 后自动完成文件替换");
            return CompletableFuture.completedFuture(null);
        });
    }

    private CompletableFuture<Void> restartApplication(String message) {
        try {
            if (!service.restartAfterExit()) {
                Host.toast("已暂停自动重启，避免连续重启触发安全模式", Host.ToastType.WARNING);
                return prompter.info(ownerFrame(), "安装完成",
                        "插件文件已安装。\n"
                                + "检测到短时间内已多次自动重启，为避免 Salt Player 进入安全模式，"
                                + "本次没有继续自动重启。\n请手动关闭并重新打开 Salt Player。");
            }
            prompter.exitHostForRestart(message);
            return CompletableFuture.completedFuture(null);
        } catch (Throwable failure) {
            Log.error("[UPDATE] event=RESTART_FAILED stage=restartApplication msg=" + failure.getMessage(), failure);
            Host.toast("自动重启失败，请手动重启 Salt Player", Host.ToastType.ERROR);
            return prompter.info(ownerFrame(), "安装完成（自动重启失败）",
                    "插件文件已安装，但自动重启失败："
                            + (failure.getMessage() != null ? failure.getMessage() : failure.getClass().getSimpleName())
                            + "\n请手动关闭并重新打开 Salt Player。");
        }
    }

    private CompletableFuture<Void> exitForDeferredInstall() {
        try {
            Log.info("[UPDATE] event=RESTART_REQUESTED mode=deferred-exit ts=" + System.currentTimeMillis());
            prompter.exitHostForRestart("安装任务已就绪，正在退出并安装...");
            Log.info("[UPDATE] event=RESTART_ACCEPTED mode=deferred-exit ts=" + System.currentTimeMillis());
            return CompletableFuture.completedFuture(null);
        } catch (Throwable failure) {
            Log.error("[UPDATE] event=RESTART_FAILED mode=deferred-exit msg=" + failure.getMessage(), failure);
            Host.toast("自动退出以完成安装失败，请手动关闭并重新启动 Salt Player", Host.ToastType.ERROR);
            return prompter.info(ownerFrame(), "安装任务已就绪（自动退出失败）",
                    "延迟安装任务已创建，但自动退出 Salt Player 失败："
                            + (failure.getMessage() != null ? failure.getMessage() : failure.getClass().getSimpleName())
                            + "\n请手动关闭 Salt Player 以完成安装。");
        }
    }

    private CompletableFuture<Void> showBatchResult(List<ModRow> rows) {
        StringBuilder text = new StringBuilder();
        for (ModRow row : rows) {
            text.append(row.mod.displayName()).append("：")
                    .append(row.message == null ? row.status.name() : row.message)
                    .append('\n');
        }
        return prompter.info(ownerFrame(), "批量更新结果", text.toString());
    }

    private static dev.saltupdater.core.UpdateError toUpdateError(Throwable failure) {
        Throwable cause = (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null)
                ? failure.getCause() : failure;
        return (cause instanceof dev.saltupdater.core.UpdateError ue)
                ? ue
                : dev.saltupdater.core.UpdateError.of(
                        "MARKET-INSTALL",
                        "市场安装失败: " + (cause != null ? cause.getMessage() : "未知错误"),
                        "检查网络/代理、GitHub API 限额，或查看日志。",
                        cause
                );
    }

    private void uninstallPlugin(ModRow row) {
        dev.saltupdater.core.ModInfo mod = (row != null) ? row.mod : null;
        if (mod == null || mod.id == null || mod.id.isBlank()) {
            fallbackOpenModManagement(null, "目标插件信息无效");
            return;
        }
        boolean isSelf = dev.saltupdater.host.HostNavigationBridge.SELF_PLUGIN_ID.equalsIgnoreCase(mod.id.trim());
        Log.info("[HostNav] 卸载入口导航决策: pluginId=" + mod.id
                + " name=" + mod.displayName()
                + " enabled=" + mod.enabled
                + " isSelf=" + isSelf
                + " target=ScreenRoute.ModManagement");

        dev.saltupdater.MainPlugin plugin = dev.saltupdater.MainPlugin.get();
        dev.saltupdater.host.HostNavigationBridge bridge = plugin != null ? plugin.hostNavigationBridge() : null;
        if (bridge == null) {
            fallbackOpenModManagement(mod, "宿主导航桥接未就绪");
            return;
        }

        bridge.openModManagementOrFallback(
                () -> {
                    dismissDetailPopupIfOpen();
                    String guidance = dev.saltupdater.host.HostNavigationBridge.formatUninstallGuidance(mod, true);
                    Host.toast(guidance, isSelf ? Host.ToastType.WARNING : Host.ToastType.SUCCESS);
                },
                reason -> fallbackOpenModManagement(mod, reason)
        );
    }

    private void dismissDetailPopupIfOpen() {
        Window detailWin = lastOpenedWindows.get("detail");
        if (detailWin != null && detailWin.isDisplayable() && detailWin.isVisible()) {
            try {
                detailWin.dispose();
            } catch (Throwable ignored) {
                // Best-effort hide detail popup so host window is unobstructed.
            }
        }
    }

    /** Preserved public entrypoint; delegates to fallback guidance. */
    public void openModManagement() {
        fallbackOpenModManagement(null, "direct_open_mod_management");
    }

    private void fallbackOpenModManagement(dev.saltupdater.core.ModInfo mod, String reason) {
        String family = "";
        try {
            if (service.paths() != null) {
                family = service.paths().packageFamilyName();
            }
        } catch (Throwable failure) {
            Log.warn("无法读取宿主包名: " + failure);
        }
        boolean launched = false;
        String fallbackMethod = "none";
        if (family != null && !family.isBlank()) {
            for (String appId : new String[]{"!SaltPlayerforWindows", "!App"}) {
                try {
                    new ProcessBuilder("explorer.exe", "shell:AppsFolder\\" + family + appId).start();
                    launched = true;
                    fallbackMethod = "msix_appsfolder:" + family + appId;
                    break;
                } catch (Throwable failure) {
                    Log.warn("激活宿主失败: " + family + appId + " (" + failure + ")");
                }
            }
        }
        if (!launched && service.paths() != null) {
            FileExplorerService.OpenResult openRes = FileExplorerService.openExisting(
                    service.paths().openablePluginsRoot(),
                    service.paths(),
                    "插件目录");
            fallbackMethod = openRes.success() ? "open_plugins_folder" : "open_plugins_folder_failed";
        }
        Log.info("[HostNav] 卸载入口回退完成: pluginId=" + (mod != null ? mod.id : "null")
                + " reason=" + reason
                + " fallbackMethod=" + fallbackMethod);
        String guidance = dev.saltupdater.host.HostNavigationBridge.formatUninstallGuidance(mod, false);
        Host.toast(guidance, Host.ToastType.WARNING);
    }

    private static boolean isEligibleForBatchUpdate(ModRow row) {
        if (row == null || row.mod == null || row.ignored) return false;
        return row.status == ModRow.Status.UPDATE_AVAILABLE
                || row.status == ModRow.Status.DOWNLOADED
                || row.status == ModRow.Status.CANCELLED
                || (row.status == ModRow.Status.ERROR && row.hasUpdate());
    }

    static boolean isDownloadTask(ModRow row) {
        if (row == null || row.status == null) {
            return false;
        }
        ModRow.ActivitySource src = row.lastActivity;
        // Strict isolation: callbacks produced by update checks NEVER enter the Download Manager.
        if (src == ModRow.ActivitySource.CHECK) {
            return false;
        }
        return switch (row.status) {
            case DOWNLOADING, DOWNLOADED, INSTALLING, DEFERRED -> true;
            case INSTALLED, CANCELLED, ERROR -> src == ModRow.ActivitySource.DOWNLOAD
                    || src == ModRow.ActivitySource.INSTALL;
            default -> false;
        };
    }

    private ModRow findInstalledRowForMarket(MarketItemSnapshot snap) {
        for (ModRow row : service.rows()) {
            if (row.mod == null) continue;
            if (snap.repoSlug != null && !snap.repoSlug.isBlank() && row.repo != null
                    && snap.repoSlug.equalsIgnoreCase(row.repo.slug())) {
                return row;
            }
            if (snap.title != null && snap.title.equalsIgnoreCase(row.mod.displayName())) {
                return row;
            }
        }
        return null;
    }

    private static String extractRepoSlug(String url) {
        if (url == null || url.isBlank()) return "";
        String cleaned = url.trim();
        int idx = cleaned.indexOf("github.com/");
        if (idx >= 0) {
            cleaned = cleaned.substring(idx + "github.com/".length());
        }
        String[] parts = cleaned.split("/");
        if (parts.length >= 2) {
            return parts[0] + "/" + parts[1];
        }
        return cleaned;
    }

    private JFrame ownerFrame() {
        Window w = mainWindow;
        return (w instanceof JFrame) ? (JFrame) w : null;
    }

    private void recordRouterCall(String key) {
        routerCalls.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    private static void applyGlobalComposeSettings(Settings.ThemeMode mode, String fontFamily, int fontScale, int scrollSpeed) {
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeThemeState");
            cls.getMethod("applyGlobalSettings", Settings.ThemeMode.class, String.class, int.class, int.class)
                    .invoke(null, mode, fontFamily == null ? "" : fontFamily, fontScale, scrollSpeed);
        } catch (Throwable ignored) {
            // Compose runtime optional in non-host environments.
        }
    }

    private static final int GREETING_RECHECK_DELAY_MS = 150;
    private volatile boolean userEnteredPluginCenter = false;
    private volatile javax.swing.Timer pendingGreetingRecheckTimer;
    private volatile dev.saltupdater.host.HostNavigationBridge nativeImportBridgeOverride;
    private volatile dev.saltupdater.host.NativePluginImportAdapter nativeImportAdapterOverride;
    private volatile dev.saltupdater.host.NativePluginUpdateAdapter nativeUpdateAdapterOverride;
    private volatile dev.saltupdater.host.HotUpdateGuardStore hotUpdateGuardStoreOverride;
    private final dev.saltupdater.host.NativePluginImportAdapter defaultNativeImportAdapter;
    private final dev.saltupdater.host.NativePluginUpdateAdapter defaultNativeUpdateAdapter;
    private final dev.saltupdater.host.HotUpdateGuardStore defaultHotUpdateGuardStore;
    private final java.util.Set<String> activeHotUpdatePluginIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> activeHotUpdateTaskIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile java.util.function.Function<java.nio.file.Path, DesktopUtil.ClipboardResult> nativeImportClipboardCopier =
            DesktopUtil::copyPathToClipboard;

    private boolean hasPendingGreeting() {
        return (festivalManager != null && festivalManager.pendingCount() > 0)
                || (solarTermManager != null && solarTermManager.pendingCount() > 0);
    }

    private boolean isAnyGreetingShowing() {
        return (festivalManager != null && festivalManager.isShowingCard())
                || (solarTermManager != null && solarTermManager.isShowingCard());
    }

    private static boolean isWindowAliveAndVisible(Window win) {
        return win != null && win.isDisplayable() && win.isVisible();
    }

    private boolean isOtherSettingsWindowOpen(String closingKey) {
        if (!"settings".equals(closingKey) && isWindowAliveAndVisible(lastOpenedWindows.get("settings"))) {
            return true;
        }
        if (!"easter-egg-settings".equals(closingKey) && isWindowAliveAndVisible(lastOpenedWindows.get("easter-egg-settings"))) {
            return true;
        }
        return false;
    }

    private void onSettingsSubWindowClosed(String closingKey) {
        lastOpenedWindows.remove(closingKey);
        if (closed) {
            return;
        }
        if (isOtherSettingsWindowOpen(closingKey)) {
            return;
        }
        Window win = mainWindow;
        if (win == null || !win.isDisplayable() || !win.isShowing()) {
            return;
        }
        Runnable restore = () -> {
            if (closed || mainWindow != win || !win.isDisplayable() || !win.isShowing()) {
                return;
            }
            if (isOtherSettingsWindowOpen(closingKey)) {
                return;
            }
            try {
                win.toFront();
                win.requestFocus();
            } catch (Throwable ignored) {
                // Best-effort focus restoration.
            }
            triggerGreetingsOrScheduleRecheck(win);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            restore.run();
        } else {
            SwingUtilities.invokeLater(restore);
        }
    }

    private void triggerGreetingsOrScheduleRecheck(Window win) {
        if (closed || win == null || mainWindow != win || !userEnteredPluginCenter) {
            return;
        }
        if (!win.isDisplayable() || !win.isShowing()) {
            cancelPendingGreetingRecheck();
            return;
        }
        if (FestivalManager.isOwnerForegroundReady(win)) {
            cancelPendingGreetingRecheck();
            festivalManager.onMainWindowReady(win);
            solarTermManager.onMainWindowReady(win);
            return;
        }
        if (hasPendingGreeting() && !isAnyGreetingShowing()) {
            scheduleOneShotGreetingRecheck(win);
        }
    }

    private void scheduleOneShotGreetingRecheck(Window win) {
        Runnable schedule = () -> {
            if (closed || win == null || mainWindow != win || !userEnteredPluginCenter) {
                return;
            }
            if (!hasPendingGreeting() || isAnyGreetingShowing()) {
                cancelPendingGreetingRecheck();
                return;
            }
            cancelPendingGreetingRecheck();
            javax.swing.Timer timer = new javax.swing.Timer(GREETING_RECHECK_DELAY_MS, evt -> {
                pendingGreetingRecheckTimer = null;
                if (closed || mainWindow != win || !userEnteredPluginCenter) {
                    return;
                }
                if (!win.isDisplayable() || !win.isShowing()) {
                    return;
                }
                if (!hasPendingGreeting() || isAnyGreetingShowing()) {
                    return;
                }
                if (FestivalManager.isOwnerForegroundReady(win)) {
                    festivalManager.onMainWindowReady(win);
                    solarTermManager.onMainWindowReady(win);
                }
            });
            timer.setRepeats(false);
            pendingGreetingRecheckTimer = timer;
            timer.start();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            schedule.run();
        } else {
            SwingUtilities.invokeLater(schedule);
        }
    }

    private void cancelPendingGreetingRecheck() {
        javax.swing.Timer existing = pendingGreetingRecheckTimer;
        pendingGreetingRecheckTimer = null;
        if (existing != null) {
            existing.stop();
        }
    }

    private void attachAndNotifyFestivalManager(Window win, boolean notifyImmediately) {
        if (win == null || closed) return;
        if (notifyImmediately) {
            userEnteredPluginCenter = true;
        }
        if (festivalAttachedWindow != win) {
            festivalAttachedWindow = win;
            win.addWindowListener(new WindowAdapter() {
                @Override
                public void windowActivated(WindowEvent e) {
                    reconcilePendingPermissionTasks();
                    triggerGreetingsOrScheduleRecheck(win);
                }

                @Override
                public void windowClosed(WindowEvent e) {
                    userEnteredPluginCenter = false;
                    cancelPendingGreetingRecheck();
                    festivalManager.onMainWindowClosed(win);
                    solarTermManager.onMainWindowClosed(win);
                    if (festivalAttachedWindow == win) {
                        festivalAttachedWindow = null;
                    }
                }
            });
            win.addWindowFocusListener(new WindowAdapter() {
                @Override
                public void windowGainedFocus(WindowEvent e) {
                    reconcilePendingPermissionTasks();
                    if (hasPendingGreeting() && !isAnyGreetingShowing()) {
                        triggerGreetingsOrScheduleRecheck(win);
                    }
                }
            });
        }
        if (notifyImmediately) {
            SwingUtilities.invokeLater(() -> triggerGreetingsOrScheduleRecheck(win));
        }
    }

    private boolean showComposeFestivalCard(
            Window owner,
            FestivalDefinition festival,
            LocalDate date,
            Runnable onDismissed) {
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeFestivalCardDialog");
            Object res = cls.getMethod(
                    "show",
                    Window.class, Theme.class, FestivalDefinition.class, LocalDate.class,
                    boolean.class, Runnable.class
            ).invoke(null, owner, theme, festival, date, false, onDismissed);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ex) {
            Log.warn("打开 ComposeFestivalCardDialog 失败: " + ex.getMessage());
            return false;
        }
    }

    private boolean showComposeSolarTermCard(
            Window owner,
            SolarTermDefinition solarTerm,
            LocalDate beijingDate,
            ZonedDateTime beijingDateTime,
            Runnable onDismissed) {
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeFestivalCardDialog");
            Object res = cls.getMethod(
                    "showSolarTerm",
                    Window.class, Theme.class, SolarTermDefinition.class,
                    LocalDate.class, ZonedDateTime.class, boolean.class, Runnable.class
            ).invoke(null, owner, theme, solarTerm, beijingDate, beijingDateTime, false, onDismissed);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ex) {
            Log.warn("打开 ComposeFestivalCardDialog(节气) 失败: " + ex.getMessage());
            return false;
        }
    }

    public void openEasterEggSettingsWindow() {
        if (closed) return;
        if (mainWindow != null) {
            userEnteredPluginCenter = true;
        }
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeEasterEggSettingsWindow");
            Runnable onDispose = () -> onSettingsSubWindowClosed("easter-egg-settings");
            Object opened = cls.getMethod("open", Window.class, Theme.class, SettingsController.class, Runnable.class)
                    .invoke(null, ownerFrame(), theme, settingsController, onDispose);
            if (opened instanceof Window w) {
                lastOpenedWindows.put("easter-egg-settings", w);
            }
        } catch (Throwable ex) {
            Log.warn("打开 ComposeEasterEggSettingsWindow 失败: " + ex.getMessage());
        }
    }

    public void openFestivalCatalogWindow() {
        if (closed) return;
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeFestivalCatalogWindow");
            cls.getMethod("open", Window.class, Theme.class, Settings.class)
                    .invoke(null, ownerFrame(), theme, service.settings());
        } catch (Throwable ex) {
            Log.warn("打开 ComposeFestivalCatalogWindow 失败: " + ex.getMessage());
        }
    }

    public void openSolarTermCatalogWindow() {
        if (closed) return;
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeSolarTermCatalogWindow");
            cls.getMethod("open", Window.class, Theme.class, Settings.class)
                    .invoke(null, ownerFrame(), theme, service.settings());
        } catch (Throwable ex) {
            Log.warn("打开 ComposeSolarTermCatalogWindow 失败: " + ex.getMessage());
        }
    }

    public FestivalManager festivalManager() {
        return festivalManager;
    }

    public SolarTermManager solarTermManager() {
        return solarTermManager;
    }

    @Override
    public void close() {
        closed = true;
        if (service.tokenStateManager() != null && tokenRecoveryListener != null) {
            service.tokenStateManager().removeRecoveryListener(tokenRecoveryListener);
        }
        cancelPendingResumeAutoCheck();
        cancelPendingGreetingRecheck();
        defaultNativeImportAdapter.shutdown();
        defaultNativeUpdateAdapter.shutdown();
        festivalManager.close();
        solarTermManager.close();
        mainController.disposeWindowObservers();
        installedController.dispose();
        marketController.dispose();
        detailController.dispose();
        downloadController.stopSyncScheduler();
        try {
            Class<?> reg = Class.forName("dev.saltupdater.ui.compose.ComposeWindowRegistry");
            reg.getMethod("closeAll").invoke(null);
        } catch (Throwable ignored) {
            // Compose runtime optional on shutdown.
        }
        cacheClearExecutor.shutdownNow();
        sharedMediaCache.clear();
        mainWindow = null;
    }
}
