package dev.saltupdater.ui;

import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.event.AdjustmentEvent;
import java.awt.event.AdjustmentListener;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;

/**
 * Browser-like continuous pixel-level smooth scrolling controller for Swing
 * {@link JScrollPane}s.
 *
 * <p>Uses a snappy fixed-duration cubic ease-out curve ({@code 1 - (1 - t)^3})
 * with immediate frame-0 response so scrolling feels crisp, responsive, and
 * free of the sluggish 1px/frame exponential tail.
 *
 * <p>Distinguishes discrete mouse wheel notches from continuous Windows Precision
 * Touchpad gestures:
 * <ul>
 *   <li><b>Trackpad</b> ({@code |preciseWheelRotation| < 0.85}): applies 1:1
 *       continuous pixel deltas immediately with sub-pixel remainder accumulation,
 *       preserving OS native inertia without double-stacking.</li>
 *   <li><b>Mouse wheel</b>: advances immediately on frame 0 (&lt;1ms input latency)
 *       and interpolates smoothly over 105–130ms on the Swing EDT using true
 *       elapsed {@code System.nanoTime()} progress.</li>
 * </ul>
 */
public final class SmoothScrollController {
    /** Per-area feel tuning presets. */
    public enum Profile {
        /** Plugin lists, search results, TOC, dialogs: crisp and snappy. */
        LIST(105.0, 1.25),
        /** Right-hand README preview and plugin detail: smooth and controlled. */
        PREVIEW(120.0, 1.15),
        /** Standalone full README reader: silky long-form reading without floaty tail. */
        READER(130.0, 1.15);

        final double durationMs;
        final double speedScale;

        Profile(double durationMs, double speedScale) {
            this.durationMs = durationMs;
            this.speedScale = speedScale;
        }
    }

    private static final String CLIENT_KEY = "spw.smoothScrollController";
    private static final int FRAME_MS = 8;
    private static final double STOP_EPSILON = 0.45;
    private static final double TRACKPAD_THRESHOLD = 0.85;
    private static final double TRACKPAD_PIXELS_PER_UNIT = 64.0;
    private static final long FAST_WHEEL_WINDOW_MS = 95L;

    private final JScrollPane scrollPane;
    private final JScrollBar vBar;
    private final Profile profile;
    private final Timer timer;
    private final MouseWheelListener wheelListener;
    private final MouseAdapter barMouseListener;
    private final AdjustmentListener barAdjustListener;
    private final HierarchyListener hierarchyListener;

    private double startPos;
    private double startVelPxPerMs;
    private double currentPos;
    private double currentVelPxPerMs;
    private double targetPos;
    private double trackpadRemainder;
    private long animStartNanos;
    private double animDurationMs;
    private boolean useHermite;
    private long lastWheelMillis;
    private int lastWheelDir;
    private int consecutiveSameDir;
    private boolean applyingInternal;
    private boolean disposed;
    private Runnable onAnimationComplete;

    public static SmoothScrollController install(JScrollPane scrollPane) {
        return install(scrollPane, Profile.LIST);
    }

    /**
     * Idempotently attaches a {@link SmoothScrollController} with the given feel
     * {@link Profile} to {@code scrollPane}.
     */
    public static SmoothScrollController install(JScrollPane scrollPane, Profile profile) {
        if (scrollPane == null) {
            return null;
        }
        Object existing = scrollPane.getClientProperty(CLIENT_KEY);
        if (existing instanceof SmoothScrollController ctrl && !ctrl.disposed) {
            return ctrl;
        }
        return new SmoothScrollController(scrollPane, profile == null ? Profile.LIST : profile);
    }

    public static SmoothScrollController get(JScrollPane scrollPane) {
        if (scrollPane == null) {
            return null;
        }
        Object existing = scrollPane.getClientProperty(CLIENT_KEY);
        return (existing instanceof SmoothScrollController ctrl && !ctrl.disposed) ? ctrl : null;
    }

    public static void jumpTo(JScrollPane scrollPane, int y) {
        if (scrollPane == null) {
            return;
        }
        SmoothScrollController ctrl = get(scrollPane);
        if (ctrl != null) {
            ctrl.jumpTo(y);
        } else if (scrollPane.getVerticalScrollBar() != null) {
            JScrollBar bar = scrollPane.getVerticalScrollBar();
            int max = Math.max(0, bar.getMaximum() - bar.getVisibleAmount());
            bar.setValue(Math.max(0, Math.min(max, y)));
        }
    }

    public SmoothScrollController(JScrollPane scrollPane) {
        this(scrollPane, Profile.READER);
    }

    public SmoothScrollController(JScrollPane scrollPane, Profile profile) {
        this.scrollPane = scrollPane;
        this.vBar = scrollPane.getVerticalScrollBar();
        this.profile = profile == null ? Profile.READER : profile;
        this.currentPos = vBar.getValue();
        this.startPos = currentPos;
        this.targetPos = currentPos;
        this.animDurationMs = this.profile.durationMs;

        // Disable Swing's default fixed-step wheel handler so events are never double-consumed.
        scrollPane.setWheelScrollingEnabled(false);
        scrollPane.putClientProperty(CLIENT_KEY, this);

        this.timer = new Timer(FRAME_MS, e -> onTick());
        this.timer.setInitialDelay(FRAME_MS);
        this.timer.setCoalesce(true);

        this.wheelListener = this::onMouseWheel;
        this.scrollPane.addMouseWheelListener(wheelListener);

        this.barMouseListener = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                cancelAnimation();
            }
        };
        this.vBar.addMouseListener(barMouseListener);

        this.barAdjustListener = this::onBarAdjusted;
        this.vBar.addAdjustmentListener(barAdjustListener);

        // Automatically stop animations when the scroll pane is removed or its window is disposed.
        this.hierarchyListener = e -> {
            if ((e.getChangeFlags() & HierarchyEvent.DISPLAYABILITY_CHANGED) != 0
                    && !scrollPane.isDisplayable() && timer.isRunning()) {
                cancelAnimation();
            }
        };
        this.scrollPane.addHierarchyListener(hierarchyListener);
    }

    /** Notifies any attached controller that viewport Y was shifted externally (e.g. image height compensation). */
    public static void notifyExternalShift(JScrollPane pane, int deltaY) {
        if (pane == null || deltaY == 0) {
            return;
        }
        Object prop = pane.getClientProperty(CLIENT_KEY);
        if (prop instanceof SmoothScrollController ctrl) {
            ctrl.shiftPositions(deltaY);
        }
    }

    public void shiftPositions(int deltaY) {
        if (disposed || deltaY == 0) {
            return;
        }
        int max = maxScroll();
        startPos = clamp(startPos + deltaY, 0, max);
        currentPos = clamp(currentPos + deltaY, 0, max);
        targetPos = clamp(targetPos + deltaY, 0, max);
    }

    /** Smoothly scrolls to a target vertical position (used for TOC jump / Back to Top). */
    public void animateTo(int y, Runnable onComplete) {
        if (disposed) {
            return;
        }
        int max = maxScroll();
        double clamped = clamp(y, 0, max);
        syncFromBarIfIdle();
        double dist = Math.abs(clamped - currentPos);
        this.onAnimationComplete = onComplete;
        this.trackpadRemainder = 0.0;
        if (dist < STOP_EPSILON) {
            this.startPos = clamped;
            this.currentPos = clamped;
            this.targetPos = clamped;
            setBarValue((int) Math.round(clamped));
            finishAnimation();
            return;
        }
        // Longer TOC jumps get slightly more time (capped at 220ms) so they stay smooth without dragging.
        double duration = Math.min(220.0, Math.max(profile.durationMs, 110.0 + dist * 0.08));
        beginAnimation(currentPos, clamped, 0.0, duration, false, false);
    }

    /** Immediately jumps to a vertical position and cancels any active animation. */
    public void jumpTo(int y) {
        if (disposed) {
            return;
        }
        cancelAnimation();
        int clamped = (int) clamp(y, 0, maxScroll());
        startPos = clamped;
        startVelPxPerMs = 0.0;
        currentPos = clamped;
        currentVelPxPerMs = 0.0;
        targetPos = clamped;
        setBarValue(clamped);
    }

    /** Stops any active smooth scroll animation and synchronizes with the current scrollbar value. */
    public void cancelAnimation() {
        if (timer.isRunning()) {
            timer.stop();
        }
        currentPos = vBar.getValue();
        startPos = currentPos;
        startVelPxPerMs = 0.0;
        currentVelPxPerMs = 0.0;
        targetPos = currentPos;
        trackpadRemainder = 0.0;
        consecutiveSameDir = 0;
        useHermite = false;
        Runnable done = onAnimationComplete;
        onAnimationComplete = null;
        if (done != null) {
            done.run();
        }
    }

    public boolean isAnimating() {
        return timer.isRunning();
    }

    public double currentTarget() {
        return targetPos;
    }

    public Profile profile() {
        return profile;
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        timer.stop();
        onAnimationComplete = null;
        scrollPane.removeMouseWheelListener(wheelListener);
        vBar.removeMouseListener(barMouseListener);
        vBar.removeAdjustmentListener(barAdjustListener);
        scrollPane.removeHierarchyListener(hierarchyListener);
        scrollPane.putClientProperty(CLIENT_KEY, null);
    }

    private void onMouseWheel(MouseWheelEvent e) {
        if (disposed || e.isConsumed()) {
            return;
        }
        double precise = e.getPreciseWheelRotation();
        if (precise == 0.0) {
            precise = e.getWheelRotation();
        }
        if (precise == 0.0) {
            return;
        }
        int max = maxScroll();
        int cur = vBar.getValue();
        // Bubble wheel events to an ancestor JScrollPane when this inner pane cannot scroll further.
        boolean atTop = cur <= 0 && !timer.isRunning() && precise < 0;
        boolean atBottom = cur >= max && !timer.isRunning() && precise > 0;
        if (max <= 0 || atTop || atBottom) {
            JScrollPane ancestor = (JScrollPane) SwingUtilities.getAncestorOfClass(
                    JScrollPane.class, scrollPane.getParent());
            if (ancestor != null) {
                ancestor.dispatchEvent(SwingUtilities.convertMouseEvent(scrollPane, e, ancestor));
            }
            return;
        }
        e.consume();

        // Block-scroll mode (Windows "one screen at a time" wheel preference).
        if (e.getScrollType() == MouseWheelEvent.WHEEL_BLOCK_SCROLL) {
            int viewportH = scrollPane.getViewport() != null ? scrollPane.getViewport().getHeight() : 400;
            double blockDelta = Math.signum(precise) * Math.max(80, viewportH - 48);
            enqueueWheelDelta(blockDelta, (int) Math.signum(precise), false);
            return;
        }

        // Precision Touchpad sends fractional rotations (< 0.85) at high frequency with OS native inertia.
        if (Math.abs(precise) < TRACKPAD_THRESHOLD) {
            handleTrackpadDelta(precise * TRACKPAD_PIXELS_PER_UNIT);
            return;
        }

        // Discrete mouse wheel notch: snappy cubic ease-out with immediate frame-0 response.
        int dir = precise > 0 ? 1 : -1;
        long now = System.currentTimeMillis();
        if (dir == lastWheelDir && (now - lastWheelMillis) <= FAST_WHEEL_WINDOW_MS) {
            consecutiveSameDir = Math.min(6, consecutiveSameDir + 1);
        } else {
            consecutiveSameDir = 0;
        }
        lastWheelMillis = now;
        lastWheelDir = dir;

        double basePixels = Math.max(54.0, Math.min(140.0, ScrollSpec.unitIncrement() * profile.speedScale));
        double accel = 1.0 + consecutiveSameDir * 0.16;
        double delta = precise * basePixels * accel;
        enqueueWheelDelta(delta, dir, true);
    }

    private void handleTrackpadDelta(double pixelDelta) {
        if (timer.isRunning()) {
            cancelAnimation();
        }
        int max = maxScroll();
        double raw = vBar.getValue() + pixelDelta + trackpadRemainder;
        double clamped = clamp(raw, 0, max);
        int intPos = (int) Math.round(clamped);
        trackpadRemainder = (clamped == 0 || clamped == max) ? 0.0 : (clamped - intPos);
        startPos = intPos;
        currentPos = intPos;
        targetPos = intPos;
        setBarValue(intPos);
    }

    private void enqueueWheelDelta(double delta, int dir, boolean resetOnReverse) {
        int max = maxScroll();
        boolean wasIdle = !timer.isRunning();
        syncFromBarIfIdle();
        onAnimationComplete = null;
        trackpadRemainder = 0.0;

        double baseTarget = targetPos;
        boolean reversed = false;
        if (!wasIdle) {
            // Advance position & instantaneous velocity to "now" before re-planning so motion stays C1-continuous.
            advanceTo(System.nanoTime());
            double remaining = targetPos - currentPos;
            if (resetOnReverse && ((remaining > 0 && dir < 0) || (remaining < 0 && dir > 0))) {
                baseTarget = currentPos;
                reversed = true;
            }
        }
        double nextTarget = clamp(baseTarget + delta, 0, max);
        if (Math.abs(nextTarget - currentPos) < STOP_EPSILON) {
            return;
        }
        // Continuing same direction mid-animation: match current velocity via Hermite spline (no sawtooth jump).
        // Starting from rest or reversing: step frame-0 immediately for <1ms response.
        boolean matchVelocity = !wasIdle && !reversed && Math.signum(currentVelPxPerMs) == Math.signum(nextTarget - currentPos);
        boolean stepNow = wasIdle || reversed;
        beginAnimation(currentPos, nextTarget, matchVelocity ? currentVelPxPerMs : 0.0,
                profile.durationMs, stepNow, matchVelocity);
    }

    private void beginAnimation(double from, double to, double initialVelPxPerMs,
                                double durationMs, boolean stepImmediately, boolean hermite) {
        this.startPos = from;
        this.currentPos = from;
        this.targetPos = to;
        this.animDurationMs = Math.max(60.0, durationMs);
        double dist = to - from;
        // Clamp Hermite entry velocity to [0, 3*dist/D] in the travel direction so the spline never overshoots.
        if (hermite && Math.abs(dist) > STOP_EPSILON) {
            double maxVel = 3.0 * Math.abs(dist) / this.animDurationMs;
            double clampedMag = Math.min(Math.abs(initialVelPxPerMs), maxVel);
            this.startVelPxPerMs = Math.copySign(clampedMag, dist);
            this.useHermite = true;
        } else {
            this.startVelPxPerMs = 0.0;
            this.useHermite = false;
        }
        long now = System.nanoTime();
        if (stepImmediately) {
            this.animStartNanos = now - (long) (FRAME_MS * 1_000_000L);
            advanceTo(now);
        } else {
            this.animStartNanos = now;
        }
        if (Math.abs(targetPos - currentPos) > STOP_EPSILON && !timer.isRunning()) {
            timer.start();
        }
    }

    private void onTick() {
        if (disposed || !scrollPane.isDisplayable()) {
            timer.stop();
            return;
        }
        if (vBar.getValueIsAdjusting()) {
            cancelAnimation();
            return;
        }
        advanceTo(System.nanoTime());
    }

    private void advanceTo(long nowNanos) {
        int max = maxScroll();
        targetPos = clamp(targetPos, 0, max);

        double elapsedMs = Math.max(0.0, (nowNanos - animStartNanos) / 1_000_000.0);
        double t = Math.min(1.0, elapsedMs / animDurationMs);
        double dist = targetPos - startPos;
        if (useHermite) {
            // C1-continuous cubic Hermite from (startPos, startVel) to (targetPos, 0): zero velocity sawtooth.
            double t2 = t * t;
            double t3 = t2 * t;
            double v0 = startVelPxPerMs * animDurationMs;
            currentPos = clamp(startPos + dist * (3.0 * t2 - 2.0 * t3) + v0 * (t3 - 2.0 * t2 + t), 0, max);
            double dpdt = dist * (6.0 * t - 6.0 * t2) + v0 * (3.0 * t2 - 4.0 * t + 1.0);
            currentVelPxPerMs = dpdt / animDurationMs;
        } else {
            // Cubic ease-out from rest/reverse: fast initial response, silky deceleration, decisive stop.
            double inv = 1.0 - t;
            double eased = 1.0 - inv * inv * inv;
            currentPos = clamp(startPos + dist * eased, 0, max);
            currentVelPxPerMs = (3.0 * dist * inv * inv) / animDurationMs;
        }

        if (t >= 1.0 || Math.abs(targetPos - currentPos) <= STOP_EPSILON) {
            currentPos = targetPos;
            currentVelPxPerMs = 0.0;
            setBarValue((int) Math.round(currentPos));
            finishAnimation();
            return;
        }
        setBarValue((int) Math.round(currentPos));
    }

    private void finishAnimation() {
        if (timer.isRunning()) {
            timer.stop();
        }
        startPos = currentPos;
        startVelPxPerMs = 0.0;
        currentVelPxPerMs = 0.0;
        useHermite = false;
        Runnable done = onAnimationComplete;
        onAnimationComplete = null;
        if (done != null) {
            done.run();
        }
    }

    private void onBarAdjusted(AdjustmentEvent e) {
        if (applyingInternal || disposed) {
            return;
        }
        if (e.getValueIsAdjusting()) {
            cancelAnimation();
        } else if (!timer.isRunning()) {
            currentPos = vBar.getValue();
            startPos = currentPos;
            targetPos = currentPos;
        }
    }

    private void syncFromBarIfIdle() {
        if (!timer.isRunning()) {
            currentPos = vBar.getValue();
            startPos = currentPos;
            targetPos = currentPos;
        }
    }

    private void setBarValue(int value) {
        int clamped = (int) clamp(value, 0, maxScroll());
        if (vBar.getValue() == clamped) {
            return;
        }
        applyingInternal = true;
        try {
            vBar.setValue(clamped);
        } finally {
            applyingInternal = false;
        }
    }

    private int maxScroll() {
        return Math.max(0, vBar.getMaximum() - vBar.getVisibleAmount());
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
