package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.UiDispatcher;

import java.util.List;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * UI-agnostic, thread-safe coordinator for the Plugin Detail view.
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Reuses existing business actions (delegated via {@link Actions}) and
 *       NEVER duplicates download/install thread pools or business logic.</li>
 *   <li>Subscribes to the shared {@link DownloadManagerController} so download
 *       progress, errors, cancellation, and completion stay 100% consistent
 *       between the Detail window and the Download Manager window.</li>
 *   <li>Uses monotonic {@code selectionGeneration} so stale async callbacks
 *       from a previously selected plugin can NEVER overwrite a newly selected plugin.</li>
 *   <li>Guards against duplicate action submissions (double clicks).</li>
 *   <li>Cancelling UI subscriptions detaches from {@link DownloadManagerController}
 *       and NEVER interrupts running background downloads or installs.</li>
 * </ul>
 */
public final class PluginDetailController {
    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    /**
     * Business-action callbacks delegated directly to existing services
     * ({@code UpdateCenterWindow} / {@code UpdateService} / {@code InstallService}).
     * Returning a {@link CompletableFuture} lets the controller track in-flight
     * action state and guard against duplicate clicks.
     */
    public interface Actions {
        default CompletableFuture<?> onCheck(ModRow row) {
            return CompletableFuture.completedFuture(null);
        }

        default CompletableFuture<?> onUpdate(ModRow row) {
            return CompletableFuture.completedFuture(null);
        }

        default CompletableFuture<List<ReleaseInfo>> fetchReleases(ModRow row) {
            return CompletableFuture.completedFuture(List.of());
        }

        default CompletableFuture<?> onInstallRelease(ModRow row, ReleaseInfo release) {
            return CompletableFuture.completedFuture(null);
        }

        default CompletableFuture<?> onEditRepo(ModRow row) {
            return CompletableFuture.completedFuture(null);
        }

        default void onOpenPlugin(ModRow row) {
        }

        default void onUninstall(ModRow row) {
        }

        default void onOpenRelease(ModRow row, String url) {
        }

        default void onOpenReadme(ModRow row, String repoUrl) {
        }

        default void onOpenChangelog(ModRow row) {
        }

        default void onCancelDownload(String pluginId) {
        }
    }

    private final DownloadManagerController downloadController;
    private final Actions actions;
    private final UiDispatcher uiDispatcher;

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<PluginDetailState>> observers = new CopyOnWriteArrayList<>();
    private final Set<String> inFlightKeys = ConcurrentHashMap.newKeySet();

    private ModRow selectedRow;
    private long selectionGeneration = 0L;
    private boolean loading = false;
    private String statusNotice = "";
    private String actionError = "";
    private DownloadTaskSnapshot matchedDownload;
    private PluginDetailSnapshot lastPluginSnapshot;
    private volatile PluginDetailState currentState = PluginDetailState.empty();

    private DownloadManagerController.Subscription downloadSub;
    private final AtomicLong publishedCount = new AtomicLong();
    private final AtomicLong staleDroppedCount = new AtomicLong();

    public PluginDetailController(
            DownloadManagerController downloadController,
            Actions actions,
            UiDispatcher uiDispatcher) {
        this.downloadController = downloadController;
        this.actions = actions != null ? actions : new Actions() {};
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
    }

    public PluginDetailState state() {
        return currentState;
    }

    public int observerCount() {
        return observers.size();
    }

    public long publishedCount() {
        return publishedCount.get();
    }

    public long staleDroppedCount() {
        return staleDroppedCount.get();
    }

    public boolean isAttachedToDownloadController() {
        synchronized (stateLock) {
            return downloadSub != null && !downloadSub.isCancelled();
        }
    }

    /**
     * Switches the selected plugin, advancing {@code selectionGeneration} so
     * any stale async callbacks from the previous plugin are discarded.
     */
    public long selectRow(ModRow row) {
        long gen;
        PluginDetailState next;
        synchronized (stateLock) {
            this.selectedRow = row;
            this.selectionGeneration++;
            gen = this.selectionGeneration;
            this.loading = false;
            this.statusNotice = "";
            this.actionError = "";
            this.lastPluginSnapshot = null;
            this.matchedDownload = findMatchingDownloadLocked(
                    downloadController != null ? downloadController.state() : null);
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
        return gen;
    }

    /** Re-reads the selected {@link ModRow} atomic snapshot and synced download task. */
    public void refreshSelected() {
        PluginDetailState next;
        boolean changed;
        synchronized (stateLock) {
            this.matchedDownload = findMatchingDownloadLocked(
                    downloadController != null ? downloadController.state() : null);
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) {
                currentState = next;
            }
        }
        if (changed) {
            publish(next);
        }
    }

    /**
     * Registers a UI observer, attaches to the shared {@link DownloadManagerController}
     * if needed, and immediately dispatches the latest state.
     * Cancelling the last observer detaches from {@link DownloadManagerController}
     * without affecting any running background downloads or installs.
     */
    public Subscription subscribe(Consumer<PluginDetailState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        ensureDownloadSubscription();
        refreshSelected();
        PluginDetailState latest = currentState;
        uiDispatcher.dispatch(() -> {
            if (observers.contains(observer)) {
                observer.accept(latest);
            }
        });
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return new Subscription() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    observers.remove(observer);
                    ensureDownloadSubscription();
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    /** Triggers "检查更新" with duplicate-submission protection and stale-generation isolation. */
    public boolean triggerCheck() {
        return runAsyncAction("check", "正在检查更新…", actions::onCheck);
    }

    /** Triggers "更新 / 安装更新" with duplicate-submission protection and stale-generation isolation. */
    public boolean triggerUpdate() {
        return runAsyncAction("update", "正在执行更新操作…", actions::onUpdate);
    }

    /** Triggers "设置仓库". */
    public boolean triggerEditRepo() {
        return runAsyncAction("repo", "", actions::onEditRepo);
    }

    /** Triggers "打开插件". */
    public void triggerOpenPlugin() {
        ModRow row = currentRow();
        if (row != null && row.mod != null && row.mod.installDir != null) {
            actions.onOpenPlugin(row);
        }
    }

    /** Triggers "卸载插件". */
    public void triggerUninstall() {
        ModRow row = currentRow();
        if (row != null) {
            actions.onUninstall(row);
        }
    }

    /** Triggers "发布页". */
    public void triggerOpenRelease() {
        ModRow row = currentRow();
        PluginDetailSnapshot snap = currentState.plugin;
        if (row != null && snap != null && !snap.releaseUrl.isBlank()) {
            actions.onOpenRelease(row, snap.releaseUrl);
        }
    }

    /** Triggers "阅读 README". */
    public void triggerOpenReadme() {
        ModRow row = currentRow();
        PluginDetailSnapshot snap = currentState.plugin;
        if (row != null && snap != null && snap.canOpenReadme) {
            actions.onOpenReadme(row, snap.repoUrl);
        }
    }

    /** Triggers "查看完整更新日志" using the unified Markdown reader. */
    public void triggerOpenChangelog() {
        ModRow row = currentRow();
        if (row != null) {
            actions.onOpenChangelog(row);
        }
    }

    /** Triggers idempotent cancellation of the selected plugin's active download. */
    public boolean triggerCancelDownload() {
        PluginDetailSnapshot snap = currentState.plugin;
        if (snap == null || snap.pluginId.isEmpty()) {
            return false;
        }
        boolean cancelled = false;
        if (downloadController != null) {
            cancelled = downloadController.cancelTask(snap.pluginId);
        }
        actions.onCancelDownload(snap.pluginId);
        refreshSelected();
        return cancelled;
    }

    /** Fetches historical GitHub Releases for the currently selected installed plugin. */
    public CompletableFuture<List<ReleaseInfo>> fetchReleasesForSelected() {
        ModRow row;
        synchronized (stateLock) {
            row = selectedRow;
        }
        if (row == null || row.mod == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        CompletableFuture<List<ReleaseInfo>> future = actions.fetchReleases(row);
        return future != null ? future : CompletableFuture.completedFuture(List.of());
    }

    /** Triggers download and installation of a specific historical Release for the selected plugin. */
    public boolean triggerInstallRelease(ReleaseInfo release) {
        if (release == null) {
            return false;
        }
        return runAsyncAction("installRelease:" + release.displayVersion(),
                "正在准备安装 " + release.displayVersion() + "…",
                row -> actions.onInstallRelease(row, release));
    }

    /**
     * Releases all UI subscriptions and detaches from {@link DownloadManagerController}.
     * NEVER cancels background downloads or installs.
     */
    public void dispose() {
        observers.clear();
        ensureDownloadSubscription();
    }

    private boolean runAsyncAction(String actionName, String notice,
                                   java.util.function.Function<ModRow, CompletableFuture<?>> invoker) {
        final ModRow row;
        final long gen;
        final String flightKey;
        synchronized (stateLock) {
            row = selectedRow;
            gen = selectionGeneration;
            if (row == null || row.mod == null) {
                return false;
            }
            flightKey = row.mod.id + ":" + actionName + ":" + gen;
            if (!inFlightKeys.add(flightKey)) {
                return false;
            }
            if (notice != null && !notice.isEmpty()) {
                this.statusNotice = notice;
            }
            this.actionError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        CompletableFuture<?> future;
        try {
            future = invoker.apply(row);
        } catch (Throwable ex) {
            finishAction(flightKey, gen, ex);
            return true;
        }
        if (future == null) {
            finishAction(flightKey, gen, null);
            return true;
        }
        future.whenComplete((ignored, failure) -> finishAction(flightKey, gen, failure));
        return true;
    }

    private void finishAction(String flightKey, long gen, Throwable failure) {
        inFlightKeys.remove(flightKey);
        PluginDetailState next = null;
        synchronized (stateLock) {
            if (gen != selectionGeneration) {
                staleDroppedCount.incrementAndGet();
                return;
            }
            this.statusNotice = "";
            if (failure != null) {
                Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                        ? failure.getCause() : failure;
                this.actionError = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
            }
            this.matchedDownload = findMatchingDownloadLocked(
                    downloadController != null ? downloadController.state() : null);
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    private void onDownloadManagerState(DownloadManagerState dlState) {
        PluginDetailState next = null;
        boolean changed = false;
        synchronized (stateLock) {
            DownloadTaskSnapshot prev = this.matchedDownload;
            DownloadTaskSnapshot matched = findMatchingDownloadLocked(dlState);
            this.matchedDownload = matched;
            PluginDetailState candidate = buildStateLocked();
            boolean dlChanged = (prev == null && matched != null)
                    || (prev != null && matched == null)
                    || (prev != null && !prev.sameContent(matched));
            if (dlChanged || !candidate.sameVisualState(currentState)) {
                this.currentState = candidate;
                next = candidate;
                changed = true;
            }
        }
        if (changed && next != null) {
            publish(next);
        }
    }

    private void ensureDownloadSubscription() {
        if (downloadController == null) {
            return;
        }
        DownloadManagerController.Subscription toCancel = null;
        boolean needSubscribe = false;
        synchronized (stateLock) {
            boolean hasObservers = !observers.isEmpty();
            if (hasObservers && (downloadSub == null || downloadSub.isCancelled())) {
                needSubscribe = true;
            } else if (!hasObservers && downloadSub != null) {
                toCancel = downloadSub;
                downloadSub = null;
            }
        }
        if (toCancel != null) {
            toCancel.cancel();
        }
        if (needSubscribe) {
            DownloadManagerController.Subscription sub = downloadController.subscribe(this::onDownloadManagerState);
            synchronized (stateLock) {
                if (observers.isEmpty()) {
                    sub.cancel();
                } else {
                    downloadSub = sub;
                }
            }
        }
    }

    private DownloadTaskSnapshot findMatchingDownloadLocked(DownloadManagerState dlState) {
        if (dlState == null || selectedRow == null || selectedRow.mod == null || selectedRow.mod.id == null) {
            return null;
        }
        String id = selectedRow.mod.id;
        for (DownloadTaskSnapshot task : dlState.tasks()) {
            if (id.equals(task.taskId())) {
                return task;
            }
        }
        return null;
    }

    private PluginDetailState buildStateLocked() {
        long now = System.currentTimeMillis();
        PluginDetailSnapshot candidate = PluginDetailSnapshot.fromModRow(selectedRow);
        PluginDetailSnapshot pluginSnap;
        if (candidate == null) {
            pluginSnap = null;
            lastPluginSnapshot = null;
        } else if (lastPluginSnapshot != null && candidate.sameContent(lastPluginSnapshot)) {
            pluginSnap = lastPluginSnapshot;
        } else {
            lastPluginSnapshot = candidate;
            pluginSnap = candidate;
        }
        boolean activeAction = selectedRow != null && selectedRow.mod != null && !inFlightKeys.isEmpty()
                && inFlightKeys.stream().anyMatch(k -> k.startsWith(selectedRow.mod.id + ":")
                && k.endsWith(":" + selectionGeneration));
        return new PluginDetailState(
                selectionGeneration,
                pluginSnap,
                matchedDownload,
                loading,
                activeAction,
                statusNotice,
                actionError,
                now
        );
    }

    private ModRow currentRow() {
        synchronized (stateLock) {
            return selectedRow;
        }
    }

    private void publish(PluginDetailState state) {
        if (observers.isEmpty()) {
            return;
        }
        publishedCount.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<PluginDetailState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }
}
