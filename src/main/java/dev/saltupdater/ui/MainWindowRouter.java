package dev.saltupdater.ui;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.MediaByteCache;

import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Pure Compose router for the Update Center Main Window. */
public final class MainWindowRouter {
    public enum Mode { COMPOSE }

    private MainWindowRouter() {
    }

    public static Mode defaultMode() {
        return Mode.COMPOSE;
    }

    public static Window open(Theme theme,
                              MainWindowController controller,
                              MediaByteCache mediaByteCache,
                              Runnable onClosed,
                              Consumer<Throwable> onError) {
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            Method isAvail = guardCls.getMethod("isComposeAvailable");
            if (!Boolean.TRUE.equals(isAvail.invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                Log.warn("Compose 运行时不可用，无法打开主窗口");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> winCls = Class.forName("dev.saltupdater.ui.compose.ComposeMainWindow");
            Method openMethod = winCls.getMethod(
                    "openWithController",
                    Theme.class,
                    MainWindowController.class,
                    MediaByteCache.class,
                    Runnable.class,
                    String.class,
                    Class.forName("dev.saltupdater.ui.compose.ComposeThemeState")
            );
            Object handle = openMethod.invoke(null, theme, controller, mediaByteCache, onClosed, null, null);
            Method getWindow = handle.getClass().getMethod("getWindow");
            return (Window) getWindow.invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) {
                throw (Error) cause;
            }
            Log.warn("Compose 主窗口初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 主窗口加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }
}
