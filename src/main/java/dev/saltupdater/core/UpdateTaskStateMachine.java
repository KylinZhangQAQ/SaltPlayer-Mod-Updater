package dev.saltupdater.core;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Explicit, validated lifecycle state machine for plugin update tasks.
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Every update task gets a globally unique {@code updateId} ({@code UPD-1}, {@code UPD-2}, ...).</li>
 *   <li>Every state transition is validated against {@link #ALLOWED_TRANSITIONS}; illegal transitions
 *       are rejected and logged without corrupting live state.</li>
 *   <li>Every terminal state ({@code COMPLETED}, {@code FAILED}, {@code CANCELLED}, {@code TIMED_OUT})
 *       is immutable once reached and permits subsequent re-submission for the same plugin.</li>
 *   <li>Emits uniform structured diagnostics logs containing {@code updateId}, {@code pluginId},
 *       previous/new stage, thread, timestamp, elapsed time, and optional exception stack trace.</li>
 * </ul>
 */
public final class UpdateTaskStateMachine {
    public enum Stage {
        IDLE(false),
        QUEUED(false),
        DOWNLOADING(false),
        VERIFYING(false),
        READY_TO_INSTALL(false),
        INSTALLING(false),
        WAITING_FOR_RESTART(false),
        RESTARTING(false),
        COMPLETED(true),
        FAILED(true),
        CANCELLED(true),
        TIMED_OUT(true);

        private final boolean terminal;

        Stage(boolean terminal) {
            this.terminal = terminal;
        }

        public boolean isTerminal() {
            return terminal;
        }
    }

    private static final AtomicLong SEQ = new AtomicLong(0L);
    private static final Map<Stage, Set<Stage>> ALLOWED_TRANSITIONS = buildTransitions();

    private static Map<Stage, Set<Stage>> buildTransitions() {
        Map<Stage, Set<Stage>> m = new EnumMap<>(Stage.class);
        m.put(Stage.IDLE, EnumSet.of(
                Stage.QUEUED, Stage.DOWNLOADING, Stage.VERIFYING, Stage.READY_TO_INSTALL,
                Stage.INSTALLING, Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.QUEUED, EnumSet.of(
                Stage.DOWNLOADING, Stage.VERIFYING, Stage.READY_TO_INSTALL,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.DOWNLOADING, EnumSet.of(
                Stage.VERIFYING, Stage.READY_TO_INSTALL,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.VERIFYING, EnumSet.of(
                Stage.READY_TO_INSTALL, Stage.INSTALLING,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.READY_TO_INSTALL, EnumSet.of(
                Stage.INSTALLING, Stage.COMPLETED,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.INSTALLING, EnumSet.of(
                Stage.WAITING_FOR_RESTART, Stage.RESTARTING, Stage.COMPLETED,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.WAITING_FOR_RESTART, EnumSet.of(
                Stage.RESTARTING, Stage.COMPLETED,
                Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        m.put(Stage.RESTARTING, EnumSet.of(
                Stage.COMPLETED, Stage.FAILED, Stage.CANCELLED, Stage.TIMED_OUT));
        // Terminal states cannot transition further; a new task must be created.
        m.put(Stage.COMPLETED, EnumSet.noneOf(Stage.class));
        m.put(Stage.FAILED, EnumSet.noneOf(Stage.class));
        m.put(Stage.CANCELLED, EnumSet.noneOf(Stage.class));
        m.put(Stage.TIMED_OUT, EnumSet.noneOf(Stage.class));
        return m;
    }

    public record Snapshot(
            String updateId,
            String pluginId,
            Stage previousStage,
            Stage stage,
            long createdAtMs,
            long lastUpdatedAtMs,
            String message,
            UpdateError error
    ) {
        public boolean isTerminal() {
            return stage.isTerminal();
        }

        public long elapsedMs() {
            return Math.max(0L, lastUpdatedAtMs - createdAtMs);
        }
    }

    private final Object lock = new Object();
    private final String updateId;
    private final String pluginId;
    private final long createdAtMs;
    private Stage previousStage = Stage.IDLE;
    private Stage stage = Stage.IDLE;
    private long lastUpdatedAtMs;
    private String message = "";
    private UpdateError error;

    public UpdateTaskStateMachine(String pluginId) {
        this.updateId = "UPD-" + SEQ.incrementAndGet();
        this.pluginId = (pluginId == null || pluginId.isBlank()) ? "unknown" : pluginId;
        this.createdAtMs = System.currentTimeMillis();
        this.lastUpdatedAtMs = this.createdAtMs;
        logEvent("UPDATE_CREATED", Stage.IDLE, Stage.IDLE, "created", null);
    }

    public String updateId() {
        return updateId;
    }

    public String pluginId() {
        return pluginId;
    }

    public long createdAtMs() {
        return createdAtMs;
    }

    public Stage stage() {
        synchronized (lock) {
            return stage;
        }
    }

    public boolean isTerminal() {
        synchronized (lock) {
            return stage.isTerminal();
        }
    }

    public Snapshot snapshot() {
        synchronized (lock) {
            return new Snapshot(updateId, pluginId, previousStage, stage, createdAtMs, lastUpdatedAtMs, message, error);
        }
    }

    /**
     * Attempts a validated state transition. Returns {@code true} if applied, or {@code false}
     * (and logs a warning) if the transition is illegal or the task is already terminal.
     */
    public boolean transition(Stage next, String eventName, String detail) {
        return transition(next, eventName, detail, null, null);
    }

    public boolean transition(Stage next, String eventName, String detail, UpdateError updateError, Throwable cause) {
        if (next == null) {
            return false;
        }
        Stage prev;
        long now = System.currentTimeMillis();
        synchronized (lock) {
            prev = this.stage;
            Set<Stage> allowed = ALLOWED_TRANSITIONS.get(prev);
            if (allowed == null || !allowed.contains(next)) {
                Log.warn("[UPDATE] event=ILLEGAL_TRANSITION updateId=" + updateId
                        + " pluginId=" + pluginId
                        + " stage=" + prev + "->" + next
                        + " reqEvent=" + safe(eventName)
                        + " thread=" + Thread.currentThread().getName()
                        + " ts=" + now
                        + " elapsedMs=" + Math.max(0L, now - createdAtMs));
                return false;
            }
            this.previousStage = prev;
            this.stage = next;
            this.lastUpdatedAtMs = now;
            if (detail != null) {
                this.message = detail;
            }
            if (updateError != null) {
                this.error = updateError;
            }
        }
        logEvent(eventName, prev, next, detail, cause);
        return true;
    }

    /** Logs a milestone event within the current stage (e.g. INSTALL_LOCK_ACQUIRED, UPDATE_CLEANED). */
    public void recordEvent(String eventName, String detail, Throwable cause) {
        Stage cur;
        synchronized (lock) {
            cur = this.stage;
            this.lastUpdatedAtMs = System.currentTimeMillis();
        }
        logEvent(eventName, cur, cur, detail, cause);
    }

    public static boolean isAllowedTransition(Stage from, Stage to) {
        if (from == null || to == null) return false;
        Set<Stage> allowed = ALLOWED_TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    private void logEvent(String eventName, Stage prev, Stage next, String detail, Throwable cause) {
        long now = System.currentTimeMillis();
        long elapsed = Math.max(0L, now - createdAtMs);
        String line = "[UPDATE] event=" + safe(eventName)
                + " updateId=" + updateId
                + " pluginId=" + pluginId
                + " stage=" + prev + "->" + next
                + " thread=" + Thread.currentThread().getName()
                + " ts=" + now
                + " elapsedMs=" + elapsed
                + (detail != null && !detail.isBlank() ? " detail=" + detail : "");
        if (cause != null) {
            Log.error(line, cause);
        } else if (next == Stage.FAILED || next == Stage.TIMED_OUT) {
            Log.warn(line);
        } else {
            Log.info(line);
        }
    }

    private static String safe(String value) {
        return (value == null || value.isBlank()) ? "UNKNOWN" : value;
    }
}
