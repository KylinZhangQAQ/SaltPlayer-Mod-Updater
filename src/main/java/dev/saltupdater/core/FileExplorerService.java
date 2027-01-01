package dev.saltupdater.core;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Unified local folder opener for all plugin UI entrypoints (backups, updates,
 * imports, logs, plugin install folders, etc.).
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Translates MSIX-virtualized logical {@code %APPDATA%} paths into physical
 *       {@code LocalCache\Roaming} paths before invoking Windows Explorer outside
 *       the MSIX container.</li>
 *   <li>Normalizes relative/redundant paths and safely handles spaces, CJK, and
 *       special characters (passing direct argv to {@link ProcessBuilder}, never
 *       routing through {@code cmd /c} or URI conversion).</li>
 *   <li>Distinguishes plugin-managed directories ({@link DirectoryPolicy#PLUGIN_MANAGED_AUTO_CREATE},
 *       which may be safely created when absent without modifying existing data) from
 *       user/external directories ({@link DirectoryPolicy#EXISTING_ONLY}, never created).</li>
 *   <li>Logs every attempt and failure clearly; never silently swallows exceptions.</li>
 * </ul>
 */
public final class FileExplorerService {
    public enum DirectoryPolicy {
        /** Plugin-owned exclusive directory (backups, updates, imports, logs, data): may create if missing. */
        PLUGIN_MANAGED_AUTO_CREATE,
        /** User, host, or external directory (pluginsRoot, mod installDir, arbitrary path): never auto-create. */
        EXISTING_ONLY
    }

    public enum Outcome {
        OPENED,
        CREATED_AND_OPENED,
        INVALID_PATH,
        NOT_FOUND,
        NOT_A_DIRECTORY,
        ACCESS_DENIED,
        CREATE_FAILED,
        LAUNCH_FAILED
    }

    public record OpenResult(
            boolean success,
            Outcome outcome,
            Path resolvedPath,
            String message,
            Throwable cause) {

        public static OpenResult ok(Outcome outcome, Path resolvedPath) {
            return new OpenResult(true, outcome, resolvedPath, "", null);
        }

        public static OpenResult fail(Outcome outcome, Path resolvedPath, String message, Throwable cause) {
            return new OpenResult(false, outcome, resolvedPath,
                    message == null ? "无法打开目录" : message, cause);
        }
    }

    /** Pluggable OS directory launcher (injectable for isolated unit testing). */
    @FunctionalInterface
    public interface SystemOpener {
        void openDirectory(Path absoluteExistingDirectory) throws IOException;
    }

    private static final FileExplorerService DEFAULT = new FileExplorerService(FileExplorerService::launchOsExplorer);

    private final SystemOpener systemOpener;

    public FileExplorerService(SystemOpener systemOpener) {
        this.systemOpener = Objects.requireNonNull(systemOpener, "systemOpener");
    }

    public static FileExplorerService getDefault() {
        return DEFAULT;
    }

    /** Convenience method for plugin-managed directories with user-visible error toast on failure. */
    public static OpenResult openPluginManaged(Path requested, AppPaths appPaths, String label) {
        OpenResult result = DEFAULT.openDirectory(requested, DirectoryPolicy.PLUGIN_MANAGED_AUTO_CREATE, appPaths, label);
        if (!result.success()) {
            Host.toast(result.message(), Host.ToastType.ERROR);
        }
        return result;
    }

    /** Convenience method for existing-only directories with user-visible error toast on failure. */
    public static OpenResult openExisting(Path requested, AppPaths appPaths, String label) {
        OpenResult result = DEFAULT.openDirectory(requested, DirectoryPolicy.EXISTING_ONLY, appPaths, label);
        if (!result.success()) {
            Host.toast(result.message(), Host.ToastType.ERROR);
        }
        return result;
    }

    /** Opens a directory given a raw string path (validates path syntax first). */
    public OpenResult openDirectoryPathString(
            String rawPath,
            DirectoryPolicy policy,
            AppPaths appPaths,
            String label) {
        String safeLabel = (label == null || label.isBlank()) ? "目标目录" : label;
        if (rawPath == null || rawPath.isBlank()) {
            String msg = safeLabel + "路径为空，无法打开";
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " outcome=INVALID_PATH reason=blank");
            return OpenResult.fail(Outcome.INVALID_PATH, null, msg, null);
        }
        Path parsed;
        try {
            parsed = Path.of(rawPath.trim());
        } catch (InvalidPathException ex) {
            String msg = safeLabel + "路径格式无效: " + rawPath;
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " path=" + rawPath + " outcome=INVALID_PATH err=" + ex.getMessage());
            return OpenResult.fail(Outcome.INVALID_PATH, null, msg, ex);
        }
        return openDirectory(parsed, policy, appPaths, safeLabel);
    }

    /**
     * Resolves, validates, optionally creates (when {@link DirectoryPolicy#PLUGIN_MANAGED_AUTO_CREATE}),
     * and opens {@code requested} in the OS file explorer.
     */
    public OpenResult openDirectory(
            Path requested,
            DirectoryPolicy policy,
            AppPaths appPaths,
            String label) {
        String safeLabel = (label == null || label.isBlank()) ? "目标目录" : label;
        DirectoryPolicy effectivePolicy = policy != null ? policy : DirectoryPolicy.EXISTING_ONLY;
        if (requested == null) {
            String msg = safeLabel + "路径未就绪，无法打开";
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " outcome=INVALID_PATH reason=null");
            return OpenResult.fail(Outcome.INVALID_PATH, null, msg, null);
        }

        Path resolved;
        try {
            Path mapped = appPaths != null ? appPaths.openablePath(requested) : requested;
            resolved = mapped.toAbsolutePath().normalize();
        } catch (InvalidPathException | SecurityException ex) {
            String msg = safeLabel + "路径解析失败: " + ex.getMessage();
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " raw=" + requested + " outcome=INVALID_PATH err=" + ex);
            return OpenResult.fail(Outcome.INVALID_PATH, null, msg, ex);
        }

        boolean created = false;
        if (!Files.exists(resolved)) {
            if (effectivePolicy == DirectoryPolicy.PLUGIN_MANAGED_AUTO_CREATE) {
                try {
                    Files.createDirectories(resolved);
                    created = true;
                    Log.info("[FileExplorer] 自动创建插件专属目录: label=" + safeLabel + " path=" + resolved);
                } catch (AccessDeniedException ex) {
                    String msg = "没有权限创建" + safeLabel + ": " + resolved;
                    Log.warn("[FileExplorer] create denied: label=" + safeLabel + " path=" + resolved + " err=" + ex);
                    return OpenResult.fail(Outcome.ACCESS_DENIED, resolved, msg, ex);
                } catch (IOException | SecurityException ex) {
                    String msg = "创建" + safeLabel + "失败: " + ex.getMessage();
                    Log.warn("[FileExplorer] create failed: label=" + safeLabel + " path=" + resolved + " err=" + ex);
                    return OpenResult.fail(Outcome.CREATE_FAILED, resolved, msg, ex);
                }
            } else {
                String msg = safeLabel + "不存在: " + resolved;
                Log.warn("[FileExplorer] open failed: label=" + safeLabel + " path=" + resolved + " outcome=NOT_FOUND");
                return OpenResult.fail(Outcome.NOT_FOUND, resolved, msg, null);
            }
        }

        if (!Files.isDirectory(resolved)) {
            String msg = safeLabel + "不是有效文件夹: " + resolved;
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " path=" + resolved + " outcome=NOT_A_DIRECTORY");
            return OpenResult.fail(Outcome.NOT_A_DIRECTORY, resolved, msg, null);
        }

        if (!Files.isReadable(resolved)) {
            String msg = "没有权限访问" + safeLabel + ": " + resolved;
            Log.warn("[FileExplorer] open failed: label=" + safeLabel + " path=" + resolved + " outcome=ACCESS_DENIED");
            return OpenResult.fail(Outcome.ACCESS_DENIED, resolved, msg, null);
        }

        try {
            systemOpener.openDirectory(resolved);
            Outcome outcome = created ? Outcome.CREATED_AND_OPENED : Outcome.OPENED;
            Log.info("[FileExplorer] 已打开目录: label=" + safeLabel + " path=" + resolved + " outcome=" + outcome);
            return OpenResult.ok(outcome, resolved);
        } catch (AccessDeniedException ex) {
            String msg = "没有权限打开" + safeLabel + ": " + resolved;
            Log.warn("[FileExplorer] launch denied: label=" + safeLabel + " path=" + resolved + " err=" + ex);
            return OpenResult.fail(Outcome.ACCESS_DENIED, resolved, msg, ex);
        } catch (Throwable ex) {
            String detail = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            String msg = "打开" + safeLabel + "失败 (" + detail + "): " + resolved;
            Log.warn("[FileExplorer] launch failed: label=" + safeLabel + " path=" + resolved + " err=" + ex);
            return OpenResult.fail(Outcome.LAUNCH_FAILED, resolved, msg, ex);
        }
    }

    /**
     * Default OS launcher. On Windows, invokes {@code explorer.exe} directly with the
     * normalized absolute path as a discrete argv element (no shell parsing, safe for
     * spaces, CJK, {@code &}, parentheses, and MSIX {@code LocalCache} paths), falling
     * back to {@link Desktop#open(java.io.File)} on non-Windows or if {@code explorer.exe}
     * cannot be launched.
     */
    private static void launchOsExplorer(Path absoluteExistingDirectory) throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            IOException firstErr = null;
            try {
                // Direct argv: explorer.exe receives exact path without cmd.exe / URI mangling.
                new ProcessBuilder("explorer.exe", absoluteExistingDirectory.toString()).start();
                return;
            } catch (IOException ex) {
                firstErr = ex;
            }
            try {
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(absoluteExistingDirectory.toFile());
                    return;
                }
            } catch (Throwable desktopErr) {
                if (firstErr != null) {
                    firstErr.addSuppressed(desktopErr);
                } else if (desktopErr instanceof IOException ioe) {
                    firstErr = ioe;
                } else {
                    firstErr = new IOException(desktopErr.getMessage(), desktopErr);
                }
            }
            throw firstErr != null ? firstErr : new IOException("无法启动 Windows 资源管理器");
        }

        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().open(absoluteExistingDirectory.toFile());
            return;
        }
        throw new IOException("当前桌面环境不支持打开文件夹");
    }
}
