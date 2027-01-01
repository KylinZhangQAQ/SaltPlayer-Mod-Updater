package dev.saltupdater.ui.compose

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.BackupEntry
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.InstallService
import dev.saltupdater.core.Log
import dev.saltupdater.core.ModRow
import dev.saltupdater.core.UpdateService
import dev.saltupdater.ui.Theme
import dev.saltupdater.ui.UserActionPrompter
import java.awt.Window
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import javax.swing.SwingUtilities

/**
 * Native Compose Backup Manager Dialog replacing legacy Swing [dev.saltupdater.ui.BackupManagerDialog].
 *
 * Preserves 100% of 1.8.1 backup listing, safety pre-backup, secondary confirmation,
 * error handling (missing/corrupted/permission), file-lock DEFERRED handling, and
 * RestartGuard safe-mode loop protection while reusing [UpdateService.restoreBackup].
 */
object ComposeBackupManagerDialog {
    private const val WINDOW_KEY = "backup-manager"

    @JvmStatic
    fun open(
        owner: Window?,
        theme: Theme,
        service: UpdateService,
        prompter: UserActionPrompter,
        onRestored: Runnable?
    ): ComposeWindowHandle {
        val themeState = ComposeThemeState.shared(theme)
        return ComposeWindowFactory.createOrFocus(
            key = WINDOW_KEY,
            title = "恢复备份",
            owner = owner,
            theme = theme,
            width = 720,
            height = 480,
            minWidth = 620,
            minHeight = 380,
            onDispose = Runnable { onRestored?.run() }
        ) { handle ->
            SaltComposeTheme(state = themeState) {
                BackupManagerContent(
                    handle = handle,
                    service = service,
                    prompter = prompter,
                    onRestored = onRestored
                )
            }
        }
    }

    /**
     * Executes the exact 1.8.1 backup restoration workflow:
     * secondary confirm -> [UpdateService.restoreBackup] -> DIRECT/DEFERRED/FAILED/Exception
     * handling with [UpdateService.restartAfterExit] safe-mode protection.
     *
     * Exposed as a static entry so automated tests can verify every file-operation,
     * error, and restart branch deterministically.
     */
    @JvmStatic
    fun executeRestore(
        owner: Window?,
        service: UpdateService,
        prompter: UserActionPrompter,
        entry: BackupEntry,
        onRestored: Runnable?,
        onCloseWindow: Runnable?
    ): CompletableFuture<Void> {
        val name = displayName(entry)
        val oldVer = versionText(entry.oldVersion())
        val newVer = versionText(entry.newVersion())
        val details = "当前版本会先创建一个新的安全备份。\n" +
            "恢复过程可能需要关闭并重启 Salt Player。\n\n" +
            "当前版本：$newVer\n" +
            "目标版本：$oldVer"

        return prompter.confirm(
            owner,
            "确认恢复",
            "恢复 $name 到 $oldVer？",
            "恢复前会自动备份当前版本以防回滚失败。",
            details,
            "恢复并重启",
            "取消"
        ).thenCompose { accepted ->
            if (accepted != true) {
                return@thenCompose CompletableFuture.completedFuture(null)
            }
            service.restoreBackup(entry, object : UpdateService.Listener {
                override fun onRowChanged(row: ModRow) {
                    // Service updates its own row; caller refreshes UI after completion.
                }
            }).handle { outcome, failure ->
                if (failure != null) {
                    val msg = rootMessage(failure)
                    Log.warn("恢复备份失败 (${entry.pluginId()}): $msg")
                    prompter.info(owner, "恢复失败", msg)
                    return@handle null
                }
                if (outcome == null) {
                    prompter.info(owner, "恢复失败", "未收到恢复结果")
                    return@handle null
                }
                when (outcome.status()) {
                    InstallService.Status.DEFERRED -> {
                        onRestored?.run()
                        onCloseWindow?.run()
                        handleDeferredRestart(owner, service, prompter)
                    }
                    InstallService.Status.FAILED -> {
                        prompter.info(owner, "恢复失败", outcome.message().ifBlank { "恢复失败" })
                    }
                    InstallService.Status.DIRECT -> {
                        onRestored?.run()
                        onCloseWindow?.run()
                        handleDirectRestart(owner, service, prompter, oldVer)
                    }
                }
                null
            }
        }
    }

    private fun handleDirectRestart(
        owner: Window?,
        service: UpdateService,
        prompter: UserActionPrompter,
        oldVersion: String
    ) {
        try {
            if (!service.restartAfterExit()) {
                prompter.info(
                    owner,
                    "恢复完成",
                    "插件已恢复到 $oldVersion。为避免连续重启触发安全模式，本次没有自动重启，请手动打开 Salt Player。"
                )
                return
            }
        } catch (error: IOException) {
            Log.warn("恢复后启动重启助手失败: ${error.message}")
            prompter.info(
                owner,
                "恢复完成",
                "插件已恢复到 $oldVersion。自动重启失败，请手动打开 Salt Player。"
            )
            return
        }
        prompter.exitHostForRestart("恢复完成，正在重启 Salt Player...")
    }

    private fun handleDeferredRestart(
        owner: Window?,
        service: UpdateService,
        prompter: UserActionPrompter
    ) {
        try {
            if (!service.restartAfterExit()) {
                prompter.info(
                    owner,
                    "恢复已排队",
                    "恢复任务已排队。为避免连续重启触发安全模式，本次不自动重启；请手动关闭 Salt Player，后台助手会完成恢复。"
                )
                return
            }
        } catch (error: IOException) {
            Log.warn("延迟恢复启动重启助手失败: ${error.message}")
            prompter.info(
                owner,
                "恢复已排队",
                "恢复任务已排队。自动重启失败，请手动关闭 Salt Player 后等待恢复。"
            )
            return
        }
        prompter.exitHostForRestart("恢复任务已就绪，正在退出并恢复...")
    }

    internal fun rootMessage(failure: Throwable): String {
        var current: Throwable = failure
        while (current.cause != null && current.cause !== current) {
            current = current.cause!!
        }
        return current.message?.takeIf { it.isNotBlank() } ?: "未知错误"
    }

    internal fun displayName(entry: BackupEntry): String {
        val n = entry.pluginName()
        return if (n == null || n.isBlank()) entry.pluginId() else n
    }

    internal fun versionText(value: String?): String {
        return if (value == null || value.isBlank()) "未知版本" else value
    }

    internal fun formatDate(millis: Long): String {
        if (millis <= 0L) return "时间未知"
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(millis))
    }
}

@Composable
private fun BackupManagerContent(
    handle: ComposeWindowHandle,
    service: UpdateService,
    prompter: UserActionPrompter,
    onRestored: Runnable?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    // One read-only snapshot powers both rows and the count/size shown elsewhere.
    var scan by remember { mutableStateOf(service.backupScan()) }
    val entries = scan.entries()
    var restoringId by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()

    fun refreshEntries() {
        scan = service.backupScan()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape && restoringId == null) {
                    handle.close()
                    true
                } else false
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · 恢复备份",
            onClose = { if (restoringId == null) handle.close() }
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(
                    text = "安装备份",
                    style = typo.title.copy(fontWeight = FontWeight.Bold)
                )
                BasicText(
                    text = "选择一个备份恢复到旧版本；恢复前会先备份当前版本。",
                    style = typo.small.copy(color = colors.muted)
                )
            }

            if (statusBanner.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceStrong)
                        .border(1.dp, colors.accentBlue.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    BasicText(
                        text = statusBanner,
                        style = typo.small.copy(color = colors.text)
                    )
                }
            }

            if (scan.error().isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.danger.copy(alpha = 0.10f))
                        .border(1.dp, colors.danger.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    BasicText(
                        text = "读取备份目录失败：${scan.error()}",
                        style = typo.small.copy(color = colors.danger)
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surface)
                            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                            .padding(20.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicText(
                            text = if (scan.error().isNotBlank()) {
                                "无法读取备份目录，请检查目录权限后点击“刷新”重试。"
                            } else {
                                "当前没有可用备份。安装或更新插件后会自动保留。"
                            },
                            style = typo.body.copy(color = if (scan.error().isNotBlank()) colors.danger else colors.muted)
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(end = 10.dp)
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (entry in entries) {
                            BackupEntryRow(
                                entry = entry,
                                busy = restoringId != null,
                                isThisRestoring = restoringId == entry.jobId(),
                                onRestore = {
                                    if (restoringId != null) return@BackupEntryRow
                                    val name = ComposeBackupManagerDialog.displayName(entry)
                                    val oldVer = ComposeBackupManagerDialog.versionText(entry.oldVersion())
                                    restoringId = entry.jobId()
                                    statusBanner = "正在等待确认或恢复 $name 到 $oldVer…"
                                    ComposeBackupManagerDialog.executeRestore(
                                        owner = handle.window,
                                        service = service,
                                        prompter = prompter,
                                        entry = entry,
                                        onRestored = onRestored,
                                        onCloseWindow = Runnable {
                                            SwingUtilities.invokeLater { handle.close() }
                                        }
                                    ).whenComplete { _, _ ->
                                        SwingUtilities.invokeLater {
                                            if (!handle.isDisposed()) {
                                                restoringId = null
                                                statusBanner = ""
                                                refreshEntries()
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(scrollState),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SaltButton(
                        text = "刷新",
                        enabled = restoringId == null,
                        onClick = { refreshEntries() }
                    )
                    SaltButton(
                        text = "打开备份目录",
                        enabled = restoringId == null,
                        onClick = {
                            val paths = service.paths()
                            if (paths == null) {
                                dev.saltupdater.core.Host.toast("备份目录尚未就绪，无法打开", dev.saltupdater.core.Host.ToastType.ERROR)
                            } else {
                                dev.saltupdater.core.FileExplorerService.openPluginManaged(
                                    paths.openableBackupsDir(),
                                    paths,
                                    "备份目录"
                                )
                            }
                        }
                    )
                }
                SaltButton(
                    text = "关闭",
                    enabled = restoringId == null,
                    onClick = { handle.close() }
                )
            }
        }
    }
}

@Composable
private fun BackupEntryRow(
    entry: BackupEntry,
    busy: Boolean,
    isThisRestoring: Boolean,
    onRestore: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val restorable = entry.restorable()
    val statusText = (if (restorable) "可恢复" else entry.reason()) +
        "  ·  " + ComposeBackupManagerDialog.formatDate(entry.createdAt())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceStrong)
            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = ComposeBackupManagerDialog.displayName(entry),
                style = typo.bodyBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            BasicText(
                text = "恢复 ${ComposeBackupManagerDialog.versionText(entry.oldVersion())}  ←  ${ComposeBackupManagerDialog.versionText(entry.newVersion())}",
                style = typo.small.copy(color = colors.textBody),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            BasicText(
                text = statusText,
                style = typo.small.copy(color = if (restorable) colors.success else colors.textFaint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        SaltButton(
            text = when {
                isThisRestoring -> "正在恢复…"
                restorable -> "恢复并重启"
                else -> "不可恢复"
            },
            primary = restorable,
            enabled = restorable && !busy,
            onClick = onRestore,
            modifier = Modifier.height(34.dp)
        )
    }
}
