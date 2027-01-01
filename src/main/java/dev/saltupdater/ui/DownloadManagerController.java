package dev.saltupdater.ui;

import dev.saltupdater.core.DownloadSpeedTracker;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UiDispatcher;
import dev.saltupdater.core.UpdateService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * UI-agnostic, thread-safe coordinator bridging mutable {@link ModRow} download
 * lists and immutable {@link DownloadManagerState} snapshots for Compose/Swing UIs.
 *
 * <p>Key guarantees:</p>
 * <ul>
 *   <li>Does NOT own or duplicate {@link dev.saltupdater.core.Downloader} logic.</li>
 *   <li>Unregistering all UI observers NEVER cancels background downloads.</li>
 *   <li>Throttles high-frequency progress updates (default 150ms) while
 *       delivering structural and terminal transitions immediately.</li>
 *   <li>Enforces generation-based terminal-state arbitration so late progress
 *       callbacks cannot regress a finished/cancelled/failed task.</li>
 * </ul>
 */
public final class DownloadManagerController {
    public static final long DEFAULT_PROGRESS_THROTTLE_MS = 150L;

    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    private static final class TaskMeta {
        long generation = 1L;
        ModRow.Status lastStatus = ModRow.Status.UNKNOWN;
        boolean terminalLocked;
        boolean cancelling;
        boolean removed;
        long removedGeneration = -1L;
        DownloadTaskSnapshot lastSnapshot;
        final DownloadSpeedTracker speedTracker;
        long lastTrackedDone = -1L;
        String realPluginId = "";
        DownloadTaskSnapshot.PermissionAuthState permissionState = DownloadTaskSnapshot.PermissionAuthState.NONE;
        String permissionDetail = "";
        long permissionRevision = 0L;
        long authorizingStartedAtMs = 0L;
        long lastEnableAttemptMs = 0L;

        TaskMeta(LongSupplier nanoClock) {
            this.speedTracker = new DownloadSpeedTracker(nanoClock);
        }

        void resetSpeed() {
            speedTracker.reset();
            lastTrackedDone = -1L;
        }

        void clearPermissionState() {
            permissionState = DownloadTaskSnapshot.PermissionAuthState.NONE;
            permissionDetail = "";
            permissionRevision++;
            authorizingStartedAtMs = 0L;
            lastEnableAttemptMs = 0L;
        }
    }

    private static final long PERMISSION_POLL_INTERVAL_MS = 1_200L;
    private static final long AUTHORIZING_PASSIVE_GRACE_MS = 3_000L;
    private static final long ENABLE_RETRY_COOLDOWN_MS = 1_500L;

    private final List<ModRow> sourceTasks;
    private final Map<ModRow, String> sourceDetails;
    private final Map<String, Long> sourceStartedAt;
    private final Consumer<ModRow> cancelAction;
    private final UiDispatcher uiDispatcher;
    private final long progressThrottleMs;
    private final LongSupplier nanoClock;
    private volatile java.util.function.BiConsumer<String, String> authorizeAction;
    private volatile java.util.function.Function<String, dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo> runtimeStateQuery;
    private volatile java.util.function.Function<String, dev.saltupdater.host.NativePluginImportAdapter.ImportOutcome> enableLoadedPluginAction;
    private volatile long lastPassivePermissionPollMs = 0L;

    private final Object stateLock = new Object();
    private final Map<String, TaskMeta> taskMeta = new HashMap<>();
    private final Map<String, ModRow> rowById = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Consumer<DownloadManagerState>> observers = new CopyOnWriteArrayList<>();

    private volatile DownloadManagerState currentState = DownloadManagerState.empty();
    private long lastPublishAtMs = 0L;
    private boolean pendingThrottledFlush = false;
    private final AtomicLong publishedEvents = new AtomicLong();
    private final AtomicLong coalescedEvents = new AtomicLong();

    private ScheduledExecutorService syncScheduler;
    private ScheduledFuture<?> syncTask;

    public DownloadManagerController(
            List<ModRow> sourceTasks,
            Map<ModRow, String> sourceDetails,
            Map<String, Long> sourceStartedAt,
            UpdateService service,
            UiDispatcher uiDispatcher) {
        this(sourceTasks, sourceDetails, sourceStartedAt,
                row -> {
                    if (service != null && row != null) {
                        service.cancel(row);
                    }
                },
                uiDispatcher,
                DEFAULT_PROGRESS_THROTTLE_MS);
    }

    public DownloadManagerController(
            List<ModRow> sourceTasks,
            Map<ModRow, String> sourceDetails,
            Map<String, Long> sourceStartedAt,
            Consumer<ModRow> cancelAction,
            UiDispatcher uiDispatcher,
            long progressThrottleMs) {
        this(sourceTasks, sourceDetails, sourceStartedAt, cancelAction, uiDispatcher,
                progressThrottleMs, System::nanoTime);
    }

    public DownloadManagerController(
            List<ModRow> sourceTasks,
            Map<ModRow, String> sourceDetails,
            Map<String, Long> sourceStartedAt,
            Consumer<ModRow> cancelAction,
            UiDispatcher uiDispatcher,
            long progressThrottleMs,
            LongSupplier nanoClock) {
        this.sourceTasks = Objects.requireNonNull(sourceTasks, "sourceTasks");
        this.sourceDetails = Objects.requireNonNull(sourceDetails, "sourceDetails");
        this.sourceStartedAt = Objects.requireNonNull(sourceStartedAt, "sourceStartedAt");
        this.cancelAction = cancelAction != null ? cancelAction : r -> {};
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.progressThrottleMs = Math.max(0L, progressThrottleMs);
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        refreshNow(true);
    }

    public DownloadManagerState state() {
        return currentState;
    }

    public int observerCount() {
        return observers.size();
    }

    public long publishedEvents() {
        return publishedEvents.get();
    }

    public long coalescedEvents() {
        return coalescedEvents.get();
    }

    /**
     * Registers an observer (deduplicated) and delivers the latest snapshot.
     * Cancelling the returned subscription detaches only this observer and
     * NEVER interrupts running background downloads.
     */
    public Subscription subscribe(Consumer<DownloadManagerState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        ensureSyncSchedulerState();
        DownloadManagerState latest = refreshAndReturn();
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
                    ensureSyncSchedulerState();
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    /**
     * Handles an ordinary progress update. Late callbacks for a terminal,
     * cancelled, or removed task generation are strictly ignored.
     * Ordinary updates within {@link #progressThrottleMs} are coalesced.
     */
    public void onProgressUpdate(String taskId, int percent, long doneBytes, long totalBytes,
                                 double bytesPerSecond, String detail) {
        if (taskId == null || taskId.isBlank()) {
            return;
        }
        long nowNanos = nanoClock.getAsLong();
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (meta.terminalLocked || meta.cancelling || meta.removed) {
                coalescedEvents.incrementAndGet();
                return;
            }
            ModRow row = rowById.get(taskId);
            if (row == null) {
                row = findInSourceLocked(taskId);
                if (row != null) {
                    rowById.put(taskId, row);
                }
            }
            if (row != null) {
                if (DownloadTaskSnapshot.isTerminalStatus(row.liveSnapshot().status())) {
                    meta.terminalLocked = true;
                    meta.resetSpeed();
                    coalescedEvents.incrementAndGet();
                    return;
                }
                long safeDone = Math.max(0L, doneBytes);
                double trackedSpeed = meta.speedTracker.recordBytes(safeDone, nowNanos);
                meta.lastTrackedDone = safeDone;
                double effectiveBps = trackedSpeed >= 0.0 ? trackedSpeed : Math.max(0.0, bytesPerSecond);
                row.mutate(r -> {
                    r.percent = percent;
                    r.done = safeDone;
                    r.total = Math.max(0L, totalBytes);
                    r.bytesPerSecond = effectiveBps;
                });
                if (detail != null && !detail.isBlank()) {
                    sourceDetails.put(row, detail);
                }
            }
        }
        requestRefresh(false);
    }

    /**
     * Explicit notification for structural or terminal transitions (task added,
     * status changed to DOWNLOADED/INSTALLED/CANCELLED/ERROR, or retry started).
     * Bypasses ordinary progress throttling.
     */
    public void onStructuralOrTerminalChange() {
        refreshNow(false);
    }

    /**
     * Explicit retry start for an existing task ID: increments generation and
     * clears terminal/removed/cancelling locks so new progress updates are accepted.
     */
    public long beginRetry(ModRow row) {
        if (row == null || row.mod == null || row.mod.id == null) {
            return -1L;
        }
        String id = row.mod.id;
        long gen;
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(id, k -> new TaskMeta(nanoClock));
            meta.generation++;
            meta.terminalLocked = false;
            meta.cancelling = false;
            meta.removed = false;
            meta.lastStatus = ModRow.Status.DOWNLOADING;
            meta.resetSpeed();
            meta.clearPermissionState();
            gen = meta.generation;
            row.mutate(r -> {
                r.status = ModRow.Status.DOWNLOADING;
                r.error = null;
                r.percent = 0;
                r.done = 0L;
                r.bytesPerSecond = 0.0;
            });
            rowById.put(id, row);
            sourceStartedAt.put(id, System.currentTimeMillis());
            if (!sourceTasks.contains(row)) {
                sourceTasks.add(0, row);
            }
        }
        refreshNow(false);
        return gen;
    }

    /**
     * Idempotent cancel request for {@code taskId}. Invokes {@link #cancelAction}
     * at most once per active download generation and immediately publishes
     * "正在取消..." without affecting other tasks.
     */
    public boolean cancelTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return false;
        }
        ModRow target = null;
        synchronized (stateLock) {
            ModRow row = rowById.get(taskId);
            if (row == null) {
                row = findInSourceLocked(taskId);
            }
            if (row == null || row.status != ModRow.Status.DOWNLOADING) {
                return false;
            }
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (meta.cancelling || meta.terminalLocked) {
                return false;
            }
            meta.cancelling = true;
            meta.resetSpeed();
            target = row;
        }
        // Invoke external cancel outside stateLock to prevent lock inversion
        cancelAction.accept(target);
        refreshNow(false);
        return true;
    }

    /** Registers the callback invoked when the user clicks "前往授权" on a task card. */
    public void setAuthorizeAction(java.util.function.BiConsumer<String, String> action) {
        this.authorizeAction = action;
    }

    /** Registers a live PF4J runtime query used to reconcile permission-waiting tasks automatically. */
    public void setRuntimeStateQuery(
            java.util.function.Function<String, dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo> query) {
        this.runtimeStateQuery = query;
    }

    /** Registers a safe enable callback used when a user completes permission authorization while plugin is still DISABLED. */
    public void setEnableLoadedPluginAction(
            java.util.function.Function<String, dev.saltupdater.host.NativePluginImportAdapter.ImportOutcome> action) {
        this.enableLoadedPluginAction = action;
    }

    /** Marks an installed/imported task as waiting for host permission confirmation. */
    public void markWaitingPermission(String taskId, String realPluginId, String detail) {
        if (taskId == null || taskId.isBlank()) return;
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (meta.permissionState == DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                return;
            }
            if (realPluginId != null && !realPluginId.isBlank()) {
                meta.realPluginId = realPluginId.trim();
            }
            meta.permissionState = DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION;
            meta.permissionDetail = detail == null ? "已导入，等待宿主权限授权" : detail;
            meta.permissionRevision++;
        }
        refreshNow(false);
    }

    /** Explicitly marks a task as STARTED (installed & enabled), locking against stale waiting regressions. */
    public void markPermissionStarted(String taskId, String realPluginId, String detail) {
        if (taskId == null || taskId.isBlank()) return;
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (realPluginId != null && !realPluginId.isBlank()) {
                meta.realPluginId = realPluginId.trim();
            }
            meta.permissionState = DownloadTaskSnapshot.PermissionAuthState.STARTED;
            meta.permissionDetail = detail == null ? "已安装 · 已启用" : detail;
            meta.permissionRevision++;
            ModRow row = rowById.get(taskId);
            if (row != null) {
                row.mutate(r -> {
                    r.status = ModRow.Status.INSTALLED;
                    r.percent = 100;
                    r.message = meta.permissionDetail;
                    r.error = null;
                });
                sourceDetails.put(row, meta.permissionDetail);
            }
        }
        refreshNow(false);
    }

    /** Marks a permission-waiting task as actively navigating to / open in host permission UI. */
    public void markAuthorizing(String taskId, String realPluginId, String detail) {
        if (taskId == null || taskId.isBlank()) return;
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (meta.permissionState == DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                return;
            }
            if (realPluginId != null && !realPluginId.isBlank()) {
                meta.realPluginId = realPluginId.trim();
            }
            meta.permissionState = DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING;
            meta.permissionDetail = detail == null ? "已打开宿主权限页面，请在 Salt Player 中完成授权" : detail;
            meta.authorizingStartedAtMs = System.currentTimeMillis();
            meta.permissionRevision++;
        }
        refreshNow(false);
    }

    /** Records a navigation failure when opening the host permission page so user can retry. */
    public void markAuthorizationNavigationFailed(String taskId, String reason) {
        if (taskId == null || taskId.isBlank()) return;
        String safeReason = (reason == null || reason.isBlank()) ? "无法自动打开宿主授权页面" : reason.trim();
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            if (meta.permissionState == DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                return;
            }
            meta.permissionState = DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION;
            meta.permissionDetail = "自动跳转授权页失败：" + safeReason + "，请点击「前往授权」重试";
            meta.permissionRevision++;
        }
        refreshNow(false);
    }

    /**
     * Triggers host permission navigation for {@code taskId} without ever re-downloading
     * or re-importing the already-installed plugin.
     */
    public boolean triggerAuthorize(String taskId) {
        if (taskId == null || taskId.isBlank()) return false;
        String pluginId;
        synchronized (stateLock) {
            TaskMeta meta = taskMeta.get(taskId);
            if (meta == null) return false;
            if (meta.permissionState != DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION
                    && meta.permissionState != DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING
                    && meta.permissionState != DownloadTaskSnapshot.PermissionAuthState.FAILED) {
                return false;
            }
            pluginId = (meta.realPluginId != null && !meta.realPluginId.isBlank()) ? meta.realPluginId : taskId;
        }
        java.util.function.BiConsumer<String, String> action = this.authorizeAction;
        if (action == null) {
            markAuthorizationNavigationFailed(taskId, "宿主授权导航未就绪");
            return false;
        }
        action.accept(taskId, pluginId);
        return true;
    }

    /** Reconciles permission states using real PF4J state (enabling retry when plugin is DISABLED). */
    public int reconcilePermissionStates() {
        return reconcilePermissionStates(true);
    }

    /**
     * Queries real host PF4J PluginState for all tasks currently waiting/authorizing permission
     * and advances them accurately to STARTED, FAILED, or WAITING_PERMISSION (DISABLED).
     *
     * <p>Guarded by monotonic {@code permissionRevision} so stale async query results can NEVER
     * overwrite a newer {@code STARTED} state. When {@code allowEnableAttempt} is {@code true}
     * (e.g. user returned focus from Salt Player) and PF4J still reports {@code DISABLED}/{@code RESOLVED},
     * attempts {@code enableLoadedPluginAction} (rate-limited) to distinguish "permission granted,
     * ready to start" from "permission still declined".</p>
     */
    public int reconcilePermissionStates(boolean allowEnableAttempt) {
        java.util.function.Function<String, dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo> query =
                this.runtimeStateQuery;
        if (query == null) return 0;

        record PendingTask(String taskId, String pluginId, long revision,
                           DownloadTaskSnapshot.PermissionAuthState state,
                           long authorizingStartedAtMs, long lastEnableAttemptMs) {}

        List<PendingTask> pending = new ArrayList<>();
        synchronized (stateLock) {
            for (var entry : taskMeta.entrySet()) {
                TaskMeta m = entry.getValue();
                if (m.removed) continue;
                if (m.permissionState == DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION
                        || m.permissionState == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING
                        || m.permissionState == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZED) {
                    String pid = (m.realPluginId != null && !m.realPluginId.isBlank()) ? m.realPluginId : entry.getKey();
                    pending.add(new PendingTask(entry.getKey(), pid, m.permissionRevision,
                            m.permissionState, m.authorizingStartedAtMs, m.lastEnableAttemptMs));
                }
            }
        }
        if (pending.isEmpty()) return 0;

        int updated = 0;
        long nowMs = System.currentTimeMillis();
        var enableAction = this.enableLoadedPluginAction;

        for (PendingTask item : pending) {
            dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo rt;
            try {
                rt = query.apply(item.pluginId());
            } catch (Throwable ignored) {
                continue;
            }
            if (rt == null || rt.state() == null) continue;

            // Case 1: Host PF4J already reached STARTED (e.g. user authorized & enabled in Salt Player)
            if (rt.state() == org.pf4j.PluginState.STARTED) {
                if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                        DownloadTaskSnapshot.PermissionAuthState.STARTED,
                        "已完成权限授权，插件已启用", "已安装 · 已启用")) {
                    updated++;
                }
                continue;
            }

            // Case 2: Host PF4J reached FAILED
            if (rt.state() == org.pf4j.PluginState.FAILED) {
                String reason = rt.failureMessage();
                String detail = reason.isBlank() ? "授权后插件启动失败" : "授权后启动失败：" + reason;
                if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                        DownloadTaskSnapshot.PermissionAuthState.FAILED, detail, detail)) {
                    updated++;
                }
                continue;
            }

            // Case 3: Still DISABLED / RESOLVED / STOPPED
            if (allowEnableAttempt && enableAction != null
                    && (nowMs - item.lastEnableAttemptMs()) >= ENABLE_RETRY_COOLDOWN_MS) {
                synchronized (stateLock) {
                    TaskMeta m = taskMeta.get(item.taskId());
                    if (m == null || m.removed || m.permissionRevision != item.revision()
                            || m.permissionState == DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                        continue;
                    }
                    m.lastEnableAttemptMs = nowMs;
                }
                dev.saltupdater.host.NativePluginImportAdapter.ImportOutcome enableOut;
                try {
                    enableOut = enableAction.apply(item.pluginId());
                } catch (Throwable ignored) {
                    continue;
                }
                if (enableOut != null) {
                    if (enableOut.status() == dev.saltupdater.host.NativePluginImportAdapter.Status.IMPORTED_AND_STARTED) {
                        if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                                DownloadTaskSnapshot.PermissionAuthState.STARTED,
                                "已完成权限授权，插件已启用", "已安装 · 已启用")) {
                            updated++;
                        }
                    } else if (enableOut.status() == dev.saltupdater.host.NativePluginImportAdapter.Status.START_FAILED) {
                        String detail = enableOut.detail() != null && !enableOut.detail().isBlank()
                                ? enableOut.detail() : "授权后插件启动失败";
                        if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                                DownloadTaskSnapshot.PermissionAuthState.FAILED, detail, detail)) {
                            updated++;
                        }
                    } else if (enableOut.status() == dev.saltupdater.host.NativePluginImportAdapter.Status.REQUIRES_PERMISSION
                            && item.state() == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING) {
                        if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                                DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION,
                                "已安装 · 未启用（尚未完成权限授权，可点击「前往授权」重试）", null)) {
                            updated++;
                        }
                    }
                }
            } else if (item.state() == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING
                    && (allowEnableAttempt || (nowMs - item.authorizingStartedAtMs()) >= AUTHORIZING_PASSIVE_GRACE_MS)) {
                if (applyReconciledStateIfCurrent(item.taskId(), item.revision(),
                        DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION,
                        "已安装 · 未启用（尚未完成权限授权，可点击「前往授权」重试）", null)) {
                    updated++;
                }
            }
        }
        if (updated > 0) {
            refreshNow(false);
        }
        return updated;
    }

    /**
     * Applies a reconciled permission state ONLY if {@code expectedRevision} still matches and the
     * task has NOT already reached terminal {@code STARTED}. Prevents stale async queries from
     * regressing an already-started plugin back to waiting/disabled.
     */
    public boolean applyReconciledStateIfCurrent(
            String taskId,
            long expectedRevision,
            DownloadTaskSnapshot.PermissionAuthState nextState,
            String detail,
            String rowMessageOverride) {
        synchronized (stateLock) {
            TaskMeta m = taskMeta.get(taskId);
            if (m == null || m.removed) return false;
            if (m.permissionState == DownloadTaskSnapshot.PermissionAuthState.STARTED
                    && nextState != DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                return false;
            }
            if (expectedRevision >= 0L && m.permissionRevision != expectedRevision) {
                return false;
            }
            m.permissionState = nextState;
            m.permissionDetail = detail == null ? "" : detail;
            m.permissionRevision++;
            ModRow row = rowById.get(taskId);
            if (row != null && rowMessageOverride != null) {
                row.mutate(r -> {
                    if (nextState == DownloadTaskSnapshot.PermissionAuthState.STARTED) {
                        r.status = ModRow.Status.INSTALLED;
                        r.percent = 100;
                        r.error = null;
                    }
                    r.message = rowMessageOverride;
                });
                sourceDetails.put(row, detail == null ? rowMessageOverride : detail);
            }
            return true;
        }
    }

    public long permissionRevisionFor(String taskId) {
        synchronized (stateLock) {
            TaskMeta m = taskMeta.get(taskId);
            return m != null ? m.permissionRevision : -1L;
        }
    }

    public boolean hasPendingPermissionTasks() {
        synchronized (stateLock) {
            for (TaskMeta m : taskMeta.values()) {
                if (!m.removed && (m.permissionState == DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION
                        || m.permissionState == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING
                        || m.permissionState == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZED)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Removes a finished/cancelled/failed task from the visible list without
     * cancelling unrelated tasks.
     */
    public boolean removeTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return false;
        }
        boolean removedAny = false;
        synchronized (stateLock) {
            ModRow row = rowById.remove(taskId);
            if (row == null) {
                row = findInSourceLocked(taskId);
            }
            if (row != null) {
                removedAny = sourceTasks.remove(row);
                sourceDetails.remove(row);
            }
            TaskMeta meta = taskMeta.computeIfAbsent(taskId, k -> new TaskMeta(nanoClock));
            meta.removed = true;
            meta.removedGeneration = meta.generation;
            meta.lastSnapshot = null;
            meta.resetSpeed();
        }
        if (removedAny) {
            refreshNow(false);
        }
        return removedAny;
    }

    /** Forces an immediate synchronized snapshot refresh and publishes if changed. */
    public void refreshNow(boolean silentIfNoObservers) {
        DownloadManagerState next;
        boolean changed;
        synchronized (stateLock) {
            next = buildSnapshotLocked();
            changed = !next.sameTasks(currentState);
            if (changed) {
                currentState = next;
                lastPublishAtMs = System.currentTimeMillis();
                pendingThrottledFlush = false;
            }
        }
        ensureSyncSchedulerState();
        if (changed && (!silentIfNoObservers || !observers.isEmpty())) {
            publishToObservers(next);
        }
    }

    /** Stops the internal UI-sync polling scheduler (NEVER cancels background downloads). */
    public void stopSyncScheduler() {
        synchronized (stateLock) {
            if (syncTask != null) {
                syncTask.cancel(false);
                syncTask = null;
            }
            if (syncScheduler != null) {
                syncScheduler.shutdownNow();
                syncScheduler = null;
            }
        }
    }

    private DownloadManagerState refreshAndReturn() {
        synchronized (stateLock) {
            DownloadManagerState next = buildSnapshotLocked();
            if (!next.sameTasks(currentState)) {
                currentState = next;
            }
            return currentState;
        }
    }

    private void requestRefresh(boolean immediate) {
        long now = System.currentTimeMillis();
        boolean shouldPublishNow;
        synchronized (stateLock) {
            if (immediate || progressThrottleMs == 0L || (now - lastPublishAtMs) >= progressThrottleMs) {
                shouldPublishNow = true;
                pendingThrottledFlush = false;
            } else {
                shouldPublishNow = false;
                pendingThrottledFlush = true;
                coalescedEvents.incrementAndGet();
            }
        }
        if (shouldPublishNow) {
            refreshNow(false);
        } else {
            ensureSyncSchedulerState();
        }
    }

    private DownloadManagerState buildSnapshotLocked() {
        long now = System.currentTimeMillis();
        List<ModRow> copy = new ArrayList<>(sourceTasks);
        // Deduplicate by mod.id, preserving most recent entry
        Map<String, ModRow> dedup = new LinkedHashMap<>();
        for (ModRow row : copy) {
            if (row == null || row.mod == null || row.mod.id == null) {
                continue;
            }
            dedup.putIfAbsent(row.mod.id, row);
        }
        rowById.clear();
        rowById.putAll(dedup);

        List<ModRow> ordered = new ArrayList<>(dedup.values());
        ordered.sort((left, right) -> Long.compare(
                sourceStartedAt.getOrDefault(right.mod.id, 0L),
                sourceStartedAt.getOrDefault(left.mod.id, 0L)));

        long nowNanos = nanoClock.getAsLong();
        List<DownloadTaskSnapshot> snapshots = new ArrayList<>(ordered.size());
        for (ModRow row : ordered) {
            String id = row.mod.id;
            TaskMeta meta = taskMeta.computeIfAbsent(id, k -> new TaskMeta(nanoClock));
            ModRow.StateSnapshot live = row.liveSnapshot();
            ModRow.Status st = live.status() != null ? live.status() : ModRow.Status.UNKNOWN;

            // Detect genuine new download attempt after terminal state
            if (meta.terminalLocked && st == ModRow.Status.DOWNLOADING && meta.lastStatus != ModRow.Status.DOWNLOADING) {
                // Only unlock if row was genuinely reset by service (error cleared & not cancelling)
                if (live.error() == null && !meta.cancelling) {
                    meta.generation++;
                    meta.terminalLocked = false;
                    meta.removed = false;
                    meta.resetSpeed();
                }
            }
            if (DownloadTaskSnapshot.isTerminalStatus(st)) {
                meta.terminalLocked = true;
                meta.cancelling = false;
                meta.resetSpeed();
            }
            meta.lastStatus = st;

            boolean useTracked = false;
            double trackedSpeed = -1.0;
            boolean speedReady = false;
            if (st == ModRow.Status.DOWNLOADING && !meta.cancelling) {
                long liveDone = Math.max(0L, live.done());
                if (liveDone != meta.lastTrackedDone && (liveDone > 0L || meta.speedTracker.hasSamples())) {
                    meta.speedTracker.recordBytes(liveDone, nowNanos);
                    meta.lastTrackedDone = liveDone;
                }
                if (meta.speedTracker.hasSamples()) {
                    useTracked = true;
                    trackedSpeed = meta.speedTracker.currentBytesPerSecond(nowNanos);
                    speedReady = trackedSpeed >= 0.0;
                }
            }

            long started = sourceStartedAt.getOrDefault(id, 0L);
            String detail = sourceDetails.get(row);
            DownloadTaskSnapshot candidate = DownloadTaskSnapshot.fromModRow(
                    row, meta.generation, detail, started, meta.cancelling, now,
                    useTracked, trackedSpeed, speedReady);
            if (meta.permissionState != DownloadTaskSnapshot.PermissionAuthState.NONE) {
                String overrideLabel = switch (meta.permissionState) {
                    case WAITING_PERMISSION -> "等待权限授权";
                    case AUTHORIZING -> "正在授权";
                    case AUTHORIZED -> "已授权，正在启用";
                    case STARTED -> "已安装 · 已启用";
                    case FAILED -> "启动失败";
                    default -> candidate.statusLabel();
                };
                String overrideMeta = (meta.permissionDetail != null && !meta.permissionDetail.isBlank())
                        ? meta.permissionDetail : candidate.metaText();
                candidate = candidate.withPermissionState(
                        meta.realPluginId, meta.permissionState, meta.permissionDetail,
                        overrideLabel, overrideMeta);
            }

            // Reuse previous immutable snapshot instance if visible fields are unchanged
            if (meta.lastSnapshot != null && candidate.sameContent(meta.lastSnapshot)) {
                snapshots.add(meta.lastSnapshot);
            } else {
                meta.lastSnapshot = candidate;
                snapshots.add(candidate);
            }
        }
        return DownloadManagerState.of(snapshots, now);
    }

    private ModRow findInSourceLocked(String taskId) {
        for (ModRow row : sourceTasks) {
            if (row != null && row.mod != null && taskId.equals(row.mod.id)) {
                return row;
            }
        }
        return null;
    }

    private void publishToObservers(DownloadManagerState state) {
        if (observers.isEmpty()) {
            return;
        }
        publishedEvents.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<DownloadManagerState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void ensureSyncSchedulerState() {
        synchronized (stateLock) {
            boolean needTick = !observers.isEmpty()
                    && (currentState.activeCount() > 0 || pendingThrottledFlush || hasPendingPermissionTasks());
            if (needTick && syncTask == null) {
                if (syncScheduler == null || syncScheduler.isShutdown()) {
                    syncScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "spw-download-ui-sync");
                        t.setDaemon(true);
                        return t;
                    });
                }
                long period = Math.max(50L, progressThrottleMs > 0 ? progressThrottleMs : 150L);
                syncTask = syncScheduler.scheduleAtFixedRate(() -> {
                    try {
                        long now = System.currentTimeMillis();
                        if (hasPendingPermissionTasks()
                                && (now - lastPassivePermissionPollMs) >= PERMISSION_POLL_INTERVAL_MS) {
                            lastPassivePermissionPollMs = now;
                            reconcilePermissionStates(false);
                        }
                        refreshNow(true);
                    } catch (RuntimeException ignored) {
                    }
                }, period, period, TimeUnit.MILLISECONDS);
            } else if (!needTick && syncTask != null) {
                syncTask.cancel(false);
                syncTask = null;
            }
        }
    }
}
