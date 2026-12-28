package dev.saltupdater.ui.compose

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import kotlinx.coroutines.launch
import java.awt.Cursor
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import javax.swing.JFrame

import kotlin.math.hypot

private val HandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Shared modern auto-hide vertical scrollbar style: refined 6dp pill thumb with
 * clear hover highlight in both dark and light themes.
 */
@Composable
fun saltAutoHideScrollbarStyle(colors: ComposeColors = LocalSaltColors.current): ScrollbarStyle {
    return ScrollbarStyle(
        minimalHeight = 28.dp,
        thickness = 6.dp,
        shape = RoundedCornerShape(4.dp),
        hoverDurationMillis = 160,
        unhoverColor = if (colors.dark) Color(0x889BA3B8) else Color(0x706B7280),
        hoverColor = if (colors.dark) Color(0xDDC6CEE2) else Color(0xBB4B5563)
    )
}

/**
 * Reusable auto-hide vertical scrollbar for [ScrollState]:
 * - Immediately fades in when scrolling begins or scroll position changes.
 * - Stays visible while hovered or actively dragged.
 * - Smoothly fades out after [hideDelayMillis] (default 1200ms) of inactivity via [graphicsLayer]
 *   (zero unnecessary recompositions, zero background threads, full mouse hit-target consistency).
 */
@Composable
fun SaltAutoHideVerticalScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    hideDelayMillis: Long = 1200L,
    fadeOutDurationMillis: Int = 240,
    fadeInDurationMillis: Int = 110
) {
    val colors = LocalSaltColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isScrolling = scrollState.isScrollInProgress
    var activityToken by remember(scrollState) { mutableStateOf(0L) }
    var visible by remember(scrollState) { mutableStateOf(false) }

    LaunchedEffect(scrollState) {
        snapshotFlow { scrollState.value }
            .distinctUntilChanged()
            .drop(1)
            .collect {
                activityToken++
            }
    }

    LaunchedEffect(activityToken, isHovered, isDragged, isScrolling) {
        if (isHovered || isDragged || isScrolling) {
            visible = true
        } else if (activityToken > 0L) {
            visible = true
            delay(hideDelayMillis)
            visible = false
        } else {
            visible = false
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) fadeInDurationMillis else fadeOutDurationMillis)
    )

    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(scrollState),
        interactionSource = interactionSource,
        style = saltAutoHideScrollbarStyle(colors),
        modifier = modifier
            .hoverable(interactionSource)
            .graphicsLayer { this.alpha = alpha }
    )
}

/**
 * Reusable auto-hide vertical scrollbar for [LazyListState]:
 * identical smooth fade-in / 1200ms idle fade-out / hover-keep / drag-keep behavior.
 */
@Composable
fun SaltAutoHideVerticalScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    hideDelayMillis: Long = 1200L,
    fadeOutDurationMillis: Int = 240,
    fadeInDurationMillis: Int = 110
) {
    val colors = LocalSaltColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isScrolling = listState.isScrollInProgress
    var activityToken by remember(listState) { mutableStateOf(0L) }
    var visible by remember(listState) { mutableStateOf(false) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .drop(1)
            .collect {
                activityToken++
            }
    }

    LaunchedEffect(activityToken, isHovered, isDragged, isScrolling) {
        if (isHovered || isDragged || isScrolling) {
            visible = true
        } else if (activityToken > 0L) {
            visible = true
            delay(hideDelayMillis)
            visible = false
        } else {
            visible = false
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) fadeInDurationMillis else fadeOutDurationMillis)
    )

    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(listState),
        interactionSource = interactionSource,
        style = saltAutoHideScrollbarStyle(colors),
        modifier = modifier
            .hoverable(interactionSource)
            .graphicsLayer { this.alpha = alpha }
    )
}

/**
 * Shared low-threshold (3px) titlebar/header drag modifier backed by [NativeWindowDrag]
 * with AWT fallback, optional double-click callback, and unconsumed-down filtering so
 * child buttons (minimize/maximize/close) never trigger window drag.
 */
@Composable
internal fun Modifier.nativeWindowDragArea(
    window: JFrame,
    dragThresholdPx: Float = 3.0f,
    onDoubleTap: (() -> Unit)? = null
): Modifier {
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
    return this.pointerInput(window, dragThresholdPx) {
        var lastTapUpMs = -10_000L
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            // Strict cross-window isolation: only accept genuine PointerEventType.Press originating on THIS window.
            // Reject synthetic Move/Enter events carrying MK_LBUTTON while another window is resizing or dragging.
            if (currentEvent.type != PointerEventType.Press) return@awaitEachGesture
            if (Win32AspectRatioResizeHook.isAnyResizeActive() || NativeWindowDrag.isDraggingOtherWindow(window)) {
                return@awaitEachGesture
            }
            val pressPos = down.position
            var startedDrag = false
            var usingNativeDrag = false
            var dragStartScreen: Point? = null
            var dragStartWin: Point? = null

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull() ?: break
                if (Win32AspectRatioResizeHook.isAnyResizeActive() || NativeWindowDrag.isDraggingOtherWindow(window)) {
                    break
                }
                if (!change.pressed) {
                    if (!startedDrag && !change.isConsumed && latestOnDoubleTap != null) {
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastTapUpMs <= 350L) {
                            lastTapUpMs = -10_000L
                            latestOnDoubleTap?.invoke()
                        } else {
                            lastTapUpMs = nowMs
                        }
                    }
                    break
                }
                if (!startedDrag) {
                    if (change.isConsumed) break
                    val dx = change.position.x - pressPos.x
                    val dy = change.position.y - pressPos.y
                    if (hypot(dx.toDouble(), dy.toDouble()).toFloat() >= dragThresholdPx) {
                        if (Win32AspectRatioResizeHook.isAnyResizeActive() || NativeWindowDrag.isDraggingOtherWindow(window)) {
                            break
                        }
                        startedDrag = true
                        change.consume()
                        usingNativeDrag = NativeWindowDrag.beginNativeDrag(window)
                        if (!usingNativeDrag) {
                            if (Win32AspectRatioResizeHook.isAnyResizeActive() || NativeWindowDrag.isDraggingOtherWindow(window)) {
                                break
                            }
                            dragStartScreen = MouseInfo.getPointerInfo()?.location
                            dragStartWin = window.location
                        }
                    }
                } else if (!usingNativeDrag) {
                    change.consume()
                    val startS = dragStartScreen
                    val startW = dragStartWin
                    val nowS = MouseInfo.getPointerInfo()?.location
                    if (startS != null && startW != null && nowS != null) {
                        if ((window.extendedState and Frame.MAXIMIZED_BOTH) != 0) {
                            window.extendedState = Frame.NORMAL
                        }
                        window.setLocation(
                            startW.x + (nowS.x - startS.x),
                            startW.y + (nowS.y - startS.y)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable undecorated Compose window title bar with drag-to-move (3px threshold),
 * double-click maximize/restore, and minimize/maximize/close controls matching WindowTitleBar.java.
 */
@Composable
fun ComposeWindowTitleBar(
    window: JFrame,
    title: String,
    onClose: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current

    fun toggleMaximize() {
        val state = window.extendedState
        if ((state and Frame.MAXIMIZED_BOTH) != 0) {
            window.extendedState = Frame.NORMAL
        } else {
            window.extendedState = Frame.MAXIMIZED_BOTH
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .nativeWindowDragArea(window = window, dragThresholdPx = 3.0f, onDoubleTap = { toggleMaximize() })
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Exact 1.8.1 WindowTitleBar 22dp 4-square purple/blue grid icon + sparkles
        val titlebarIcon = rememberTitlebarPuzzleBitmap()
        if (titlebarIcon != null) {
            Image(
                bitmap = titlebarIcon,
                contentDescription = "Salt Player 插件中心",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(21.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Brush.linearGradient(listOf(colors.primaryFrom, colors.primaryTo)))
            )
        }
        Spacer(Modifier.width(8.dp))
        BasicText(
            text = title,
            style = typo.windowTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        WindowCaptionButton(CaptionGlyph.MINIMIZE, colors.muted, isClose = false) {
            window.extendedState = window.extendedState or Frame.ICONIFIED
        }
        WindowCaptionButton(CaptionGlyph.MAXIMIZE, colors.muted, isClose = false) {
            toggleMaximize()
        }
        WindowCaptionButton(CaptionGlyph.CLOSE, colors.danger, isClose = true) {
            onClose()
        }
    }
}

private enum class CaptionGlyph { MINIMIZE, MAXIMIZE, CLOSE }

/**
 * Vector-drawn window caption button with uniform 36x28dp hit target, identical 10x10dp
 * optical glyph box and 1.45dp stroke weight across Minimize, Maximize, and Close so all
 * three controls share exact visual balance regardless of OS font metrics or DPI.
 */
@Composable
private fun WindowCaptionButton(
    glyph: CaptionGlyph,
    tint: Color,
    isClose: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalSaltColors.current
    val interactionSource = remember(glyph) { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val hoverBg = when {
        !hovered -> Color.Transparent
        isClose -> colors.danger.copy(alpha = if (colors.dark) 0.22f else 0.14f)
        else -> if (colors.dark) colors.surfaceAlt.copy(alpha = 0.85f) else colors.divider.copy(alpha = 0.85f)
    }
    val effectiveTint = if (hovered && !isClose) colors.text else tint

    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(hoverBg)
            .hoverable(interactionSource)
            .pointerHoverIcon(HandCursor)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(10.dp)) {
            val sw = 1.45.dp.toPx()
            val w = size.width
            val h = size.height
            when (glyph) {
                CaptionGlyph.MINIMIZE -> {
                    drawLine(
                        color = effectiveTint,
                        start = Offset(0f, h / 2f),
                        end = Offset(w, h / 2f),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                }
                CaptionGlyph.MAXIMIZE -> {
                    val inset = sw / 2f
                    drawRoundRect(
                        color = effectiveTint,
                        topLeft = Offset(inset, inset),
                        size = Size(w - sw, h - sw),
                        cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                        style = Stroke(width = sw, join = StrokeJoin.Round)
                    )
                }
                CaptionGlyph.CLOSE -> {
                    val pad = 0.5.dp.toPx()
                    drawLine(
                        color = effectiveTint,
                        start = Offset(pad, pad),
                        end = Offset(w - pad, h - pad),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = effectiveTint,
                        start = Offset(w - pad, pad),
                        end = Offset(pad, h - pad),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

/**
 * Reusable pill/flat button supporting primary gradient or secondary surface style.
 */
@Composable
fun SaltButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    textStyle: androidx.compose.ui.text.TextStyle? = null,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    val shape = RoundedCornerShape(dims.buttonRadius)

    val bgModifier = if (primary && enabled) {
        Modifier.background(
            Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)),
            shape
        )
    } else {
        Modifier
            .background(if (enabled) colors.pillFill else colors.surfaceAlt, shape)
            .border(1.dp, if (enabled) colors.border else colors.divider, shape)
    }
    val textColor = when {
        !enabled -> colors.textFaint
        primary -> Color.White
        else -> colors.text
    }

    Box(
        modifier = modifier
            .clip(shape)
            .then(bgModifier)
            .then(
                if (enabled) Modifier.pointerHoverIcon(HandCursor).clickable(onClick = onClick)
                else Modifier
            )
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (leadingIcon != null) {
                leadingIcon()
            }
            BasicText(
                text = text,
                style = (textStyle ?: typo.button).copy(color = textColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun SaltBadgeChip(text: String, modifier: Modifier = Modifier) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.accentSoft)
            .border(1.dp, colors.accent.copy(alpha = if (colors.dark) 0.28f else 0.30f), shape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = text,
            style = typo.meta.copy(color = colors.accent, fontWeight = FontWeight.Medium),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun SaltLoadingState(message: String = "正在加载内容…", modifier: Modifier = Modifier) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Box(
        modifier = modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                BasicText("…", style = typo.h2.copy(color = colors.accent))
            }
            Spacer(Modifier.height(12.dp))
            BasicText(message, style = typo.body.copy(color = colors.muted))
        }
    }
}

@Composable
fun SaltErrorState(
    title: String,
    message: String,
    onRetry: (() -> Unit)? = null,
    onOpenExternal: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    Box(
        modifier = modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(dims.cardRadius))
                .background(colors.surfaceAlt)
                .border(1.dp, colors.border, RoundedCornerShape(dims.cardRadius))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BasicText(title, style = typo.h3.copy(color = colors.danger))
            Spacer(Modifier.height(8.dp))
            BasicText(message, style = typo.small.copy(color = colors.muted))
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onRetry != null) {
                    SaltButton("重试", onClick = onRetry, primary = true)
                }
                if (onOpenExternal != null) {
                    SaltButton("在 GitHub 打开", onClick = onOpenExternal, primary = false)
                }
            }
        }
    }
}

@Composable
fun SaltEmptyState(message: String = "暂无内容", modifier: Modifier = Modifier) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Box(
        modifier = modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(message, style = typo.body.copy(color = colors.muted))
    }
}

/**
 * Pure boundary-safe horizontal scroll delta calculator.
 *
 * Scope alignment with 1.8.1 (GAP-14):
 * The user's configured scrollSpeed (40..160 px, default 72 px) controls horizontal scrolling
 * (list/detail horizontal marquee in ComposeMarquee.kt and horizontal wheel deltas here).
 * Vertical mouse-wheel and trackpad scrolling is intentionally NOT scaled by scrollSpeed so
 * vertical lists, Settings, Detail, and README keep their independent native scroll speed and
 * zero boundary oscillation.
 */
object ScrollBoundaryMath {
    @JvmStatic
    fun computeScaledDeltaPx(
        dy: Float,
        scrollSpeedPx: Int,
        canScrollForward: Boolean,
        canScrollBackward: Boolean
    ): Float {
        if (dy == 0f) return 0f
        if (dy > 0f && !canScrollForward) return 0f
        if (dy < 0f && !canScrollBackward) return 0f
        val clampedSpeed = scrollSpeedPx.coerceIn(40, 160)
        return dy * 64f * (clampedSpeed / 72f)
    }

    @JvmStatic
    fun computeHorizontalScaledDeltaPx(
        dx: Float,
        scrollSpeedPx: Int,
        canScrollForward: Boolean,
        canScrollBackward: Boolean
    ): Float = computeScaledDeltaPx(dx, scrollSpeedPx, canScrollForward, canScrollBackward)

    @JvmStatic
    fun affectsVerticalWheel(): Boolean = false
}

/**
 * Applies the user's configured [LocalSaltScrollSpeed] (40..160 px, default 72 px) strictly
 * to horizontal scroll gestures, leaving vertical mouse-wheel and trackpad scrolling completely
 * untouched at Compose's native independent vertical speed (GAP-14).
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.saltScrollSpeed(scrollableState: ScrollableState): Modifier = composed {
    val latestSpeed by rememberUpdatedState(LocalSaltScrollSpeed.current)
    val latestScrollable by rememberUpdatedState(scrollableState)
    val scope = rememberCoroutineScope()
    this.onPointerEvent(PointerEventType.Scroll, pass = PointerEventPass.Initial) { evt ->
        val change = evt.changes.firstOrNull() ?: return@onPointerEvent
        if (change.isConsumed) return@onPointerEvent
        val delta = change.scrollDelta
        // Leave all vertical wheel/trackpad scrolling untouched so scrollSpeed never alters vertical speed
        if (delta.x == 0f || kotlin.math.abs(delta.y) >= kotlin.math.abs(delta.x)) {
            return@onPointerEvent
        }
        val scrollable = latestScrollable
        val scaledPx = ScrollBoundaryMath.computeHorizontalScaledDeltaPx(
            dx = delta.x,
            scrollSpeedPx = latestSpeed,
            canScrollForward = scrollable.canScrollForward,
            canScrollBackward = scrollable.canScrollBackward
        )
        if (scaledPx != 0f) {
            evt.changes.forEach { it.consume() }
            scope.launch {
                scrollable.scrollBy(scaledPx)
            }
        }
    }
}
