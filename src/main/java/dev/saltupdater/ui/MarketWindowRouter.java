package dev.saltupdater.ui;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.MediaByteCache;

import javax.swing.JFrame;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Pure Compose router for the Plugin Market window. */
public final class MarketWindowRouter {
    public enum Mode { COMPOSE }

    private MarketWindowRouter() {
    }

    public static Mode defaultMode() {
        return Mode.COMPOSE;
    }

    public static Window open(JFrame owner,
                              Theme theme,
                              MarketController controller,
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
            Class<?> winCls = Class.forName("dev.saltupdater.ui.compose.ComposeMarketWindow");
            Method openMethod = winCls.getMethod(
                    "openWithController",
                    Window.class,
                    Theme.class,
                    MarketController.class,
                    MediaByteCache.class,
                    Runnable.class,
                    String.class,
                    Class.forName("dev.saltupdater.ui.compose.ComposeThemeState")
            );
            Object handle = openMethod.invoke(null, owner, theme, controller, mediaByteCache, onClosed, null, null);
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose 插件市场窗口初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 插件市场窗口加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }
}
