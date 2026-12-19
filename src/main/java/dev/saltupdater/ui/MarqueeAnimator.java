package dev.saltupdater.ui;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** One shared EDT clock for all marquee labels, advanced by real elapsed time. */
public final class MarqueeAnimator {
    private static final List<WeakReference<MarqueeLabel>> LABELS = new ArrayList<>();
    private static Timer timer;
    private static long lastTick;
    private static boolean active = true;

    private MarqueeAnimator() {
    }

    static void register(MarqueeLabel label) {
        if (label == null) {
            return;
        }
        boolean hasAny;
        synchronized (LABELS) {
            LABELS.removeIf(reference -> reference.get() == null);
            boolean exists = false;
            for (WeakReference<MarqueeLabel> reference : LABELS) {
                if (reference.get() == label) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                LABELS.add(new WeakReference<>(label));
            }
            hasAny = !LABELS.isEmpty();
        }
        if (active && hasAny) {
            runOnEdt(MarqueeAnimator::ensureTimer);
        }
    }

    static void unregister(MarqueeLabel label) {
        boolean empty;
        synchronized (LABELS) {
            LABELS.removeIf(reference -> {
                MarqueeLabel value = reference.get();
                return value == null || value == label;
            });
            empty = LABELS.isEmpty();
        }
        if (empty) {
            runOnEdt(MarqueeAnimator::stopTimer);
        }
    }

    public static void setActive(boolean nextActive) {
        active = nextActive;
        lastTick = 0L;
        if (!active) {
            runOnEdt(MarqueeAnimator::stopTimer);
        } else {
            boolean hasAny;
            synchronized (LABELS) {
                LABELS.removeIf(reference -> reference.get() == null);
                hasAny = !LABELS.isEmpty();
            }
            if (hasAny) {
                runOnEdt(MarqueeAnimator::ensureTimer);
            }
        }
    }

    public static boolean isActive() {
        return active;
    }

    private static void runOnEdt(Runnable task) {
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    private static void ensureTimer() {
        if (!active) {
            return;
        }
        if (timer == null) {
            timer = new Timer(16, event -> tick());
            timer.setCoalesce(true);
        }
        if (!timer.isRunning()) {
            lastTick = 0L;
            timer.start();
        }
    }

    private static void stopTimer() {
        if (timer != null && timer.isRunning()) {
            timer.stop();
        }
        lastTick = 0L;
    }

    private static void tick() {
        if (!active) {
            stopTimer();
            return;
        }
        List<MarqueeLabel> snapshot = new ArrayList<>();
        synchronized (LABELS) {
            LABELS.removeIf(reference -> reference.get() == null);
            for (WeakReference<MarqueeLabel> reference : LABELS) {
                MarqueeLabel label = reference.get();
                if (label != null) {
                    snapshot.add(label);
                }
            }
        }
        if (snapshot.isEmpty()) {
            stopTimer();
            return;
        }
        long now = System.nanoTime();
        if (lastTick == 0L) {
            lastTick = now;
            return;
        }
        double deltaSeconds = Math.min(0.05, (now - lastTick) / 1_000_000_000.0);
        lastTick = now;
        if (deltaSeconds <= 0) {
            return;
        }
        double pixels = ScrollSpec.marqueePixelsPerSecond() * deltaSeconds;
        for (MarqueeLabel label : snapshot) {
            if (label.isShowing() && label.isOverflowing()) {
                label.advance(pixels);
            }
        }
    }
}
