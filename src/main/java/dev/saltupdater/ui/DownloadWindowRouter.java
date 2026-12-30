package dev.saltupdater.ui;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UpdateService;

import javax.swing.JFrame;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Pure Compose router for the Download Manager window. */
public final class DownloadWindowRouter {
    public enum Mode { COMPOSE }

    private DownloadWindowRouter() {
    }

    public static Mode defaultMode() {
        return Mode.COMPOSE;
    }

    public static Window openWithController(JFrame owner,
                                            Theme theme,
                                            DownloadManagerController controller,
                                            Runnable onClosed,
                                            Consumer<Throwable> onError) {
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            if (!Boolean.TRUE.equals(guardCls.getMethod("isComposeAvailable").invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> winCls = Class.forName("dev.saltupdater.ui.compose.ComposeDownloadManagerWindow");
            Class<?> themeStateCls = Class.forName("dev.saltupdater.ui.compose.ComposeThemeState");
            Method openMethod = winCls.getMethod(
                    "openWithController",
                    Window.class,
                    Theme.class,
                    DownloadManagerController.class,
                    boolean.class,
                    Runnable.class,
                    String.class,
                    themeStateCls
            );
            Object handle = openMethod.invoke(null, owner, theme, controller, false, onClosed, null, null);
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose 下载管理窗口初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 下载管理窗口加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }

    public static Window open(JFrame owner,
                              Theme theme,
                              List<ModRow> tasks,
                              Map<ModRow, String> details,
                              Map<String, Long> startedAt,
                              UpdateService service,
                              Runnable onClosed,
                              Consumer<Throwable> onError) {
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            if (!Boolean.TRUE.equals(guardCls.getMethod("isComposeAvailable").invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> winCls = Class.forName("dev.saltupdater.ui.compose.ComposeDownloadManagerWindow");
            Method openMethod = winCls.getMethod(
                    "open",
                    Window.class,
                    Theme.class,
                    List.class,
                    Map.class,
                    Map.class,
                    UpdateService.class,
                    Runnable.class
            );
            Object handle = openMethod.invoke(null, owner, theme, tasks, details, startedAt, service, onClosed);
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose 下载管理窗口初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 下载管理窗口加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }
}
