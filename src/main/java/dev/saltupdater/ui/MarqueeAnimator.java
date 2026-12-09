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
        synchronized (LABELS) {
            for (WeakReference<MarqueeLabel> reference : LABELS) {
                if (reference.get() == label) {
                    return;
                }
            }
            LABELS.add(new WeakReference<>(label));
        }
        ensureTimer();
    }

    static void unregister(MarqueeLabel label) {
        synchronized (LABELS) {
            LABELS.removeIf(reference -> {
                MarqueeLabel value = reference.get();
                return value == null || value == label;
            });
        }
    }

    public static void setActive(boolean nextActive) {
        active = nextActive;
        lastTick = 0L;
        if (!active) {
            stopTimer();
        } else {
            ensureTimer();
        }
    }

    public static boolean isActive() {
        return active;
    }

    private static void ensureTimer() {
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
        if (timer != null) {
            timer.stop();
        }
        lastTick = 0L;
    }

    private static void tick() {
        if (!active) {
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
        for (MarqueeLabel label : snapshot) {
            if (label.isShowing() && label.isOverflowing()) {
                label.advance(pixels);
            }
        }
    }
}
