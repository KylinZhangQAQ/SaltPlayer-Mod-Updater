package dev.saltupdater.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single source of truth for Windows taskbar and Alt+Tab window icons across
 * every JFrame and JDialog in the Plugin Center.
 *
 * <p>Salt Player for Windows runs on JetBrains Runtime (JBR), whose default AWT
 * window icon is the JB logo whenever a top-level Swing window omits
 * {@link Window#setIconImages(List)}. Providing crisp multi-DPI variants
 * (16..128px) of the Plugin Center's official icon ensures consistent identity
 * across the main window, README reader, image preview, and auxiliary dialogs.
 */
public final class AppWindowIcon {
    private static final int[] SIZES = {16, 24, 32, 48, 64, 128};
    private static final Map<Integer, List<Image>> CACHE = new ConcurrentHashMap<>();

    private AppWindowIcon() {
    }

    public static void apply(Window window, Theme theme) {
        if (window == null) {
            return;
        }
        Color accent = (theme != null && theme.accent != null)
                ? theme.accent
                : new Color(0x6D, 0x5B, 0xFF);
        window.setIconImages(icons(accent));
    }

    public static List<Image> icons(Color accent) {
        int rgb = accent.getRGB();
        return CACHE.computeIfAbsent(rgb, key -> {
            List<Image> list = new ArrayList<>(SIZES.length);
            for (int size : SIZES) {
                list.add(render(size, accent));
            }
            return List.copyOf(list);
        });
    }

    private static BufferedImage render(int size, Color accent) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            double s = size / 32.0;
            g.setColor(accent);
            int pad = Math.max(1, (int) Math.round(1 * s));
            int span = Math.max(1, size - pad * 2);
            int arc = Math.max(4, (int) Math.round(9 * s));
            g.fillRoundRect(pad, pad, span, span, arc, arc);

            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke((float) Math.max(1.2, 2.4 * s),
                    BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int cx = (int) Math.round(16 * s);
            g.drawLine(cx, (int) Math.round(7 * s), cx, (int) Math.round(20 * s));
            g.drawLine((int) Math.round(10 * s), (int) Math.round(15 * s), cx, (int) Math.round(21 * s));
            g.drawLine((int) Math.round(22 * s), (int) Math.round(15 * s), cx, (int) Math.round(21 * s));
            g.drawLine((int) Math.round(8 * s), (int) Math.round(25 * s),
                    (int) Math.round(24 * s), (int) Math.round(25 * s));
        } finally {
            g.dispose();
        }
        return image;
    }
}
