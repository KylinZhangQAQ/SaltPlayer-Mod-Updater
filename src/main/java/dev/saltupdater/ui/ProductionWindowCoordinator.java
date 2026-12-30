package dev.saltupdater.ui;

import dev.saltupdater.core.DesktopUtil;
import dev.saltupdater.core.DownloadSpeedTracker;
import dev.saltupdater.core.Downloader;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.GitHubRepoItem;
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
        Settings settings = service.settings();
        this.theme = themeOverride != null
                ? themeOverride
                : new Theme(settings != null ? settings.fontFamily : "", settings != null ? settings.fontScale : 100);
        MediaByteCache mediaCache = new MediaByteCache(new HttpMediaRepository(settings));
        if (service.paths() != null && service.paths().dataDir != null) {
            mediaCache.withDiskCache(service.paths().dataDir.resolve("media-cache"));
        }
        this.sharedMediaCache = mediaCache;
        this.githubClient = new GitHubClient(settings);
        this.steamClient = new SteamWorkshopClient(settings);
        this.readmeRepository = new HttpReadmeRepository(settings);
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
                    public int clearBackups() {
                        return service.clearBackups();
                    }

                    @Override
                    public void onOpenBackupsFolder() {
                        if (service.paths() != null) {
                            DesktopUtil.openFolder(service.paths().backupsDir);
                        }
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
                this.uiDispatcher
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
                        openModFolder(row);
                    }

                    @Override
                    public void onUninstall(ModRow row) {
                        openModManagement();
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
                        openReadme(snapshot.title, snapshot.repoSlug, snapshot.url, null);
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
                        openModManagement();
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
    }

    public MainWindowController mainController() { return mainController; }
    public InstalledListController installedController() { return installedController; }
    public MarketController marketController() { return marketController; }
    public PluginDetailController detailController() { return detailController; }
    public DownloadManagerController downloadController() { return downloadController; }
    public SettingsController settingsController() { return settingsController; }
    public MediaByteCache sharedMediaCache() { return sharedMediaCache; }
    public Theme theme() { return theme; }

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
        SettingsWindowRouter.Mode mode = SettingsWindowRouter.defaultMode();
        recordRouterCall("settings");
        Log.info("ProductionWindowCoordinator.openSettings -> SettingsWindowRouter mode=" + mode);
        Window opened = SettingsWindowRouter.open(
                ownerFrame(),
                theme,
                settingsController,
                () -> mainController.markSubWindowClosed("settings"),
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
        try {
            service.refresh();
        } catch (Throwable failure) {
            Log.warn("刷新本地模组列表失败: " + failure.getMessage());
        }
        syncAllFromService();
    }

    private void syncAllFromService() {
        List<ModRow> rows = service.rows();
        installedController.setRows(rows);
        marketController.syncInstalledRows(rows);
        if (detailController.state().plugin == null && !rows.isEmpty()) {
            detailController.selectRow(rows.get(0));
        } else {
            detailController.refreshSelected();
        }
        downloadController.onStructuralOrTerminalChange();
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

    private static void openModFolder(ModRow row) {
        if (row == null || row.mod == null) return;
        if (row.mod.installDir != null) {
            DesktopUtil.openFolder(row.mod.installDir);
        } else if (row.mod.packageFile != null && row.mod.packageFile.getParent() != null) {
            DesktopUtil.openFolder(row.mod.packageFile.getParent());
        }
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
    }

    /**
     * Exact 1.8.1 Market GitHub installation workflow (latest or selected historical Release):
     * confirm("从 GitHub 安装插件") -> askRestart -> service.installFromRepo(item, selectedRelease) ->
     * record repo mapping -> DIRECT(restart or toast) / DEFERRED(exitForDeferredInstall or info) / FAILED(showError).
     */
    public CompletableFuture<Void> installMarketRepoWithPrompts(GitHubRepoItem item) {
        return installMarketRepoWithPrompts(item, null);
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
        String dialogTitle = selectedRelease != null ? "安装指定版本" : "从 GitHub 安装插件";
        String dialogHeading = selectedRelease != null
                ? item.fullName() + "  " + selectedRelease.displayVersion()
                : item.fullName();
        String dialogSubtitle = selectedRelease != null
                ? "将下载该仓库的指定 Release（" + selectedRelease.displayVersion() + "）安装包并安装；如已安装则会替换为该版本。"
                : "将通过该仓库的最新 Release 下载安装包并安装。Steam 源不参与这个操作。";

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
            return askRestart("安装 " + item.fullName() + verSuffix).thenCompose(restart -> {
                if (closed) {
                    return CompletableFuture.completedFuture(null);
                }
                boolean useRestart = Boolean.TRUE.equals(restart);
                boolean previousRestart = service.settings().autoRestart;
                service.settings().autoRestart = useRestart;
                mainController.showNotice("正在准备安装 " + item.fullName() + verSuffix);
                return service.installFromRepo(item, targetRelease, serviceListener).handle((result, failure) -> {
                    service.settings().autoRestart = previousRestart;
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
                            if (useRestart) {
                                restartApplication("安装完成，正在重启 Salt Player...");
                            } else {
                                Host.toast(result.name() + " " + result.version() + " 已安装", Host.ToastType.SUCCESS);
                            }
                        }
                        case DEFERRED -> {
                            syncAllFromService();
                            if (useRestart) {
                                exitForDeferredInstall();
                            } else {
                                prompter.info(ownerFrame(), "已加入安装队列", outcome.message());
                            }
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
            });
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
            return askRestart(actionWord + " " + row.mod.displayName() + " 至 " + selectedRelease.displayVersion()).thenCompose(restart -> {
                if (closed) {
                    return CompletableFuture.completedFuture(null);
                }
                boolean useRestart = Boolean.TRUE.equals(restart);
                boolean previousRestart = service.settings().autoRestart;
                service.settings().autoRestart = useRestart;
                mainController.showNotice("正在准备" + actionWord + " " + row.mod.displayName() + " " + selectedRelease.displayVersion());
                return service.installReleaseForMod(row, selectedRelease, serviceListener).handle((result, failure) -> {
                    service.settings().autoRestart = previousRestart;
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
                            if (useRestart) {
                                restartApplication("安装完成，正在重启 Salt Player...");
                            } else {
                                Host.toast(result.name() + " 已" + actionWord + "至 " + result.version(), Host.ToastType.SUCCESS);
                            }
                        }
                        case DEFERRED -> {
                            syncAllFromService();
                            if (useRestart) {
                                exitForDeferredInstall();
                            } else {
                                prompter.info(ownerFrame(), "已加入退出后安装", outcome.message());
                            }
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
            return askRestart("安装 " + row.mod.displayName()).thenCompose(restart -> {
                if (closed) {
                    return CompletableFuture.completedFuture(null);
                }
                boolean useRestart = Boolean.TRUE.equals(restart);
                boolean previousRestart = service.settings().autoRestart;
                service.settings().autoRestart = useRestart;
                return service.install(row, serviceListener)
                        .whenComplete((unused, err) -> service.settings().autoRestart = previousRestart)
                        .thenCompose(unused -> {
                            service.refresh();
                            syncAllFromService();
                            if (row.status == ModRow.Status.INSTALLED) {
                                if (useRestart) {
                                    return restartApplication("安装完成，正在重启 Salt Player...");
                                }
                                return CompletableFuture.completedFuture(null);
                            }
                            if (row.status == ModRow.Status.DEFERRED) {
                                if (useRestart) {
                                    return exitForDeferredInstall();
                                }
                                return prompter.info(ownerFrame(), "已加入退出后安装",
                                        "关闭 Salt Player 后会自动安装；如不重启，可稍后手动启动。\n" + row.message);
                            }
                            if (row.status == ModRow.Status.ERROR && row.error != null) {
                                return prompter.showError(ownerFrame(), "安装失败", row.error);
                            }
                            return CompletableFuture.completedFuture(null);
                        });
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
                    return askRestart("批量安装 " + ready.size() + " 个更新").thenCompose(restart -> {
                        if (closed) {
                            return CompletableFuture.completedFuture(null);
                        }
                        boolean useRestart = Boolean.TRUE.equals(restart);
                        boolean previousRestart = service.settings().autoRestart;
                        service.settings().autoRestart = useRestart;
                        // Non-blocking sequential CompletableFuture chain (never blocks ForkJoinPool with .join())
                        CompletableFuture<Void> installChain = CompletableFuture.completedFuture(null);
                        for (ModRow row : ready) {
                            installChain = installChain.thenCompose(ignored -> {
                                if (closed) {
                                    return CompletableFuture.completedFuture(null);
                                }
                                return service.install(row, serviceListener)
                                        .exceptionally(ex -> {
                                            Log.warn("批量安装异常 (" + row.mod.id + "): " + ex.getMessage());
                                            return null;
                                        });
                            });
                        }
                        return installChain
                                .whenComplete((v, err) -> service.settings().autoRestart = previousRestart)
                                .thenCompose(v -> {
                                    batchUpdateRunning.set(false);
                                    service.refresh();
                                    syncAllFromService();
                                    long installedCount = ready.stream().filter(r -> r.status == ModRow.Status.INSTALLED).count();
                                    long deferredCount = ready.stream().filter(r -> r.status == ModRow.Status.DEFERRED).count();
                                    if (deferredCount > 0 && useRestart) {
                                        return exitForDeferredInstall();
                                    }
                                    if (installedCount > 0 && useRestart) {
                                        return restartApplication("批量安装完成，正在重启 Salt Player...");
                                    }
                                    return showBatchResult(ready);
                                });
                    });
                });
            });
        }).whenComplete((v, err) -> batchUpdateRunning.set(false));
    }

    private CompletableFuture<Boolean> askRestart(String title) {
        return prompter.confirm(
                ownerFrame(),
                title,
                "安装完成后是否重启 Salt Player？",
                "选择“安装并重启”会在安装任务完成后自动启动播放器；选择“仅安装”则只提示，不自动重启。",
                "安装过程中请勿手动再次启动 Salt Player。",
                "安装并重启",
                "仅安装"
        );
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

    /** Exact 1.8.1 uninstall guidance: activate Salt Player foreground (fallback to pluginsRoot) + toast. */
    public void openModManagement() {
        String family = "";
        try {
            if (service.paths() != null) {
                family = service.paths().packageFamilyName();
            }
        } catch (Throwable failure) {
            Log.warn("无法读取宿主包名: " + failure);
        }
        boolean launched = false;
        if (family != null && !family.isBlank()) {
            for (String appId : new String[]{"!SaltPlayerforWindows", "!App"}) {
                try {
                    new ProcessBuilder("explorer.exe", "shell:AppsFolder\\" + family + appId).start();
                    launched = true;
                    break;
                } catch (Throwable failure) {
                    Log.warn("激活宿主失败: " + family + appId + " (" + failure + ")");
                }
            }
        }
        if (!launched && service.paths() != null) {
            try {
                DesktopUtil.openFolder(service.paths().pluginsRoot);
            } catch (Throwable failure) {
                Log.warn("打开插件目录失败: " + failure);
            }
        }
        Host.toast("请在 Salt Player 的「设置 -> 模组管理」中卸载该插件", Host.ToastType.WARNING);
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

    private volatile boolean userEnteredPluginCenter = false;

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
                    if (!closed && mainWindow == win && userEnteredPluginCenter) {
                        festivalManager.onMainWindowReady(win);
                        solarTermManager.onMainWindowReady(win);
                    }
                }

                @Override
                public void windowClosed(WindowEvent e) {
                    userEnteredPluginCenter = false;
                    festivalManager.onMainWindowClosed(win);
                    solarTermManager.onMainWindowClosed(win);
                    if (festivalAttachedWindow == win) {
                        festivalAttachedWindow = null;
                    }
                }
            });
        }
        if (notifyImmediately) {
            SwingUtilities.invokeLater(() -> {
                if (!closed && mainWindow == win && FestivalManager.isOwnerForegroundReady(win)) {
                    festivalManager.onMainWindowReady(win);
                    solarTermManager.onMainWindowReady(win);
                }
            });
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
        try {
            Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeEasterEggSettingsWindow");
            cls.getMethod("open", Window.class, Theme.class, SettingsController.class)
                    .invoke(null, ownerFrame(), theme, settingsController);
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
        cancelPendingResumeAutoCheck();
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
        sharedMediaCache.clear();
        mainWindow = null;
    }
}
