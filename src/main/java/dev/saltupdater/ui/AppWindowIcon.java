package dev.saltupdater.ui;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Single source of truth for Plugin Center brand icons across:
 * <ul>
 *   <li>Custom Compose window titlebars ({@link #renderBrandIcon(int)}),</li>
 *   <li>Windows taskbar hover thumbnails ({@code WM_SETICON / ICON_SMALL}), and</li>
 *   <li>Windows Alt+Tab / Task View window switchers ({@code WM_SETICON / ICON_BIG}).</li>
 * </ul>
 *
 * <p>Salt Player for Windows runs on JetBrains Runtime (JBR), whose default AWT
 * window icon is the JB logo whenever a top-level window omits
 * {@link Window#setIconImages(List)}. Supplying multi-DPI variants
 * (16..256px) of the Plugin Center's official purple gradient puzzle-grid +
 * sparkles mark keeps the titlebar, taskbar thumbnail, and Alt+Tab identity
 * visually identical without touching Salt Player's MSIX host AppUserModelID.
 */
public final class AppWindowIcon {
    /** Multi-DPI Windows icon sizes covering 100%, 125%, 150%, 200% and Alt+Tab. */
    public static final int[] SIZES = {16, 20, 24, 32, 40, 48, 64, 128, 256};

    private static final Color GRADIENT_START = new Color(0x6366F1);
    private static final Color GRADIENT_END = new Color(0xA855F7);
    private static final Color SPARKLE_PRIMARY = new Color(0xFF9BC8);
    private static final Color SPARKLE_SECONDARY = new Color(0xA46BFF);

    private static volatile List<Image> cachedIcons;

    private AppWindowIcon() {
    }

    public static void apply(Window window, Theme theme) {
        if (window == null) {
            return;
        }
        window.setIconImages(icons());
    }

    public static List<Image> icons() {
        List<Image> cached = cachedIcons;
        if (cached != null) {
            return cached;
        }
        synchronized (AppWindowIcon.class) {
            cached = cachedIcons;
            if (cached == null) {
                List<Image> list = new ArrayList<>(SIZES.length);
                for (int size : SIZES) {
                    list.add(renderBrandIcon(size));
                }
                cached = List.copyOf(list);
                cachedIcons = cached;
            }
            return cached;
        }
    }

    /** Retained for backward compatibility; always returns the unified brand icon set. */
    public static List<Image> icons(Color ignoredAccent) {
        return icons();
    }

    /**
     * Renders the unified Plugin Center brand icon: 4-tile indigo-to-purple gradient
     * grid ({@code #6366F1 -> #A855F7}) with 2 four-point sparkles ({@code #FF9BC8},
     * {@code #A46BFF}), matching the custom Compose window titlebar mark at any DPI.
     */
    public static BufferedImage renderBrandIcon(int size) {
        int dim = Math.max(16, size);
        BufferedImage image = new BufferedImage(dim, dim, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            double scale = dim / 44.0;
            double pad = dim * 0.14;
            double gap = Math.max(1.0, dim * 0.08);
            double cell = (dim - pad * 2.0 - gap) / 2.0;
            double arc = Math.max(2.0, cell * 0.42);

            g.setPaint(new GradientPaint(
                    (float) pad, (float) pad, GRADIENT_START,
                    (float) (dim - pad), (float) (dim - pad), GRADIENT_END
            ));

            double c2 = pad + cell + gap;
            g.fill(new RoundRectangle2D.Double(pad, pad, cell, cell, arc, arc));
            g.fill(new RoundRectangle2D.Double(c2, pad, cell, cell, arc, arc));
            g.fill(new RoundRectangle2D.Double(pad, c2, cell, cell, arc, arc));
            g.fill(new RoundRectangle2D.Double(c2, c2, cell, cell, arc, arc));

            drawSparkle(g, 34.0 * scale, 8.0 * scale, Math.max(2.0, 8.0 * scale), SPARKLE_PRIMARY);
            drawSparkle(g, 40.0 * scale, 18.0 * scale, Math.max(1.5, 6.0 * scale), SPARKLE_SECONDARY);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void drawSparkle(Graphics2D g, double cx, double cy, double r, Color color) {
        g.setColor(color);
        Path2D.Double p = new Path2D.Double();
        p.moveTo(cx, cy - r);
        p.quadTo(cx, cy, cx + r, cy);
        p.quadTo(cx, cy, cx, cy + r);
        p.quadTo(cx, cy, cx - r, cy);
        p.quadTo(cx, cy, cx, cy - r);
        p.closePath();
        g.fill(p);
    }
}
