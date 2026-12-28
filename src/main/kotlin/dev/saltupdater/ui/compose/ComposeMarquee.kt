package dev.saltupdater.ui.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.ScrollSpeedSpec
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure, UI-independent state calculator for single-line continuous wrap-around marquee,
 * faithfully matching 1.8.1 [dev.saltupdater.ui.MarqueeLabel] + [dev.saltupdater.ui.MarqueeAnimator]:
 *
 * - Only scrolls when `availableWidthPx > 0 && textWidthPx > availableWidthPx`.
 * - Short text stays completely static at offset 0.
 * - Initial start dwell (`START_DWELL_SECONDS`) before scrolling, then continuous wrap with `GAP_PX`.
 * - Pauses cleanly on mouse hover or list scrolling without jumping; resumes from preserved offset.
 * - Resets offset to 0 whenever text, resetKey, font metrics, or overflow status changes.
 */
class MarqueeScrollModel(
    val gapPx: Float = DEFAULT_GAP_PX,
    val startDwellSeconds: Double = DEFAULT_START_DWELL_SECONDS
) {
    companion object {
        const val DEFAULT_GAP_PX = 28f
        const val DEFAULT_START_DWELL_SECONDS = 0.85
        const val MAX_DELTA_SECONDS = 0.05

        @JvmStatic
        fun pixelsPerSecondForScrollSpeed(scrollSpeed: Int): Double {
            val clamped = scrollSpeed.coerceIn(ScrollSpeedSpec.MIN_SPEED, ScrollSpeedSpec.MAX_SPEED)
            return maxOf(28.0, clamped * 0.72)
        }
    }

    var offsetPx: Float = 0f
        private set
    private var dwellElapsed: Double = 0.0
    private var lastKey: String = ""
    private var lastText: String = ""
    private var lastTextWidth: Float = -1f
    private var lastAvailableWidth: Float = -1f

    fun isOverflowing(textWidthPx: Float, availableWidthPx: Float): Boolean {
        return availableWidthPx > 0f && textWidthPx > availableWidthPx + 0.5f
    }

    fun syncKeyAndGeometry(
        resetKey: String,
        text: String,
        textWidthPx: Float,
        availableWidthPx: Float
    ) {
        val textChanged = resetKey != lastKey || text != lastText
        val metricsChanged = lastTextWidth >= 0f && kotlin.math.abs(textWidthPx - lastTextWidth) > 1f
        if (textChanged || metricsChanged || !isOverflowing(textWidthPx, availableWidthPx)) {
            offsetPx = 0f
            dwellElapsed = 0.0
        }
        lastKey = resetKey
        lastText = text
        lastTextWidth = textWidthPx
        lastAvailableWidth = availableWidthPx
    }

    fun advance(
        deltaSecondsRaw: Double,
        pixelsPerSecond: Double,
        textWidthPx: Float,
        availableWidthPx: Float,
        paused: Boolean
    ): Float {
        if (paused || !isOverflowing(textWidthPx, availableWidthPx) || deltaSecondsRaw <= 0.0 || pixelsPerSecond <= 0.0) {
            return offsetPx
        }
        val dt = minOf(MAX_DELTA_SECONDS, deltaSecondsRaw)
        if (dwellElapsed < startDwellSeconds) {
            dwellElapsed += dt
            return offsetPx
        }
        val cycle = textWidthPx + gapPx
        if (cycle <= 0f) return 0f
        offsetPx += (pixelsPerSecond * dt).toFloat()
        if (offsetPx >= cycle) {
            offsetPx %= cycle
            // Brief dwell at the start of each new loop cycle, matching natural readability
            if (offsetPx < 2f) {
                offsetPx = 0f
                dwellElapsed = 0.0
            }
        }
        return offsetPx
    }

    fun reset() {
        offsetPx = 0f
        dwellElapsed = 0.0
    }
}

/**
 * One shared frame clock per Compose window (analogous to 1.8.1 [dev.saltupdater.ui.MarqueeAnimator]).
 *
 * Only runs a single `withFrameNanos` coroutine while at least one overflowing [SaltMarqueeText]
 * is actively registered and [scrollPaused] is false. Zero per-row timers or polling loops.
 */
@Stable
class ComposeMarqueeClock {
    private val activeCount = AtomicInteger(0)
    var hasActiveLabels by mutableStateOf(false)
        private set
    var scrollPaused by mutableStateOf(false)
    var frameNanos by mutableLongStateOf(0L)
        private set
    var deltaSeconds by mutableStateOf(0.0)
        private set

    fun register(): () -> Unit {
        val n = activeCount.incrementAndGet()
        if (n > 0) hasActiveLabels = true
        var unregistered = false
        return {
            if (!unregistered) {
                unregistered = true
                val rem = activeCount.decrementAndGet().coerceAtLeast(0)
                if (rem == 0) hasActiveLabels = false
            }
        }
    }

    fun activeRegistrationCount(): Int = activeCount.get().coerceAtLeast(0)

    fun publishFrame(nowNanos: Long, prevNanos: Long) {
        deltaSeconds = if (prevNanos == 0L) 0.0 else minOf(MarqueeScrollModel.MAX_DELTA_SECONDS, (nowNanos - prevNanos) / 1_000_000_000.0)
        frameNanos = nowNanos
    }
}

val LocalMarqueeClock = compositionLocalOf<ComposeMarqueeClock?> { null }

@Composable
fun ProvideMarqueeClock(
    scrollPaused: Boolean = false,
    content: @Composable () -> Unit
) {
    val clock = remember { ComposeMarqueeClock() }
    clock.scrollPaused = scrollPaused

    LaunchedEffect(clock.hasActiveLabels, clock.scrollPaused) {
        if (!clock.hasActiveLabels || clock.scrollPaused) return@LaunchedEffect
        var prev = 0L
        while (clock.hasActiveLabels && !clock.scrollPaused) {
            withFrameNanos { now ->
                clock.publishFrame(now, prev)
                prev = now
            }
        }
    }

    CompositionLocalProvider(LocalMarqueeClock provides clock) {
        content()
    }
}

/**
 * Single-line Compose marquee text matching 1.8.1 [dev.saltupdater.ui.MarqueeLabel]:
 * - Static [BasicText] when text fits completely within available width (zero animation overhead).
 * - Smooth GPU-rendered dual-copy wrap-around scroll when overflowing, driven by [LocalMarqueeClock].
 * - Pauses on hover and resumes on pointer exit; pauses during list scroll; resets cleanly on [resetKey]/text change.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SaltMarqueeText(
    text: String,
    style: TextStyle,
    resetKey: String,
    modifier: Modifier = Modifier,
    pauseOnHover: Boolean = true
) {
    val clock = LocalMarqueeClock.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val availableWidthPx = constraints.maxWidth.toFloat()
        val measured = remember(text, style, density) {
            textMeasurer.measure(
                text = text,
                style = style,
                maxLines = 1,
                softWrap = false
            )
        }
        val textWidthPx = measured.size.width.toFloat()
        val lineHeightDp = with(density) { measured.size.height.coerceAtLeast(16).toDp() }
        val gapPx = with(density) { 28.dp.toPx() }
        val model = remember(resetKey, gapPx) { MarqueeScrollModel(gapPx = gapPx) }
        val overflowing = model.isOverflowing(textWidthPx, availableWidthPx)

        model.syncKeyAndGeometry(resetKey, text, textWidthPx, availableWidthPx)

        if (!overflowing || clock == null) {
            BasicText(
                text = text,
                style = style,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            var hovered by remember(resetKey) { mutableStateOf(false) }

            DisposableEffect(clock, resetKey, overflowing) {
                val unregister = clock.register()
                onDispose { unregister() }
            }

            // Reactively subscribe to LocalSaltScrollSpeed so changing scroll speed in Settings
            // immediately accelerates/decelerates all running marquee rows WITHOUT resetting offsetPx!
            val currentScrollSpeed = LocalSaltScrollSpeed.current
            val latestSpeedPxPerSec by rememberUpdatedState(
                with(density) {
                    MarqueeScrollModel.pixelsPerSecondForScrollSpeed(currentScrollSpeed).toFloat().dp.toPx()
                }.toDouble()
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(lineHeightDp)
                    .clipToBounds()
                    .onPointerEvent(PointerEventType.Enter) { if (pauseOnHover) hovered = true }
                    .onPointerEvent(PointerEventType.Exit) { if (pauseOnHover) hovered = false }
            ) {
                @Suppress("UNUSED_VARIABLE")
                val tick = clock.frameNanos
                val offset = model.advance(
                    deltaSecondsRaw = clock.deltaSeconds,
                    pixelsPerSecond = latestSpeedPxPerSec,
                    textWidthPx = textWidthPx,
                    availableWidthPx = size.width,
                    paused = hovered || clock.scrollPaused
                )
                val x = -offset
                drawText(textLayoutResult = measured, topLeft = Offset(x, 0f))
                drawText(textLayoutResult = measured, topLeft = Offset(x + textWidthPx + gapPx, 0f))
            }
        }
    }
}
