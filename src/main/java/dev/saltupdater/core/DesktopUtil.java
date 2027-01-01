package dev.saltupdater.core;

import java.awt.Desktop;
import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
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
        return FileExplorerService.getDefault()
                .openDirectory(target, FileExplorerService.DirectoryPolicy.EXISTING_ONLY, null, "文件夹")
                .success();
    }

    /** Opens a folder, creating the requested directory first when possible. */
    public static boolean openFolderRobust(Path requested, Path fallback) {
        if (requested != null) {
            FileExplorerService.OpenResult res = FileExplorerService.getDefault().openDirectory(
                    requested, FileExplorerService.DirectoryPolicy.PLUGIN_MANAGED_AUTO_CREATE, null, "目录");
            if (res.success()) {
                return true;
            }
        }
        if (fallback != null) {
            return FileExplorerService.getDefault().openDirectory(
                    fallback, FileExplorerService.DirectoryPolicy.EXISTING_ONLY, null, "目录").success();
        }
        return false;
    }

    public record ClipboardResult(boolean success, String detail) {
    }

    public static ClipboardResult copyTextWithResult(String text) {
        if (text == null || text.isBlank()) {
            return new ClipboardResult(false, "复制内容为空");
        }
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(new StringSelection(text), null);
            return new ClipboardResult(true, "ok");
        } catch (HeadlessException e) {
            Log.warn("系统剪贴板不可用（无头环境）: " + e.getMessage());
            return new ClipboardResult(false, "当前环境不支持系统剪贴板（Headless）");
        } catch (SecurityException e) {
            Log.warn("系统剪贴板访问被拒绝: " + e.getMessage());
            return new ClipboardResult(false, "无权限访问系统剪贴板");
        } catch (IllegalStateException e) {
            Log.warn("系统剪贴板当前被占用: " + e.getMessage());
            return new ClipboardResult(false, "系统剪贴板当前正被其他程序占用");
        } catch (Throwable e) {
            Log.warn("写入系统剪贴板失败: " + e.getMessage());
            return new ClipboardResult(false, "写入剪贴板失败: " + e.getMessage());
        }
    }

    public static ClipboardResult copyPathToClipboard(Path path) {
        if (path == null) {
            return new ClipboardResult(false, "文件路径为空");
        }
        return copyTextWithResult(path.toAbsolutePath().normalize().toString());
    }

    public static void copy(String text) {
        copyTextWithResult(text == null ? "" : text);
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
