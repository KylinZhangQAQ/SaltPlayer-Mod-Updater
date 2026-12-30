package dev.saltupdater.ui;

import dev.saltupdater.core.HttpReadmeRepository;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.MediaByteCache;
import dev.saltupdater.core.ReadmeRepository;
import dev.saltupdater.core.Settings;

import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Pure Compose router for the standalone README reader window. */
public final class ReadmeWindowRouter {
    public enum Mode { COMPOSE }

    private ReadmeWindowRouter() {
    }

    public static Mode defaultMode() {
        return Mode.COMPOSE;
    }

    public static Window open(Window owner,
                              Theme theme,
                              MediaByteCache mediaByteCache,
                              Settings settings,
                              ReadmeRepository repository,
                              String pluginName,
                              String repoFullName,
                              String repoHtmlUrl,
                              MarkdownDocument document,
                              Consumer<Throwable> onError) {
        ReadmeRepository repo = repository != null ? repository : new HttpReadmeRepository(settings);
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            if (!Boolean.TRUE.equals(guardCls.getMethod("isComposeAvailable").invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> composeCls = Class.forName("dev.saltupdater.ui.compose.ComposeReadmeWindow");
            Method openMethod = composeCls.getMethod(
                    "openWithRepository",
                    Window.class,
                    Theme.class,
                    MediaByteCache.class,
                    ReadmeRepository.class,
                    String.class,
                    String.class,
                    String.class,
                    MarkdownDocument.class,
                    String.class,
                    Class.forName("dev.saltupdater.ui.compose.ComposeThemeState")
            );
            Object handle = openMethod.invoke(
                    null,
                    owner,
                    theme,
                    mediaByteCache,
                    repo,
                    pluginName,
                    repoFullName,
                    repoHtmlUrl,
                    document,
                    null,
                    null
            );
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose README 阅读器初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose README 阅读器加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }

    public static Window openChangelog(Window owner,
                                       Theme theme,
                                       MediaByteCache mediaByteCache,
                                       Settings settings,
                                       ReadmeRepository repository,
                                       String pluginId,
                                       String pluginName,
                                       String version,
                                       String repoFullName,
                                       String repoHtmlUrl,
                                       String releaseUrl,
                                       String changelogMarkdown,
                                       Consumer<Throwable> onError) {
        ReadmeRepository repo = repository != null ? repository : new HttpReadmeRepository(settings);
        try {
            Class<?> guardCls = Class.forName("dev.saltupdater.ui.compose.ComposeRuntimeGuard");
            if (!Boolean.TRUE.equals(guardCls.getMethod("isComposeAvailable").invoke(null))) {
                RuntimeException ex = new IllegalStateException("Host Compose runtime unavailable");
                if (onError != null) onError.accept(ex);
                return null;
            }
            Class<?> composeCls = Class.forName("dev.saltupdater.ui.compose.ComposeReadmeWindow");
            Method openMethod = composeCls.getMethod(
                    "openChangelog",
                    Window.class,
                    Theme.class,
                    MediaByteCache.class,
                    ReadmeRepository.class,
                    String.class,
                    String.class,
                    String.class,
                    String.class,
                    String.class,
                    String.class,
                    String.class,
                    String.class,
                    Class.forName("dev.saltupdater.ui.compose.ComposeThemeState")
            );
            Object handle = openMethod.invoke(
                    null,
                    owner,
                    theme,
                    mediaByteCache,
                    repo,
                    pluginId,
                    pluginName,
                    version,
                    repoFullName,
                    repoHtmlUrl,
                    releaseUrl,
                    changelogMarkdown,
                    null,
                    null
            );
            return (Window) handle.getClass().getMethod("getWindow").invoke(handle);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            Log.warn("Compose 更新日志阅读器初始化失败: " + cause);
            if (onError != null) onError.accept(cause);
        } catch (LinkageError | RuntimeException | ReflectiveOperationException ex) {
            Log.warn("Compose 更新日志阅读器加载失败: " + ex);
            if (onError != null) onError.accept(ex);
        }
        return null;
    }
}
