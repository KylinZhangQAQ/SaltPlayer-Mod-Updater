package dev.saltupdater.ui;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;

public final class UiUtil {
    private UiUtil() {
    }

    /** Rounds an avatar without resampling, so the same 64px source stays crisp at 150% DPI. */
    public static javax.swing.Icon roundedIcon(final javax.swing.ImageIcon icon, final int radius) {
        if (icon == null || icon.getIconWidth() <= 0 || icon.getIconHeight() <= 0) {
            return icon;
        }
        final int width = icon.getIconWidth();
        final int height = icon.getIconHeight();
        return new javax.swing.Icon() {
            @Override
            public void paintIcon(java.awt.Component component, java.awt.Graphics graphics,
                                  int x, int y) {
                java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                            java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    java.awt.Shape old = g.getClip();
                    java.awt.geom.Area area = new java.awt.geom.Area(
                            new java.awt.geom.RoundRectangle2D.Float(x, y, width, height,
                                    radius * 2f, radius * 2f));
                    if (old != null) {
                        area.intersect(new java.awt.geom.Area(old));
                    }
                    g.setClip(area);
                    g.drawImage(icon.getImage(), x, y, width, height, null);
                    g.setClip(old);
                } finally {
                    g.dispose();
                }
            }

            @Override
            public int getIconWidth() {
                return width;
            }

            @Override
            public int getIconHeight() {
                return height;
            }
        };
    }

    /** Scales the original image at paint time, then clips rounded corners. */
    public static javax.swing.Icon scaledRoundedIcon(final javax.swing.ImageIcon icon,
                                                     final int size, final int radius) {
        if (icon == null) {
            return null;
        }
        return new javax.swing.Icon() {
            @Override
            public void paintIcon(java.awt.Component component, java.awt.Graphics graphics,
                                  int x, int y) {
                java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                            java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                            java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING,
                            java.awt.RenderingHints.VALUE_RENDER_QUALITY);
                    java.awt.Shape old = g.getClip();
                    java.awt.geom.Area area = new java.awt.geom.Area(
                            new java.awt.geom.RoundRectangle2D.Float(x, y, size, size,
                                    radius * 2f, radius * 2f));
                    if (old != null) {
                        area.intersect(new java.awt.geom.Area(old));
                    }
                    g.setClip(area);
                    g.drawImage(icon.getImage(), x, y, size, size, null);
                    g.setClip(old);
                } finally {
                    g.dispose();
                }
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        };
    }

    /** Small colored vector glyph used before section headings. */
    public static javax.swing.ImageIcon sectionIcon(Theme theme, boolean readme) {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(
                18, 18, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            if (readme) {
                Icons.checklist(g, 9, 9, 6, theme.accentBlue);
            } else {
                Icons.cube(g, 9, 9, 6, theme.accent);
            }
        } finally {
            g.dispose();
        }
        return new javax.swing.ImageIcon(image);
    }
    /** HTML block that reliably wraps inside Swing labels at the given width. */
    public static String htmlBlock(String text, int width) {
        return "<html><table width=" + width + " cellpadding=0 cellspacing=0><tr><td>"
                + html(text) + "</td></tr></table></html>";
    }
    public static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    public static String html(String value) {
        return escapeHtml(value).replace("\n", "<br>");
    }

    public static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        if (value.length() <= max) {
            return value;
        }
        return value.substring(0, Math.max(0, max - 1)) + "...";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "未知";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, mb >= 10 ? "%.0f MB" : "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    public static String githubReadmeUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String value = raw.trim();
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            value = "https://github.com/" + value;
        }
        return value.contains("#") ? value : value + "#readme";
    }

    public static void open(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception ignored) {
            // Ignore.
        }
    }

    public static boolean openFolder(Path path) {
        if (path == null) {
            return false;
        }
        Path target = path;
        while (target != null && !java.nio.file.Files.isDirectory(target)) {
            target = target.getParent();
        }
        if (target == null) {
            return false;
        }
        return openExistingFolder(target);
    }

    /** Opens a folder, creating the requested directory first when possible. */
    public static boolean openFolderRobust(Path requested, Path fallback) {
        Path target = requested;
        try {
            if (target != null && !java.nio.file.Files.isDirectory(target)) {
                java.nio.file.Files.createDirectories(target);
            }
        } catch (Exception ignored) {
            // Try the fallback below.
        }
        if (target != null && java.nio.file.Files.isDirectory(target) && openExistingFolder(target)) {
            return true;
        }
        if (fallback != null && java.nio.file.Files.isDirectory(fallback)
                && openExistingFolder(fallback)) {
            return true;
        }
        return false;
    }

    private static boolean openExistingFolder(Path target) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(target.toFile());
                return true;
            }
        } catch (Exception ignored) {
            // Fall through to explorer.exe for packaged/MSIX paths.
        }
        try {
            new ProcessBuilder("explorer.exe", target.toString()).start();
            return true;
        } catch (Exception ignored) {
            // Try the select form as a last fallback.
        }
        try {
            new ProcessBuilder("explorer.exe", "/select,", target.toString()).start();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void setEnabledDeep(java.awt.Component component, boolean enabled) {
        component.setEnabled(enabled);
        if (component instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                setEnabledDeep(child, enabled);
            }
        }
    }

    public static void styleField(javax.swing.JTextField field, Theme theme) {
        field.setFont(theme.body);
        field.setForeground(theme.text);
        field.setCaretColor(theme.text);
        field.setBackground(theme.surfaceAlt);
        field.setBorder(javax.swing.BorderFactory.createCompoundBorder(
                javax.swing.BorderFactory.createLineBorder(theme.border, 1, true),
                javax.swing.BorderFactory.createEmptyBorder(8, 10, 8, 10)));
    }

    public static void copy(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(text == null ? "" : text), null);
        } catch (Exception ignored) {
            // Ignore.
        }
    }

    public static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    public static boolean exists(Path path) {
        try {
            return path != null && java.nio.file.Files.exists(path);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Ignore.
        }
    }
}
