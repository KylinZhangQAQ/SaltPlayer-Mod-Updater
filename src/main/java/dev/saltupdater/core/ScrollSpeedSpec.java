package dev.saltupdater.core;

/**
 * Pure, UI-framework-agnostic single source of truth for horizontal/marquee
 * scroll speed settings (40..160 px, default 72 px).
 *
 * <p>Has zero AWT or Swing dependencies so Compose UI and core settings share
 * scroll speed state without touching Swing {@code JScrollPane} APIs.</p>
 */
public final class ScrollSpeedSpec {
    public static final int MIN_SPEED = 40;
    public static final int MAX_SPEED = 160;
    public static final int DEFAULT_SPEED = 72;

    private static volatile int speed = DEFAULT_SPEED;

    private ScrollSpeedSpec() {
    }

    public static void apply(Settings settings) {
        if (settings != null) {
            speed = clamp(settings.scrollSpeed);
        }
    }

    public static void setSpeed(int value) {
        speed = clamp(value);
    }

    public static int speed() {
        return speed;
    }

    public static double marqueePixelsPerSecond() {
        return Math.max(28.0, speed * 0.72);
    }

    public static int clamp(int value) {
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, value));
    }
}
