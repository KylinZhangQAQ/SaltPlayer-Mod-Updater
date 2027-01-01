package dev.saltupdater.ui.compose

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.ScrollSpeedSpec
import dev.saltupdater.core.Settings
import dev.saltupdater.ui.FontCatalog
import dev.saltupdater.ui.SettingsController
import dev.saltupdater.ui.SettingsSnapshot
import dev.saltupdater.ui.SettingsState
import dev.saltupdater.ui.Theme
import kotlin.math.roundToInt
import java.awt.Cursor
import java.awt.Window
import java.util.function.Consumer

private val SettingsHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
private val SettingsLabelWidth = 126.dp

/**
 * Compose Desktop implementation of the Update Center Settings window.
 * Preserves all 12 [Settings] options, backup management actions, live theme
 * preview, validation/clamping, and serialized persistence feedback.
 */
object ComposeSettingsWindow {
    private const val DEFAULT_WIDTH = 734
    private const val DEFAULT_HEIGHT = 790
    private const val WINDOW_KEY = "updater-settings"

    @JvmStatic
    fun openWithController(
        owner: Window?,
        theme: Theme,
        controller: SettingsController,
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
            title = "更新中心设置",
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 580,
            minHeight = 460,
            onDispose = Runnable { onClosed?.run() }
        ) { handle ->
            SaltComposeTheme(themeState) {
                SettingsScreen(
                    handle = handle,
                    themeState = themeState,
                    controller = controller
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: SettingsController
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember { mutableStateOf(controller.state()) }
    var showToken by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    DisposableEffect(controller) {
        val sub = controller.subscribe(Consumer<SettingsState> { next ->
            if (!handle.isDisposed()) state = next
        })
        onDispose { sub.cancel() }
    }

    val draft = state.draft

    fun update(transform: (SettingsSnapshot) -> SettingsSnapshot) {
        controller.updateDraft(transform)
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
                } else false
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · 更新中心设置",
            onClose = { handle.close() }
        )

        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "更新中心设置",
                style = typo.h2,
                modifier = Modifier.weight(1f)
            )
        }

        // Scrollable form body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .saltScrollSpeed(scrollState)
                    .verticalScroll(scrollState)
                    .padding(end = 10.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                // 1.8.1 Flat Single-Column Form (No Nested Card Borders)
                SettingsRow("自动检查") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (mode in Settings.AutoCheckMode.values()) {
                            SettingsOptionChip(
                                label = mode.label,
                                selected = draft.autoCheckMode == mode
                            ) {
                                update { s ->
                                    SettingsSnapshot(
                                        mode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                        s.titlebarButton, s.backupEnabled, s.maxBackups,
                                        s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsToggleRow("包含预发布版本（Pre-release）", draft.includePrerelease) { checked ->
                    update { s ->
                        SettingsSnapshot(
                            s.autoCheckMode, checked, s.autoRestart, s.openOnStart,
                            s.titlebarButton, s.backupEnabled, s.maxBackups,
                            s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                        )
                    }
                }
                SettingsToggleRow("关闭后安装完成后自动重启 Salt Player", draft.autoRestart) { checked ->
                    update { s ->
                        SettingsSnapshot(
                            s.autoCheckMode, s.includePrerelease, checked, s.openOnStart,
                            s.titlebarButton, s.backupEnabled, s.maxBackups,
                            s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                        )
                    }
                }
                SettingsToggleRow("Salt Player 启动时自动打开更新中心", draft.openOnStart) { checked ->
                    update { s ->
                        SettingsSnapshot(
                            s.autoCheckMode, s.includePrerelease, s.autoRestart, checked,
                            s.titlebarButton, s.backupEnabled, s.maxBackups,
                            s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                        )
                    }
                }
                SettingsToggleRow("显示标题栏悬浮按钮（实验性）", draft.titlebarButton) { checked ->
                    update { s ->
                        SettingsSnapshot(
                            s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                            checked, s.backupEnabled, s.maxBackups,
                            s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                        )
                    }
                }
                SettingsRow("节日与节气彩蛋") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        SaltButton("配置与预览", onClick = { controller.triggerOpenEasterEggSettings() })
                        BasicText(
                            text = when {
                                !draft.easterEggsMasterEnabled -> "已关闭（可随时手动预览）"
                                draft.festivalEasterEggsEnabled && draft.solarTermsEnabled -> "已启用 · 35 个节日 + 24 个节气"
                                draft.festivalEasterEggsEnabled -> "已启用 · 仅 35 个节日"
                                draft.solarTermsEnabled -> "已启用 · 仅 24 个节气"
                                else -> "总开关已开启 · 子项均已关闭"
                            },
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                    }
                }
                SettingsToggleSettingRow("保留安装备份", draft.backupEnabled) { checked ->
                    update { s ->
                        SettingsSnapshot(
                            s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                            s.titlebarButton, checked, s.maxBackups,
                            s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                        )
                    }
                }
                SettingsRow("保留备份数") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        for (count in listOf(1, 2, 3, 5)) {
                            SettingsOptionChip(
                                label = count.toString(),
                                selected = draft.maxBackups == count,
                                enabled = draft.backupEnabled
                            ) {
                                update { s ->
                                    SettingsSnapshot(
                                        s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                        s.titlebarButton, s.backupEnabled, count,
                                        s.githubToken, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsRow(
                    label = "备份管理",
                    following = {
                        val backupSummaryText = if (state.backupError.isNotBlank()) {
                            "当前备份：读取失败（${state.backupError}）"
                        } else {
                            "当前备份：${state.backupEntries} 个 | ${DesktopUtil.formatBytes(state.backupBytes)}"
                        }
                        BasicText(
                            text = backupSummaryText,
                            style = typo.meta.copy(
                                color = if (state.backupError.isNotBlank()) colors.danger else colors.textFaint
                            )
                        )
                    }
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        SaltButton("恢复备份", onClick = { controller.triggerRestoreBackups() })
                        SaltButton("清理全部备份", onClick = {
                            if (state.backupEntries <= 0) {
                                dev.saltupdater.core.Host.toast("当前没有可清理的备份", dev.saltupdater.core.Host.ToastType.WARNING)
                            } else {
                                ComposeConfirmDialog.confirm(
                                    owner = handle.window,
                                    theme = Theme(themeState.fontFamilyName, themeState.fontScale),
                                    title = "清理全部备份",
                                    heading = "确认删除全部 ${state.backupEntries} 个备份？",
                                    subtitle = "清理后将无法从本地恢复旧版本插件。",
                                    details = "预计释放空间：${DesktopUtil.formatBytes(state.backupBytes)}",
                                    confirmLabel = "清理备份",
                                    cancelLabel = "取消"
                                ).thenAccept { ok ->
                                    if (ok == true) {
                                        val cleared = controller.clearBackups()
                                        dev.saltupdater.core.Host.toast("已清理 $cleared 个备份", dev.saltupdater.core.Host.ToastType.SUCCESS)
                                    }
                                }
                            }
                        })
                        SaltButton("打开备份文件夹", onClick = { controller.triggerOpenBackupsFolder() })
                    }
                }
                SettingsFirstLineTextRow(
                    label = "缓存管理",
                    text = "清除插件缓存可以解决列表内容或图片显示异常。清理后，相关内容将在下次访问时重新加载。",
                    following = {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            SaltButton(
                                text = if (state.cacheClearing) "正在清理…" else "清除缓存",
                                enabled = !state.cacheClearing,
                                onClick = {
                                    ComposeConfirmDialog.confirm(
                                        owner = handle.window,
                                        theme = Theme(themeState.fontFamilyName, themeState.fontScale),
                                        title = "清除缓存？",
                                        heading = "清除缓存？",
                                        subtitle = "即将清除插件保存的列表数据缓存、图片缓存及图片解码缓存。清理后，相关内容需要重新从网络加载，首次访问可能稍慢。",
                                        details = "仅清除本插件缓存，不会删除已安装插件、用户设置、GitHub Token、插件备份、下载记录或其他插件数据。",
                                        confirmLabel = "确认清除",
                                        cancelLabel = "取消"
                                    ).thenAccept { confirmed ->
                                        if (confirmed == true) {
                                            controller.clearCaches()
                                        }
                                    }
                                }
                            )
                            when {
                                state.cacheClearing -> BasicText(
                                    text = "正在清理缓存…",
                                    style = typo.meta.copy(color = colors.accentBlue)
                                )
                                state.cacheNotice.isNotBlank() -> BasicText(
                                    text = state.cacheNotice,
                                    style = typo.meta.copy(color = colors.success)
                                )
                                state.cacheError.isNotBlank() -> BasicText(
                                    text = state.cacheError,
                                    style = typo.meta.copy(color = colors.danger)
                                )
                            }
                        }
                    }
                )
                SettingsRow(
                    label = "GitHub Token",
                    following = {
                        val tokenSnap = state.tokenStatus
                        val dotColor = when (tokenSnap?.status()) {
                            dev.saltupdater.core.GitHubTokenStateManager.TokenStatus.VALID -> colors.success
                            dev.saltupdater.core.GitHubTokenStateManager.TokenStatus.EXPIRED_OR_INVALID -> colors.danger
                            dev.saltupdater.core.GitHubTokenStateManager.TokenStatus.RATE_LIMITED -> colors.warning
                            else -> colors.textFaint
                        }
                        val statusText = "当前状态：${tokenSnap?.statusBadgeText() ?: "未配置（匿名 60 次/小时）"}"
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(dotColor)
                            )
                            BasicText(
                                text = statusText,
                                style = typo.meta.copy(
                                    color = if (tokenSnap?.status() == dev.saltupdater.core.GitHubTokenStateManager.TokenStatus.EXPIRED_OR_INVALID)
                                        colors.danger else colors.textFaint
                                )
                            )
                            if (tokenSnap?.status() == dev.saltupdater.core.GitHubTokenStateManager.TokenStatus.EXPIRED_OR_INVALID) {
                                BasicText(
                                    text = "立即重新配置",
                                    style = typo.meta.copy(color = colors.accent, fontWeight = FontWeight.SemiBold),
                                    modifier = Modifier.clickable { controller.triggerOpenTokenGuide() }
                                )
                            }
                        }
                    }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SettingsTextInput(
                            value = draft.githubToken,
                            placeholder = "留空则匿名访问（60 次/小时）",
                            password = !showToken,
                            modifier = Modifier.weight(1f)
                        ) { v ->
                            update { s ->
                                SettingsSnapshot(
                                    s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                    s.titlebarButton, s.backupEnabled, s.maxBackups,
                                    v, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                )
                            }
                        }
                        SaltButton(if (showToken) "隐藏" else "显示", onClick = { showToken = !showToken })
                        SaltButton("如何获取 GitHub Token？", onClick = { controller.triggerOpenTokenGuide() })
                    }
                }
                SettingsRow("代理") {
                    SettingsTextInput(
                        value = draft.proxy,
                        placeholder = "留空自动使用系统代理；填 direct 强制直连",
                        password = false,
                        modifier = Modifier.fillMaxWidth()
                    ) { v ->
                        update { s ->
                            SettingsSnapshot(
                                s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                s.titlebarButton, s.backupEnabled, s.maxBackups,
                                s.githubToken, v, s.fontFamily, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                            )
                        }
                    }
                }
                SettingsRow("同时下载任务数") {
                    SaltSlider(
                        value = draft.maxConcurrentDownloads,
                        min = Settings.MIN_CONCURRENT_DOWNLOADS,
                        max = Settings.MAX_CONCURRENT_DOWNLOADS_LIMIT,
                        majorTickStep = 3,
                        valueLabel = "${draft.maxConcurrentDownloads} 个",
                        onValueChange = { limit ->
                            update { s -> s.withMaxConcurrentDownloads(limit) }
                        }
                    )
                }
                SettingsRow("外观主题") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        for (tm in Settings.ThemeMode.values()) {
                            SettingsOptionChip(
                                label = tm.label,
                                selected = draft.themeMode == tm
                            ) {
                                update { s -> s.withThemeMode(tm) }
                                themeState.updateThemeMode(tm)
                            }
                        }
                        if (draft.themeMode == Settings.ThemeMode.SYSTEM) {
                            BasicText(
                                text = "当前生效：${if (colors.dark) "深色" else "浅色"}",
                                style = typo.meta.copy(color = colors.textFaint)
                            )
                        }
                    }
                }
                SettingsRow("界面字体") {
                    val availableFonts = remember {
                        buildList {
                            add(SettingsSnapshot.DEFAULT_FONT_LABEL)
                            for (fam in FontCatalog.familyNames()) {
                                if (!contains(fam)) add(fam)
                            }
                        }
                    }
                    SettingsFontDropdown(
                        selectedFont = draft.fontFamily.ifBlank { SettingsSnapshot.DEFAULT_FONT_LABEL },
                        fonts = availableFonts,
                        onSelect = { picked ->
                            val normalized = SettingsSnapshot.normalizeFontFamily(picked)
                            update { s ->
                                SettingsSnapshot(
                                    s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                    s.titlebarButton, s.backupEnabled, s.maxBackups,
                                    s.githubToken, s.proxy, normalized, s.fontScale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                )
                            }
                            themeState.updateFontFamily(normalized)
                        }
                    )
                }
                SettingsRow("字体大小") {
                    SaltSlider(
                        value = draft.fontScale,
                        min = 85,
                        max = 125,
                        majorTickStep = 20,
                        valueLabel = "${draft.fontScale}%",
                        onValueChange = { scale ->
                            update { s ->
                                SettingsSnapshot(
                                    s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                    s.titlebarButton, s.backupEnabled, s.maxBackups,
                                    s.githubToken, s.proxy, s.fontFamily, scale, s.scrollSpeed, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                )
                            }
                            themeState.updateFontScale(scale)
                        }
                    )
                }
                SettingsRow("滚动速度") {
                    SaltSlider(
                        value = draft.scrollSpeed,
                        min = ScrollSpeedSpec.MIN_SPEED,
                        max = ScrollSpeedSpec.MAX_SPEED,
                        majorTickStep = 40,
                        valueLabel = "${draft.scrollSpeed} px",
                        onValueChange = { spd ->
                            update { s ->
                                SettingsSnapshot(
                                    s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                                    s.titlebarButton, s.backupEnabled, s.maxBackups,
                                    s.githubToken, s.proxy, s.fontFamily, s.fontScale, spd, s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled, s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
                                )
                            }
                            ScrollSpeedSpec.setSpeed(spd)
                            themeState.updateScrollSpeed(spd)
                        }
                    )
                }
                SettingsRow(
                    label = "窗口大小",
                    following = {
                        BasicText(
                            text = "恢复主窗口及全部已打开子窗口为各自默认尺寸，并居中到各自当前显示器",
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                    }
                ) {
                    SaltButton(
                        text = "恢复默认窗口大小",
                        onClick = { controller.triggerResetMainWindowSize() }
                    )
                }
                SettingsRow("") {
                    BasicText(
                        text = "Token 只保存在本机插件数据目录；匿名访问 GitHub API 限额为 60 次/小时。代理留空会自动使用 Windows 系统代理；填 direct 强制直连。",
                        style = typo.meta.copy(color = colors.textFaint)
                    )
                }

                if (state.saveError.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.danger.copy(alpha = 0.08f))
                            .border(1.dp, colors.danger.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                            .padding(12.dp)
                    ) {
                        BasicText(state.saveError, style = typo.meta.copy(color = colors.danger))
                    }
                }
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            )
        }

        // Footer bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BasicText(
                text = when {
                    state.saveNotice.isNotBlank() -> state.saveNotice
                    state.dirty -> "有未保存的更改"
                    else -> "配置已同步"
                },
                style = typo.meta.copy(color = if (state.dirty) colors.accentBlue else colors.textFaint),
                modifier = Modifier.weight(1f)
            )
            SaltButton("恢复默认", onClick = {
                controller.resetDraftToDefaults()
                val def = SettingsSnapshot.defaults()
                themeState.updateThemeMode(def.themeMode)
                themeState.updateFontFamily(def.fontFamily)
                themeState.updateFontScale(def.fontScale)
                themeState.updateScrollSpeed(def.scrollSpeed)
                ScrollSpeedSpec.setSpeed(def.scrollSpeed)
            })
            SaltButton("取消", onClick = {
                val saved = state.saved
                themeState.updateThemeMode(saved.themeMode)
                themeState.updateFontFamily(saved.fontFamily)
                themeState.updateFontScale(saved.fontScale)
                themeState.updateScrollSpeed(saved.scrollSpeed)
                ScrollSpeedSpec.setSpeed(saved.scrollSpeed)
                handle.close()
            })
            SaltButton(
                text = if (state.saving) "保存中…" else "保存",
                primary = true,
                enabled = !state.saving,
                onClick = {
                    val saved = controller.save()
                    val applied = controller.state().saved
                    if (saved) {
                        themeState.updateThemeMode(applied.themeMode)
                        themeState.updateFontFamily(applied.fontFamily)
                        themeState.updateFontScale(applied.fontScale)
                        themeState.updateScrollSpeed(applied.scrollSpeed)
                        ScrollSpeedSpec.setSpeed(applied.scrollSpeed)
                    } else {
                        // Save failed: revert live runtime preview to last persisted values while keeping draft & showing error
                        themeState.updateThemeMode(applied.themeMode)
                        themeState.updateFontFamily(applied.fontFamily)
                        themeState.updateFontScale(applied.fontScale)
                        themeState.updateScrollSpeed(applied.scrollSpeed)
                        ScrollSpeedSpec.setSpeed(applied.scrollSpeed)
                    }
                }
            )
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceAlt)
            .border(1.dp, colors.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        BasicText(title, style = typo.bodyBold.copy(color = colors.text))
        content()
    }
}

@Composable
private fun SettingsRow(
    label: String,
    following: (@Composable () -> Unit)? = null,
    control: @Composable () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (label.isNotBlank()) {
                BasicText(
                    text = label,
                    style = typo.small.copy(color = colors.text),
                    modifier = Modifier.width(SettingsLabelWidth).padding(end = 12.dp)
                )
            } else {
                Spacer(Modifier.width(SettingsLabelWidth))
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start
                ) {
                    control()
                }
            }
        }
        if (following != null) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = SettingsLabelWidth)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start
                ) {
                    following()
                }
            }
        }
    }
}

@Composable
private fun SettingsFirstLineTextRow(
    label: String,
    text: String,
    following: (@Composable () -> Unit)? = null
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            BasicText(
                text = label,
                style = typo.small.copy(color = colors.text),
                modifier = Modifier
                    .width(SettingsLabelWidth)
                    .padding(end = 12.dp)
                    .alignByBaseline()
            )
            BasicText(
                text = text,
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier.weight(1f).alignByBaseline()
            )
        }
        if (following != null) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = SettingsLabelWidth)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start
                ) {
                    following()
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    // Grouped under auto-check: switch + description remain inside the content column.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(SettingsHandCursor)
            .clickable { onToggle(!checked) }
            .padding(start = SettingsLabelWidth, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingsSwitch(checked)
        BasicText(label, style = typo.small.copy(color = colors.text, fontWeight = FontWeight.Medium))
    }
}

@Composable
private fun SettingsToggleSettingRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(SettingsHandCursor)
            .clickable { onToggle(!checked) }
    ) {
        SettingsRow(label) {
            Box(
                modifier = Modifier.height(30.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                SettingsSwitch(checked)
            }
        }
    }
}

@Composable
private fun SettingsSwitch(checked: Boolean) {
    val colors = LocalSaltColors.current
    Box(
        modifier = Modifier
            .size(width = 38.dp, height = 22.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (checked) colors.accentBlue else colors.divider)
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

@Composable
private fun SettingsOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .then(
                if (selected && enabled) Modifier.background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)), shape)
                else Modifier.background(colors.surfaceAlt, shape)
            )
            .then(if (enabled) Modifier.pointerHoverIcon(SettingsHandCursor).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 13.dp, vertical = 6.dp)
    ) {
        BasicText(
            text = label,
            style = typo.meta.copy(
                color = when {
                    !enabled -> colors.textFaint
                    selected -> Color.White
                    else -> colors.text
                },
                fontWeight = if (selected && enabled) FontWeight.SemiBold else FontWeight.Normal
            )
        )
    }
}

@Composable
private fun SettingsTextInput(
    value: String,
    placeholder: String,
    password: Boolean,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            BasicText(placeholder, style = typo.meta.copy(color = colors.textFaint))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = typo.small.copy(color = colors.text),
            cursorBrush = SolidColor(colors.accentBlue),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Real interactive Font Family Dropdown aligned with 1.8.1 FontPicker / FontCatalog:
 * click to expand scrollable list, filter by keyword, navigate via mouse or Up/Down/Enter/Esc.
 */
@Composable
private fun SettingsFontDropdown(
    selectedFont: String,
    fonts: List<String>,
    onSelect: (String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var expanded by remember { mutableStateOf(false) }
    var filterText by remember { mutableStateOf("") }
    val filtered = remember(fonts, filterText) {
        val q = filterText.trim().lowercase()
        if (q.isEmpty()) fonts else fonts.filter { it.lowercase().contains(q) }
    }
    var highlightedIdx by remember(filtered, selectedFont) {
        mutableStateOf(filtered.indexOf(selectedFont).coerceAtLeast(0))
    }

    val density = LocalDensity.current
    var triggerWidthPx by remember { mutableStateOf(0) }
    val searchFocusRequester = remember { FocusRequester() }
    val gapPx = with(density) { 4.dp.roundToPx() }
    val positionProvider = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset {
                val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
                val x = anchorBounds.left.coerceIn(0, maxX)
                val belowY = anchorBounds.bottom + gapPx
                val aboveY = anchorBounds.top - popupContentSize.height - gapPx
                val y = when {
                    belowY + popupContentSize.height <= windowSize.height -> belowY
                    aboveY >= 0 -> aboveY
                    else -> (windowSize.height - popupContentSize.height).coerceAtLeast(0)
                }
                return IntOffset(x, y)
            }
        }
    }

    LaunchedEffect(expanded) {
        if (expanded) {
            try {
                searchFocusRequester.requestFocus()
            } catch (_: RuntimeException) {
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords -> triggerWidthPx = coords.size.width }
    ) {
        // Dropdown Trigger Box (fixed height; parent layout never shifts on open/close)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surface)
                .border(1.dp, if (expanded) colors.accentBlue else colors.border, RoundedCornerShape(8.dp))
                .pointerHoverIcon(SettingsHandCursor)
                .clickable {
                    expanded = !expanded
                    if (expanded) filterText = ""
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = selectedFont,
                style = typo.small.copy(color = colors.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            BasicText(
                text = if (expanded) "▴" else "▾",
                style = typo.small.copy(color = colors.muted)
            )
        }

        // True Floating Popup Dropdown Menu (does not participate in parent settings layout measurement)
        if (expanded) {
            val popupWidthDp = with(density) {
                if (triggerWidthPx > 0) triggerWidthPx.toDp() else 360.dp
            }
            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true)
            ) {
                val listState = rememberLazyListState()
                Column(
                    modifier = Modifier
                        .width(popupWidthDp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surface)
                        .border(1.dp, colors.accentBlue.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(8.dp)
                        .onPreviewKeyEvent { evt ->
                            if (evt.type == KeyEventType.KeyDown) {
                                when (evt.key) {
                                    Key.DirectionDown -> {
                                        if (filtered.isNotEmpty()) highlightedIdx = (highlightedIdx + 1).coerceAtMost(filtered.lastIndex)
                                        true
                                    }
                                    Key.DirectionUp -> {
                                        if (filtered.isNotEmpty()) highlightedIdx = (highlightedIdx - 1).coerceAtLeast(0)
                                        true
                                    }
                                    Key.Enter -> {
                                        filtered.getOrNull(highlightedIdx)?.let {
                                            onSelect(it)
                                            expanded = false
                                        }
                                        true
                                    }
                                    Key.Escape -> {
                                        expanded = false
                                        true
                                    }
                                    else -> false
                                }
                            } else false
                        },
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Quick filter inside floating dropdown
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.surfaceAlt)
                            .border(1.dp, colors.divider, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (filterText.isEmpty()) {
                            BasicText("筛选字体 (${fonts.size} 个可用)…", style = typo.meta.copy(color = colors.textFaint))
                        }
                        BasicTextField(
                            value = filterText,
                            onValueChange = { filterText = it },
                            singleLine = true,
                            textStyle = typo.meta.copy(color = colors.text),
                            cursorBrush = SolidColor(colors.accentBlue),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester)
                        )
                    }

                    Box(modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                        if (filtered.isEmpty()) {
                            BasicText(
                                text = "没有匹配的字体",
                                style = typo.meta.copy(color = colors.muted),
                                modifier = Modifier.padding(10.dp)
                            )
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxWidth().padding(end = 13.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                itemsIndexed(filtered) { idx, fontName ->
                                    val isSel = fontName == selectedFont
                                    val isHl = idx == highlightedIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                when {
                                                    isSel -> colors.accentSoft
                                                    isHl -> colors.surfaceAlt
                                                    else -> Color.Transparent
                                                }
                                            )
                                            .pointerHoverIcon(SettingsHandCursor)
                                            .clickable {
                                                onSelect(fontName)
                                                expanded = false
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        BasicText(
                                            text = fontName,
                                            style = typo.small.copy(
                                                color = if (isSel) colors.accentBlue else colors.text,
                                                fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (isSel) {
                                            BasicText("✓", style = typo.meta.copy(color = colors.accentBlue))
                                        }
                                    }
                                }
                            }
                            VerticalScrollbar(
                                adapter = rememberScrollbarAdapter(listState),
                                style = saltScrollbarStyle(colors),
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(colors.divider.copy(alpha = if (colors.dark) 0.45f else 0.65f))
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Real draggable horizontal slider aligned with 1.8.1 JSlider for Font Size (85..125)
 * and Scroll Speed (40..160). Supports click-to-seek, continuous horizontal dragging,
 * tick marks, and live value readout.
 */
@Composable
private fun SaltSlider(
    value: Int,
    min: Int,
    max: Int,
    majorTickStep: Int,
    valueLabel: String,
    onValueChange: (Int) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val density = LocalDensity.current
    val clamped = value.coerceIn(min, max)
    val fraction = ((clamped - min).toFloat() / (max - min).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val thumbSizeDp = 16.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(34.dp)
                .pointerHoverIcon(SettingsHandCursor)
        ) {
            val trackWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val thumbPx = with(density) { thumbSizeDp.toPx() }
            val usablePx = (trackWidthPx - thumbPx).coerceAtLeast(1f)

            fun xToValue(xPx: Float): Int {
                val f = ((xPx - thumbPx / 2f) / usablePx).coerceIn(0f, 1f)
                return (min + f * (max - min)).roundToInt().coerceIn(min, max)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(min, max, trackWidthPx) {
                        detectTapGestures { offset ->
                            onValueChange(xToValue(offset.x))
                        }
                    }
                    .pointerInput(min, max, trackWidthPx) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            onValueChange(xToValue(change.position.x))
                        }
                    }
            ) {
                // Background track
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.divider)
                ) {
                    // Active filled track
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)))
                    )
                }

                // Major tick marks below track (aligned with 1.8.1 JSlider ticks)
                if (majorTickStep > 0) {
                    var tick = min
                    while (tick <= max) {
                        val tf = (tick - min).toFloat() / (max - min).coerceAtLeast(1).toFloat()
                        val tx = (thumbPx / 2f + tf * usablePx).roundToInt()
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .offset { IntOffset(tx, -2) }
                                .size(width = 1.dp, height = 5.dp)
                                .background(colors.textFaint.copy(alpha = 0.55f))
                        )
                        tick += majorTickStep
                    }
                }

                // Draggable circular thumb
                val thumbOffsetX = (fraction * usablePx).roundToInt()
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(thumbOffsetX, 0) }
                        .size(thumbSizeDp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(2.dp, colors.accentBlue, CircleShape)
                )
            }
        }

        BasicText(
            text = valueLabel,
            style = typo.meta.copy(color = colors.muted, fontWeight = FontWeight.Medium),
            modifier = Modifier.width(54.dp)
        )
    }
}
