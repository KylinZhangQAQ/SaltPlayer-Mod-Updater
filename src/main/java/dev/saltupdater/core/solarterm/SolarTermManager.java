package dev.saltupdater.core.solarterm;

import dev.saltupdater.core.Log;

import java.awt.Window;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Independent coordinator for the 24 Chinese Solar Terms (二十四节气).
 *
 * <p>Designed to plug into {@link dev.saltupdater.core.festival.FestivalManager}'s
 * existing single background scheduler (zero duplicate threads, zero high-frequency
 * polling) while maintaining completely separate settings, Beijing-time astronomical
 * date matching, and {@code solar-term-shown.json} deduplication.</p>
 *
 * <p>Coordinates cleanly with {@code FestivalManager} via {@code externalCardShowingSupplier}
 * and {@code onQueueIdleCallback} so when a festival and a solar term land on the exact
 * same date, they present sequentially without stacking or racing for the card window.</p>
 */
public final class SolarTermManager implements AutoCloseable {
    public interface CardPresenter {
        boolean showCard(
                Window owner,
                SolarTermDefinition solarTerm,
                LocalDate beijingDate,
                ZonedDateTime beijingDateTime,
                Runnable onDismissed
        );
    }

    private final SolarTermShownStore shownStore;
    private final BooleanSupplier enabledSupplier;
    private final CardPresenter presenter;
    private final Supplier<Clock> clockSupplier;
    private final Predicate<Window> ownerReadyPredicate;
    private final BooleanSupplier externalCardShowingSupplier;

    private final Object lock = new Object();
    private final Deque<PendingEntry> pendingQueue = new ArrayDeque<>();

    private volatile boolean closed = false;
    private volatile Window readyOwner = null;
    private volatile Runnable onQueueIdleCallback = null;
    private volatile Predicate<LocalDate> qingmingCoveredByFestivalPredicate = d -> false;
    private boolean cardCurrentlyShowing = false;
    private String activeSolarTermKey = null;

    private record PendingEntry(SolarTermDefinition solarTerm, LocalDate beijingDate, ZonedDateTime beijingDateTime) {
        String key() {
            return solarTerm.dedupKey(beijingDate.getYear());
        }
    }

    public SolarTermManager(
            SolarTermShownStore shownStore,
            BooleanSupplier enabledSupplier,
            CardPresenter presenter,
            BooleanSupplier externalCardShowingSupplier) {
        this(shownStore, enabledSupplier, presenter, Clock::systemDefaultZone,
                dev.saltupdater.core.festival.FestivalManager::isOwnerForegroundReady,
                externalCardShowingSupplier);
    }

    public SolarTermManager(
            SolarTermShownStore shownStore,
            BooleanSupplier enabledSupplier,
            CardPresenter presenter,
            Supplier<Clock> clockSupplier,
            Predicate<Window> ownerReadyPredicate,
            BooleanSupplier externalCardShowingSupplier) {
        this.shownStore = Objects.requireNonNull(shownStore, "shownStore");
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.presenter = Objects.requireNonNull(presenter, "presenter");
        this.clockSupplier = Objects.requireNonNull(clockSupplier, "clockSupplier");
        this.ownerReadyPredicate = ownerReadyPredicate != null ? ownerReadyPredicate : (w -> w != null && w.isDisplayable());
        this.externalCardShowingSupplier = externalCardShowingSupplier != null ? externalCardShowingSupplier : () -> false;
    }

    public void setOnQueueIdleCallback(Runnable callback) {
        this.onQueueIdleCallback = callback;
    }

    /**
     * Coordinates Qingming Festival &amp; Qingming Solar Term on the exact same date:
     * when the Festival system is enabled and handles Qingming Day auto-display,
     * SolarTermManager skips auto-popping a duplicate Qingming card on that date
     * without writing to {@code solar-term-shown.json} or affecting manual preview.
     */
    public void setQingmingCoveredByFestivalPredicate(Predicate<LocalDate> predicate) {
        this.qingmingCoveredByFestivalPredicate = predicate != null ? predicate : (d -> false);
    }

    public void onMainWindowReady(Window owner) {
        if (closed) return;
        synchronized (lock) {
            if (closed) return;
            this.readyOwner = owner;
        }
        checkDateAndTrigger("window-ready");
    }

    public void onMainWindowClosed(Window owner) {
        synchronized (lock) {
            if (owner == null || this.readyOwner == owner) {
                this.readyOwner = null;
            }
        }
    }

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

    /** Called by the shared coordinator whenever another theme card finishes and closes. */
    public void onExternalCardIdle() {
        if (closed) return;
        checkDateAndTrigger("queue-after-festival");
    }

    /**
     * Checks today's Beijing-time date ({@code Asia/Shanghai}) against all 24 solar terms
     * and queues/presents any unshown hit.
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
        LocalDate beijingToday = SolarTermCalculator.beijingToday(c);
        List<SolarTermDefinition> hits = SolarTermCatalog.matchBeijingDate(beijingToday);

        PendingEntry toShow = null;
        Window ownerToUse = null;

        synchronized (lock) {
            if (closed) return;
            pendingQueue.removeIf(e -> !e.beijingDate().equals(beijingToday));

            for (SolarTermDefinition def : hits) {
                if ("qingming".equals(def.solarTermId()) && qingmingCoveredByFestivalPredicate.test(beijingToday)) {
                    continue;
                }
                int year = beijingToday.getYear();
                String key = def.dedupKey(year);
                if (shownStore.hasShown(def.solarTermId(), year)) continue;
                if (key.equals(activeSolarTermKey)) continue;
                boolean alreadyQueued = pendingQueue.stream().anyMatch(e -> e.key().equals(key));
                if (!alreadyQueued) {
                    ZonedDateTime zdt = SolarTermCalculator.beijingDateTimeOf(year, def);
                    pendingQueue.addLast(new PendingEntry(def, beijingToday, zdt));
                }
            }

            if (!cardCurrentlyShowing
                    && !externalCardShowingSupplier.getAsBoolean()
                    && !pendingQueue.isEmpty()
                    && isOwnerReadyLocked()) {
                toShow = pendingQueue.pollFirst();
                ownerToUse = readyOwner;
                cardCurrentlyShowing = true;
                activeSolarTermKey = toShow.key();
            }
        }

        if (toShow != null) {
            presentEntry(ownerToUse, toShow, reason);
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
            Log.info("SolarTermManager 触发节气彩蛋: id=" + entry.solarTerm().solarTermId()
                    + " beijingDate=" + entry.beijingDate() + " reason=" + reason);
            opened = presenter.showCard(
                    owner,
                    entry.solarTerm(),
                    entry.beijingDate(),
                    entry.beijingDateTime(),
                    () -> onCardDismissed(entry)
            );
        } catch (Throwable ex) {
            Log.warn("展示节气祝福卡片失败: " + ex.getMessage());
            opened = false;
        }
        if (!opened) {
            // Never mark shown if presentation failed! Re-queue for retry.
            synchronized (lock) {
                cardCurrentlyShowing = false;
                activeSolarTermKey = null;
                if (!closed && !shownStore.hasShown(entry.solarTerm().solarTermId(), entry.beijingDate().getYear())) {
                    pendingQueue.addFirst(entry);
                }
            }
        }
    }

    private void onCardDismissed(PendingEntry entry) {
        shownStore.markShown(entry.solarTerm().solarTermId(), entry.beijingDate().getYear());
        PendingEntry next = null;
        Window ownerToUse = null;
        boolean becameIdle = false;
        synchronized (lock) {
            cardCurrentlyShowing = false;
            activeSolarTermKey = null;
            if (!closed
                    && enabledSupplier.getAsBoolean()
                    && !externalCardShowingSupplier.getAsBoolean()
                    && !pendingQueue.isEmpty()
                    && isOwnerReadyLocked()) {
                next = pendingQueue.pollFirst();
                ownerToUse = readyOwner;
                cardCurrentlyShowing = true;
                activeSolarTermKey = next.key();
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

    private boolean isOwnerReadyLocked() {
        return !closed && ownerReadyPredicate.test(readyOwner);
    }

    @Override
    public void close() {
        closed = true;
        synchronized (lock) {
            readyOwner = null;
            pendingQueue.clear();
            cardCurrentlyShowing = false;
            activeSolarTermKey = null;
        }
    }
}
