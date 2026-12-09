package dev.saltupdater.ui;

import dev.saltupdater.core.Settings;

import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;

/** Single source of truth for wheel, block and marquee scrolling speed. */
public final class ScrollSpec {
    public static final int MIN_SPEED = 40;
    public static final int MAX_SPEED = 160;
    private static int speed = 72;

    private ScrollSpec() {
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

    public static int unitIncrement() {
        return speed;
    }

    public static int blockIncrement() {
        return speed * 5;
    }

    public static double marqueePixelsPerSecond() {
        return Math.max(28, speed * 0.72);
    }

    public static void apply(JScrollPane scroll) {
        if (scroll == null) {
            return;
        }
        configure(scroll.getVerticalScrollBar());
        configure(scroll.getHorizontalScrollBar());
    }

    public static void configure(JScrollBar bar) {
        if (bar == null) {
            return;
        }
        bar.setUnitIncrement(unitIncrement());
        bar.setBlockIncrement(blockIncrement());
    }

    public static void applyToAllWindows() {
        for (Window window : Window.getWindows()) {
            if (window != null && window.isDisplayable()) {
                applyDeep(window);
            }
        }
    }

    private static void applyDeep(Component component) {
        if (component instanceof JScrollPane scroll) {
            apply(scroll);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                applyDeep(child);
            }
        }
    }

    private static int clamp(int value) {
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, value));
    }
}
