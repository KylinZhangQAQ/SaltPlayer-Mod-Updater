package dev.saltupdater.core;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * UI-framework-agnostic desktop, clipboard, URL, and formatting utilities shared by
 * both Compose and legacy Swing layers without any {@code javax.swing} dependency.
 */
public final class DesktopUtil {
    private DesktopUtil() {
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
        while (target != null && !Files.isDirectory(target)) {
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
            if (target != null && !Files.isDirectory(target)) {
                Files.createDirectories(target);
            }
        } catch (Exception ignored) {
            // Try the fallback below.
        }
        if (target != null && Files.isDirectory(target) && openExistingFolder(target)) {
            return true;
        }
        if (fallback != null && Files.isDirectory(fallback) && openExistingFolder(fallback)) {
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
            return path != null && Files.exists(path);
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
