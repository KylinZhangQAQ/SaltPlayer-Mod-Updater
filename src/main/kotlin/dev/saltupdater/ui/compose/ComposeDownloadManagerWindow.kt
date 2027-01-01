package dev.saltupdater.ui.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.saltupdater.core.ModRow
import dev.saltupdater.core.UpdateService
import dev.saltupdater.ui.DownloadManagerController
import dev.saltupdater.ui.DownloadManagerState
import dev.saltupdater.ui.DownloadTaskSnapshot
import dev.saltupdater.ui.Theme
import kotlinx.coroutines.delay
import java.awt.Cursor
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.StringSelection
import java.util.function.Consumer
import javax.swing.SwingUtilities

private val DlHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
private const val DEFAULT_COLLAPSED_ERROR_LINES = 4

/**
 * Inserts zero-width soft break hints (\u200B) into unbroken ASCII segments
 * (package IDs, file paths, long URLs) for visual display ONLY.
 * Clipboard copy ALWAYS uses the untouched original string.
 */
internal fun insertSoftBreaksForDisplay(raw: String): String {
    if (raw.isEmpty()) return ""
    val sb = StringBuilder(raw.length + 32)
    var run = 0
    for (ch in raw) {
        sb.append(ch)
        if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
            run = 0
        } else if (ch == '/' || ch == '\\' || ch == '.' || ch == '-' || ch == '_'
            || ch == ',' || ch == ';' || ch == ':' || ch == '|' || ch == ')' || ch == ']'
        ) {
            sb.append('\u200B')
            run = 0
        } else {
            run++
            if (run >= 24 && ch.code < 128) {
                sb.append('\u200B')
                run = 0
            }
        }
    }
    return sb.toString()
}

/**
 * Compose Desktop implementation of the standalone Download Manager window.
 *
 * Reuses [ComposeWindowFactory], [ComposeThemeState], [ComposeComponents],
 * and the thread-safe [DownloadManagerController] adapter.
 * Closing this window NEVER cancels background downloads.
 */
object ComposeDownloadManagerWindow {
    private const val DEFAULT_WIDTH = 780
    private const val DEFAULT_HEIGHT = 520
    private const val WINDOW_KEY = "download-manager"

    @JvmStatic
    fun open(
        owner: Window?,
        theme: Theme,
        tasks: List<ModRow>,
        details: Map<ModRow, String>,
        startedAt: Map<String, Long>,
        service: UpdateService?,
        onClosed: Runnable?
    ): ComposeWindowHandle {
        val controller = DownloadManagerController(
            tasks,
            details,
            startedAt,
            service,
            { action -> SwingUtilities.invokeLater(action) }
        )
        return openWithController(
            owner = owner,
            theme = theme,
            controller = controller,
            ownsControllerSync = true,
            onClosed = onClosed,
            windowKeyOverride = null,
            themeStateOverride = null
        )
    }

    @JvmStatic
    fun openWithController(
        owner: Window?,
        theme: Theme,
        controller: DownloadManagerController,
        ownsControllerSync: Boolean,
        onClosed: Runnable?,
        windowKeyOverride: String? = null,
        themeStateOverride: ComposeThemeState? = null
    ): ComposeWindowHandle {
        val key = windowKeyOverride ?: WINDOW_KEY
        ComposeWindowRegistry.get(key)?.let { existing ->
            existing.focusWindow()
            return existing
        }

        val themeState = themeStateOverride ?: ComposeThemeState.shared(theme)

        return ComposeWindowFactory.createOrFocus(
            key = key,
            title = "下载管理",
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 560,
            minHeight = 380,
            onDispose = Runnable {
                if (ownsControllerSync) {
                    controller.stopSyncScheduler()
                }
                onClosed?.run()
            }
        ) { handle ->
            SaltComposeTheme(themeState) {
                DownloadManagerScreen(
                    handle = handle,
                    themeState = themeState,
                    controller = controller
                )
            }
        }
    }
}

@Composable
private fun DownloadManagerScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: DownloadManagerController
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember { mutableStateOf(controller.state()) }
    val listState = rememberLazyListState()

    // Subscribe to DownloadManagerController; reconcile permission states on window focus return
    DisposableEffect(controller, handle.window) {
        val sub = controller.subscribe(Consumer<DownloadManagerState> { next ->
            if (!handle.isDisposed()) {
                state = next
            }
        })
        val focusAdapter = object : java.awt.event.WindowAdapter() {
            override fun windowActivated(e: java.awt.event.WindowEvent?) {
                if (!handle.isDisposed()) {
                    controller.reconcilePermissionStates(true)
                }
            }

            override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                if (!handle.isDisposed()) {
                    controller.reconcilePermissionStates(true)
                }
            }
        }
        handle.window.addWindowListener(focusAdapter)
        handle.window.addWindowFocusListener(focusAdapter)
        onDispose {
            handle.window.removeWindowListener(focusAdapter)
            handle.window.removeWindowFocusListener(focusAdapter)
            sub.cancel()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape) {
                    handle.close()
                    true
                } else {
                    false
                }
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · 下载管理",
            onClose = { handle.close() }
        )

        // Header bar matching DownloadManagerDialog.java
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "下载管理",
                style = typo.h2.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold)
            )
            Spacer(Modifier.width(10.dp))
            BasicText(
                text = "${state.totalCount} 个任务",
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier.weight(1f)
            )
        }

        // Main Task List
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
        ) {
            if (state.tasks.isEmpty()) {
                SaltEmptyState("暂无下载任务")
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = state.tasks,
                        key = { it.taskId }
                    ) { task ->
                        DownloadTaskCard(
                            task = task,
                            onCancel = { controller.cancelTask(task.taskId) },
                            onAuthorize = { controller.triggerAuthorize(task.taskId) },
                            onRemove = { controller.removeTask(task.taskId) }
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                )
            }
        }

        // Footer hint matching DownloadManagerDialog.java:109
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "关闭本窗口不会关闭悬浮卡；下载任务会保留在这里。",
                style = typo.meta.copy(color = colors.textFaint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTaskSnapshot,
    onCancel: () -> Unit,
    onAuthorize: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)

    val statusColor = when (task.permissionState) {
        DownloadTaskSnapshot.PermissionAuthState.WAITING_PERMISSION -> colors.warning
        DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING,
        DownloadTaskSnapshot.PermissionAuthState.AUTHORIZED -> colors.accentBlue
        DownloadTaskSnapshot.PermissionAuthState.STARTED -> colors.success
        DownloadTaskSnapshot.PermissionAuthState.FAILED -> colors.danger
        else -> when (task.status) {
            ModRow.Status.DOWNLOADING, ModRow.Status.INSTALLING -> colors.accentBlue
            ModRow.Status.INSTALLED, ModRow.Status.UP_TO_DATE, ModRow.Status.DOWNLOADED -> colors.success
            ModRow.Status.ERROR -> colors.danger
            ModRow.Status.CANCELLED -> colors.warning
            else -> colors.muted
        }
    }
    val pctText = if (task.percent >= 0) "${task.percent}%" else "-"
    val pctColor = if (task.percent >= 0) colors.accentBlue else colors.textFaint

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceAlt)
            .border(1.dp, colors.divider, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top
    ) {
        // Left percentage indicator
        Box(
            modifier = Modifier.width(64.dp).padding(top = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(
                text = pctText,
                style = typo.h2.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold, color = pctColor),
                maxLines = 1
            )
        }

        Spacer(Modifier.width(12.dp))

        // Center content column
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = task.displayName,
                style = typo.bodyBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            val statusLine = if (task.version.isNotBlank()) "${task.statusLabel} | v${task.version}" else task.statusLabel
            BasicText(
                text = statusLine,
                style = typo.meta.copy(color = statusColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            DownloadProgressBar(
                percent = task.percent,
                indeterminate = task.indeterminate
            )
            if (task.metaText.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                val displayMeta = remember(task.metaText) { insertSoftBreaksForDisplay(task.metaText) }
                BasicText(
                    text = displayMeta,
                    style = typo.meta.copy(color = colors.textFaint)
                )
            }
            if (task.errorText.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                DownloadErrorSection(rawErrorText = task.errorText)
            }
        }

        Spacer(Modifier.width(12.dp))

        // Right action buttons: Cancel when downloading; Go Authorize + Remove when waiting permission; Remove otherwise
        if (task.canCancel) {
            SaltButton(
                text = if (task.cancelling) "取消中" else "取消",
                enabled = !task.cancelling,
                onClick = onCancel
            )
        } else if (task.canAuthorize()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SaltButton(
                    text = if (task.permissionState == DownloadTaskSnapshot.PermissionAuthState.AUTHORIZING) "打开授权页" else "前往授权",
                    primary = true,
                    onClick = onAuthorize
                )
                SaltButton(
                    text = "移除",
                    onClick = onRemove
                )
            }
        } else {
            SaltButton(
                text = "移除",
                onClick = onRemove
            )
        }
    }
}

@Composable
private fun DownloadProgressBar(
    percent: Int,
    indeterminate: Boolean
) {
    val colors = LocalSaltColors.current
    val shape = RoundedCornerShape(3.dp)
    val trackColor = colors.divider
    val fillBrush = Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo))

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(shape)
            .background(trackColor)
    ) {
        if (indeterminate) {
            val transition = rememberInfiniteTransition()
            val pos by transition.animateFloat(
                initialValue = -0.35f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1100, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
            val barW = maxWidth * 0.35f
            Box(
                modifier = Modifier
                    .offset(x = maxWidth * pos)
                    .width(barW)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(fillBrush)
            )
        } else {
            val frac = (percent.coerceIn(0, 100)) / 100f
            if (frac > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac)
                        .fillMaxHeight()
                        .clip(shape)
                        .background(fillBrush)
                )
            }
        }
    }
}

/**
 * Full Compose parity for Swing's WrappingMessageView error block:
 * - Default collapsed to 4 lines
 * - Character-level wrapping for unbroken package IDs / paths / stack traces
 * - Expand / Collapse toggle showing exact line count when > 4 lines
 * - One-click "复制错误" copying the exact untouched original string
 */
@Composable
private fun DownloadErrorSection(rawErrorText: String) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var expanded by remember(rawErrorText) { mutableStateOf(false) }
    var overflowed by remember(rawErrorText) { mutableStateOf(false) }
    var knownTotalLines by remember(rawErrorText) { mutableStateOf(0) }
    var copied by remember(rawErrorText) { mutableStateOf(false) }

    val displayText = remember(rawErrorText) { insertSoftBreaksForDisplay(rawErrorText) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        BasicText(
            text = displayText,
            style = typo.meta.copy(color = colors.danger),
            maxLines = if (expanded) Int.MAX_VALUE else DEFAULT_COLLAPSED_ERROR_LINES,
            overflow = TextOverflow.Clip,
            onTextLayout = { layout ->
                if (!expanded) {
                    if (layout.hasVisualOverflow) {
                        overflowed = true
                    }
                } else {
                    knownTotalLines = layout.lineCount
                    if (layout.lineCount > DEFAULT_COLLAPSED_ERROR_LINES) {
                        overflowed = true
                    }
                }
            }
        )
        Spacer(Modifier.height(3.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (overflowed) {
                val toggleLabel = when {
                    expanded -> "收起"
                    knownTotalLines > DEFAULT_COLLAPSED_ERROR_LINES -> "展开完整错误（共 $knownTotalLines 行）"
                    else -> "展开完整错误"
                }
                BasicText(
                    text = toggleLabel,
                    style = typo.meta.copy(color = colors.accentBlue, fontWeight = FontWeight.Medium),
                    modifier = Modifier
                        .pointerHoverIcon(DlHandCursor)
                        .clickable { expanded = !expanded }
                )
            }
            BasicText(
                text = if (copied) "已复制" else "复制错误",
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier
                    .pointerHoverIcon(DlHandCursor)
                    .clickable {
                        try {
                            Toolkit.getDefaultToolkit().systemClipboard
                                .setContents(StringSelection(rawErrorText), null)
                            copied = true
                        } catch (_: RuntimeException) {
                        }
                    }
            )
        }
    }
}
