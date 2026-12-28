package dev.saltupdater.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.Host
import dev.saltupdater.ui.Theme
import java.awt.Window
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities

/**
 * Native Compose modal confirmation, info, and error-detail dialogs matching 2.0.0's
 * visual theme while restoring 1.8.1's exact confirmation, restart, and error semantics.
 *
 * - Non-blocking on EDT (returns CompletableFuture)
 * - Centered on owner window via ComposeWindowFactory / WindowPositioner (zero 4K->2K flash)
 * - Enter confirms, Escape / close cancels safely
 * - Always-on-top relative to host windows so dialogs are never hidden behind Salt Player
 */
object ComposeConfirmDialog {
    private val seq = AtomicLong(0L)

    @JvmStatic
    fun confirm(
        owner: Window?,
        theme: Theme,
        title: String,
        heading: String,
        subtitle: String,
        details: String,
        confirmLabel: String,
        cancelLabel: String
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val completed = AtomicBoolean(false)
        val finish: (Boolean) -> Unit = { accepted ->
            if (completed.compareAndSet(false, true)) {
                result.complete(accepted)
            }
        }
        val show = Runnable {
            try {
                val key = "confirm-dialog:${seq.incrementAndGet()}"
                val hasDetails = details.isNotBlank()
                val height = if (hasDetails) 420 else 250
                val handle = ComposeWindowFactory.createOrFocus(
                    key = key,
                    title = title.ifBlank { "确认操作" },
                    owner = owner,
                    theme = theme,
                    width = 560,
                    height = height,
                    minWidth = 460,
                    minHeight = 220,
                    onDispose = Runnable { finish(false) }
                ) { h ->
                    val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                    SaltComposeTheme(state = themeState) {
                        ConfirmDialogContent(
                            handle = h,
                            title = title.ifBlank { "确认操作" },
                            heading = heading,
                            subtitle = subtitle,
                            details = details,
                            confirmLabel = confirmLabel.ifBlank { "确定" },
                            cancelLabel = cancelLabel.ifBlank { "取消" },
                            onConfirm = {
                                finish(true)
                                h.close()
                            },
                            onCancel = {
                                finish(false)
                                h.close()
                            }
                        )
                    }
                }
                handle.window.isAlwaysOnTop = true
                handle.focusWindow()
            } catch (t: Throwable) {
                finish(false)
            }
        }
        if (SwingUtilities.isEventDispatchThread()) show.run() else SwingUtilities.invokeLater(show)
        return result
    }

    @JvmStatic
    fun info(
        owner: Window?,
        theme: Theme,
        title: String,
        message: String
    ): CompletableFuture<Void> {
        val result = CompletableFuture<Void>()
        val completed = AtomicBoolean(false)
        val finish: () -> Unit = {
            if (completed.compareAndSet(false, true)) {
                result.complete(null)
            }
        }
        val show = Runnable {
            try {
                val key = "info-dialog:${seq.incrementAndGet()}"
                val handle = ComposeWindowFactory.createOrFocus(
                    key = key,
                    title = title.ifBlank { "提示" },
                    owner = owner,
                    theme = theme,
                    width = 520,
                    height = 290,
                    minWidth = 420,
                    minHeight = 220,
                    onDispose = Runnable { finish() }
                ) { h ->
                    val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                    SaltComposeTheme(state = themeState) {
                        InfoDialogContent(
                            handle = h,
                            title = title.ifBlank { "提示" },
                            message = message,
                            onClose = {
                                finish()
                                h.close()
                            }
                        )
                    }
                }
                handle.window.isAlwaysOnTop = true
                handle.focusWindow()
            } catch (_: Throwable) {
                finish()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) show.run() else SwingUtilities.invokeLater(show)
        return result
    }

    @JvmStatic
    fun error(
        owner: Window?,
        theme: Theme,
        title: String,
        code: String,
        message: String,
        suggestion: String,
        copyText: String
    ): CompletableFuture<Void> {
        val result = CompletableFuture<Void>()
        val completed = AtomicBoolean(false)
        val finish: () -> Unit = {
            if (completed.compareAndSet(false, true)) {
                result.complete(null)
            }
        }
        val show = Runnable {
            try {
                val key = "error-dialog:${seq.incrementAndGet()}"
                val handle = ComposeWindowFactory.createOrFocus(
                    key = key,
                    title = title.ifBlank { "操作失败" },
                    owner = owner,
                    theme = theme,
                    width = 580,
                    height = 420,
                    minWidth = 460,
                    minHeight = 300,
                    onDispose = Runnable { finish() }
                ) { h ->
                    val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                    SaltComposeTheme(state = themeState) {
                        ErrorDialogContent(
                            handle = h,
                            title = title.ifBlank { "操作失败" },
                            code = code,
                            message = message,
                            suggestion = suggestion,
                            copyText = copyText,
                            onClose = {
                                finish()
                                h.close()
                            }
                        )
                    }
                }
                handle.window.isAlwaysOnTop = true
                handle.focusWindow()
            } catch (_: Throwable) {
                finish()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) show.run() else SwingUtilities.invokeLater(show)
        return result
    }

    @JvmStatic
    fun promptInput(
        owner: Window?,
        theme: Theme,
        title: String,
        heading: String,
        subtitle: String,
        initialValue: String,
        placeholder: String,
        confirmLabel: String,
        cancelLabel: String
    ): CompletableFuture<String?> {
        val result = CompletableFuture<String?>()
        val completed = AtomicBoolean(false)
        val finish: (String?) -> Unit = { value ->
            if (completed.compareAndSet(false, true)) {
                result.complete(value)
            }
        }
        val show = Runnable {
            try {
                val key = "input-dialog:${seq.incrementAndGet()}"
                val handle = ComposeWindowFactory.createOrFocus(
                    key = key,
                    title = title.ifBlank { "输入" },
                    owner = owner,
                    theme = theme,
                    width = 560,
                    height = 290,
                    minWidth = 460,
                    minHeight = 240,
                    onDispose = Runnable { finish(null) }
                ) { h ->
                    val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                    SaltComposeTheme(state = themeState) {
                        InputDialogContent(
                            handle = h,
                            title = title.ifBlank { "输入" },
                            heading = heading,
                            subtitle = subtitle,
                            initialValue = initialValue,
                            placeholder = placeholder,
                            confirmLabel = confirmLabel.ifBlank { "保存" },
                            cancelLabel = cancelLabel.ifBlank { "取消" },
                            onConfirm = { text ->
                                finish(text)
                                h.close()
                            },
                            onCancel = {
                                finish(null)
                                h.close()
                            }
                        )
                    }
                }
                handle.window.isAlwaysOnTop = true
                handle.focusWindow()
            } catch (_: Throwable) {
                finish(null)
            }
        }
        if (SwingUtilities.isEventDispatchThread()) show.run() else SwingUtilities.invokeLater(show)
        return result
    }
}

@Composable
private fun ConfirmDialogContent(
    handle: ComposeWindowHandle,
    title: String,
    heading: String,
    subtitle: String,
    details: String,
    confirmLabel: String,
    cancelLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown) {
                    when (evt.key) {
                        Key.Escape -> { onCancel(); true }
                        Key.Enter, Key.NumPadEnter -> { onConfirm(); true }
                        else -> false
                    }
                } else false
            }
    ) {
        ComposeWindowTitleBar(window = handle.window, title = title, onClose = onCancel)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (heading.isNotBlank()) {
                BasicText(text = heading, style = typo.h3)
            }
            if (subtitle.isNotBlank()) {
                BasicText(text = subtitle, style = typo.body.copy(color = colors.muted))
            }
            if (details.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    BasicText(
                        text = details,
                        style = typo.small.copy(color = colors.textBody),
                        modifier = Modifier
                            .fillMaxSize()
                            .saltScrollSpeed(scroll)
                            .verticalScroll(scroll)
                    )
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SaltButton(text = cancelLabel, onClick = onCancel, primary = false)
            SaltButton(text = confirmLabel, onClick = onConfirm, primary = true)
        }
    }
}

@Composable
private fun InfoDialogContent(
    handle: ComposeWindowHandle,
    title: String,
    message: String,
    onClose: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown &&
                    (evt.key == Key.Escape || evt.key == Key.Enter || evt.key == Key.NumPadEnter)
                ) {
                    onClose()
                    true
                } else false
            }
    ) {
        ComposeWindowTitleBar(window = handle.window, title = title, onClose = onClose)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceAlt)
                .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                .padding(14.dp)
        ) {
            BasicText(
                text = message,
                style = typo.body.copy(color = colors.textBody),
                modifier = Modifier
                    .fillMaxSize()
                    .saltScrollSpeed(scroll)
                    .verticalScroll(scroll)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.End
        ) {
            SaltButton(text = "知道了", onClick = onClose, primary = true)
        }
    }
}

@Composable
private fun ErrorDialogContent(
    handle: ComposeWindowHandle,
    title: String,
    code: String,
    message: String,
    suggestion: String,
    copyText: String,
    onClose: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val scroll = rememberScrollState()
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape) {
                    onClose()
                    true
                } else false
            }
    ) {
        ComposeWindowTitleBar(window = handle.window, title = title, onClose = onClose)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BasicText(text = "错误码：$code", style = typo.small.copy(color = colors.danger, fontWeight = FontWeight.Bold))
            BasicText(text = message, style = typo.bodyBold.copy(color = colors.text))
            if (suggestion.isNotBlank()) {
                BasicText(text = "建议：$suggestion", style = typo.small.copy(color = colors.muted))
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.logInner)
                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                BasicText(
                    text = copyText,
                    style = typo.code.copy(color = colors.textBody),
                    modifier = Modifier
                        .fillMaxSize()
                        .saltScrollSpeed(scroll)
                        .verticalScroll(scroll)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SaltButton(
                text = if (copied) "已复制" else "复制错误信息",
                onClick = {
                    DesktopUtil.copy(copyText)
                    copied = true
                    Host.toast("错误信息已复制", Host.ToastType.SUCCESS)
                },
                primary = false
            )
            SaltButton(text = "关闭", onClick = onClose, primary = true)
        }
    }
}

@Composable
private fun InputDialogContent(
    handle: ComposeWindowHandle,
    title: String,
    heading: String,
    subtitle: String,
    initialValue: String,
    placeholder: String,
    confirmLabel: String,
    cancelLabel: String,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var text by remember(initialValue) { mutableStateOf(initialValue) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown) {
                    when (evt.key) {
                        Key.Escape -> {
                            onCancel()
                            true
                        }
                        Key.Enter -> {
                            onConfirm(text)
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = title,
            onClose = onCancel
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (heading.isNotBlank()) {
                BasicText(text = heading, style = typo.title.copy(fontWeight = FontWeight.Bold))
            }
            if (subtitle.isNotBlank()) {
                BasicText(text = subtitle, style = typo.small.copy(color = colors.muted))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceStrong)
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (text.isEmpty() && placeholder.isNotBlank()) {
                    BasicText(
                        text = placeholder,
                        style = typo.body.copy(color = colors.textFaint)
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = typo.body.copy(color = colors.text),
                    cursorBrush = SolidColor(colors.accentBlue),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SaltButton(text = cancelLabel, onClick = onCancel, primary = false)
            SaltButton(text = confirmLabel, onClick = { onConfirm(text) }, primary = true)
        }
    }
}
