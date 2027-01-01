package dev.saltupdater.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.awt.ComposeWindow
import dev.saltupdater.core.Log
import dev.saltupdater.core.WindowBoundsStore
import dev.saltupdater.ui.AppWindowIcon
import dev.saltupdater.ui.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Frame
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowStateListener
import java.beans.PropertyChangeListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Canonical default & min/max size specification for a Compose window type.
 * Decoupled from first-open coordinates so global reset always restores each window
 * to its own design dimensions on its currently owned monitor.
 */
data class WindowDefaultSpec(
    val defaultWidth: Int,
    val defaultHeight: Int,
    val minWidth: Int,
    val minHeight: Int,
    val maxWidth: Int = Int.MAX_VALUE,
    val maxHeight: Int = Int.MAX_VALUE
)

/**
 * Centralized registry of default dimensions for every Compose window type in the plugin.
 */
object WindowDefaultSpecs {
    private val specs: Map<String, WindowDefaultSpec> = mapOf(
        "main" to WindowDefaultSpec(1200, 780, 960, 640),
        "settings" to WindowDefaultSpec(734, 790, 580, 460),
        "easter-egg-settings" to WindowDefaultSpec(560, 532, 500, 480),
        "festival-greeting-card" to WindowDefaultSpec(500, 484, 460, 445, 719, 696),
        "festival-catalog" to WindowDefaultSpec(760, 640, 640, 520),
        "solar-term-catalog" to WindowDefaultSpec(780, 650, 660, 520),
        "download" to WindowDefaultSpec(780, 520, 560, 380),
        "backup-manager" to WindowDefaultSpec(720, 480, 620, 380),
        "github-token-guide" to WindowDefaultSpec(700, 680, 600, 540),
        "plugin-market" to WindowDefaultSpec(940, 660, 700, 480),
        "market" to WindowDefaultSpec(940, 660, 700, 480),
        "installed" to WindowDefaultSpec(860, 640, 640, 460),
        "detail" to WindowDefaultSpec(760, 640, 560, 440),
        "readme" to WindowDefaultSpec(1140, 760, 760, 520)
    )

    @JvmStatic
    fun forKey(rawKey: String, fallback: WindowDefaultSpec? = null): WindowDefaultSpec {
        val type = WindowBoundsStore.normalizeType(rawKey)
        return specs[type] ?: fallback ?: WindowDefaultSpec(760, 600, 500, 400)
    }

    @JvmStatic
    fun allRegisteredTypes(): Set<String> = specs.keys
}

/**
 * Unified lifecycle handle for a ComposeWindow.
 * Guarantees idempotent close, CoroutineScope cancellation, registry removal,
 * post-dispose protection, default-size ownership, and last-valid monitor tracking.
 */
class ComposeWindowHandle(
    val key: String,
    val window: ComposeWindow,
    val scope: CoroutineScope,
    val defaultSpec: WindowDefaultSpec = WindowDefaultSpecs.forKey(key),
    initialMonitorId: String = "",
    initialWorkArea: Rectangle? = null
) {
    private val disposed = AtomicBoolean(false)
    private val closeListeners = CopyOnWriteArrayList<Runnable>()

    @Volatile
    var lastValidMonitorId: String = initialMonitorId

    @Volatile
    var lastValidWorkArea: Rectangle? = initialWorkArea?.let { Rectangle(it) }

    fun updateMonitorOwnership(monitor: WindowBoundsStore.MonitorInfo?) {
        if (monitor != null && monitor.id.isNotBlank()) {
            lastValidMonitorId = monitor.id
            lastValidWorkArea = Rectangle(monitor.workArea)
        }
    }

    fun isDisposed(): Boolean = disposed.get()

    fun addOnDispose(action: Runnable) {
        if (disposed.get()) {
            try { action.run() } catch (_: RuntimeException) {}
            return
        }
        closeListeners.addIfAbsent(action)
    }

    fun focusWindow() {
        if (disposed.get()) return
        val act = Runnable {
            if (disposed.get() || !window.isDisplayable) return@Runnable
            if ((window.extendedState and Frame.ICONIFIED) != 0) {
                window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
            }
            window.isVisible = true
            window.toFront()
            window.requestFocus()
        }
        if (SwingUtilities.isEventDispatchThread()) act.run() else SwingUtilities.invokeLater(act)
    }

    /** Idempotent close & full resource cleanup. */
    fun close() {
        if (!disposed.compareAndSet(false, true)) return
        ComposeWindowRegistry.unregister(key, this)
        try {
            scope.cancel("ComposeWindow closed: $key")
        } catch (_: RuntimeException) {
        }
        for (listener in closeListeners) {
            try {
                listener.run()
            } catch (ex: RuntimeException) {
                Log.warn("ComposeWindow close listener error ($key): ${ex.message}")
            }
        }
        closeListeners.clear()
        val disposeUi = Runnable {
            try {
                if (window.isDisplayable) {
                    window.isVisible = false
                    window.dispose()
                }
            } catch (ex: RuntimeException) {
                Log.warn("ComposeWindow dispose error ($key): ${ex.message}")
            }
        }
        if (SwingUtilities.isEventDispatchThread()) disposeUi.run() else SwingUtilities.invokeLater(disposeUi)
    }

    internal fun markClosedFromSystemEvent() {
        if (!disposed.compareAndSet(false, true)) return
        ComposeWindowRegistry.unregister(key, this)
        try {
            scope.cancel("ComposeWindow system-closed: $key")
        } catch (_: RuntimeException) {
        }
        for (listener in closeListeners) {
            try {
                listener.run()
            } catch (ex: RuntimeException) {
                Log.warn("ComposeWindow close listener error ($key): ${ex.message}")
            }
        }
        closeListeners.clear()
    }
}

/**
 * Registry preventing duplicate business windows for the same key and supporting
 * clean plugin-stop disposal.
 */
object ComposeWindowRegistry {
    private val openWindows = ConcurrentHashMap<String, ComposeWindowHandle>()

    @JvmStatic
    fun get(key: String): ComposeWindowHandle? {
        val h = openWindows[key] ?: return null
        if (h.isDisposed() || !h.window.isDisplayable) {
            openWindows.remove(key, h)
            return null
        }
        return h
    }

    internal fun register(key: String, handle: ComposeWindowHandle) {
        openWindows[key] = handle
    }

    internal fun unregister(key: String, handle: ComposeWindowHandle) {
        openWindows.remove(key, handle)
    }

    @JvmStatic
    fun activeCount(): Int = openWindows.size

    @JvmStatic
    fun closeAll() {
        val snapshot = ArrayList(openWindows.values)
        for (handle in snapshot) {
            handle.close()
        }
    }

    @JvmStatic
    fun isRegisteredWindow(window: Window?): Boolean {
        if (window == null) return false
        for (handle in openWindows.values) {
            if (!handle.isDisposed() && handle.window === window) return true
        }
        return false
    }

    @JvmStatic
    fun findKeyForWindow(window: Window?): String? {
        if (window == null) return null
        for ((k, handle) in openWindows) {
            if (!handle.isDisposed() && handle.window === window) return k
        }
        return null
    }

    /** Synchronizes opaque AWT backing panes for all currently open Compose windows. */
    @JvmStatic
    fun syncBackdropForAll(dark: Boolean) {
        for (handle in openWindows.values) {
            if (!handle.isDisposed()) {
                ComposeWindowFactory.syncBackdropForTheme(handle.window, dark)
            }
        }
    }

    /**
     * Global window reset: restores EVERY currently open Compose window (main + all secondary
     * windows) to its own canonical default dimensions, centered cleanly within its currently
     * owned monitor's usable work area — preserving Monitor 2 ownership even if dragged
     * completely off-screen — without closing, recreating, or losing any page/business state.
     *
     * Also clears persisted bounds for currently closed windows so they reopen cleanly at
     * their defaults on next launch.
     */
    @JvmStatic
    fun resetAllOpenWindowsToDefault(): Int {
        val snapshot = ArrayList(openWindows.values).filter { !it.isDisposed() }
        val openTypes = snapshot.map { WindowBoundsStore.normalizeType(it.key) }.filter { it.isNotEmpty() }.toSet()

        // Clear persisted bounds for closed windows so they also reopen at default sizes next time
        val savedKeys = ArrayList(WindowBoundsStore.get().snapshot().keys)
        for (savedType in savedKeys) {
            if (savedType !in openTypes) {
                WindowBoundsStore.get().clearRecord(savedType)
            }
        }

        if (snapshot.isEmpty()) {
            WindowBoundsStore.get().clearRecord(ComposeMainWindow.WINDOW_KEY)
            return 0
        }

        val resetAction = Runnable {
            val monitors = WindowBoundsStore.currentMonitors()
            val fallbackGc = WindowPositioner.resolveTargetGraphicsConfiguration(null)
            val fallbackMonitor = WindowBoundsStore.MonitorInfo.from(fallbackGc)
            val darkNow = try {
                ComposeThemeState.shared(Theme("", 100)).colors.dark
            } catch (_: RuntimeException) {
                false
            }

            for (handle in snapshot) {
                if (handle.isDisposed()) continue
                val win = handle.window
                if (!win.isDisplayable) continue
                try {
                    if ((win.extendedState and (Frame.MAXIMIZED_BOTH or Frame.ICONIFIED)) != 0) {
                        win.extendedState = Frame.NORMAL
                    }
                    val targetMonitor = WindowBoundsStore.resolveOwningMonitor(
                        win.bounds,
                        monitors,
                        handle.lastValidMonitorId,
                        fallbackMonitor
                    )
                    val spec = handle.defaultSpec
                    val target = WindowBoundsStore.computeResetBounds(
                        targetMonitor,
                        spec.defaultWidth,
                        spec.defaultHeight,
                        spec.minWidth,
                        spec.minHeight
                    )
                    win.isLocationByPlatform = false
                    win.setBounds(target.x, target.y, target.width, target.height)
                    handle.updateMonitorOwnership(targetMonitor)
                    if (handle.key.startsWith("festival-greeting-card")) {
                        NativeWindowStyle.applyImmersiveCardBorder(win, dark = darkNow)
                    } else {
                        NativeWindowStyle.applyRoundedCorners(win, rounded = true, dark = darkNow)
                    }
                    ComposeDpiSurfaceGuard.resyncNow(win, handle.key, "global-reset")
                    val normType = WindowBoundsStore.normalizeType(handle.key)
                    if (normType.isNotEmpty()) {
                        WindowBoundsStore.get().saveImmediate(
                            WindowBoundsStore.Record(
                                handle.key,
                                target.x,
                                target.y,
                                target.width,
                                target.height,
                                targetMonitor.id,
                                targetMonitor.bounds,
                                targetMonitor.dpiScale
                            )
                        )
                    }
                    Log.info(
                        "GlobalWindowReset [${handle.key}] monitor=${targetMonitor.id} " +
                            "dpi=${"%.2f".format(targetMonitor.dpiScale)} " +
                            "bounds=${target.x},${target.y},${target.width}x${target.height}"
                    )
                } catch (ex: Throwable) {
                    Log.warn("GlobalWindowReset [${handle.key}] failed: ${ex.message}")
                }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) resetAction.run() else SwingUtilities.invokeLater(resetAction)
        return snapshot.size
    }
}

/**
 * Unified, multi-monitor & HiDPI-safe window positioning calculator.
 *
 * Rules:
 * 1. If a visible parent/owner window exists, center the child relative to parent bounds:
 *    X = Xp + (Wp - Wc) / 2, Y =Yp + (Hp - Hc) / 2.
 * 2. If no explicit owner is passed, fall back to the visible Salt Player host window;
 *    if none is available, center within the active monitor's usable work area (excluding taskbar).
 * 3. Always clamp strictly inside the target monitor's usable work area so windows never spawn
 *    off-screen or under the taskbar, even when the parent is near a screen edge or on a secondary monitor.
 */
object WindowPositioner {
    @JvmStatic
    fun computeCenteredLocation(
        parentBounds: Rectangle?,
        workArea: Rectangle,
        childWidth: Int,
        childHeight: Int
    ): Point {
        val w = maxOf(1, childWidth)
        val h = maxOf(1, childHeight)
        val rawX: Int
        val rawY: Int
        if (parentBounds != null && parentBounds.width > 0 && parentBounds.height > 0) {
            rawX = parentBounds.x + (parentBounds.width - w) / 2
            rawY = parentBounds.y + (parentBounds.height - h) / 2
        } else {
            rawX = workArea.x + (workArea.width - w) / 2
            rawY = workArea.y + (workArea.height - h) / 2
        }
        val maxX = workArea.x + maxOf(0, workArea.width - w)
        val maxY = workArea.y + maxOf(0, workArea.height - h)
        val clampedX = rawX.coerceIn(workArea.x, maxX)
        val clampedY = rawY.coerceIn(workArea.y, maxY)
        return Point(clampedX, clampedY)
    }

    @JvmStatic
    fun usableWorkArea(gc: GraphicsConfiguration): Rectangle {
        val b = gc.bounds
        val insets = try {
            Toolkit.getDefaultToolkit().getScreenInsets(gc)
        } catch (_: RuntimeException) {
            java.awt.Insets(0, 0, 0, 0)
        }
        return Rectangle(
            b.x + insets.left,
            b.y + insets.top,
            maxOf(1, b.width - insets.left - insets.right),
            maxOf(1, b.height - insets.top - insets.bottom)
        )
    }

    @JvmStatic
    fun resolveEffectiveOwner(explicitOwner: Window?): Window? {
        if (explicitOwner != null && explicitOwner.isShowing && explicitOwner.width > 0 && explicitOwner.height > 0) {
            return explicitOwner
        }
        // Fallback 1: our own open UpdateCenter main window (if opening a sub-window with null owner)
        ComposeWindowRegistry.get("update-center-main")?.window?.let { mainW ->
            if (mainW.isShowing && mainW.width > 0 && mainW.height > 0) return mainW
        }
        // Fallback 2: Salt Player host main window (largest visible non-plugin top-level window)
        var bestHost: Window? = null
        var bestArea = 0L
        for (w in Window.getWindows()) {
            if (w == null || !w.isShowing || !w.isDisplayable) continue
            if (ComposeWindowRegistry.isRegisteredWindow(w)) continue
            if (w.width < 200 || w.height < 150) continue
            val area = w.width.toLong() * w.height.toLong()
            if (area > bestArea) {
                bestArea = area
                bestHost = w
            }
        }
        return bestHost
    }

    @JvmStatic
    fun resolveTargetGraphicsConfiguration(owner: Window?): GraphicsConfiguration? {
        owner?.graphicsConfiguration?.let { return it }
        try {
            MouseInfo.getPointerInfo()?.device?.defaultConfiguration?.let { return it }
        } catch (_: RuntimeException) {
        }
        return try {
            GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        } catch (_: RuntimeException) {
            null
        }
    }

    @JvmStatic
    fun findGraphicsConfigurationById(monitorId: String?): GraphicsConfiguration? {
        if (monitorId.isNullOrBlank()) return null
        return try {
            for (dev in GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices) {
                if (dev != null && dev.iDstring == monitorId) {
                    return dev.defaultConfiguration
                }
            }
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Resolves target bounds AND target GraphicsConfiguration BEFORE constructing ComposeWindow,
     * so AWT WWindowPeer and Compose Density initialize directly on the target monitor's DPI
     * (e.g. 2K 100% scale=1.00) without ever flashing at the primary 4K 150% size.
     */
    data class InitialPlacement(
        val resolved: WindowBoundsStore.ResolvedBounds,
        val targetGc: GraphicsConfiguration?,
        val parentBounds: Rectangle?
    )

    @JvmStatic
    fun resolveInitialPlacement(
        explicitOwner: Window?,
        width: Int,
        height: Int,
        minWidth: Int,
        minHeight: Int,
        key: String
    ): InitialPlacement {
        val effectiveOwner = resolveEffectiveOwner(explicitOwner)
        val fallbackGc = resolveTargetGraphicsConfiguration(effectiveOwner)
        val fallbackMonitor = WindowBoundsStore.MonitorInfo.from(fallbackGc)
        val parentBounds = if (effectiveOwner != null && effectiveOwner.isShowing) effectiveOwner.bounds else null
        val monitors = WindowBoundsStore.currentMonitors()
        val saved = WindowBoundsStore.get().getRecord(key)
        val resolved = WindowBoundsStore.resolveInitialBounds(
            saved,
            monitors,
            parentBounds,
            fallbackMonitor,
            width,
            height,
            minWidth,
            minHeight
        )
        val targetGc = findGraphicsConfigurationById(resolved.targetMonitor?.id) ?: fallbackGc
        return InitialPlacement(resolved, targetGc, parentBounds)
    }

    @JvmStatic
    fun applyInitialPlacement(window: Window, placement: InitialPlacement, key: String) {
        val resolved = placement.resolved
        window.isLocationByPlatform = false
        window.size = Dimension(resolved.bounds.width, resolved.bounds.height)
        window.setLocation(resolved.bounds.x, resolved.bounds.y)
        if (resolved.recoveredFromFallback && resolved.targetMonitor != null) {
            val tm = resolved.targetMonitor
            WindowBoundsStore.get().recordDebounced(
                WindowBoundsStore.Record(
                    key,
                    resolved.bounds.x,
                    resolved.bounds.y,
                    resolved.bounds.width,
                    resolved.bounds.height,
                    tm.id,
                    tm.bounds,
                    tm.dpiScale
                )
            )
        }
        val monId = resolved.targetMonitor?.id ?: "default"
        val dpiScale = resolved.targetMonitor?.dpiScale ?: 1.0
        Log.info(
            "WindowPositioner [$key] reason=${resolved.reason} monitor=$monId dpi=${"%.2f".format(dpiScale)} " +
                "parent=${placement.parentBounds?.let { "${it.x},${it.y},${it.width}x${it.height}" } ?: "none"} " +
                "bounds=${resolved.bounds.x},${resolved.bounds.y},${resolved.bounds.width}x${resolved.bounds.height}"
        )
    }

    @JvmStatic
    fun positionWindow(window: Window, explicitOwner: Window?, width: Int, height: Int, key: String) {
        positionWindow(window, explicitOwner, width, height, 720, 500, key)
    }

    @JvmStatic
    fun positionWindow(
        window: Window,
        explicitOwner: Window?,
        width: Int,
        height: Int,
        minWidth: Int,
        minHeight: Int,
        key: String
    ) {
        val placement = resolveInitialPlacement(explicitOwner, width, height, minWidth, minHeight, key)
        applyInitialPlacement(window, placement, key)
    }
}

/**
 * Cross-monitor DPI surface resync guard for ComposeWindow on Windows mixed-DPI setups
 * (e.g. 4K 150% <-> 2K 100%).
 *
 * Root cause addressed:
 * When a ComposeWindow moves between monitors with different DPI scales, Skiko's one-shot
 * peerBufferSizeFixJob can execute before Windows finishes WM_DPICHANGED, leaving the child
 * HardwareLayer / DXGI swapchain stuck at the old scale (e.g. 1.0 / 1.5 = 2/3 viewport crop)
 * with misaligned pointer hit-testing.
 *
 * This guard listens to graphicsConfiguration and move/resize transitions, performs zero
 * per-frame work when scale is unchanged, and triggers a coalesced post-WM_DPICHANGED
 * SkiaLayer + HardwareLayer bounds & contentScale resync + immediate render.
 */
object ComposeDpiSurfaceGuard {
    @JvmStatic
    fun findSkiaLayer(root: Component?): SkiaLayer? {
        if (root == null) return null
        if (root is SkiaLayer) return root
        if (root is Container) {
            for (child in root.components) {
                val found = findSkiaLayer(child)
                if (found != null) return found
            }
        }
        return null
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @JvmStatic
    fun resyncNow(window: ComposeWindow, key: String, reason: String) {
        if (!window.isDisplayable || !window.isShowing) return
        val skiaLayer = findSkiaLayer(window.contentPane) ?: findSkiaLayer(window.rootPane)
        val cp = window.contentPane
        val cw = cp?.width ?: window.width
        val ch = cp?.height ?: window.height
        if (cw <= 0 || ch <= 0) return

        try {
            if (skiaLayer != null) {
                skiaLayer.checkContentScale()
                if (skiaLayer.width != cw || skiaLayer.height != ch) {
                    skiaLayer.setBounds(0, 0, cw, ch)
                }
                val canvas = skiaLayer.canvas
                if (canvas != null) {
                    // Nudge native child HWND peer so WCanvasPeer recalculates physical pixel buffer
                    // at the new monitor's DPI after WM_DPICHANGED settles.
                    canvas.setSize(cw, ch)
                    canvas.setLocation(1, 0)
                    canvas.setLocation(0, 0)
                }
                skiaLayer.reshape(0, 0, cw, ch)
                skiaLayer.revalidate()
                skiaLayer.needRedraw()
            }
            window.revalidate()
            window.repaint()
            window.renderImmediately()
            val gc = window.graphicsConfiguration
            val sx = gc?.defaultTransform?.scaleX ?: 1.0
            val monId = gc?.device?.iDstring ?: "unknown"
            val canvasSize = skiaLayer?.canvas?.let { "${it.width}x${it.height}" } ?: "null"
            Log.info(
                "ComposeDpiSync [$key] reason=$reason monitor=$monId dpi=${"%.2f".format(sx)} " +
                    "win=${window.x},${window.y},${window.width}x${window.height} cp=${cw}x${ch} canvas=$canvasSize"
            )
        } catch (ex: Throwable) {
            Log.warn("ComposeDpiSync [$key] resync error: ${ex.message}")
        }
    }

    @JvmStatic
    fun install(window: ComposeWindow, handle: ComposeWindowHandle, trackingArmed: AtomicBoolean) {
        val key = handle.key
        var lastScaleX = window.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0
        var lastScaleY = window.graphicsConfiguration?.defaultTransform?.scaleY ?: 1.0
        var lastMonitorId = window.graphicsConfiguration?.device?.iDstring ?: ""

        val settleTimer = Timer(140, null)
        settleTimer.isRepeats = false
        settleTimer.addActionListener {
            if (handle.isDisposed() || !window.isDisplayable || !window.isShowing) return@addActionListener
            // Never disturb an in-flight Win32 native drag (WM_ENTERSIZEMOVE) while LBUTTON is still held.
            if (NativeWindowDrag.isLeftMouseButtonDown()) {
                settleTimer.restart()
                return@addActionListener
            }
            resyncNow(window, key, "dpi-settle-140ms")
        }

        fun checkAndScheduleDpiResync(source: String) {
            if (handle.isDisposed() || !window.isDisplayable) return
            val gc = window.graphicsConfiguration ?: return
            val tx = gc.defaultTransform
            val nx = tx?.scaleX ?: 1.0
            val ny = tx?.scaleY ?: 1.0
            val nMon = gc.device?.iDstring ?: ""
            val scaleChanged = abs(nx - lastScaleX) > 0.001 || abs(ny - lastScaleY) > 0.001
            val monitorChanged = nMon.isNotEmpty() && nMon != lastMonitorId
            if (!scaleChanged && !monitorChanged) return

            val prevScale = lastScaleX
            lastScaleX = nx
            lastScaleY = ny
            lastMonitorId = nMon
            NativeWindowDrag.notifyDpiChanged(window)
            if (NativeWindowDrag.diagnosticsEnabled) {
                Log.info(
                    "ComposeDpiSync [$key] detected $source transition: scale=${"%.2f".format(prevScale)}->${"%.2f".format(nx)} " +
                        "monitor=$nMon lbuttonDown=${NativeWindowDrag.isLeftMouseButtonDown()}"
                )
            }
            if (!NativeWindowDrag.isLeftMouseButtonDown()) {
                SwingUtilities.invokeLater {
                    if (!handle.isDisposed() && window.isDisplayable && window.isShowing && !NativeWindowDrag.isLeftMouseButtonDown()) {
                        resyncNow(window, key, "$source-immediate")
                    }
                }
            }
            settleTimer.restart()
        }

        fun recordCurrentBounds() {
            if (!trackingArmed.get() || handle.isDisposed() || !window.isShowing) return
            val state = window.extendedState
            if ((state and Frame.ICONIFIED) != 0 || (state and Frame.MAXIMIZED_BOTH) != 0) return
            val b = window.bounds
            if (b.width < 200 || b.height < 150) return
            // Update last-valid monitor ownership ONLY when the window intersects a connected monitor;
            // if dragged completely off-screen, preserve handle.lastValidMonitorId for accurate reset!
            val intersecting = WindowBoundsStore.findBestIntersectingMonitor(b, WindowBoundsStore.currentMonitors())
            if (intersecting != null) {
                handle.updateMonitorOwnership(intersecting)
                WindowBoundsStore.get().recordDebounced(
                    WindowBoundsStore.Record(key, b.x, b.y, b.width, b.height, intersecting.id, intersecting.bounds, intersecting.dpiScale)
                )
            }
        }

        val gcListener = PropertyChangeListener {
            checkAndScheduleDpiResync("graphicsConfiguration")
        }
        val compListener = object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent?) {
                checkAndScheduleDpiResync("componentMoved")
                // Skip synchronous Toolkit.getScreenInsets + ScheduledFuture churn during active drag;
                // final bounds are recorded once cleanly when drag ends.
                if (!NativeWindowDrag.isDragging()) {
                    recordCurrentBounds()
                }
            }

            override fun componentResized(e: ComponentEvent?) {
                checkAndScheduleDpiResync("componentResized")
                if (!NativeWindowDrag.isDragging()) {
                    recordCurrentBounds()
                }
            }
        }

        window.addPropertyChangeListener("graphicsConfiguration", gcListener)
        window.addComponentListener(compListener)
        handle.addOnDispose(Runnable {
            settleTimer.stop()
            NativeWindowDrag.cancelActiveDragForWindow(window)
            window.removePropertyChangeListener("graphicsConfiguration", gcListener)
            window.removeComponentListener(compListener)
            WindowBoundsStore.get().flushNow()
        })
    }
}

/**
 * Pre-cached Win32 native drag API bindings (Strategy C).
 * Loaded lazily ONLY when native drag is invoked on Windows, keeping headless unit tests
 * without JNA on the classpath completely safe while eliminating all per-frame reflection.
 */
private object Win32DragApi {
    private const val GA_ROOT = 2
    private const val VK_LBUTTON = 0x01
    private const val WM_CANCELMODE = 0x001F
    private const val CREATE_WAITABLE_TIMER_HIGH_RESOLUTION = 0x00000002
    private const val TIMER_ALL_ACCESS = 0x001F0003

    private val getAncestorFn = com.sun.jna.Function.getFunction("user32", "GetAncestor")
    private val getAsyncKeyStateFn = com.sun.jna.Function.getFunction("user32", "GetAsyncKeyState")
    private val getCursorPosFn = com.sun.jna.Function.getFunction("user32", "GetCursorPos")
    private val getWindowRectFn = com.sun.jna.Function.getFunction("user32", "GetWindowRect")
    private val setWindowPosFn = com.sun.jna.Function.getFunction("user32", "SetWindowPos")
    private val isWindowFn = com.sun.jna.Function.getFunction("user32", "IsWindow")
    private val postMessageFn = com.sun.jna.Function.getFunction("user32", "PostMessageW")

    private val createWaitableTimerExFn: com.sun.jna.Function? = try {
        com.sun.jna.Function.getFunction("kernel32", "CreateWaitableTimerExW")
    } catch (_: Throwable) {
        null
    }
    private val setWaitableTimerFn: com.sun.jna.Function? = try {
        com.sun.jna.Function.getFunction("kernel32", "SetWaitableTimer")
    } catch (_: Throwable) {
        null
    }
    private val waitForSingleObjectFn: com.sun.jna.Function? = try {
        com.sun.jna.Function.getFunction("kernel32", "WaitForSingleObject")
    } catch (_: Throwable) {
        null
    }
    private val closeHandleFn: com.sun.jna.Function? = try {
        com.sun.jna.Function.getFunction("kernel32", "CloseHandle")
    } catch (_: Throwable) {
        null
    }

    fun resolveRootHwndPointer(rawHwndLong: Long): com.sun.jna.Pointer {
        val rawPtr = com.sun.jna.Pointer.createConstant(rawHwndLong)
        val rootPtr = try {
            getAncestorFn.invokePointer(arrayOf<Any>(rawPtr, GA_ROOT))
        } catch (_: Throwable) {
            null
        }
        return if (rootPtr != null && com.sun.jna.Pointer.nativeValue(rootPtr) != 0L) rootPtr else rawPtr
    }

    fun pointerNativeValue(ptr: com.sun.jna.Pointer): Long = com.sun.jna.Pointer.nativeValue(ptr)

    fun isLeftButtonDown(): Boolean {
        val state = getAsyncKeyStateFn.invokeInt(arrayOf<Any>(VK_LBUTTON))
        return (state and 0x8000) != 0
    }

    fun isWindow(hwnd: com.sun.jna.Pointer): Boolean = isWindowFn.invokeInt(arrayOf<Any>(hwnd)) != 0

    fun postCancelMode(hwnd: com.sun.jna.Pointer) {
        try {
            postMessageFn.invokeInt(arrayOf<Any>(hwnd, WM_CANCELMODE, 0, 0))
        } catch (_: Throwable) {
        }
    }

    fun newPointBuffer(): com.sun.jna.Memory = com.sun.jna.Memory(8L)
    fun newRectBuffer(): com.sun.jna.Memory = com.sun.jna.Memory(16L)
    fun newDueTimeBuffer(): com.sun.jna.Memory = com.sun.jna.Memory(8L)

    fun getCursorPos(ptBuf: com.sun.jna.Memory): Boolean = getCursorPosFn.invokeInt(arrayOf<Any>(ptBuf)) != 0

    fun getWindowRect(hwnd: com.sun.jna.Pointer, rectBuf: com.sun.jna.Memory): Boolean =
        getWindowRectFn.invokeInt(arrayOf<Any>(hwnd, rectBuf)) != 0

    fun setWindowPos(hwnd: com.sun.jna.Pointer, x: Int, y: Int, flags: Int): Boolean =
        setWindowPosFn.invokeInt(arrayOf<Any?>(hwnd, null, x, y, 0, 0, flags)) != 0

    /**
     * Creates a Windows 10/11 high-resolution kernel waitable timer (immune to 15.6ms timer
     * coalescing without polluting global timeBeginPeriod(1)). Returns null on unsupported OS.
     */
    fun createHighResWaitableTimer(): com.sun.jna.Pointer? {
        val fn = createWaitableTimerExFn ?: return null
        return try {
            val h = fn.invokePointer(arrayOf<Any?>(null, null, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS))
            if (h != null && com.sun.jna.Pointer.nativeValue(h) != 0L) h else null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Sleeps for [duration100Ns] (negative value = relative 100ns units, e.g. -10_000L = 1ms).
     * Returns false if waitable timer failed so caller can fall back to LockSupport.parkNanos.
     */
    fun waitHighResTimer(timerHandle: com.sun.jna.Pointer, dueTimeBuf: com.sun.jna.Memory, duration100Ns: Long): Boolean {
        val setFn = setWaitableTimerFn ?: return false
        val waitFn = waitForSingleObjectFn ?: return false
        return try {
            dueTimeBuf.setLong(0L, duration100Ns)
            val ok = setFn.invokeInt(arrayOf<Any?>(timerHandle, dueTimeBuf, 0, null, null, false)) != 0
            if (!ok) return false
            waitFn.invokeInt(arrayOf<Any>(timerHandle, 5)) == 0
        } catch (_: Throwable) {
            false
        }
    }

    fun closeHandle(handle: com.sun.jna.Pointer?) {
        if (handle == null) return
        try {
            closeHandleFn?.invokeInt(arrayOf<Any>(handle))
        } catch (_: Throwable) {
        }
    }
}

/**
 * Initiates a Win32 physical-cursor, kernel-tracked window drag session.
 *
 * Strategy C (default, validated in Phase 2 direction-reversal audit):
 * - Single-threaded serial synchronous SetWindowPos(SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE),
 *   removing SWP_ASYNCWINDOWPOS queueing so reversals and sudden stops have zero stale backlog.
 * - Always reads the latest physical cursor (GetCursorPos) and naturally discards intermediate
 *   coordinates that occurred during SetWindowPos execution.
 * - Uses CreateWaitableTimerExW(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION) for 1ms idle waits
 *   (0% CPU, immune to Windows 11 15.6ms timer coalescing, zero global timeBeginPeriod(1)),
 *   with automatic fallback to LockSupport.parkNanos.
 * - Posts WM_CANCELMODE to release mouse capture on the HWND's owning AWT-Windows thread.
 * - Refreshes window width only at drag start and on cross-monitor DPI changes (zero per-frame GetWindowRect).
 * - Protects concurrency & window disposal with monotonic dragSessionId and IsWindow(hwnd).
 *
 * Legacy Strategy A (250Hz SWP_ASYNCWINDOWPOS) is retained as a switchable fallback via
 * `-Dsaltupdater.drag.legacy=true` or [useLegacyDrag].
 */
object NativeWindowDrag {
    private const val GA_ROOT = 2
    private const val VK_LBUTTON = 0x01
    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val SWP_ASYNCWINDOWPOS = 0x4000
    private const val SWP_SYNC_MOVE_FLAGS = SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE
    private const val SWP_LEGACY_ASYNC_FLAGS = SWP_SYNC_MOVE_FLAGS or SWP_ASYNCWINDOWPOS
    private const val LEGACY_DRAG_PERIOD_NS = 4_000_000L // ~250 Hz (legacy fallback only)
    private const val IDLE_WAIT_100NS = -10_000L // 1.0 ms relative waitable timer interval
    private const val IDLE_FALLBACK_PARK_NS = 1_000_000L // 1.0 ms LockSupport fallback

    @JvmStatic
    @Volatile
    var diagnosticsEnabled: Boolean = java.lang.Boolean.getBoolean("saltupdater.drag.debug")

    @JvmStatic
    @Volatile
    var useLegacyDrag: Boolean = java.lang.Boolean.getBoolean("saltupdater.drag.legacy")

    @JvmStatic
    @Volatile
    var nativeDragSuccessCount: Int = 0
        private set

    @JvmStatic
    @Volatile
    var nativeDragFallbackCount: Int = 0
        private set

    @JvmStatic
    @Volatile
    var lastDragSummary: String = ""
        private set

    @JvmStatic
    @Volatile
    var lastDragUpdateCount: Int = 0
        private set

    @JvmStatic
    @Volatile
    var lastDragMeanMs: Double = 0.0
        private set

    @JvmStatic
    @Volatile
    var lastDragP95Ms: Double = 0.0
        private set

    @JvmStatic
    @Volatile
    var lastDragP99Ms: Double = 0.0
        private set

    @JvmStatic
    @Volatile
    var lastDragOver33ms: Int = 0
        private set

    @JvmStatic
    @Volatile
    var lastDragOver50ms: Int = 0
        private set

    private val dragActive = AtomicBoolean(false)
    private val dragSessionCounter = AtomicLong(0L)
    private val activeDragWindow = AtomicReference<JFrame?>(null)
    private val dpiEpochByWindow = ConcurrentHashMap<JFrame, AtomicInteger>()

    /** Observable Compose state holding the currently dragged window (updated on EDT). */
    private val draggingWindowComposeState = mutableStateOf<JFrame?>(null)

    @Volatile
    private var activeDragThread: Thread? = null

    @JvmStatic
    fun isDragging(): Boolean = dragActive.get()

    @JvmStatic
    fun isWindowDragging(window: JFrame?): Boolean = window != null && activeDragWindow.get() === window && dragActive.get()

    @JvmStatic
    fun isDraggingOtherWindow(window: JFrame?): Boolean =
        dragActive.get() && activeDragWindow.get() != null && activeDragWindow.get() !== window

    /** Compose-observable check whether [window] is currently being dragged (isolated per window). */
    fun isWindowDraggingState(window: JFrame): Boolean = draggingWindowComposeState.value === window

    @JvmStatic
    fun currentSessionId(): Long = dragSessionCounter.get()

    @JvmStatic
    fun notifyDpiChanged(window: JFrame) {
        dpiEpochByWindow.computeIfAbsent(window) { AtomicInteger(0) }.incrementAndGet()
    }

    private fun publishDraggingWindowToCompose(window: JFrame?) {
        val update = Runnable { draggingWindowComposeState.value = window }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }

    @JvmStatic
    fun cancelActiveDrag() {
        dragSessionCounter.incrementAndGet()
        dragActive.set(false)
        activeDragWindow.set(null)
        publishDraggingWindowToCompose(null)
        val t = activeDragThread
        activeDragThread = null
        if (t != null && t.isAlive) {
            t.interrupt()
        }
    }

    @JvmStatic
    fun cancelActiveDragForWindow(window: JFrame) {
        dpiEpochByWindow.remove(window)
        if (activeDragWindow.get() === window) {
            cancelActiveDrag()
        }
    }

    private fun invokeWinmmTimerPeriod(fnName: String, periodMs: Int) {
        try {
            val fnCls = Class.forName("com.sun.jna.Function")
            val fn = fnCls.getMethod("getFunction", String::class.java, String::class.java)
                .invoke(null, "winmm", fnName)
            fn.javaClass.getMethod("invokeInt", Array<Any>::class.java)
                .invoke(fn, arrayOf<Any>(periodMs))
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun isLeftMouseButtonDown(): Boolean {
        return try {
            Win32DragApi.isLeftButtonDown()
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun resolveTopLevelHwnd(window: JFrame): Long {
        if (window !is ComposeWindow) return 0L
        val rawHwndLong = try {
            window.windowHandle
        } catch (_: Throwable) {
            0L
        }
        if (rawHwndLong == 0L) return 0L
        return try {
            val rootPtr = Win32DragApi.resolveRootHwndPointer(rawHwndLong)
            val peer = Win32DragApi.pointerNativeValue(rootPtr)
            if (peer != 0L) peer else rawHwndLong
        } catch (_: Throwable) {
            rawHwndLong
        }
    }

    private fun finalizeDragSession(
        window: ComposeWindow,
        mySession: Long,
        intervalsMs: ArrayList<Double>,
        modeLabel: String
    ) {
        val isStillOwner = dragSessionCounter.get() == mySession
        if (isStillOwner) {
            dragActive.set(false)
            activeDragWindow.compareAndSet(window, null)
            publishDraggingWindowToCompose(null)
        }
        if (intervalsMs.isNotEmpty()) {
            intervalsMs.sort()
            val n = intervalsMs.size
            lastDragUpdateCount = n
            lastDragMeanMs = intervalsMs.sum() / n
            lastDragP95Ms = intervalsMs[((n - 1) * 0.95).toInt()]
            lastDragP99Ms = intervalsMs[((n - 1) * 0.99).toInt()]
            lastDragOver33ms = intervalsMs.count { it > 33.0 }
            lastDragOver50ms = intervalsMs.count { it > 50.0 }
        }
        if (isStillOwner) {
            // Persist final window bounds ONCE after drag ends (zero disk/insets churn during drag)
            SwingUtilities.invokeLater {
                if (window.isDisplayable && window.isShowing) {
                    val state = window.extendedState
                    if ((state and Frame.ICONIFIED) == 0 && (state and Frame.MAXIMIZED_BOTH) == 0) {
                        val b = window.bounds
                        if (b.width >= 200 && b.height >= 150) {
                            val mon = WindowBoundsStore.MonitorInfo.from(window.graphicsConfiguration)
                            val key = ComposeWindowRegistry.findKeyForWindow(window)
                            if (key != null) {
                                WindowBoundsStore.get().recordDebounced(
                                    WindowBoundsStore.Record(key, b.x, b.y, b.width, b.height, mon.id, mon.bounds, mon.dpiScale)
                                )
                            }
                        }
                    }
                }
            }
        }
        if (diagnosticsEnabled) {
            Log.info(
                "NativeWindowDrag END [$modeLabel] | session=$mySession updates=$lastDragUpdateCount " +
                    "mean=${"%.2f".format(lastDragMeanMs)}ms p95=${"%.2f".format(lastDragP95Ms)}ms " +
                    "p99=${"%.2f".format(lastDragP99Ms)}ms over33=$lastDragOver33ms over50=$lastDragOver50ms"
            )
        }
    }

    @JvmStatic
    fun beginNativeDrag(window: JFrame): Boolean {
        if (window !is ComposeWindow) return false
        // Never allow another window to start dragging while a proportional resize session
        // or another window's drag session is active.
        if (Win32AspectRatioResizeHook.isAnyResizeActive()) return false
        if (isDraggingOtherWindow(window)) return false
        if (useLegacyDrag) {
            return beginLegacyNativeDrag(window)
        }
        return beginSyncLatestNativeDrag(window)
    }

    /**
     * Strategy C (default): Single-threaded serial synchronous SetWindowPos with latest-coordinate
     * semantics (stale intermediate coordinates naturally discarded), high-resolution waitable timer
     * for idle waits, WM_CANCELMODE capture release, and monotonic dragSessionId protection.
     */
    private fun beginSyncLatestNativeDrag(window: ComposeWindow): Boolean {
        val mySession = dragSessionCounter.incrementAndGet()
        val prevThread = activeDragThread
        if (prevThread != null && prevThread.isAlive) {
            prevThread.interrupt()
        }
        val t0 = System.currentTimeMillis()
        val rawHwndLong = try {
            window.windowHandle
        } catch (_: Throwable) {
            0L
        }
        if (rawHwndLong == 0L) {
            nativeDragFallbackCount++
            lastDragSummary = "fallback(hwnd=0)"
            return false
        }
        return try {
            if ((window.extendedState and Frame.MAXIMIZED_BOTH) != 0) {
                window.extendedState = Frame.NORMAL
            }
            val rootHwnd = Win32DragApi.resolveRootHwndPointer(rawHwndLong)
            if (!Win32DragApi.isWindow(rootHwnd)) {
                throw IllegalStateException("IsWindow=false")
            }

            val initPt = Win32DragApi.newPointBuffer()
            val initRect = Win32DragApi.newRectBuffer()
            val gotCursor = Win32DragApi.getCursorPos(initPt)
            val gotRect = Win32DragApi.getWindowRect(rootHwnd, initRect)
            if (!gotCursor || !gotRect) {
                throw IllegalStateException("GetCursorPos=$gotCursor GetWindowRect=$gotRect")
            }

            val startCurX = initPt.getInt(0L)
            val startCurY = initPt.getInt(4L)
            val startLeft = initRect.getInt(0L)
            val startTop = initRect.getInt(4L)
            val startW = maxOf(1, initRect.getInt(8L) - startLeft)
            val startH = maxOf(1, initRect.getInt(12L) - startTop)
            val grabRatioX = ((startCurX - startLeft).toDouble() / startW.toDouble()).coerceIn(0.05, 0.95)
            val grabOffsetY = (startCurY - startTop).coerceIn(4, maxOf(4, minOf(64, startH / 4)))

            // Release mouse capture on AWT-Windows thread via WM_CANCELMODE so AWT/Compose stops
            // consuming redundant WM_MOUSEMOVE events while Win32 drag is active.
            Win32DragApi.postCancelMode(rootHwnd)

            val dpiEpoch = dpiEpochByWindow.computeIfAbsent(window) { AtomicInteger(0) }
            activeDragWindow.set(window)
            dragActive.set(true)
            publishDraggingWindowToCompose(window)

            val dragThread = Thread({
                val ptBuf = Win32DragApi.newPointBuffer()
                val rectBuf = Win32DragApi.newRectBuffer()
                val dueTimeBuf = Win32DragApi.newDueTimeBuffer()
                var highResTimer = Win32DragApi.createHighResWaitableTimer()
                val intervalsMs = ArrayList<Double>(256)
                var curW = startW
                var lastSeenDpiEpoch = dpiEpoch.get()
                var lastTargetX = startLeft
                var lastTargetY = startTop
                var lastMoveNs = System.nanoTime()
                try {
                    while (
                        dragActive.get() &&
                        dragSessionCounter.get() == mySession &&
                        window.isDisplayable &&
                        window.isShowing &&
                        Win32DragApi.isWindow(rootHwnd)
                    ) {
                        if (!Win32DragApi.isLeftButtonDown()) {
                            break
                        }
                        // Refresh window width ONLY on cross-monitor DPI change (zero per-frame GetWindowRect)
                        val epochNow = dpiEpoch.get()
                        if (epochNow != lastSeenDpiEpoch) {
                            lastSeenDpiEpoch = epochNow
                            if (Win32DragApi.getWindowRect(rootHwnd, rectBuf)) {
                                curW = maxOf(1, rectBuf.getInt(8L) - rectBuf.getInt(0L))
                            }
                        }
                        if (Win32DragApi.getCursorPos(ptBuf)) {
                            val curX = ptBuf.getInt(0L)
                            val curY = ptBuf.getInt(4L)
                            val targetX = curX - (curW * grabRatioX).roundToInt()
                            val targetY = curY - grabOffsetY
                            if (targetX != lastTargetX || targetY != lastTargetY) {
                                // Final guard right before SetWindowPos so an obsolete session or disposed window never writes
                                if (dragSessionCounter.get() != mySession || !window.isDisplayable || !Win32DragApi.isWindow(rootHwnd)) {
                                    break
                                }
                                lastTargetX = targetX
                                lastTargetY = targetY
                                Win32DragApi.setWindowPos(rootHwnd, targetX, targetY, SWP_SYNC_MOVE_FLAGS)
                                val nowNs = System.nanoTime()
                                intervalsMs.add((nowNs - lastMoveNs) / 1_000_000.0)
                                lastMoveNs = nowNs
                                // Immediately re-sample cursor after sync SetWindowPos to pick up the latest
                                // coordinate without waiting for a fixed timer (naturally dropping stale intermediates).
                                continue
                            }
                        }
                        // Cursor is stationary: wait 1ms via high-resolution waitable timer (0% CPU,
                        // immune to Windows 11 15.6ms timer coalescing), falling back to LockSupport.parkNanos.
                        val waited = if (highResTimer != null) {
                            val ok = Win32DragApi.waitHighResTimer(highResTimer, dueTimeBuf, IDLE_WAIT_100NS)
                            if (!ok) {
                                Win32DragApi.closeHandle(highResTimer)
                                highResTimer = null
                            }
                            ok
                        } else {
                            false
                        }
                        if (!waited) {
                            LockSupport.parkNanos(IDLE_FALLBACK_PARK_NS)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    Win32DragApi.closeHandle(highResTimer)
                    finalizeDragSession(window, mySession, intervalsMs, "sync-latest-C")
                }
            }, "saltupdater-win32-drag")
            dragThread.isDaemon = true
            dragThread.priority = Thread.NORM_PRIORITY
            activeDragThread = dragThread
            dragThread.start()

            nativeDragSuccessCount++
            val gc = window.graphicsConfiguration
            val monId = gc?.device?.iDstring ?: "unknown"
            val scale = gc?.defaultTransform?.scaleX ?: 1.0
            lastDragSummary = "win32-sync-latest(t=$t0,session=$mySession,rawHwnd=0x${rawHwndLong.toString(16)},start=$startLeft,$startTop,mon=$monId,dpi=${"%.2f".format(scale)})"
            if (diagnosticsEnabled) {
                Log.info("NativeWindowDrag START [sync-latest-C] | $lastDragSummary")
            }
            true
        } catch (ex: Throwable) {
            if (dragSessionCounter.get() == mySession) {
                dragActive.set(false)
                activeDragWindow.compareAndSet(window, null)
                publishDraggingWindowToCompose(null)
            }
            nativeDragFallbackCount++
            lastDragSummary = "fallback(${ex.javaClass.simpleName}:${ex.message})"
            Log.warn("NativeWindowDrag fallback to AWT drag: ${ex.message}")
            false
        }
    }

    /**
     * Legacy Strategy A fallback (250Hz SWP_ASYNCWINDOWPOS), retained for quick rollback via
     * `-Dsaltupdater.drag.legacy=true` or `NativeWindowDrag.useLegacyDrag = true`.
     */
    private fun beginLegacyNativeDrag(window: ComposeWindow): Boolean {
        val mySession = dragSessionCounter.incrementAndGet()
        val prevThread = activeDragThread
        if (prevThread != null && prevThread.isAlive) {
            prevThread.interrupt()
        }
        val t0 = System.currentTimeMillis()
        val rawHwndLong = try {
            window.windowHandle
        } catch (_: Throwable) {
            0L
        }
        if (rawHwndLong == 0L) {
            nativeDragFallbackCount++
            lastDragSummary = "fallback(hwnd=0)"
            return false
        }
        return try {
            if ((window.extendedState and Frame.MAXIMIZED_BOTH) != 0) {
                window.extendedState = Frame.NORMAL
            }
            val pointerCls = Class.forName("com.sun.jna.Pointer")
            val hwndCls = Class.forName("com.sun.jna.platform.win32.WinDef\$HWND")
            val ptCls = Class.forName("com.sun.jna.platform.win32.WinDef\$POINT")
            val rectCls = Class.forName("com.sun.jna.platform.win32.WinDef\$RECT")
            val user32Cls = Class.forName("com.sun.jna.platform.win32.User32")
            val user32 = user32Cls.getField("INSTANCE").get(null)

            val rawPtr = pointerCls.getMethod("createConstant", Long::class.javaPrimitiveType).invoke(null, rawHwndLong)
            val rawHwnd = hwndCls.getConstructor(pointerCls).newInstance(rawPtr)
            val rootHwnd = user32Cls.getMethod("GetAncestor", hwndCls, Int::class.javaPrimitiveType)
                .invoke(user32, rawHwnd, GA_ROOT) ?: rawHwnd

            val getCursorPosM = user32Cls.getMethod("GetCursorPos", ptCls)
            val getWindowRectM = user32Cls.getMethod("GetWindowRect", hwndCls, rectCls)
            val setWindowPosM = user32Cls.getMethod(
                "SetWindowPos",
                hwndCls,
                hwndCls,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            val ptXField = ptCls.getField("x")
            val ptYField = ptCls.getField("y")
            val rectLeftField = rectCls.getField("left")
            val rectTopField = rectCls.getField("top")
            val rectRightField = rectCls.getField("right")
            val rectBottomField = rectCls.getField("bottom")

            val pt = ptCls.getConstructor().newInstance()
            val rect = rectCls.getConstructor().newInstance()
            val gotCursor = getCursorPosM.invoke(user32, pt) as Boolean
            val gotRect = getWindowRectM.invoke(user32, rootHwnd, rect) as Boolean
            if (!gotCursor || !gotRect) {
                throw IllegalStateException("GetCursorPos=$gotCursor GetWindowRect=$gotRect")
            }

            val startCurX = ptXField.getInt(pt)
            val startCurY = ptYField.getInt(pt)
            val startLeft = rectLeftField.getInt(rect)
            val startTop = rectTopField.getInt(rect)
            val startW = maxOf(1, rectRightField.getInt(rect) - startLeft)
            val startH = maxOf(1, rectBottomField.getInt(rect) - startTop)
            val grabRatioX = ((startCurX - startLeft).toDouble() / startW.toDouble()).coerceIn(0.05, 0.95)
            val grabOffsetY = (startCurY - startTop).coerceIn(4, maxOf(4, minOf(64, startH / 4)))
            val getAsyncKeyM = user32Cls.getMethod("GetAsyncKeyState", Int::class.javaPrimitiveType)

            activeDragWindow.set(window)
            dragActive.set(true)
            publishDraggingWindowToCompose(window)

            val dragThread = Thread({
                invokeWinmmTimerPeriod("timeBeginPeriod", 1)
                val intervalsMs = ArrayList<Double>(256)
                var lastTargetX = startLeft
                var lastTargetY = startTop
                var lastTickNs = System.nanoTime()
                var nextWakeNs = lastTickNs + LEGACY_DRAG_PERIOD_NS
                try {
                    while (dragActive.get() && dragSessionCounter.get() == mySession && window.isDisplayable && window.isShowing) {
                        val keyState = (getAsyncKeyM.invoke(user32, VK_LBUTTON) as Number).toInt()
                        if ((keyState and 0x8000) == 0) {
                            break
                        }
                        val okPt = getCursorPosM.invoke(user32, pt) as Boolean
                        val okRect = getWindowRectM.invoke(user32, rootHwnd, rect) as Boolean
                        if (okPt && okRect) {
                            val curX = ptXField.getInt(pt)
                            val curY = ptYField.getInt(pt)
                            val curW = maxOf(1, rectRightField.getInt(rect) - rectLeftField.getInt(rect))
                            val targetX = curX - (curW * grabRatioX).toInt()
                            val targetY = curY - grabOffsetY
                            if (targetX != lastTargetX || targetY != lastTargetY) {
                                lastTargetX = targetX
                                lastTargetY = targetY
                                setWindowPosM.invoke(user32, rootHwnd, null, targetX, targetY, 0, 0, SWP_LEGACY_ASYNC_FLAGS)
                                val nowNs = System.nanoTime()
                                intervalsMs.add((nowNs - lastTickNs) / 1_000_000.0)
                                lastTickNs = nowNs
                            }
                        }
                        val remNs = nextWakeNs - System.nanoTime()
                        if (remNs > 1_200_000L) {
                            LockSupport.parkNanos(remNs - 800_000L)
                        }
                        while (System.nanoTime() < nextWakeNs && dragActive.get() && dragSessionCounter.get() == mySession) {
                            Thread.onSpinWait()
                        }
                        val afterNs = System.nanoTime()
                        nextWakeNs = if (afterNs - nextWakeNs > LEGACY_DRAG_PERIOD_NS * 2) afterNs + LEGACY_DRAG_PERIOD_NS else nextWakeNs + LEGACY_DRAG_PERIOD_NS
                    }
                } catch (_: Throwable) {
                } finally {
                    invokeWinmmTimerPeriod("timeEndPeriod", 1)
                    finalizeDragSession(window, mySession, intervalsMs, "legacy-async-A")
                }
            }, "saltupdater-win32-drag-legacy")
            dragThread.isDaemon = true
            dragThread.priority = Thread.NORM_PRIORITY
            activeDragThread = dragThread
            dragThread.start()

            nativeDragSuccessCount++
            val gc = window.graphicsConfiguration
            val monId = gc?.device?.iDstring ?: "unknown"
            val scale = gc?.defaultTransform?.scaleX ?: 1.0
            lastDragSummary = "win32-legacy-async(t=$t0,session=$mySession,rawHwnd=0x${rawHwndLong.toString(16)},start=$startLeft,$startTop,mon=$monId,dpi=${"%.2f".format(scale)})"
            if (diagnosticsEnabled) {
                Log.info("NativeWindowDrag START [legacy-async-A] | $lastDragSummary")
            }
            true
        } catch (ex: Throwable) {
            if (dragSessionCounter.get() == mySession) {
                dragActive.set(false)
                activeDragWindow.compareAndSet(window, null)
                publishDraggingWindowToCompose(null)
            }
            nativeDragFallbackCount++
            lastDragSummary = "fallback(${ex.javaClass.simpleName}:${ex.message})"
            Log.warn("NativeWindowDrag fallback to AWT drag: ${ex.message}")
            false
        }
    }
}

/**
 * Windows 11 native DWM rounded corners & theme-matched window border helper.
 *
 * Uses {@code dwmapi.dll!DwmSetWindowAttribute} ({@code DWMWA_WINDOW_CORNER_PREFERENCE = 33}
 * and {@code DWMWA_BORDER_COLOR = 34}) directly on opaque undecorated ComposeWindows so we get
 * GPU-composited hardware-antialiased rounded corners and native drop shadow with ZERO
 * {@code WS_EX_LAYERED} overhead and full compatibility with 160Hz D3D12 presentation,
 * Win32 physical drag, and maximize/restore transitions.
 */
object NativeWindowStyle {
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
    private const val DWMWA_BORDER_COLOR = 34
    private const val DWMWCP_DONOTROUND = 1
    private const val DWMWCP_ROUND = 2
    // Official Windows 11 DWM constant suppressing the 1px system border ring while keeping rounded corners + shadow
    private const val DWMWA_COLOR_NONE = -2 // 0xFFFFFFFE

    // COLORREF is 0x00BBGGRR
    private const val BORDER_DARK_COLORREF = 0x00403835   // #353840
    private const val BORDER_LIGHT_COLORREF = 0x00EBD0C5  // #C5D0EB
    private const val CARD_LIGHT_BORDER_COLORREF = 0x00EEDED8 // #D8DEEE

    @Volatile
    var lastRoundedApplied: Boolean = false
        private set

    @JvmStatic
    fun applyRoundedCorners(window: JFrame, rounded: Boolean, dark: Boolean): Boolean {
        return applyDwmFrameAttributes(
            window = window,
            rounded = rounded,
            dark = dark,
            borderColorRef = if (dark) BORDER_DARK_COLORREF else BORDER_LIGHT_COLORREF
        )
    }

    /**
     * Festival-card-only DWM styling: keeps Windows 11 native rounded corners and
     * soft drop shadow while suppressing the 1px bright system border ring in dark
     * mode ({@code DWMWA_COLOR_NONE}) and setting immersive dark frame compositing.
     */
    @JvmStatic
    fun applyImmersiveCardBorder(window: JFrame, dark: Boolean): Boolean {
        return applyDwmFrameAttributes(
            window = window,
            rounded = true,
            dark = dark,
            borderColorRef = if (dark) DWMWA_COLOR_NONE else CARD_LIGHT_BORDER_COLORREF
        )
    }

    private fun applyDwmFrameAttributes(
        window: JFrame,
        rounded: Boolean,
        dark: Boolean,
        borderColorRef: Int
    ): Boolean {
        val hwndLong = NativeWindowDrag.resolveTopLevelHwnd(window)
        if (hwndLong == 0L) return false
        return try {
            val pointerCls = Class.forName("com.sun.jna.Pointer")
            val hwndCls = Class.forName("com.sun.jna.platform.win32.WinDef\$HWND")
            val intByRefCls = Class.forName("com.sun.jna.ptr.IntByReference")
            val fnCls = Class.forName("com.sun.jna.Function")

            val ptr = pointerCls.getMethod("createConstant", Long::class.javaPrimitiveType).invoke(null, hwndLong)
            val hwnd = hwndCls.getConstructor(pointerCls).newInstance(ptr)
            val dwmFn = fnCls.getMethod("getFunction", String::class.java, String::class.java)
                .invoke(null, "dwmapi", "DwmSetWindowAttribute")
            val invokeInt = dwmFn.javaClass.getMethod("invokeInt", Array<Any>::class.java)

            val darkRef = intByRefCls.getConstructor(Int::class.javaPrimitiveType).newInstance(if (dark) 1 else 0)
            invokeInt.invoke(dwmFn, arrayOf<Any>(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkRef, 4))

            val prefVal = if (rounded) DWMWCP_ROUND else DWMWCP_DONOTROUND
            val prefRef = intByRefCls.getConstructor(Int::class.javaPrimitiveType).newInstance(prefVal)
            val hrCorner = (invokeInt.invoke(
                dwmFn,
                arrayOf<Any>(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, prefRef, 4)
            ) as Number).toInt()

            val borderRef = intByRefCls.getConstructor(Int::class.javaPrimitiveType).newInstance(borderColorRef)
            invokeInt.invoke(
                dwmFn,
                arrayOf<Any>(hwnd, DWMWA_BORDER_COLOR, borderRef, 4)
            )

            val ok = hrCorner == 0
            if (ok) lastRoundedApplied = rounded
            ok
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Pure, DPI-independent Win32 WM_SIZING proportional geometry solver.
 *
 * Computes the exact target window RECT BEFORE Windows applies or paints a resize frame:
 * - Left/Right edge drag: width drives height; opposite horizontal edge stays anchored;
 *   vertical axis expands/contracts symmetrically around the window's vertical center.
 * - Top/Bottom edge drag: height drives width; opposite vertical edge stays anchored;
 *   horizontal axis expands/contracts symmetrically around the window's horizontal center.
 * - Four-corner drag: dominant delta axis drives the paired axis; opposite corner stays anchored.
 * - Strictly enforces [minW..maxW] x [minH..maxH] while preserving [aspectRatio] cleanly at
 *   both boundaries (zero jitter when dragging past min/max).
 */
object ProportionalSizingMath {
    const val WMSZ_LEFT = 1
    const val WMSZ_RIGHT = 2
    const val WMSZ_TOP = 3
    const val WMSZ_TOPLEFT = 4
    const val WMSZ_TOPRIGHT = 5
    const val WMSZ_BOTTOM = 6
    const val WMSZ_BOTTOMLEFT = 7
    const val WMSZ_BOTTOMRIGHT = 8

    data class SizingRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /**
     * Infers the Win32 `WMSZ_*` edge/corner from how a proposed `WINDOWPOS` rect moved
     * relative to the current window rect (used when `UndecoratedWindowResizer` resizes
     * an undecorated `ComposeWindow` via `window.setBounds` -> `SetWindowPos` -> `WM_WINDOWPOSCHANGING`).
     */
    @JvmStatic
    fun inferEdge(current: SizingRect, proposed: SizingRect): Int {
        val leftMoved = proposed.left != current.left
        val rightMoved = proposed.right != current.right
        val topMoved = proposed.top != current.top
        val bottomMoved = proposed.bottom != current.bottom
        return when {
            leftMoved && topMoved -> WMSZ_TOPLEFT
            rightMoved && topMoved -> WMSZ_TOPRIGHT
            leftMoved && bottomMoved -> WMSZ_BOTTOMLEFT
            rightMoved && bottomMoved -> WMSZ_BOTTOMRIGHT
            leftMoved && !rightMoved -> WMSZ_LEFT
            rightMoved && !leftMoved -> WMSZ_RIGHT
            topMoved && !bottomMoved -> WMSZ_TOP
            bottomMoved && !topMoved -> WMSZ_BOTTOM
            abs(proposed.width - current.width) >= abs(proposed.height - current.height) -> WMSZ_RIGHT
            else -> WMSZ_BOTTOM
        }
    }

    /**
     * Unified canonical min/max physical pixel bounds reconciled to [aspectRatio].
     * Both width-driven and height-driven clamping converge on the exact same integer pair
     * `(effMinW, effMinH)` and `(effMaxW, effMaxH)`, preventing 1px rounding oscillation at bounds.
     */
    @JvmStatic
    fun canonicalMinMax(aspectRatio: Double, minW: Int, minH: Int, maxW: Int, maxH: Int): IntArray {
        val ratio = if (aspectRatio > 0.0) aspectRatio else 1.0
        val effMinW = maxOf(minW, (minH * ratio).roundToInt())
        val effMaxW = maxOf(effMinW, minOf(maxW, (maxH * ratio).roundToInt()))
        val effMinH = (effMinW / ratio).roundToInt()
        val effMaxH = (effMaxW / ratio).roundToInt()
        return intArrayOf(effMinW, effMinH, effMaxW, effMaxH)
    }

    /**
     * Classifies which border edge or corner a physical screen cursor `(cursorX, cursorY)` sits on
     * relative to the window's physical [rect] at the start of a resize drag session.
     * Returns one of `WMSZ_*` or `0` if the cursor is not within [borderPx] of any border.
     */
    @JvmStatic
    fun classifyBorderHit(rect: SizingRect, cursorX: Int, cursorY: Int, borderPx: Int): Int {
        val tol = maxOf(4, borderPx)
        if (cursorX < rect.left - tol || cursorX > rect.right + tol ||
            cursorY < rect.top - tol || cursorY > rect.bottom + tol
        ) {
            return 0
        }
        val nearLeft = abs(cursorX - rect.left) <= tol
        val nearRight = abs(cursorX - rect.right) <= tol
        val nearTop = abs(cursorY - rect.top) <= tol
        val nearBottom = abs(cursorY - rect.bottom) <= tol
        return when {
            nearLeft && nearTop -> WMSZ_TOPLEFT
            nearRight && nearTop -> WMSZ_TOPRIGHT
            nearLeft && nearBottom -> WMSZ_BOTTOMLEFT
            nearRight && nearBottom -> WMSZ_BOTTOMRIGHT
            nearLeft -> WMSZ_LEFT
            nearRight -> WMSZ_RIGHT
            nearTop -> WMSZ_TOP
            nearBottom -> WMSZ_BOTTOM
            else -> 0
        }
    }

    /**
     * Computes the exact proportional target rectangle purely from the immutable drag-session
     * baseline [anchor] and cumulative physical cursor displacement `(dx, dy)`.
     * Never depends on the previous clamped window rectangle, eliminating min/max boundary
     * feedback oscillation and supporting instant bidirectional reversals on all 4 edges & 4 corners.
     */
    @JvmStatic
    fun computeFromCursorDelta(
        edge: Int,
        anchor: SizingRect,
        dx: Int,
        dy: Int,
        aspectRatio: Double,
        minW: Int,
        minH: Int,
        maxW: Int,
        maxH: Int
    ): SizingRect {
        val ratio = if (aspectRatio > 0.0) aspectRatio else 1.0
        val mm = canonicalMinMax(ratio, minW, minH, maxW, maxH)
        val effMinW = mm[0]
        val effMinH = mm[1]
        val effMaxW = mm[2]
        val effMaxH = mm[3]

        fun fitFromWidth(rawW: Int): Pair<Int, Int> {
            val w = rawW.coerceIn(effMinW, effMaxW)
            val h = if (w == effMinW) effMinH else if (w == effMaxW) effMaxH else (w / ratio).roundToInt().coerceIn(effMinH, effMaxH)
            return w to h
        }

        fun fitFromHeight(rawH: Int): Pair<Int, Int> {
            val h = rawH.coerceIn(effMinH, effMaxH)
            val w = if (h == effMinH) effMinW else if (h == effMaxH) effMaxW else (h * ratio).roundToInt().coerceIn(effMinW, effMaxW)
            return w to h
        }

        return when (edge) {
            WMSZ_LEFT -> {
                val (w, h) = fitFromWidth(anchor.width - dx)
                val cy = (anchor.top + anchor.bottom) / 2.0
                val top = (cy - h / 2.0).roundToInt()
                SizingRect(anchor.right - w, top, anchor.right, top + h)
            }
            WMSZ_RIGHT -> {
                val (w, h) = fitFromWidth(anchor.width + dx)
                val cy = (anchor.top + anchor.bottom) / 2.0
                val top = (cy - h / 2.0).roundToInt()
                SizingRect(anchor.left, top, anchor.left + w, top + h)
            }
            WMSZ_TOP -> {
                val (w, h) = fitFromHeight(anchor.height - dy)
                val cx = (anchor.left + anchor.right) / 2.0
                val left = (cx - w / 2.0).roundToInt()
                SizingRect(left, anchor.bottom - h, left + w, anchor.bottom)
            }
            WMSZ_BOTTOM -> {
                val (w, h) = fitFromHeight(anchor.height + dy)
                val cx = (anchor.left + anchor.right) / 2.0
                val left = (cx - w / 2.0).roundToInt()
                SizingRect(left, anchor.top, left + w, anchor.top + h)
            }
            WMSZ_TOPLEFT, WMSZ_TOPRIGHT, WMSZ_BOTTOMLEFT, WMSZ_BOTTOMRIGHT -> {
                val rawW = if (edge == WMSZ_TOPLEFT || edge == WMSZ_BOTTOMLEFT) anchor.width - dx else anchor.width + dx
                val rawH = if (edge == WMSZ_TOPLEFT || edge == WMSZ_TOPRIGHT) anchor.height - dy else anchor.height + dy
                val normDw = abs(dx).toDouble() / maxOf(1, anchor.width).toDouble()
                val normDh = abs(dy).toDouble() / maxOf(1, anchor.height).toDouble()
                val (w, h) = if (normDw >= normDh) fitFromWidth(rawW) else fitFromHeight(rawH)
                when (edge) {
                    WMSZ_TOPLEFT -> SizingRect(anchor.right - w, anchor.bottom - h, anchor.right, anchor.bottom)
                    WMSZ_TOPRIGHT -> SizingRect(anchor.left, anchor.bottom - h, anchor.left + w, anchor.bottom)
                    WMSZ_BOTTOMLEFT -> SizingRect(anchor.right - w, anchor.top, anchor.right, anchor.top + h)
                    else -> SizingRect(anchor.left, anchor.top, anchor.left + w, anchor.top + h)
                }
            }
            else -> anchor
        }
    }

    @JvmStatic
    fun adjustRect(
        edge: Int,
        proposed: SizingRect,
        prev: SizingRect?,
        aspectRatio: Double,
        minW: Int,
        minH: Int,
        maxW: Int,
        maxH: Int
    ): SizingRect {
        val ratio = if (aspectRatio > 0.0) aspectRatio else 1.0
        val mm = canonicalMinMax(ratio, minW, minH, maxW, maxH)
        val effMinW = mm[0]
        val effMinH = mm[1]
        val effMaxW = mm[2]
        val effMaxH = mm[3]

        fun fitFromWidth(rawW: Int): Pair<Int, Int> {
            val w = rawW.coerceIn(effMinW, effMaxW)
            val h = if (w == effMinW) effMinH else if (w == effMaxW) effMaxH else (w / ratio).roundToInt().coerceIn(effMinH, effMaxH)
            return w to h
        }

        fun fitFromHeight(rawH: Int): Pair<Int, Int> {
            val h = rawH.coerceIn(effMinH, effMaxH)
            val w = if (h == effMinH) effMinW else if (h == effMaxH) effMaxW else (h * ratio).roundToInt().coerceIn(effMinW, effMaxW)
            return w to h
        }

        val ref = prev ?: proposed
        return when (edge) {
            WMSZ_LEFT -> {
                val (w, h) = fitFromWidth(proposed.width)
                val cy = (ref.top + ref.bottom) / 2.0
                val top = (cy - h / 2.0).roundToInt()
                SizingRect(proposed.right - w, top, proposed.right, top + h)
            }
            WMSZ_RIGHT -> {
                val (w, h) = fitFromWidth(proposed.width)
                val cy = (ref.top + ref.bottom) / 2.0
                val top = (cy - h / 2.0).roundToInt()
                SizingRect(proposed.left, top, proposed.left + w, top + h)
            }
            WMSZ_TOP -> {
                val (w, h) = fitFromHeight(proposed.height)
                val cx = (ref.left + ref.right) / 2.0
                val left = (cx - w / 2.0).roundToInt()
                SizingRect(left, proposed.bottom - h, left + w, proposed.bottom)
            }
            WMSZ_BOTTOM -> {
                val (w, h) = fitFromHeight(proposed.height)
                val cx = (ref.left + ref.right) / 2.0
                val left = (cx - w / 2.0).roundToInt()
                SizingRect(left, proposed.top, left + w, proposed.top + h)
            }
            WMSZ_TOPLEFT, WMSZ_TOPRIGHT, WMSZ_BOTTOMLEFT, WMSZ_BOTTOMRIGHT -> {
                val refW = maxOf(1, ref.width)
                val refH = maxOf(1, ref.height)
                val normDw = abs(proposed.width - refW).toDouble() / refW.toDouble()
                val normDh = abs(proposed.height - refH).toDouble() / refH.toDouble()
                val (w, h) = if (normDw >= normDh) fitFromWidth(proposed.width) else fitFromHeight(proposed.height)
                when (edge) {
                    WMSZ_TOPLEFT -> SizingRect(proposed.right - w, proposed.bottom - h, proposed.right, proposed.bottom)
                    WMSZ_TOPRIGHT -> SizingRect(proposed.left, proposed.bottom - h, proposed.left + w, proposed.bottom)
                    WMSZ_BOTTOMLEFT -> SizingRect(proposed.right - w, proposed.top, proposed.right, proposed.top + h)
                    else -> SizingRect(proposed.left, proposed.top, proposed.left + w, proposed.top + h)
                }
            }
            else -> proposed
        }
    }
}

/**
 * Cross-thread-safe Win32 `GWLP_WNDPROC` hook that intercepts `WM_SIZING` (0x0214) and
 * `WM_GETMINMAXINFO` (0x0024) on a ComposeWindow's root HWND to enforce flicker-free
 * real-time proportional resizing across mixed-DPI multi-monitor setups.
 *
 * Why `SetWindowLongPtrW(GWLP_WNDPROC)` instead of `comctl32!SetWindowSubclass`:
 * On Windows AWT/Compose, `CreateWindowExW` runs on the native `AWT-Windows` toolkit thread,
 * whereas Java/Swing/Compose UI code runs on `AWT-EventQueue-0` (EDT). Microsoft's
 * `SetWindowSubclass` rejects cross-thread calls (`GetWindowThreadProcessId != GetCurrentThreadId`)
 * and silently returns `FALSE`. `SetWindowLongPtrW(GWLP_WNDPROC)` is explicitly supported from
 * any thread in the owning process; the installed WndProc executes synchronously on `AWT-Windows`
 * before Windows commits or paints any resize frame, and safely restores `origWndProc` on
 * `WM_NCDESTROY` or `ComposeWindowHandle.onDispose` (verifying `GetWindowLongPtrW` first so
 * another chain is never clobbered).
 */
object Win32AspectRatioResizeHook {
    private const val GWLP_WNDPROC = -4
    private const val WM_CANCELMODE = 0x001F
    private const val WM_GETMINMAXINFO = 0x0024
    private const val WM_WINDOWPOSCHANGING = 0x0046
    private const val WM_NCDESTROY = 0x0082
    private const val WM_SIZING = 0x0214
    private const val WM_CAPTURECHANGED = 0x0215
    private const val WM_ENTERSIZEMOVE = 0x0231
    private const val WM_EXITSIZEMOVE = 0x0232
    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOMOVE = 0x0002

    private val resizeSessionCounter = AtomicLong(0L)
    /** Maps active resizing root HWND -> its monotonic resize sessionId (strict per-HWND isolation). */
    private val activeResizeSessions = ConcurrentHashMap<Long, Long>()

    @JvmStatic
    fun isAnyResizeActive(): Boolean = activeResizeSessions.isNotEmpty()

    @JvmStatic
    fun isResizeActiveForHwnd(hwndValue: Long): Boolean = activeResizeSessions.containsKey(hwndValue)

    @JvmStatic
    fun activeResizeSessionIdForHwnd(hwndValue: Long): Long = activeResizeSessions[hwndValue] ?: 0L

    @JvmField
    @Volatile
    var diagnosticsEnabled: Boolean = java.lang.Boolean.getBoolean("saltupdater.resize.diag")

    /** Optional test-only cursor override used by LiveWin32ResizeProbe (always null in production). */
    data class SimulatedCursor(val leftButtonDown: Boolean, val x: Int, val y: Int)

    @JvmField
    @Volatile
    var simulatedCursorForTest: SimulatedCursor? = null

    @JvmStatic
    fun resetAllSessions() {
        simulatedCursorForTest = null
        activeHooks.values.forEach { it.resetSession.run() }
    }

    private interface WndProcCallback : com.sun.jna.win32.StdCallLibrary.StdCallCallback {
        fun callback(
            hWnd: com.sun.jna.Pointer,
            uMsg: Int,
            wParam: Long,
            lParam: Long
        ): Long
    }

    private data class ActiveHook(
        val key: String,
        val hwnd: com.sun.jna.Pointer,
        val hwndValue: Long,
        val callback: WndProcCallback,
        val callbackPtr: com.sun.jna.Pointer,
        val origWndProc: com.sun.jna.Pointer,
        val resetSession: Runnable,
        val awtMouseListener: java.awt.event.AWTEventListener?,
        val removed: AtomicBoolean = AtomicBoolean(false)
    )

    private val activeHooks = ConcurrentHashMap<Long, ActiveHook>()

    private val setWindowLongPtrFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "SetWindowLongPtrW") } catch (_: Throwable) { null }
    }
    private val getWindowLongPtrFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "GetWindowLongPtrW") } catch (_: Throwable) { null }
    }
    private val callWindowProcFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "CallWindowProcW") } catch (_: Throwable) { null }
    }
    private val getDpiForWindowFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "GetDpiForWindow") } catch (_: Throwable) { null }
    }
    private val getWindowRectFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "GetWindowRect") } catch (_: Throwable) { null }
    }
    private val isZoomedFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "IsZoomed") } catch (_: Throwable) { null }
    }
    private val isIconicFn: com.sun.jna.Function? by lazy {
        try { com.sun.jna.Function.getFunction("user32", "IsIconic") } catch (_: Throwable) { null }
    }

    private fun queryDpi(hwnd: com.sun.jna.Pointer): Int {
        val fn = getDpiForWindowFn ?: return 96
        return try {
            val d = fn.invokeInt(arrayOf<Any>(hwnd))
            if (d in 48..576) d else 96
        } catch (_: Throwable) {
            96
        }
    }

    private fun detach(hook: ActiveHook, reason: String) {
        if (!hook.removed.compareAndSet(false, true)) return
        activeHooks.remove(hook.hwndValue, hook)
        hook.resetSession.run()
        hook.awtMouseListener?.let { listener ->
            try {
                java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(listener)
            } catch (_: Throwable) {
            }
        }
        try {
            val getFn = getWindowLongPtrFn
            val setFn = setWindowLongPtrFn
            if (getFn != null && setFn != null && Win32DragApi.isWindow(hook.hwnd)) {
                val cur = getFn.invokePointer(arrayOf<Any>(hook.hwnd, GWLP_WNDPROC))
                if (cur != null && com.sun.jna.Pointer.nativeValue(cur) == com.sun.jna.Pointer.nativeValue(hook.callbackPtr)) {
                    setFn.invokePointer(arrayOf<Any>(hook.hwnd, GWLP_WNDPROC, hook.origWndProc))
                }
            }
            if (diagnosticsEnabled) {
                Log.info("Win32AspectRatioResizeHook detached [${hook.key}] hwnd=0x${hook.hwndValue.toString(16)} reason=$reason")
            }
        } catch (ex: Throwable) {
            Log.warn("Win32AspectRatioResizeHook detach warning [${hook.key}]: ${ex.message}")
        }
    }

    @JvmStatic
    fun install(
        handle: ComposeWindowHandle,
        aspectRatio: Double,
        minWidthLogical: Int,
        minHeightLogical: Int,
        maxWidthLogical: Int,
        maxHeightLogical: Int
    ): Boolean {
        val setFn = setWindowLongPtrFn
        val callFn = callWindowProcFn
        if (setFn == null || callFn == null) {
            Log.warn("Win32AspectRatioResizeHook unavailable [${handle.key}]: SetWindowLongPtrW/CallWindowProcW missing")
            return false
        }
        val win = handle.window
        val rawHwnd = try { win.windowHandle } catch (_: Throwable) { 0L }
        if (rawHwnd == 0L) {
            Log.warn("Win32AspectRatioResizeHook skipped [${handle.key}]: windowHandle=0 (displayable=${win.isDisplayable}, showing=${win.isShowing})")
            return false
        }

        val rootHwnd = try {
            Win32DragApi.resolveRootHwndPointer(rawHwnd)
        } catch (_: Throwable) {
            com.sun.jna.Pointer.createConstant(rawHwnd)
        }
        val hwndVal = com.sun.jna.Pointer.nativeValue(rootHwnd)
        if (hwndVal == 0L) {
            Log.warn("Win32AspectRatioResizeHook skipped [${handle.key}]: rootHwnd=0")
            return false
        }

        // Detach any prior hook on the same HWND before installing
        activeHooks[hwndVal]?.let { detach(it, "reinstall") }

        val st = object {
            @Volatile var sessionId: Long = 0L
            @Volatile var sessionAnchorRect: ProportionalSizingMath.SizingRect? = null
            @Volatile var sessionStartMouseX: Int = 0
            @Volatile var sessionStartMouseY: Int = 0
            @Volatile var lockedDragEdge: Int = 0
            @Volatile var lastRawW: Int = -1
            @Volatile var lastRawH: Int = -1
            @Volatile var lastAdjustedRect: ProportionalSizingMath.SizingRect? = null
            @Volatile var lastAdjustedMs: Long = 0L
        }
        val resetSession = Runnable {
            val prevId = st.sessionId
            if (prevId != 0L) {
                activeResizeSessions.remove(hwndVal, prevId)
            }
            st.sessionId = 0L
            st.sessionAnchorRect = null
            st.lockedDragEdge = 0
            st.lastRawW = -1
            st.lastRawH = -1
            st.lastAdjustedRect = null
            st.lastAdjustedMs = 0L
        }
        val awtMouseListener = java.awt.event.AWTEventListener { evt ->
            if (evt is java.awt.event.MouseEvent) {
                val id = evt.id
                if (id == java.awt.event.MouseEvent.MOUSE_PRESSED || id == java.awt.event.MouseEvent.MOUSE_RELEASED) {
                    val src = evt.component
                    if (src === win || (src != null && SwingUtilities.getWindowAncestor(src) === win)) {
                        resetSession.run()
                    }
                }
            }
        }
        val rectScratch = com.sun.jna.Memory(16L)
        val cursorScratch = Win32DragApi.newPointBuffer()
        val origProcRef = AtomicReference<com.sun.jna.Pointer?>(null)
        val hookRef = AtomicReference<ActiveHook?>(null)

        val proc = object : WndProcCallback {
            override fun callback(
                hWnd: com.sun.jna.Pointer,
                uMsg: Int,
                wParam: Long,
                lParam: Long
            ): Long {
                val orig = origProcRef.get()
                if (uMsg == WM_NCDESTROY) {
                    resetSession.run()
                    hookRef.get()?.let { detach(it, "WM_NCDESTROY") }
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_CANCELMODE) {
                    if (diagnosticsEnabled && st.sessionId != 0L) {
                        Log.info("Win32AspectRatioResizeHook WM_CANCELMODE [${handle.key}] hwnd=0x${hwndVal.toString(16)} session=${st.sessionId}")
                    }
                    resetSession.run()
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_CAPTURECHANGED) {
                    if (st.sessionId != 0L) {
                        val sim = simulatedCursorForTest
                        val lbtnNow = sim?.leftButtonDown ?: try { Win32DragApi.isLeftButtonDown() } catch (_: Throwable) { false }
                        val transferredToOtherTopLevel = if (lParam != 0L) {
                            try {
                                val newRoot = Win32DragApi.pointerNativeValue(Win32DragApi.resolveRootHwndPointer(lParam))
                                newRoot != 0L && newRoot != hwndVal
                            } catch (_: Throwable) {
                                false
                            }
                        } else {
                            false
                        }
                        if (!lbtnNow || transferredToOtherTopLevel) {
                            if (diagnosticsEnabled) {
                                Log.info(
                                    "Win32AspectRatioResizeHook WM_CAPTURECHANGED [${handle.key}] hwnd=0x${hwndVal.toString(16)} " +
                                        "session=${st.sessionId} lbtn=$lbtnNow otherTop=$transferredToOtherTopLevel"
                                )
                            }
                            resetSession.run()
                        }
                    }
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_ENTERSIZEMOVE) {
                    try {
                        val fn = getWindowRectFn
                        if (fn != null && fn.invokeInt(arrayOf<Any>(hWnd, rectScratch)) != 0) {
                            st.sessionAnchorRect = ProportionalSizingMath.SizingRect(
                                rectScratch.getInt(0L),
                                rectScratch.getInt(4L),
                                rectScratch.getInt(8L),
                                rectScratch.getInt(12L)
                            )
                            st.lockedDragEdge = 0
                            if (diagnosticsEnabled) {
                                val r = st.sessionAnchorRect
                                Log.info("Win32AspectRatioResizeHook WM_ENTERSIZEMOVE [${handle.key}] hwnd=0x${hwndVal.toString(16)} anchor=${r?.left},${r?.top},${r?.width}x${r?.height}")
                            }
                        }
                    } catch (_: Throwable) {
                    }
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_EXITSIZEMOVE) {
                    if (diagnosticsEnabled) {
                        Log.info("Win32AspectRatioResizeHook WM_EXITSIZEMOVE [${handle.key}] hwnd=0x${hwndVal.toString(16)}")
                    }
                    resetSession.run()
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_WINDOWPOSCHANGING && lParam != 0L) {
                    try {
                        // Never interfere with Strategy C titlebar/body window dragging
                        if (NativeWindowDrag.isWindowDragging(win)) {
                            st.sessionAnchorRect = null
                            st.lockedDragEdge = 0
                            return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                        }
                        val wpPtr = com.sun.jna.Pointer(lParam)
                        val ptrSize = com.sun.jna.Native.POINTER_SIZE.toLong()
                        val offX = ptrSize * 2L
                        val offY = offX + 4L
                        val offCx = offX + 8L
                        val offCy = offX + 12L
                        val offFlags = offX + 16L
                        val flags = wpPtr.getInt(offFlags)
                        val hasSize = (flags and SWP_NOSIZE) == 0
                        val noMove = (flags and SWP_NOMOVE) != 0
                        val isZoomed = try { isZoomedFn?.invokeInt(arrayOf<Any>(hWnd)) != 0 } catch (_: Throwable) { false }
                        val isIconic = try { isIconicFn?.invokeInt(arrayOf<Any>(hWnd)) != 0 } catch (_: Throwable) { false }

                        val sim = simulatedCursorForTest
                        val lbtnDown = sim?.leftButtonDown ?: try { Win32DragApi.isLeftButtonDown() } catch (_: Throwable) { false }
                        var haveCursor = false
                        var mouseX = 0
                        var mouseY = 0
                        if (sim != null) {
                            haveCursor = true
                            mouseX = sim.x
                            mouseY = sim.y
                        } else if (lbtnDown) {
                            haveCursor = try { Win32DragApi.getCursorPos(cursorScratch) } catch (_: Throwable) { false }
                            if (haveCursor) {
                                mouseX = cursorScratch.getInt(0L)
                                mouseY = cursorScratch.getInt(4L)
                            }
                        }

                        if (!isZoomed && !isIconic && (hasSize || !noMove)) {
                            val fn = getWindowRectFn
                            if (fn != null && fn.invokeInt(arrayOf<Any>(hWnd, rectScratch)) != 0) {
                                val cur = ProportionalSizingMath.SizingRect(
                                    rectScratch.getInt(0L),
                                    rectScratch.getInt(4L),
                                    rectScratch.getInt(8L),
                                    rectScratch.getInt(12L)
                                )
                                val px = if (noMove) cur.left else wpPtr.getInt(offX)
                                val py = if (noMove) cur.top else wpPtr.getInt(offY)
                                val pw = if (hasSize) wpPtr.getInt(offCx) else cur.width
                                val ph = if (hasSize) wpPtr.getInt(offCy) else cur.height
                                val proposed = ProportionalSizingMath.SizingRect(px, py, px + pw, py + ph)
                                val nowMs = System.currentTimeMillis()
                                val dpi = queryDpi(hWnd)
                                val scale = dpi / 96.0
                                val minW = (minWidthLogical * scale).roundToInt()
                                val minH = (minHeightLogical * scale).roundToInt()
                                val maxW = (maxWidthLogical * scale).roundToInt()
                                val maxH = (maxHeightLogical * scale).roundToInt()
                                val mm = ProportionalSizingMath.canonicalMinMax(aspectRatio, minW, minH, maxW, maxH)

                                if (lbtnDown && haveCursor) {
                                    // Border-resize drag session: lock immutable anchor, start cursor, and edge ONCE.
                                    if (st.sessionAnchorRect == null || st.lockedDragEdge == 0) {
                                        val borderTol = maxOf(24, (24 * scale).roundToInt())
                                        val hitEdge = ProportionalSizingMath.classifyBorderHit(cur, mouseX, mouseY, borderTol)
                                        val resolvedEdge = if (hitEdge != 0) {
                                            hitEdge
                                        } else if (hasSize && (pw != cur.width || ph != cur.height)) {
                                            ProportionalSizingMath.inferEdge(cur, proposed)
                                        } else if (!noMove && (px != cur.left || py != cur.top)) {
                                            when {
                                                px != cur.left && py != cur.top -> ProportionalSizingMath.WMSZ_TOPLEFT
                                                px != cur.left -> ProportionalSizingMath.WMSZ_LEFT
                                                else -> ProportionalSizingMath.WMSZ_TOP
                                            }
                                        } else {
                                            0
                                        }
                                        if (resolvedEdge != 0) {
                                            val newSessionId = resizeSessionCounter.incrementAndGet()
                                            st.sessionId = newSessionId
                                            activeResizeSessions[hwndVal] = newSessionId
                                            st.sessionAnchorRect = cur
                                            st.sessionStartMouseX = mouseX
                                            st.sessionStartMouseY = mouseY
                                            st.lockedDragEdge = resolvedEdge
                                        }
                                    }

                                    val anchor = st.sessionAnchorRect
                                    val edge = st.lockedDragEdge
                                    if (anchor != null && edge != 0) {
                                        val dx = mouseX - st.sessionStartMouseX
                                        val dy = mouseY - st.sessionStartMouseY
                                        val target = ProportionalSizingMath.computeFromCursorDelta(
                                            edge, anchor, dx, dy, aspectRatio, minW, minH, maxW, maxH
                                        )
                                        val hitMin = target.width == mm[0] && target.height == mm[1]
                                        val hitMax = target.width == mm[2] && target.height == mm[3]
                                        if (target == cur) {
                                            // Already at exact target (e.g. clamped at min/max, or 2nd call of setLocation+setSize,
                                            // or AWT internal SetWindowPos echo): turn into pure OS no-op (zero jitter!).
                                            wpPtr.setInt(offFlags, flags or SWP_NOMOVE or SWP_NOSIZE)
                                        } else {
                                            wpPtr.setInt(offX, target.left)
                                            wpPtr.setInt(offY, target.top)
                                            wpPtr.setInt(offCx, target.width)
                                            wpPtr.setInt(offCy, target.height)
                                            wpPtr.setInt(offFlags, flags and SWP_NOMOVE.inv() and SWP_NOSIZE.inv())
                                            st.lastRawW = pw
                                            st.lastRawH = ph
                                            st.lastAdjustedRect = target
                                            st.lastAdjustedMs = nowMs
                                        }
                                        if (diagnosticsEnabled) {
                                            Log.info(
                                                "Win32AspectRatioResizeHook SESSION [${handle.key}] edge=$edge " +
                                                    "mouse=($mouseX,$mouseY) d=($dx,$dy) anchor=(${anchor.left},${anchor.top},${anchor.width}x${anchor.height}) " +
                                                    "in=(${proposed.left},${proposed.top},${proposed.width}x${proposed.height}) " +
                                                    "out=(${target.left},${target.top},${target.width}x${target.height}) " +
                                                    "noop=${target == cur} min=$hitMin max=$hitMax"
                                            )
                                        }
                                    }
                                } else {
                                    // Mouse button is NOT down: end ONLY this HWND's active drag session cleanly.
                                    val prevId = st.sessionId
                                    if (prevId != 0L) {
                                        activeResizeSessions.remove(hwndVal, prevId)
                                        st.sessionId = 0L
                                    }
                                    st.sessionAnchorRect = null
                                    st.lockedDragEdge = 0
                                    if (hasSize && pw > 0 && ph > 0 && (pw != cur.width || ph != cur.height)) {
                                        // Strict AWT echo suppression: only suppress when the window is STILL at lastAdjustedRect
                                        // and AWT re-emitted the exact same pre-adjustment (pw, ph) within 25ms.
                                        val isAwtEcho = st.lastAdjustedRect != null &&
                                            cur == st.lastAdjustedRect &&
                                            pw == st.lastRawW &&
                                            ph == st.lastRawH &&
                                            (nowMs - st.lastAdjustedMs) <= 25L
                                        if (isAwtEcho) {
                                            wpPtr.setInt(offFlags, flags or SWP_NOMOVE or SWP_NOSIZE)
                                            if (diagnosticsEnabled) {
                                                Log.info(
                                                    "Win32AspectRatioResizeHook ECHO_SUPPRESSED [${handle.key}] " +
                                                        "in=(${proposed.left},${proposed.top},${proposed.width}x${proposed.height}) " +
                                                        "keep=(${cur.left},${cur.top},${cur.width}x${cur.height})"
                                                )
                                            }
                                        } else {
                                            val edge = ProportionalSizingMath.inferEdge(cur, proposed)
                                            val adjusted = ProportionalSizingMath.adjustRect(
                                                edge, proposed, cur, aspectRatio, minW, minH, maxW, maxH
                                            )
                                            wpPtr.setInt(offX, adjusted.left)
                                            wpPtr.setInt(offY, adjusted.top)
                                            wpPtr.setInt(offCx, adjusted.width)
                                            wpPtr.setInt(offCy, adjusted.height)
                                            if (noMove && (adjusted.left != cur.left || adjusted.top != cur.top)) {
                                                wpPtr.setInt(offFlags, flags and SWP_NOMOVE.inv())
                                            }
                                            st.lastRawW = pw
                                            st.lastRawH = ph
                                            st.lastAdjustedRect = adjusted
                                            st.lastAdjustedMs = nowMs
                                            if (diagnosticsEnabled) {
                                                Log.info(
                                                    "Win32AspectRatioResizeHook PROG_RESIZE [${handle.key}] edge=$edge " +
                                                        "in=(${proposed.left},${proposed.top},${proposed.width}x${proposed.height}) " +
                                                        "out=(${adjusted.left},${adjusted.top},${adjusted.width}x${adjusted.height})"
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (!lbtnDown) {
                            val prevId = st.sessionId
                            if (prevId != 0L) {
                                activeResizeSessions.remove(hwndVal, prevId)
                                st.sessionId = 0L
                            }
                            st.sessionAnchorRect = null
                            st.lockedDragEdge = 0
                        }
                    } catch (ex: Throwable) {
                        Log.warn("Win32AspectRatioResizeHook WM_WINDOWPOSCHANGING error [${handle.key}]: ${ex.message}")
                    }
                    return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                }
                if (uMsg == WM_SIZING && lParam != 0L) {
                    try {
                        val rectPtr = com.sun.jna.Pointer(lParam)
                        val proposed = ProportionalSizingMath.SizingRect(
                            rectPtr.getInt(0L),
                            rectPtr.getInt(4L),
                            rectPtr.getInt(8L),
                            rectPtr.getInt(12L)
                        )
                        val anchor = st.sessionAnchorRect ?: proposed.also { st.sessionAnchorRect = it }
                        val dpi = queryDpi(hWnd)
                        val scale = dpi / 96.0
                        val minW = (minWidthLogical * scale).roundToInt()
                        val minH = (minHeightLogical * scale).roundToInt()
                        val maxW = (maxWidthLogical * scale).roundToInt()
                        val maxH = (maxHeightLogical * scale).roundToInt()
                        val adjusted = ProportionalSizingMath.adjustRect(
                            wParam.toInt(), proposed, anchor, aspectRatio, minW, minH, maxW, maxH
                        )
                        rectPtr.setInt(0L, adjusted.left)
                        rectPtr.setInt(4L, adjusted.top)
                        rectPtr.setInt(8L, adjusted.right)
                        rectPtr.setInt(12L, adjusted.bottom)
                        if (diagnosticsEnabled) {
                            Log.info(
                                "Win32AspectRatioResizeHook WM_SIZING [${handle.key}] edge=${wParam.toInt()} dpi=$dpi " +
                                    "in=(${proposed.left},${proposed.top},${proposed.width}x${proposed.height}) " +
                                    "out=(${adjusted.left},${adjusted.top},${adjusted.width}x${adjusted.height})"
                            )
                        }
                        return 1L
                    } catch (ex: Throwable) {
                        Log.warn("Win32AspectRatioResizeHook WM_SIZING error [${handle.key}]: ${ex.message}")
                    }
                }
                if (uMsg == WM_GETMINMAXINFO && lParam != 0L) {
                    val res = if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
                    try {
                        val mmiPtr = com.sun.jna.Pointer(lParam)
                        val scale = queryDpi(hWnd) / 96.0
                        val minW = (minWidthLogical * scale).roundToInt()
                        val minH = (minHeightLogical * scale).roundToInt()
                        val maxW = (maxWidthLogical * scale).roundToInt()
                        val maxH = (maxHeightLogical * scale).roundToInt()
                        mmiPtr.setInt(24L, minW)
                        mmiPtr.setInt(28L, minH)
                        mmiPtr.setInt(32L, maxW)
                        mmiPtr.setInt(36L, maxH)
                    } catch (_: Throwable) {
                    }
                    return res
                }
                return if (orig != null) callFn.invokeLong(arrayOf<Any>(orig, hWnd, uMsg, wParam, lParam)) else 0L
            }
        }

        val callbackPtr = try {
            com.sun.jna.CallbackReference.getFunctionPointer(proc)
        } catch (ex: Throwable) {
            Log.warn("Win32AspectRatioResizeHook getFunctionPointer failed [${handle.key}]: ${ex.message}")
            return false
        }

        // Pre-populate origProcRef BEFORE swapping GWLP_WNDPROC so zero race window exists
        // if AWT-Windows dispatches a message immediately upon SetWindowLongPtrW.
        try {
            getWindowLongPtrFn?.invokePointer(arrayOf<Any>(rootHwnd, GWLP_WNDPROC))?.let {
                if (com.sun.jna.Pointer.nativeValue(it) != 0L) origProcRef.set(it)
            }
        } catch (_: Throwable) {
        }

        val origPtr = try {
            setFn.invokePointer(arrayOf<Any>(rootHwnd, GWLP_WNDPROC, callbackPtr))
        } catch (ex: Throwable) {
            Log.warn("Win32AspectRatioResizeHook SetWindowLongPtrW failed [${handle.key}]: ${ex.message}")
            null
        }
        if (origPtr == null || com.sun.jna.Pointer.nativeValue(origPtr) == 0L) {
            Log.warn("Win32AspectRatioResizeHook SetWindowLongPtrW returned NULL [${handle.key}] hwnd=0x${hwndVal.toString(16)}")
            return false
        }
        origProcRef.set(origPtr)
        try {
            java.awt.Toolkit.getDefaultToolkit().addAWTEventListener(
                awtMouseListener,
                java.awt.AWTEvent.MOUSE_EVENT_MASK
            )
        } catch (_: Throwable) {
        }
        val active = ActiveHook(handle.key, rootHwnd, hwndVal, proc, callbackPtr, origPtr, resetSession, awtMouseListener)
        hookRef.set(active)
        activeHooks[hwndVal] = active
        handle.addOnDispose(Runnable { detach(active, "handle-dispose") })
        Log.info(
            "Win32AspectRatioResizeHook installed [${handle.key}] hwnd=0x${hwndVal.toString(16)} " +
                "origProc=0x${com.sun.jna.Pointer.nativeValue(origPtr).toString(16)} ratio=${"%.4f".format(aspectRatio)}"
        )
        return true
    }

    @JvmStatic
    fun activeHookCount(): Int = activeHooks.size
}

/**
 * Factory creating opaque, undecorated ComposeWindows aligned with updatemod's
 * Round 3 P0 policy (no WS_EX_LAYERED transparency) and Phase 0.5 lifecycle contract.
 */
object ComposeWindowFactory {
    @JvmStatic
    fun createOrFocus(
        key: String,
        title: String,
        owner: Window?,
        theme: Theme,
        width: Int,
        height: Int,
        minWidth: Int = 720,
        minHeight: Int = 500,
        onDispose: Runnable? = null,
        content: @Composable (ComposeWindowHandle) -> Unit
    ): ComposeWindowHandle {
        ComposeWindowRegistry.get(key)?.let { existing ->
            existing.focusWindow()
            return existing
        }

        // Resolve target monitor & GraphicsConfiguration BEFORE constructing ComposeWindow,
        // so AWT WWindowPeer and Compose Density initialize directly at the target monitor's DPI
        // (e.g. 2K 100% scale=1.00) with zero 4K-size flash on first show.
        val placement = WindowPositioner.resolveInitialPlacement(owner, width, height, minWidth, minHeight, key)
        val window = if (placement.targetGc != null) {
            ComposeWindow(placement.targetGc)
        } else {
            ComposeWindow()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val creationSpec = WindowDefaultSpec(width, height, minWidth, minHeight)
        val canonicalSpec = WindowDefaultSpecs.forKey(key, fallback = creationSpec)
        val initMonitor = placement.resolved.targetMonitor
        val handle = ComposeWindowHandle(
            key = key,
            window = window,
            scope = scope,
            defaultSpec = canonicalSpec,
            initialMonitorId = initMonitor?.id ?: (placement.targetGc?.device?.iDstring ?: ""),
            initialWorkArea = initMonitor?.workArea
        )
        if (onDispose != null) {
            handle.addOnDispose(onDispose)
        }

        val effectiveDark = try {
            ComposeThemeState.shared(theme).colors.dark
        } catch (_: RuntimeException) {
            theme.dark
        }
        val initialBackdrop = if (effectiveDark) java.awt.Color(0x14, 0x12, 0x21) else java.awt.Color(0xDF, 0xE9, 0xFD)

        window.name = "saltupdater-$key"
        window.title = title
        window.isUndecorated = true
        window.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
        window.minimumSize = Dimension(minWidth, minHeight)
        applyOpaqueBackdrop(window, initialBackdrop)
        AppWindowIcon.apply(window, theme)

        // Apply pre-resolved multi-monitor & HiDPI-safe bounds BEFORE setVisible(true)
        WindowPositioner.applyInitialPlacement(window, placement, key)

        val trackingArmed = AtomicBoolean(false)
        ComposeDpiSurfaceGuard.install(window, handle, trackingArmed)

        window.addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                handle.markClosedFromSystemEvent()
            }

            override fun windowClosing(e: WindowEvent?) {
                WindowBoundsStore.get().flushNow()
                handle.close()
            }
        })

        window.addWindowStateListener(WindowStateListener { evt ->
            val maximized = (evt.newState and Frame.MAXIMIZED_BOTH) != 0
            val darkNow = try {
                ComposeThemeState.shared(theme).colors.dark
            } catch (_: RuntimeException) {
                theme.dark
            }
            NativeWindowStyle.applyRoundedCorners(window, rounded = !maximized, dark = darkNow)
        })

        ComposeWindowRegistry.register(key, handle)
        try {
            window.setContent {
                content(handle)
            }
            window.isVisible = true
            // Apply Windows 11 native DWM rounded corners once HWND is created
            SwingUtilities.invokeLater {
                val maximized = (window.extendedState and Frame.MAXIMIZED_BOTH) != 0
                val darkNow = try {
                    ComposeThemeState.shared(theme).colors.dark
                } catch (_: RuntimeException) {
                    theme.dark
                }
                if (key.startsWith("festival-greeting-card")) {
                    val cardBg = if (darkNow) java.awt.Color(0x20, 0x21, 0x27) else java.awt.Color(0xFC, 0xFC, 0xFE)
                    applyOpaqueBackdrop(window, cardBg)
                    NativeWindowStyle.applyImmersiveCardBorder(window, dark = darkNow)
                } else {
                    NativeWindowStyle.applyRoundedCorners(window, rounded = !maximized, dark = darkNow)
                }
                trackingArmed.set(true)
            }
        } catch (t: Throwable) {
            handle.close()
            throw t
        }
        return handle
    }

    /**
     * Synchronizes AWT JFrame / JRootPane / ContentPane opaque backgrounds to match
     * Compose's root backdrop, preventing 1px Swing default light-gray/white edge lines
     * under Windows fractional HiDPI (e.g. 150%) while keeping the window fully opaque.
     */
    @JvmStatic
    fun applyOpaqueBackdrop(window: ComposeWindow, awtBg: java.awt.Color) {
        window.background = awtBg
        window.rootPane?.let { rp ->
            rp.isOpaque = true
            rp.background = awtBg
            rp.border = null
        }
        window.contentPane?.let { cp ->
            cp.background = awtBg
            if (cp is javax.swing.JComponent) {
                cp.isOpaque = true
                cp.border = null
            }
        }
    }

    @JvmStatic
    fun syncBackdropForTheme(window: ComposeWindow, dark: Boolean) {
        val key = ComposeWindowRegistry.findKeyForWindow(window) ?: ""
        val isFestivalCard = key.startsWith("festival-greeting-card")
        val awtBg = if (isFestivalCard) {
            if (dark) java.awt.Color(0x20, 0x21, 0x27) else java.awt.Color(0xFC, 0xFC, 0xFE)
        } else {
            if (dark) java.awt.Color(0x14, 0x12, 0x21) else java.awt.Color(0xDF, 0xE9, 0xFD)
        }
        val act = Runnable {
            if (window.isDisplayable) {
                applyOpaqueBackdrop(window, awtBg)
                if (isFestivalCard) {
                    NativeWindowStyle.applyImmersiveCardBorder(window, dark = dark)
                } else {
                    val maximized = (window.extendedState and Frame.MAXIMIZED_BOTH) != 0
                    NativeWindowStyle.applyRoundedCorners(window, rounded = !maximized, dark = dark)
                }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) act.run() else SwingUtilities.invokeLater(act)
    }
}
