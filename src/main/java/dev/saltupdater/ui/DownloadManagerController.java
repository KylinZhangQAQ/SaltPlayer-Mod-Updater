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

        TaskMeta(LongSupplier nanoClock) {
            this.speedTracker = new DownloadSpeedTracker(nanoClock);
        }

        void resetSpeed() {
            speedTracker.reset();
            lastTrackedDone = -1L;
        }
    }

    private final List<ModRow> sourceTasks;
    private final Map<ModRow, String> sourceDetails;
    private final Map<String, Long> sourceStartedAt;
    private final Consumer<ModRow> cancelAction;
    private final UiDispatcher uiDispatcher;
    private final long progressThrottleMs;
    private final LongSupplier nanoClock;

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
                    && (currentState.activeCount() > 0 || pendingThrottledFlush);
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
