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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.saltupdater.core.ReleaseInfo
import dev.saltupdater.ui.ReleaseHistoryFormatter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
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

/**
 * Unified Split Button: left primary action segment and right dropdown arrow segment
 * share one rounded shell, border, background, hover feedback, and theme tokens,
 * while maintaining independent enabled states and click hit targets.
 */
@Composable
fun SaltSplitButton(
    text: String,
    onPrimaryClick: () -> Unit,
    onMenuClick: () -> Unit,
    primary: Boolean = true,
    primaryEnabled: Boolean = true,
    menuEnabled: Boolean = true,
    menuExpanded: Boolean = false,
    modifier: Modifier = Modifier,
    textStyle: androidx.compose.ui.text.TextStyle? = null,
    arrowWidth: Dp = 34.dp
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    val shape = RoundedCornerShape(dims.buttonRadius)

    val primaryInteraction = remember { MutableInteractionSource() }
    val primaryHovered by primaryInteraction.collectIsHoveredAsState()
    val menuInteraction = remember { MutableInteractionSource() }
    val menuHovered by menuInteraction.collectIsHoveredAsState()

    val isPrimaryFilled = primary && primaryEnabled
    val anyEnabled = primaryEnabled || menuEnabled

    val outerBgModifier = when {
        isPrimaryFilled -> Modifier.background(
            Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)),
            shape
        )
        anyEnabled -> Modifier
            .background(colors.pillFill, shape)
            .border(1.dp, colors.border, shape)
        else -> Modifier
            .background(colors.surfaceAlt, shape)
            .border(1.dp, colors.divider, shape)
    }

    val primarySegmentBg = when {
        !primaryEnabled && anyEnabled -> colors.surfaceAlt
        isPrimaryFilled && primaryHovered -> Color.White.copy(alpha = 0.12f)
        !isPrimaryFilled && primaryEnabled && primaryHovered -> colors.accentSoft.copy(alpha = 0.55f)
        else -> Color.Transparent
    }

    val menuSegmentBg = when {
        !menuEnabled && anyEnabled -> colors.surfaceAlt
        isPrimaryFilled && (menuHovered || menuExpanded) -> Color.White.copy(alpha = 0.16f)
        !isPrimaryFilled && menuEnabled && (menuHovered || menuExpanded) -> colors.accentSoft.copy(alpha = 0.65f)
        else -> Color.Transparent
    }

    val dividerColor = when {
        isPrimaryFilled -> Color.White.copy(alpha = 0.28f)
        anyEnabled -> colors.border
        else -> colors.divider
    }

    val primaryTextColor = when {
        !primaryEnabled -> colors.textFaint
        isPrimaryFilled -> Color.White
        else -> colors.text
    }

    val arrowColor = when {
        !menuEnabled -> colors.textFaint
        isPrimaryFilled -> Color.White
        else -> colors.text
    }

    Row(
        modifier = modifier
            .clip(shape)
            .then(outerBgModifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(primarySegmentBg)
                .hoverable(primaryInteraction, enabled = primaryEnabled)
                .then(
                    if (primaryEnabled) Modifier
                        .pointerHoverIcon(HandCursor)
                        .clickable(
                            interactionSource = primaryInteraction,
                            indication = null,
                            onClick = onPrimaryClick
                        )
                    else Modifier
                )
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(
                text = text,
                style = (textStyle ?: typo.button).copy(color = primaryTextColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(dividerColor)
        )
        Box(
            modifier = Modifier
                .width(arrowWidth)
                .fillMaxHeight()
                .background(menuSegmentBg)
                .hoverable(menuInteraction, enabled = menuEnabled)
                .then(
                    if (menuEnabled) Modifier
                        .pointerHoverIcon(HandCursor)
                        .clickable(
                            interactionSource = menuInteraction,
                            indication = null,
                            onClick = onMenuClick
                        )
                    else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(10.dp)) {
                val sw = 1.6.dp.toPx()
                val cx = size.width / 2f
                val leftX = size.width * 0.16f
                val rightX = size.width * 0.84f
                val topY = size.height * 0.32f
                val botY = size.height * 0.68f
                if (menuExpanded) {
                    drawLine(arrowColor, Offset(leftX, botY), Offset(cx, topY), sw, StrokeCap.Round)
                    drawLine(arrowColor, Offset(cx, topY), Offset(rightX, botY), sw, StrokeCap.Round)
                } else {
                    drawLine(arrowColor, Offset(leftX, topY), Offset(cx, botY), sw, StrokeCap.Round)
                    drawLine(arrowColor, Offset(cx, botY), Offset(rightX, topY), sw, StrokeCap.Round)
                }
            }
        }
    }
}

/**
 * Split Button with integrated floating Release History dropdown menu:
 * - Left click executes the primary install/update action.
 * - Right chevron click asynchronously loads GitHub Releases via [fetchReleases]
 *   and displays a scrollable, window-clamped version menu distinguishing
 *   installed ("当前"), latest ("最新"), prerelease ("预发布"), and non-installable ("无安装包") releases.
 */
@Composable
fun SaltReleaseSplitButton(
    identityKey: String,
    text: String,
    installedVersion: String,
    onPrimaryClick: () -> Unit,
    fetchReleases: () -> CompletableFuture<List<ReleaseInfo>>,
    onSelectRelease: (ReleaseInfo) -> Unit,
    primary: Boolean = true,
    primaryEnabled: Boolean = true,
    menuEnabled: Boolean = true,
    modifier: Modifier = Modifier,
    textStyle: androidx.compose.ui.text.TextStyle? = null,
    arrowWidth: Dp = 34.dp
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val scope = rememberCoroutineScope()

    var expanded by remember(identityKey) { mutableStateOf(false) }
    var loading by remember(identityKey) { mutableStateOf(false) }
    var releases by remember(identityKey) { mutableStateOf<List<ReleaseInfo>>(emptyList()) }
    var errorText by remember(identityKey) { mutableStateOf("") }
    var requestGen by remember(identityKey) { mutableStateOf(0L) }

    val latestFetch by rememberUpdatedState(fetchReleases)

    fun loadReleases() {
        val nextGen = requestGen + 1L
        requestGen = nextGen
        loading = true
        errorText = ""
        val future = try {
            latestFetch()
        } catch (ex: Throwable) {
            CompletableFuture.failedFuture(ex)
        }
        future.whenComplete { list, err ->
            scope.launch {
                if (requestGen != nextGen) return@launch
                loading = false
                if (err != null) {
                    val cause = if (err is CompletionException && err.cause != null) err.cause else err
                    val msg = cause?.message?.takeIf { it.isNotBlank() } ?: "读取版本列表失败"
                    errorText = msg
                    releases = emptyList()
                } else {
                    releases = list ?: emptyList()
                    errorText = ""
                }
            }
        }
    }

    // Dismiss popup cleanly if button becomes disabled (e.g., download started)
    LaunchedEffect(menuEnabled) {
        if (!menuEnabled && expanded) {
            expanded = false
        }
    }

    Box(modifier = modifier) {
        SaltSplitButton(
            text = text,
            onPrimaryClick = {
                expanded = false
                onPrimaryClick()
            },
            onMenuClick = {
                if (expanded) {
                    expanded = false
                } else {
                    expanded = true
                    loadReleases()
                }
            },
            primary = primary,
            primaryEnabled = primaryEnabled,
            menuEnabled = menuEnabled,
            menuExpanded = expanded,
            modifier = Modifier.fillMaxSize(),
            textStyle = textStyle,
            arrowWidth = arrowWidth
        )

        if (expanded) {
            val positionProvider = remember {
                object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: IntRect,
                        windowSize: IntSize,
                        layoutDirection: LayoutDirection,
                        popupContentSize: IntSize
                    ): IntOffset {
                        val gap = 6
                        val margin = 8
                        val preferredX = anchorBounds.right - popupContentSize.width
                        val x = preferredX.coerceIn(
                            margin,
                            (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
                        )
                        val belowY = anchorBounds.bottom + gap
                        val aboveY = anchorBounds.top - popupContentSize.height - gap
                        val y = when {
                            belowY + popupContentSize.height + margin <= windowSize.height -> belowY
                            aboveY >= margin -> aboveY
                            else -> (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)
                        }
                        return IntOffset(x, y)
                    }
                }
            }

            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true)
            ) {
                val popupShape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .widthIn(min = 256.dp, max = 336.dp)
                        .clip(popupShape)
                        .background(colors.surface)
                        .border(1.dp, colors.border, popupShape)
                        .padding(vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        BasicText(
                            text = "选择历史版本",
                            style = typo.meta.copy(color = colors.text, fontWeight = FontWeight.Bold)
                        )
                        if (!loading && errorText.isBlank() && releases.isNotEmpty()) {
                            BasicText(
                                text = "${releases.size} 个版本",
                                style = typo.meta.copy(color = colors.textFaint)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .height(1.dp)
                            .background(colors.divider)
                    )

                    when {
                        loading -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 16.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                BasicText(
                                    text = "正在读取版本列表…",
                                    style = typo.small.copy(color = colors.muted)
                                )
                            }
                        }
                        errorText.isNotBlank() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                BasicText(
                                    text = errorText,
                                    style = typo.small.copy(color = colors.danger),
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                                SaltButton(
                                    text = "重新加载",
                                    onClick = { loadReleases() },
                                    modifier = Modifier.height(32.dp)
                                )
                            }
                        }
                        releases.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 16.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                BasicText(
                                    text = "没有可用的 Release 版本",
                                    style = typo.small.copy(color = colors.muted)
                                )
                            }
                        }
                        else -> {
                            val listState = rememberLazyListState()
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 268.dp)
                            ) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    items(
                                        items = releases,
                                        key = { r -> (r.tag() ?: "") + "|" + (r.publishedAt() ?: "") }
                                    ) { release ->
                                        val installable = ReleaseHistoryFormatter.hasInstallableAsset(release)
                                        val isCurrent = ReleaseHistoryFormatter.isInstalledVersion(installedVersion, release)
                                        val isLatest = ReleaseHistoryFormatter.isLatestRelease(release, releases)
                                        val dateText = ReleaseHistoryFormatter.formatPublishedDate(release.publishedAt())
                                        val rowInteraction = remember { MutableInteractionSource() }
                                        val rowHovered by rowInteraction.collectIsHoveredAsState()

                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 6.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    when {
                                                        installable && rowHovered -> colors.accentSoft.copy(alpha = 0.72f)
                                                        isCurrent -> colors.success.copy(alpha = if (colors.dark) 0.12f else 0.08f)
                                                        else -> Color.Transparent
                                                    }
                                                )
                                                .hoverable(rowInteraction, enabled = installable)
                                                .then(
                                                    if (installable) Modifier
                                                        .pointerHoverIcon(HandCursor)
                                                        .clickable(
                                                            interactionSource = rowInteraction,
                                                            indication = null
                                                        ) {
                                                            expanded = false
                                                            onSelectRelease(release)
                                                        }
                                                    else Modifier
                                                )
                                                .padding(horizontal = 8.dp, vertical = 7.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                BasicText(
                                                    text = release.displayVersion(),
                                                    style = typo.bodyBold.copy(
                                                        color = if (installable) colors.text else colors.textFaint
                                                    ),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (isCurrent) {
                                                    ReleaseTagPill("当前", colors.success)
                                                }
                                                if (isLatest) {
                                                    ReleaseTagPill("最新", colors.accentBlue)
                                                }
                                                if (release.prerelease()) {
                                                    ReleaseTagPill("预发布", colors.warning)
                                                }
                                                if (!installable) {
                                                    ReleaseTagPill("无安装包", colors.textFaint)
                                                }
                                            }
                                            if (dateText.isNotBlank()) {
                                                BasicText(
                                                    text = "发布于 $dateText",
                                                    style = typo.meta.copy(
                                                        color = if (installable) colors.muted else colors.textFaint
                                                    ),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                                VerticalScrollbar(
                                    adapter = rememberScrollbarAdapter(listState),
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .fillMaxHeight()
                                        .padding(end = 2.dp),
                                    style = saltScrollbarStyle(colors)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseTagPill(text: String, tint: Color) {
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(tint.copy(alpha = 0.14f))
            .border(1.dp, tint.copy(alpha = 0.30f), shape)
            .padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = text,
            style = typo.badge.copy(color = tint, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            softWrap = false
        )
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

/**
 * Shared scroll-to-top effect for sorted [LazyColumn] lists:
 * - Resets [listState] to item 0 (offset 0) whenever [sortMode] actually changes.
 * - Ignores initial composition, tab re-entry with unchanged [sortMode], and no-op clicks on the active sort.
 * - Uses single-key [LaunchedEffect] so rapid consecutive sort switches cancel prior pending resets
 *   and settle deterministically at the top of the final sort order.
 * - Waits one layout frame via [withFrameNanos] before [LazyListState.scrollToItem] so Compose
 *   key-anchoring on reordered keyed items cannot override the reset, and any active fling is cancelled cleanly.
 */
@Composable
fun SaltSortScrollResetEffect(
    sortMode: String,
    listState: LazyListState
) {
    var lastObservedSort by remember { mutableStateOf(sortMode) }
    LaunchedEffect(sortMode) {
        if (sortMode == lastObservedSort) return@LaunchedEffect
        lastObservedSort = sortMode
        androidx.compose.runtime.withFrameNanos { }
        listState.scrollToItem(0, 0)
    }
}
