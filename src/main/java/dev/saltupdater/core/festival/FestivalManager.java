package dev.saltupdater.core.festival;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.Settings;

import java.awt.Window;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Single long-lived coordinator for the Festival Easter Egg system.
 *
 * <p>Owned once by {@link dev.saltupdater.ui.ProductionWindowCoordinator} and disposed cleanly
 * on plugin shutdown. Guarantees:</p>
 * <ul>
 *   <li>Daily check scheduled for exact next local midnight (+2s) — never polls per second/minute.</li>
 *   <li>Low-frequency 5-minute wall-clock / timezone drift watchdog detects Windows sleep-resume,
 *       system clock jumps, and timezone changes automatically even when the window stays open.</li>
 *   <li>Immediate re-check on startup, window open, and window activation/focus.</li>
 *   <li>Once-per-year per-festival deduplication via {@link FestivalShownStore} ({@code festivalId:year}).</li>
 *   <li>Queued sequential presentation when multiple festivals land on the same date (never stacks multiple popups).</li>
 *   <li>Defers presentation safely if main window is not yet ready, and aborts cleanly if closing/disposed.</li>
 * </ul>
 */
public final class FestivalManager implements AutoCloseable {
    public interface CardPresenter {
        /**
         * Displays the festival greeting card for {@code festival} on {@code owner}.
         * Must invoke {@code onDismissed} when the user closes the card.
         * Returns {@code true} if the card was actually opened.
         */
        boolean showCard(Window owner, FestivalDefinition festival, LocalDate date, Runnable onDismissed);
    }

    private static final long MIDNIGHT_BUFFER_MS = 2_000L;
    private static final long WATCHDOG_PERIOD_MS = 5L * 60L * 1000L; // 5 minutes, low-frequency
    private static final long WALL_DRIFT_THRESHOLD_MS = 60_000L;

    private final FestivalShownStore shownStore;
    private final BooleanSupplier enabledSupplier;
    private final CardPresenter presenter;
    private final Supplier<Clock> clockSupplier;
    private final Predicate<Window> ownerReadyPredicate;
    private final boolean backgroundSchedulingEnabled;

    private final Object lock = new Object();
    private final Deque<PendingEntry> pendingQueue = new ArrayDeque<>();
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> midnightTask;
    private ScheduledFuture<?> watchdogTask;

    private volatile boolean closed = false;
    private volatile Window readyOwner = null;
    private volatile BooleanSupplier externalCardShowingSupplier = () -> false;
    private volatile Runnable onQueueIdleCallback = null;
    private volatile Runnable onSharedScheduleTickHook = null;
    private volatile Supplier<Settings.SmallYearRegion> smallYearRegionSupplier = () -> Settings.SmallYearRegion.SOUTHERN;
    private boolean cardCurrentlyShowing = false;
    private String activeFestivalKey = null;

    private LocalDate lastCheckedDate;
    private ZoneId lastCheckedZone;
    private long lastWallMs;
    private long lastMonoNs;

    private record PendingEntry(FestivalDefinition festival, LocalDate date) {
        String key() {
            return festival.dedupKey(date.getYear());
        }
    }

    /**
     * Default owner-readiness guard: a greeting card may ONLY auto-present when the Plugin Center
     * main window is actually visible, foreground/active, and not minimized — never during silent
     * player startup, background midnight ticks, or while the user is working in another app.
     */
    public static boolean isOwnerForegroundReady(Window w) {
        if (w == null || !w.isDisplayable() || !w.isShowing() || !w.isActive()) {
            return false;
        }
        if (w instanceof java.awt.Frame f) {
            return (f.getExtendedState() & java.awt.Frame.ICONIFIED) == 0;
        }
        return true;
    }

    public FestivalManager(
            FestivalShownStore shownStore,
            BooleanSupplier enabledSupplier,
            CardPresenter presenter) {
        this(shownStore, enabledSupplier, presenter, Clock::systemDefaultZone,
                FestivalManager::isOwnerForegroundReady, true);
    }

    /** Testable constructor with injectable clock supplier, owner-readiness predicate, and optional background scheduler. */
    public FestivalManager(
            FestivalShownStore shownStore,
            BooleanSupplier enabledSupplier,
            CardPresenter presenter,
            Supplier<Clock> clockSupplier,
            Predicate<Window> ownerReadyPredicate,
            boolean backgroundSchedulingEnabled) {
        this.shownStore = Objects.requireNonNull(shownStore, "shownStore");
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.presenter = Objects.requireNonNull(presenter, "presenter");
        this.clockSupplier = Objects.requireNonNull(clockSupplier, "clockSupplier");
        this.ownerReadyPredicate = ownerReadyPredicate != null ? ownerReadyPredicate : (w -> w != null && w.isDisplayable());
        this.backgroundSchedulingEnabled = backgroundSchedulingEnabled;

        Clock c = clockSupplier.get();
        this.lastCheckedDate = LocalDate.now(c);
        this.lastCheckedZone = c.getZone();
        this.lastWallMs = c.millis();
        this.lastMonoNs = System.nanoTime();

        if (backgroundSchedulingEnabled) {
            this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "spw-festival-scheduler");
                t.setDaemon(true);
                return t;
            });
            scheduleNextMidnightLocked();
            this.watchdogTask = scheduler.scheduleAtFixedRate(
                    this::onWatchdogTick,
                    WATCHDOG_PERIOD_MS,
                    WATCHDOG_PERIOD_MS,
                    TimeUnit.MILLISECONDS
            );
        } else {
            this.scheduler = null;
        }
    }

    public void setSmallYearRegionSupplier(Supplier<Settings.SmallYearRegion> supplier) {
        this.smallYearRegionSupplier = supplier != null ? supplier : () -> Settings.SmallYearRegion.SOUTHERN;
    }

    public void setExternalCardShowingSupplier(BooleanSupplier supplier) {
        this.externalCardShowingSupplier = supplier != null ? supplier : () -> false;
    }

    public void setOnQueueIdleCallback(Runnable callback) {
        this.onQueueIdleCallback = callback;
    }

    public void setOnSharedScheduleTickHook(Runnable hook) {
        this.onSharedScheduleTickHook = hook;
    }

    public void onExternalCardIdle() {
        if (closed) return;
        checkDateAndTrigger("queue-after-external");
    }

    /** Called when the main window is created/visible/activated and ready to own a greeting card. */
    public void onMainWindowReady(Window owner) {
        if (closed) return;
        synchronized (lock) {
            if (closed) return;
            this.readyOwner = owner;
        }
        checkDateAndTrigger("window-ready");
    }

    /** Called when the main window is closed or hidden so cards are never opened onto a dead window. */
    public void onMainWindowClosed(Window owner) {
        synchronized (lock) {
            if (owner == null || this.readyOwner == owner) {
                this.readyOwner = null;
            }
        }
    }

    /** Called when settings change (e.g. user toggles festival easter eggs on/off). */
    public void onSettingsChanged() {
        if (closed) return;
        if (!enabledSupplier.getAsBoolean()) {
            synchronized (lock) {
                pendingQueue.clear();
            }
        } else {
            checkDateAndTrigger("settings-enabled");
        }
    }

    /**
     * Explicit check entrypoint — invoked on startup, window ready, window activation,
     * midnight timer fire, sleep/resume wake, or system clock/timezone change.
     */
    public void checkDateAndTrigger(String reason) {
        if (closed) return;
        if (!enabledSupplier.getAsBoolean()) {
            synchronized (lock) {
                pendingQueue.clear();
            }
            return;
        }

        Clock c = clockSupplier.get();
        LocalDate today = LocalDate.now(c);
        ZoneId zone = c.getZone();

        Settings.SmallYearRegion region = smallYearRegionSupplier.get();
        List<FestivalDefinition> hits = FestivalCatalog.matchDate(today, region);
        PendingEntry toShow = null;
        Window ownerToUse = null;

        synchronized (lock) {
            if (closed) return;
            boolean dateOrZoneChanged = !today.equals(lastCheckedDate) || !zone.equals(lastCheckedZone);
            lastCheckedDate = today;
            lastCheckedZone = zone;
            lastWallMs = c.millis();
            lastMonoNs = System.nanoTime();

            if (dateOrZoneChanged && backgroundSchedulingEnabled) {
                scheduleNextMidnightLocked();
            }

            // Drop stale pending items from previous dates
            pendingQueue.removeIf(e -> !e.date().equals(today));

            for (FestivalDefinition def : hits) {
                int year = today.getYear();
                String key = def.dedupKey(year);
                if (shownStore.hasShown(def.festivalId(), year)) continue;
                if (key.equals(activeFestivalKey)) continue;
                boolean alreadyQueued = pendingQueue.stream().anyMatch(e -> e.key().equals(key));
                if (!alreadyQueued) {
                    pendingQueue.addLast(new PendingEntry(def, today));
                }
            }

            if (!cardCurrentlyShowing
                    && !externalCardShowingSupplier.getAsBoolean()
                    && !pendingQueue.isEmpty()
                    && isOwnerReadyLocked()) {
                toShow = pendingQueue.pollFirst();
                ownerToUse = readyOwner;
                cardCurrentlyShowing = true;
                activeFestivalKey = toShow.key();
            }
        }

        if (toShow != null) {
            presentEntry(ownerToUse, toShow, reason);
        }
    }

    /** Computes exact milliseconds until next local midnight + 2s using the active clock. */
    public long computeDelayToNextMidnightMs() {
        Clock c = clockSupplier.get();
        ZonedDateTime now = ZonedDateTime.now(c);
        ZonedDateTime nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone());
        long ms = Duration.between(now, nextMidnight).toMillis();
        return Math.max(1_000L, ms + MIDNIGHT_BUFFER_MS);
    }

    /** Exposed for tests: checks wall-clock drift / date / timezone change. */
    public void onWatchdogTick() {
        if (closed) return;
        Clock c = clockSupplier.get();
        LocalDate nowDate = LocalDate.now(c);
        ZoneId nowZone = c.getZone();
        long nowWall = c.millis();
        long nowMono = System.nanoTime();

        if (!enabledSupplier.getAsBoolean()) {
            boolean driftOrDateChange;
            synchronized (lock) {
                long wallDelta = nowWall - lastWallMs;
                long monoDelta = (nowMono - lastMonoNs) / 1_000_000L;
                boolean wallDrift = Math.abs(wallDelta - monoDelta) > WALL_DRIFT_THRESHOLD_MS;
                boolean dateChanged = !nowDate.equals(lastCheckedDate);
                boolean zoneChanged = !nowZone.equals(lastCheckedZone);
                driftOrDateChange = dateChanged || zoneChanged || wallDrift;
                pendingQueue.clear();
                lastCheckedDate = nowDate;
                lastCheckedZone = nowZone;
                lastWallMs = nowWall;
                lastMonoNs = nowMono;
            }
            if (driftOrDateChange) {
                notifySharedScheduleTickHook();
            }
            return;
        }

        boolean shouldCheck;
        synchronized (lock) {
            long wallDelta = nowWall - lastWallMs;
            long monoDelta = (nowMono - lastMonoNs) / 1_000_000L;
            boolean wallDrift = Math.abs(wallDelta - monoDelta) > WALL_DRIFT_THRESHOLD_MS;
            boolean dateChanged = !nowDate.equals(lastCheckedDate);
            boolean zoneChanged = !nowZone.equals(lastCheckedZone);
            shouldCheck = dateChanged || zoneChanged || wallDrift;
            if (!shouldCheck) {
                lastWallMs = nowWall;
                lastMonoNs = nowMono;
            }
        }
        if (shouldCheck) {
            Log.info("FestivalManager 检测到跨日/休眠唤醒/时钟或时区变化，重新检查节日日期");
            checkDateAndTrigger("watchdog-date-or-resume");
            notifySharedScheduleTickHook();
        }
    }

    public int pendingCount() {
        synchronized (lock) {
            return pendingQueue.size();
        }
    }

    public boolean isShowingCard() {
        synchronized (lock) {
            return cardCurrentlyShowing;
        }
    }

    private void presentEntry(Window owner, PendingEntry entry, String reason) {
        boolean opened = false;
        try {
            Log.info("FestivalManager 触发节日彩蛋: id=" + entry.festival().festivalId()
                    + " date=" + entry.date() + " reason=" + reason);
            opened = presenter.showCard(owner, entry.festival(), entry.date(), () -> onCardDismissed(entry));
        } catch (Throwable ex) {
            Log.warn("展示节日祝福卡片失败: " + ex.getMessage());
            opened = false;
        }
        if (!opened) {
            synchronized (lock) {
                cardCurrentlyShowing = false;
                activeFestivalKey = null;
                if (!closed && !shownStore.hasShown(entry.festival().festivalId(), entry.date().getYear())) {
                    pendingQueue.addFirst(entry);
                }
            }
        }
    }

    private void onCardDismissed(PendingEntry entry) {
        shownStore.markShown(entry.festival().festivalId(), entry.date().getYear());
        PendingEntry next = null;
        Window ownerToUse = null;
        boolean becameIdle = false;
        synchronized (lock) {
            cardCurrentlyShowing = false;
            activeFestivalKey = null;
            if (!closed
                    && enabledSupplier.getAsBoolean()
                    && !externalCardShowingSupplier.getAsBoolean()
                    && !pendingQueue.isEmpty()
                    && isOwnerReadyLocked()) {
                next = pendingQueue.pollFirst();
                ownerToUse = readyOwner;
                cardCurrentlyShowing = true;
                activeFestivalKey = next.key();
            } else {
                becameIdle = true;
            }
        }
        if (next != null) {
            presentEntry(ownerToUse, next, "queue-next");
        } else if (becameIdle) {
            Runnable cb = onQueueIdleCallback;
            if (cb != null) {
                try { cb.run(); } catch (RuntimeException ignored) {}
            }
        }
    }

    private void notifySharedScheduleTickHook() {
        Runnable hook = onSharedScheduleTickHook;
        if (hook != null && !closed) {
            try { hook.run(); } catch (RuntimeException ignored) {}
        }
    }

    private boolean isOwnerReadyLocked() {
        return !closed && ownerReadyPredicate.test(readyOwner);
    }

    private void scheduleNextMidnightLocked() {
        if (scheduler == null || closed) return;
        if (midnightTask != null) {
            midnightTask.cancel(false);
        }
        long delayMs = computeDelayToNextMidnightMs();
        midnightTask = scheduler.schedule(() -> {
            if (!closed) {
                checkDateAndTrigger("midnight-timer");
                notifySharedScheduleTickHook();
                synchronized (lock) {
                    scheduleNextMidnightLocked();
                }
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        closed = true;
        synchronized (lock) {
            readyOwner = null;
            pendingQueue.clear();
            cardCurrentlyShowing = false;
            activeFestivalKey = null;
            if (midnightTask != null) {
                midnightTask.cancel(false);
                midnightTask = null;
            }
            if (watchdogTask != null) {
                watchdogTask.cancel(false);
                watchdogTask = null;
            }
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
