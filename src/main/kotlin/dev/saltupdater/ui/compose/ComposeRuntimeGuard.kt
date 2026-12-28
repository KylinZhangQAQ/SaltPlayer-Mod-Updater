package dev.saltupdater.ui.compose

import dev.saltupdater.core.Log
import java.awt.Window
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * Runtime safety guard for Compose/Skiko host integration.
 *
 * Enforces the Phase 0 / Phase 0.5 verified fallback contract:
 * - Catches [LinkageError] (host ABI drift / missing class or method) and falls back to Swing.
 * - Catches [RuntimeException] during Compose window creation/init and falls back to Swing.
 * - NEVER swallows [OutOfMemoryError] or other serious JVM [Error]s.
 */
object ComposeRuntimeGuard {
    private val cachedAvailability = AtomicInteger(-1) // -1 = unknown, 0 = false, 1 = true

    @JvmStatic
    fun isComposeAvailable(): Boolean {
        val cached = cachedAvailability.get()
        if (cached != -1) return cached == 1
        val ok = try {
            val cl = ComposeRuntimeGuard::class.java.classLoader
            Class.forName("androidx.compose.runtime.Composer", false, cl)
            Class.forName("androidx.compose.ui.awt.ComposeWindow", false, cl)
            Class.forName("org.jetbrains.skiko.SkiaLayer", false, cl)
            true
        } catch (_: LinkageError) {
            false
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        cachedAvailability.compareAndSet(-1, if (ok) 1 else 0)
        return ok
    }

    /** Clears cached probe result (for unit tests). */
    @JvmStatic
    fun resetCacheForTests() {
        cachedAvailability.set(-1)
    }

    /**
     * Attempts [composeOpener]; on [LinkageError] or [RuntimeException] disposes any
     * partially created window, logs diagnostics, and invokes [swingFallback] once.
     * Serious JVM [Error]s such as [OutOfMemoryError] propagate untouched.
     */
    @JvmStatic
    fun <T : Window> openSafe(
        featureName: String,
        composeOpener: Supplier<T?>,
        swingFallback: Supplier<T>,
        onFallback: ((Throwable) -> Unit)? = null
    ): T {
        var created: T? = null
        try {
            created = composeOpener.get()
            if (created != null) {
                return created
            }
            val ex = IllegalStateException("Compose opener returned null for $featureName")
            Log.warn("Compose 初始化返回空窗口 ($featureName)，回退到 Swing 实现")
            onFallback?.invoke(ex)
        } catch (le: LinkageError) {
            disposeQuietly(created)
            Log.warn("Compose ABI/依赖不兼容 ($featureName): ${le.javaClass.simpleName}: ${le.message}，已安全回退到 Swing 实现")
            onFallback?.invoke(le)
        } catch (re: RuntimeException) {
            disposeQuietly(created)
            Log.warn("Compose 窗口初始化异常 ($featureName): ${re.javaClass.simpleName}: ${re.message}，已安全回退到 Swing 实现")
            onFallback?.invoke(re)
        }
        return swingFallback.get()
    }

    private fun disposeQuietly(window: Window?) {
        if (window != null) {
            try {
                window.isVisible = false
                window.dispose()
            } catch (_: RuntimeException) {
            }
        }
    }
}
