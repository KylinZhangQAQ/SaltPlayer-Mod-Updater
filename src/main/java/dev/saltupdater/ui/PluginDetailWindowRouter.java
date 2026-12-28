package dev.saltupdater.ui;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.MediaByteCache;
import dev.saltupdater.core.ModRow;

import javax.swing.JFrame;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Pure Compose router for the standalone Plugin Detail window. */
public final class PluginDetailWindowRouter {
    public enum Mode { COMPOSE }

    private PluginDetailWindowRouter() {
    }

    public static Mode defaultMode() {
        return Mode.COMPOSE;
    }

    public static Window open(JFrame owner,
                              Theme theme,
                              ModRow row,
                              PluginDetailController controller,
                              MediaByteCache mediaByteCache,
                              Runnable onClosed,
                              Consumer<Throwable> onError) {
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            if (!Boolean.TRUE.equals(guardCls.getMethod("isComposeAvailable").invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> winCls = Class.forName("dev.saltupdater.ui.compose.ComposePluginDetailWindow");
            Method openMethod = winCls.getMethod(
                    "openWithController",
                    Window.class,
                    Theme.class,
                    PluginDetailController.class,
                    MediaByteCache.class,
                    Runnable.class,
                    String.class,
                    Class.forName("dev.saltupdater.ui.compose.ComposeThemeState")
            );
            if (row != null) {
                controller.selectRow(row);
            }
            Object handle = openMethod.invoke(null, owner, theme, controller, mediaByteCache, onClosed, null, null);
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose 插件详情窗口初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 插件详情窗口加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }
}
