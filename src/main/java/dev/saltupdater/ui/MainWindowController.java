package dev.saltupdater.ui;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.PendingRestartStore;
import dev.saltupdater.core.UiDispatcher;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Unified, UI-agnostic coordinator for the Compose Main Window.
 *
 * <p>Composes (without duplicating data) the Phase 3–5 controllers:
 * {@link InstalledListController}, {@link MarketController},
 * {@link PluginDetailController}, {@link DownloadManagerController}, and
 * {@link SettingsController}. Manages page navigation, global toolbar actions,
 * unified theme state, and sub-window lifecycle tracking.</p>
 *
 * <p>Window-level observers detach cleanly on window close without ever
 * shutting down application-level services or background downloads.</p>
 */
public final class MainWindowController {
    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    public interface Actions {
        default CompletableFuture<?> onRefreshAll() {
            return CompletableFuture.completedFuture(null);
        }

        default CompletableFuture<?> onCheckAll() {
            return CompletableFuture.completedFuture(null);
        }

        default CompletableFuture<?> onAutoCheckAll() {
            return onCheckAll();
        }

        default CompletableFuture<?> onUpdateAll() {
            return CompletableFuture.completedFuture(null);
        }

        default void onOpenSettings() {
        }

        default void onOpenDownloadManager() {
        }

        default void onOpenReadme(String title, String repoUrl) {
        }

        default void onOpenPluginDetailWindow(String pluginId) {
        }

        default void onThemeChanged(boolean darkMode, int fontScale) {
        }

        default CompletableFuture<?> onRestartHostNow() {
            return CompletableFuture.completedFuture(null);
        }
    }

    private final InstalledListController installedController;
    private final MarketController marketController;
    private final PluginDetailController detailController;
    private final DownloadManagerController downloadController;
    private final SettingsController settingsController;
    private final Actions actions;
    private final UiDispatcher uiDispatcher;

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<MainWindowState>> observers = new CopyOnWriteArrayList<>();
    private final Set<String> openSubWindows = new LinkedHashSet<>();

    private long navigationGeneration = 0L;
    private MainWindowSnapshot.Page activePage = MainWindowSnapshot.Page.INSTALLED;
    private String statusText = "已安装模组";
    private String progressDetail = "检查本地模组的 GitHub Releases";
    private int totalInstalledCount = 0;
    private int updatableCount = 0;
    private int activeDownloadCount = 0;
    private String activeDownloadSummary = "";
    private boolean batchRunning = false;
    private long activeBatchTaskId = 0L;
    private String activeBatchKind = "IDLE";
    private long activeBatchStartedAtMs = 0L;
    private final AtomicLong batchTaskSeq = new AtomicLong(0L);
    private boolean darkMode = false;
    private int fontScale = 100;
    private String globalNotice = "";
    private String globalError = "";
    private boolean windowVisible = false;
    private List<PendingRestartStore.Entry> pendingRestarts = List.of();

    private volatile MainWindowState currentState;
    private InstalledListController.Subscription instSub;
    private DownloadManagerController.Subscription dlSub;
    private final AtomicLong publishedCount = new AtomicLong();
    private final AtomicLong staleDroppedCount = new AtomicLong();

    public MainWindowController(
            InstalledListController installedController,
            MarketController marketController,
            PluginDetailController detailController,
            DownloadManagerController downloadController,
            SettingsController settingsController,
            Actions actions,
            UiDispatcher uiDispatcher,
            boolean initialDarkMode,
            int initialFontScale) {
        this.installedController = installedController;
        this.marketController = marketController;
        this.detailController = detailController;
        this.downloadController = downloadController;
        this.settingsController = settingsController;
        this.actions = actions != null ? actions : new Actions() {};
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.darkMode = initialDarkMode;
        this.fontScale = Math.max(85, Math.min(125, initialFontScale));
        if (installedController != null) {
            InstalledListState st = installedController.state();
            this.totalInstalledCount = st.totalInstalledCount;
            this.updatableCount = st.updatableCount;
        }
        if (downloadController != null) {
            this.activeDownloadCount = downloadController.state().activeCount();
        }
        this.currentState = buildStateLocked();
    }

    public InstalledListController installedController() { return installedController; }
    public MarketController marketController() { return marketController; }
    public PluginDetailController detailController() { return detailController; }
    public DownloadManagerController downloadController() { return downloadController; }
    public SettingsController settingsController() { return settingsController; }

    public MainWindowState state() { return currentState; }
    public int observerCount() { return observers.size(); }
    public long publishedCount() { return publishedCount.get(); }
    public long staleDroppedCount() { return staleDroppedCount.get(); }

    public long activeBatchTaskId() {
        synchronized (stateLock) { return activeBatchTaskId; }
    }

    public String activeBatchKind() {
        synchronized (stateLock) { return activeBatchKind; }
    }

    public long activeBatchElapsedMs() {
        synchronized (stateLock) {
            return (batchRunning && activeBatchStartedAtMs > 0L)
                    ? Math.max(0L, System.currentTimeMillis() - activeBatchStartedAtMs) : 0L;
        }
    }

    public boolean isAttachedToChildControllers() {
        synchronized (stateLock) {
            boolean instOk = (installedController == null) || (instSub != null && !instSub.isCancelled());
            boolean dlOk = (downloadController == null) || (dlSub != null && !dlSub.isCancelled());
            return !observers.isEmpty() && instOk && dlOk;
        }
    }

    public Subscription subscribe(Consumer<MainWindowState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        ensureChildSubscriptions();
        MainWindowState latest = currentState;
        uiDispatcher.dispatch(() -> {
            if (observers.contains(observer)) observer.accept(latest);
        });
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return new Subscription() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    observers.remove(observer);
                    ensureChildSubscriptions();
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    /** Navigates to {@code page}; duplicate clicks on the active page are a no-op. */
    public long navigate(MainWindowSnapshot.Page page) {
        MainWindowSnapshot.Page target = page != null ? page : MainWindowSnapshot.Page.INSTALLED;
        MainWindowState next = null;
        long gen;
        synchronized (stateLock) {
            if (this.activePage == target) {
                return this.navigationGeneration;
            }
            this.activePage = target;
            this.navigationGeneration++;
            gen = this.navigationGeneration;
            if (!batchRunning) {
                if (target == MainWindowSnapshot.Page.INSTALLED) {
                    this.statusText = "已安装模组";
                    this.progressDetail = "检查本地模组的 GitHub Releases";
                } else {
                    this.statusText = "插件市场";
                    this.progressDetail = "GitHub 与 Steam 分组展示；Steam 内容由 Steam 客户端下载";
                }
            }
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
        return gen;
    }

    public void setWindowVisible(boolean visible) {
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            this.windowVisible = visible;
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setTheme(boolean dark, int scale) {
        int clamped = Math.max(85, Math.min(125, scale));
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            this.darkMode = dark;
            this.fontScale = clamped;
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) {
            actions.onThemeChanged(dark, clamped);
            publish(next);
        }
    }

    public void markSubWindowOpen(String key) {
        if (key == null || key.isBlank()) return;
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            changed = openSubWindows.add(key);
            next = buildStateLocked();
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setPendingRestarts(List<PendingRestartStore.Entry> entries) {
        List<PendingRestartStore.Entry> safe = entries == null ? List.of() : List.copyOf(entries);
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            this.pendingRestarts = safe;
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public CompletableFuture<?> triggerRestartHostNow() {
        try {
            CompletableFuture<?> future = actions.onRestartHostNow();
            return future != null ? future : CompletableFuture.completedFuture(null);
        } catch (Throwable failure) {
            Log.warn("触发立即重启失败: " + failure.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    public void markSubWindowClosed(String key) {
        if (key == null || key.isBlank()) return;
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            changed = openSubWindows.remove(key);
            next = buildStateLocked();
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void showNotice(String notice) {
        MainWindowState next;
        synchronized (stateLock) {
            this.globalNotice = notice == null ? "" : notice;
            this.globalError = "";
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    public void showError(String error) {
        MainWindowState next;
        synchronized (stateLock) {
            this.globalError = error == null ? "" : error;
            this.globalNotice = "";
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    /** Executes a guarded global batch action ("刷新" / "检查全部" / "全部更新"). */
    public boolean triggerRefreshAll() {
        return runBatchAction("REFRESH", "正在刷新本地模组与插件市场…", "已刷新本地模组与插件市场", actions::onRefreshAll);
    }

    public boolean triggerCheckAll() {
        return runBatchAction("CHECK_ALL", "正在检查全部模组更新…", "检查全部完成", actions::onCheckAll);
    }

    public boolean triggerAutoCheckAll() {
        return runBatchAction("CHECK_ALL", "正在自动检查全部模组更新…", "检查全部完成", actions::onAutoCheckAll);
    }

    public boolean triggerUpdateAll() {
        return runBatchAction("UPDATE_ALL", "正在批量更新可用模组…", "批量更新流程已结束", actions::onUpdateAll);
    }

    /**
     * Recovers a stale CHECK_ALL batch state after Windows sleep/resume or explicit cancellation.
     * Cancels the underlying check task first and resets UI state only if the active batch
     * is CHECK_ALL, preventing stale pre-sleep tasks from permanently disabling toolbar buttons.
     */
    public boolean recoverStaleCheckOnResume(String reason, Runnable cancelUnderlying) {
        long staleId;
        long elapsedMs;
        MainWindowState next;
        synchronized (stateLock) {
            if (!batchRunning || !"CHECK_ALL".equals(activeBatchKind)) {
                return false;
            }
            staleId = activeBatchTaskId;
            elapsedMs = activeBatchStartedAtMs > 0L
                    ? Math.max(0L, System.currentTimeMillis() - activeBatchStartedAtMs) : 0L;
            batchRunning = false;
            activeBatchTaskId = 0L;
            activeBatchKind = "IDLE";
            activeBatchStartedAtMs = 0L;
            statusText = activePage == MainWindowSnapshot.Page.INSTALLED ? "已安装模组" : "插件市场";
            globalNotice = "系统休眠唤醒后已自动重置过期检查状态";
            globalError = "";
            next = buildStateLocked();
            currentState = next;
        }
        Log.warn("[UI-BATCH] taskId=UI-" + staleId + " kind=CHECK_ALL state=RECOVERED reason="
                + reason + " elapsedMs=" + elapsedMs + " resetAt=" + System.currentTimeMillis());
        if (cancelUnderlying != null) {
            try {
                cancelUnderlying.run();
            } catch (Throwable ignored) {
            }
        }
        publish(next);
        return true;
    }

    /**
     * Reconciles UI {@code batchRunning} state against real backend task state (e.g. when reopening
     * the Plugin Center after an abnormal dialog close or restart failure).
     *
     * <p>NEVER forcibly resets {@code batchRunning} while a real backend task is still active;
     * only recovers when {@code backendBusy} confirms the backend is completely idle.</p>
     */
    public boolean recoverStaleBatchIfBackendIdle(String reason, java.util.function.BooleanSupplier backendBusy) {
        long staleId;
        String staleKind;
        synchronized (stateLock) {
            if (!batchRunning) {
                return false;
            }
            staleId = activeBatchTaskId;
            staleKind = activeBatchKind;
        }
        boolean busy;
        try {
            busy = backendBusy != null && backendBusy.getAsBoolean();
        } catch (Throwable ex) {
            Log.warn("[UI-BATCH] backendBusy check failed during recovery: " + ex.getMessage());
            return false;
        }
        if (busy) {
            return false;
        }
        long elapsedMs;
        MainWindowState next;
        synchronized (stateLock) {
            if (!batchRunning || activeBatchTaskId != staleId) {
                return false;
            }
            elapsedMs = activeBatchStartedAtMs > 0L
                    ? Math.max(0L, System.currentTimeMillis() - activeBatchStartedAtMs) : 0L;
            batchRunning = false;
            activeBatchTaskId = 0L;
            activeBatchKind = "IDLE";
            activeBatchStartedAtMs = 0L;
            statusText = activePage == MainWindowSnapshot.Page.INSTALLED ? "已安装模组" : "插件市场";
            globalNotice = "";
            next = buildStateLocked();
            currentState = next;
        }
        Log.warn("[UI-BATCH] taskId=UI-" + staleId + " kind=" + staleKind
                + " state=RECOVERED_IDLE reason=" + reason + " elapsedMs=" + elapsedMs
                + " resetAt=" + System.currentTimeMillis());
        publish(next);
        return true;
    }

    public void triggerOpenSettings() {
        markSubWindowOpen("settings");
        actions.onOpenSettings();
    }

    public void triggerOpenDownloadManager() {
        markSubWindowOpen("download-manager");
        actions.onOpenDownloadManager();
    }

    public void triggerOpenReadme(String title, String repoUrl) {
        markSubWindowOpen("readme:" + repoUrl);
        actions.onOpenReadme(title, repoUrl);
    }

    public void triggerOpenDetailWindow(String pluginId) {
        markSubWindowOpen("detail:" + pluginId);
        actions.onOpenPluginDetailWindow(pluginId);
    }

    /** Detaches window-level observers without closing application-level services. */
    public void disposeWindowObservers() {
        observers.clear();
        ensureChildSubscriptions();
        synchronized (stateLock) {
            this.windowVisible = false;
            this.currentState = buildStateLocked();
        }
    }

    private boolean runBatchAction(String kind, String runningText, String doneNotice,
                                   java.util.function.Supplier<CompletableFuture<?>> invoker) {
        final long gen;
        final long taskId;
        MainWindowState startState;
        synchronized (stateLock) {
            if (batchRunning) {
                long heldMs = activeBatchStartedAtMs > 0L
                        ? Math.max(0L, System.currentTimeMillis() - activeBatchStartedAtMs) : 0L;
                Log.info("[UI-BATCH] rejected kind=" + kind + " because activeTaskId=UI-" + activeBatchTaskId
                        + " activeKind=" + activeBatchKind + " elapsedMs=" + heldMs);
                return false;
            }
            batchRunning = true;
            taskId = batchTaskSeq.incrementAndGet();
            activeBatchTaskId = taskId;
            activeBatchKind = kind;
            activeBatchStartedAtMs = System.currentTimeMillis();
            gen = navigationGeneration;
            statusText = runningText;
            globalError = "";
            globalNotice = "";
            startState = buildStateLocked();
            currentState = startState;
        }
        Log.info("[UI-BATCH] taskId=UI-" + taskId + " kind=" + kind + " state=START thread="
                + Thread.currentThread().getName());
        publish(startState);

        CompletableFuture<?> fut;
        try {
            fut = invoker.get();
        } catch (Throwable ex) {
            finishBatch(taskId, gen, kind, doneNotice, ex);
            return true;
        }
        if (fut == null) {
            finishBatch(taskId, gen, kind, doneNotice, null);
            return true;
        }
        fut.whenComplete((ignored, err) -> finishBatch(taskId, gen, kind, doneNotice, err));
        return true;
    }

    private void finishBatch(long taskId, long gen, String kind, String doneNotice, Throwable err) {
        MainWindowState next;
        long elapsedMs;
        synchronized (stateLock) {
            // TaskId guard: never allow a superseded/stale task to overwrite a newer task's state
            if (activeBatchTaskId != taskId) {
                staleDroppedCount.incrementAndGet();
                Log.info("[UI-BATCH] taskId=UI-" + taskId + " kind=" + kind
                        + " state=STALE_IGNORED currentActiveTaskId=UI-" + activeBatchTaskId);
                return;
            }
            elapsedMs = activeBatchStartedAtMs > 0L
                    ? Math.max(0L, System.currentTimeMillis() - activeBatchStartedAtMs) : 0L;
            batchRunning = false;
            activeBatchTaskId = 0L;
            activeBatchKind = "IDLE";
            activeBatchStartedAtMs = 0L;
            if (err != null) {
                Throwable cause = err instanceof java.util.concurrent.CompletionException && err.getCause() != null
                        ? err.getCause() : err;
                globalError = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                statusText = "操作失败";
            } else {
                if (gen != navigationGeneration) {
                    staleDroppedCount.incrementAndGet();
                } else {
                    globalNotice = doneNotice;
                    statusText = activePage == MainWindowSnapshot.Page.INSTALLED ? "已安装模组" : "插件市场";
                }
            }
            next = buildStateLocked();
            currentState = next;
        }
        Log.info("[UI-BATCH] taskId=UI-" + taskId + " kind=" + kind + " state="
                + (err != null ? "FAILED" : "RESET") + " elapsedMs=" + elapsedMs
                + " resetAt=" + System.currentTimeMillis());
        publish(next);
    }

    private void onInstalledState(InstalledListState st) {
        if (st == null) return;
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            this.totalInstalledCount = st.totalInstalledCount;
            this.updatableCount = st.updatableCount;
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    private void onDownloadState(DownloadManagerState st) {
        if (st == null) return;
        MainWindowState next;
        boolean changed;
        synchronized (stateLock) {
            this.activeDownloadCount = st.activeCount();
            this.activeDownloadSummary = formatActiveDownloadSummary(st);
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    private static String formatActiveDownloadSummary(DownloadManagerState st) {
        if (st == null || st.tasks() == null || st.tasks().isEmpty()) {
            return "";
        }
        java.util.List<DownloadTaskSnapshot> downloading = new java.util.ArrayList<>();
        for (DownloadTaskSnapshot task : st.tasks()) {
            if (task != null && task.status() == dev.saltupdater.core.ModRow.Status.DOWNLOADING && !task.cancelling()) {
                downloading.add(task);
            }
        }
        if (downloading.size() == 1) {
            DownloadTaskSnapshot single = downloading.get(0);
            StringBuilder sb = new StringBuilder("正在下载 ");
            sb.append(single.displayName());
            if (single.percent() >= 0) {
                sb.append(" ").append(single.percent()).append("%");
            }
            String speed = single.speedText();
            if (speed != null && !speed.isBlank()) {
                sb.append(" · ").append(speed);
            }
            sb.append(" · 点击查看");
            return sb.toString();
        }
        int active = st.activeCount();
        return active > 0 ? "正在下载 " + active + " 个任务 · 点击查看" : "";
    }

    private void ensureChildSubscriptions() {
        InstalledListController.Subscription cancelInst = null;
        DownloadManagerController.Subscription cancelDl = null;
        boolean needInst = false;
        boolean needDl = false;
        synchronized (stateLock) {
            boolean hasObs = !observers.isEmpty();
            if (hasObs) {
                if (installedController != null && (instSub == null || instSub.isCancelled())) needInst = true;
                if (downloadController != null && (dlSub == null || dlSub.isCancelled())) needDl = true;
            } else {
                if (instSub != null) { cancelInst = instSub; instSub = null; }
                if (dlSub != null) { cancelDl = dlSub; dlSub = null; }
            }
        }
        if (cancelInst != null) cancelInst.cancel();
        if (cancelDl != null) cancelDl.cancel();
        if (needInst) {
            InstalledListController.Subscription s = installedController.subscribe(this::onInstalledState);
            synchronized (stateLock) {
                if (observers.isEmpty()) s.cancel();
                else instSub = s;
            }
        }
        if (needDl) {
            DownloadManagerController.Subscription s = downloadController.subscribe(this::onDownloadState);
            synchronized (stateLock) {
                if (observers.isEmpty()) s.cancel();
                else dlSub = s;
            }
        }
    }

    private MainWindowState buildStateLocked() {
        MainWindowSnapshot snap = new MainWindowSnapshot(
                activePage, statusText, progressDetail,
                totalInstalledCount, updatableCount, activeDownloadCount, activeDownloadSummary,
                batchRunning, darkMode, fontScale, openSubWindows, pendingRestarts
        );
        return new MainWindowState(
                navigationGeneration, snap, globalNotice, globalError,
                windowVisible, System.currentTimeMillis()
        );
    }

    private void publish(MainWindowState state) {
        if (observers.isEmpty()) return;
        publishedCount.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<MainWindowState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }
}
