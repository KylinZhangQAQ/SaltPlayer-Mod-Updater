package dev.saltupdater.ui.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.core.ModRow
import dev.saltupdater.ui.DownloadTaskSnapshot
import dev.saltupdater.ui.MarkdownDocument
import dev.saltupdater.ui.PluginDetailController
import dev.saltupdater.ui.PluginDetailSnapshot
import dev.saltupdater.ui.PluginDetailState
import dev.saltupdater.ui.Theme
import dev.saltupdater.core.DesktopUtil
import kotlinx.coroutines.delay
import java.awt.Cursor
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.StringSelection
import java.util.function.Consumer

private val DetailHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
private const val DETAIL_ERROR_COLLAPSED_LINES = 4

/**
 * Compose Desktop implementation of the standalone Plugin Detail window.
 *
 * Reuses [ComposeWindowFactory], [ComposeThemeState], [ComposeComponents],
 * [ComposeMediaLoader], and the thread-safe [PluginDetailController] synced
 * with [dev.saltupdater.ui.DownloadManagerController].
 * Closing this window NEVER interrupts running background downloads or installs.
 */
object ComposePluginDetailWindow {
    private const val DEFAULT_WIDTH = 760
    private const val DEFAULT_HEIGHT = 640
    private const val WINDOW_KEY = "plugin-detail"

    @JvmStatic
    fun openWithController(
        owner: Window?,
        theme: Theme,
        controller: PluginDetailController,
        mediaByteCache: MediaByteCache?,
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
            title = "插件详情",
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 560,
            minHeight = 440,
            onDispose = Runnable {
                onClosed?.run()
            }
        ) { handle ->
            SaltComposeTheme(themeState) {
                PluginDetailScreen(
                    handle = handle,
                    themeState = themeState,
                    controller = controller,
                    mediaByteCache = mediaByteCache
                )
            }
        }
    }
}

@Composable
private fun PluginDetailScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: PluginDetailController,
    mediaByteCache: MediaByteCache?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember { mutableStateOf(controller.state()) }

    // Subscribe to PluginDetailController; cleanly unsubscribe on window dispose
    DisposableEffect(controller) {
        val sub = controller.subscribe(Consumer<PluginDetailState> { next ->
            if (!handle.isDisposed()) {
                state = next
            }
        })
        onDispose {
            sub.cancel()
        }
    }

    val plugin = state.plugin
    val detailScrollKey = ContentScrollIdentity.standaloneDetailKey(plugin?.pluginId)
    val scrollState = remember(detailScrollKey) { ScrollState(0) }
    var lightboxImage by remember { mutableStateOf<Pair<String, String>?>(null) }
    val windowTitle = if (plugin != null && plugin.displayName.isNotBlank()) {
        "Salt Player 插件中心 · ${plugin.displayName}"
    } else {
        "Salt Player 插件中心 · 插件详情"
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape) {
                    if (lightboxImage != null) {
                        lightboxImage = null
                    } else {
                        handle.close()
                    }
                    true
                } else {
                    false
                }
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = windowTitle,
            onClose = { handle.close() }
        )

        // Top toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "插件详情",
                style = typo.h2.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold)
            )
            Spacer(Modifier.width(10.dp))
            if (state.statusNotice.isNotBlank()) {
                BasicText(
                    text = state.statusNotice,
                    style = typo.meta.copy(color = colors.accentBlue),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            SaltButton(
                text = if (colors.dark) "浅色" else "深色",
                onClick = { themeState.setDarkMode(!colors.dark) }
            )
        }

        // Scrollable detail body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            if (plugin == null) {
                SaltEmptyState("尚未选择插件")
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .padding(end = 10.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PluginHeaderSection(
                        plugin = plugin,
                        mediaByteCache = mediaByteCache
                    )

                    if (plugin.description.isNotBlank()) {
                        val displayDesc = remember(plugin.description) {
                            insertSoftBreaksForDisplay(plugin.description)
                        }
                        BasicText(
                            text = displayDesc,
                            style = typo.contentBody
                        )
                    }

                    PluginMetaChipsSection(plugin = plugin)

                    if (plugin.repoUrl.isNotBlank()) {
                        BasicText(
                            text = plugin.repoUrl,
                            style = typo.meta.copy(color = colors.accentBlue),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .pointerHoverIcon(DetailHandCursor)
                                .clickable {
                                    try {
                                        DesktopUtil.open(plugin.repoUrl)
                                    } catch (_: RuntimeException) {
                                    }
                                }
                        )
                    }

                    PluginStatusBannerSection(
                        plugin = plugin,
                        activeDownload = state.activeDownload,
                        onCancelDownload = { controller.triggerCancelDownload() }
                    )

                    PluginActionsSection(
                        plugin = plugin,
                        actionInFlight = state.actionInFlight,
                        downloading = (state.activeDownload != null && state.activeDownload.status() == ModRow.Status.DOWNLOADING)
                            || plugin.status == ModRow.Status.DOWNLOADING,
                        onOpen = { controller.triggerOpenPlugin() },
                        onUninstall = { controller.triggerUninstall() },
                        onCheck = { controller.triggerCheck() },
                        onUpdate = { controller.triggerUpdate() },
                        onFetchReleases = { controller.fetchReleasesForSelected() },
                        onSelectRelease = { rel -> controller.triggerInstallRelease(rel) },
                        onRelease = { controller.triggerOpenRelease() },
                        onEditRepo = { controller.triggerEditRepo() },
                        onOpenReadme = { controller.triggerOpenReadme() }
                    )

                    if (plugin.hasError() || state.actionError.isNotBlank()) {
                        PluginErrorSection(
                            plugin = plugin,
                            actionError = state.actionError
                        )
                    }

                    PluginChangelogSection(
                        pluginId = plugin.pluginId,
                        version = plugin.changelogVersion,
                        markdown = plugin.changelogMarkdown,
                        repoUrl = plugin.repoUrl,
                        mediaByteCache = mediaByteCache,
                        onOpenFullChangelog = if (plugin.changelogMarkdown.isNotBlank()) {
                            { controller.triggerOpenChangelog() }
                        } else null,
                        onImageClick = { url, alt -> lightboxImage = url to alt }
                    )
                }

                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(scrollState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                )
            }
        }
    }

    val activeImg = lightboxImage
    if (activeImg != null) {
        val lightboxCache = mediaByteCache ?: remember {
            MediaByteCache(dev.saltupdater.core.HttpMediaRepository(dev.saltupdater.MainPlugin.get()?.settings()))
        }
        SaltImageLightboxOverlay(
            imageUrl = activeImg.first,
            altText = activeImg.second,
            mediaByteCache = lightboxCache,
            onDismiss = { lightboxImage = null }
        )
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginHeaderSection(
    plugin: PluginDetailSnapshot,
    mediaByteCache: MediaByteCache?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var copiedId by remember(plugin.pluginId) { mutableStateOf(false) }

    LaunchedEffect(copiedId) {
        if (copiedId) {
            delay(1500)
            copiedId = false
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        PluginAvatarTile(
            avatarUrl = plugin.avatarUrl,
            initial = plugin.avatarInitial,
            mediaByteCache = mediaByteCache
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                BasicText(
                    text = plugin.displayName,
                    style = typo.h2.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.success.copy(alpha = 0.12f))
                        .border(1.dp, colors.success.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 9.dp, vertical = 2.dp)
                ) {
                    BasicText(
                        text = "已安装",
                        style = typo.meta.copy(color = colors.success, fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    BasicText(
                        text = plugin.pluginId,
                        style = typo.meta.copy(color = colors.muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    BasicText(
                        text = if (copiedId) "已复制 ID" else "复制 ID",
                        style = typo.meta.copy(color = colors.accentBlue),
                        maxLines = 1,
                        modifier = Modifier
                            .pointerHoverIcon(DetailHandCursor)
                            .clickable {
                                try {
                                    Toolkit.getDefaultToolkit().systemClipboard
                                        .setContents(StringSelection(plugin.pluginId), null)
                                    copiedId = true
                                } catch (_: RuntimeException) {
                                }
                            }
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (plugin.provider.isNotBlank()) {
                        BasicText(
                            text = plugin.provider,
                            style = typo.meta.copy(color = colors.textFaint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        BasicText(
                            text = "·",
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                    }
                    BasicText(
                        text = if (plugin.enabled) "已启用" else "已禁用",
                        style = typo.meta.copy(
                            color = if (plugin.enabled) colors.success else colors.muted,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginAvatarTile(
    avatarUrl: String,
    initial: String,
    mediaByteCache: MediaByteCache?
) {
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(20.dp)
    var bitmap by remember(avatarUrl) {
        mutableStateOf<ImageBitmap?>(
            if (avatarUrl.isNotBlank()) ComposeMediaLoader.getDecodedIfPresent(avatarUrl) else null
        )
    }

    // Cancel stale avatar callback immediately on plugin switch or window dispose
    DisposableEffect(avatarUrl, mediaByteCache) {
        val sub = if (bitmap == null && avatarUrl.isNotBlank() && mediaByteCache != null) {
            ComposeMediaLoader.loadAsync(avatarUrl, mediaByteCache, ComposeMediaLoader.MediaPriority.AVATAR) { bmp, _ ->
                if (bmp != null) {
                    bitmap = bmp
                }
            }
        } else null
        onDispose {
            sub?.cancel()
        }
    }

    Box(
        modifier = Modifier
            .size(88.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF8AB4FF), Color(0xFFD3A9FF))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = initial,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(shape)
            )
        } else {
            BasicText(
                text = initial.ifBlank { "?" },
                style = typo.h1.copy(fontSize = 36.sp, fontWeight = FontWeight.Bold, color = Color.White)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginMetaChipsSection(plugin: PluginDetailSnapshot) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val chips = listOf(
        "版本：v${plugin.installedVersion.ifBlank { "-" }}",
        "更新于：${plugin.checkedAtText.ifBlank { "尚未检查" }}",
        "来源：${plugin.sourceLabel.ifBlank { "本地" }}"
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (text in chips) {
            val shape = RoundedCornerShape(14.dp)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(colors.surfaceAlt)
                    .border(1.dp, colors.divider, shape)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                BasicText(text = text, style = typo.meta.copy(color = colors.text))
            }
        }
    }
}

@Composable
private fun PluginStatusBannerSection(
    plugin: PluginDetailSnapshot,
    activeDownload: DownloadTaskSnapshot?,
    onCancelDownload: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(16.dp)

    // Prefer synced DownloadTaskSnapshot when active so Detail & DownloadManager stay 100% consistent
    val isDownloading = (activeDownload != null && activeDownload.status() == ModRow.Status.DOWNLOADING)
        || plugin.status == ModRow.Status.DOWNLOADING
    val pct = when {
        activeDownload != null && activeDownload.percent() >= 0 -> activeDownload.percent()
        plugin.percent >= 0 -> plugin.percent
        else -> -1
    }
    val heading = when {
        activeDownload != null && activeDownload.status() == ModRow.Status.DOWNLOADING ->
            if (activeDownload.cancelling()) "正在取消下载…"
            else "正在下载" + if (pct >= 0) " $pct%" else ""
        activeDownload != null && activeDownload.status() == ModRow.Status.DOWNLOADED ->
            "更新包已下载"
        activeDownload != null && activeDownload.status() == ModRow.Status.ERROR ->
            "下载失败"
        activeDownload != null && activeDownload.status() == ModRow.Status.CANCELLED ->
            "已取消下载"
        else -> plugin.bannerHeading
    }
    val detail = when {
        activeDownload != null && activeDownload.metaText().isNotBlank() -> activeDownload.metaText()
        else -> plugin.bannerDetail
    }
    val positive = plugin.bannerPositive && !isDownloading && (activeDownload == null || activeDownload.isSuccess())

    val bgColor = if (positive) colors.success.copy(alpha = 0.10f) else colors.surfaceAlt
    val borderColor = if (positive) colors.success.copy(alpha = 0.35f) else colors.divider
    val accentColor = if (positive) colors.success else colors.accentBlue

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgColor)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    text = if (positive) "✓" else "i",
                    style = typo.bodyBold.copy(color = accentColor)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = heading,
                    style = typo.h4.copy(color = colors.text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (detail.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    BasicText(
                        text = insertSoftBreaksForDisplay(detail),
                        style = typo.meta.copy(color = colors.muted),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isDownloading) {
                Spacer(Modifier.width(10.dp))
                val cancelling = activeDownload != null && activeDownload.cancelling()
                SaltButton(
                    text = if (cancelling) "取消中" else "取消下载",
                    enabled = !cancelling,
                    onClick = onCancelDownload
                )
            }
        }

        if (isDownloading && pct >= 0) {
            val barShape = RoundedCornerShape(3.dp)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(barShape)
                    .background(colors.divider)
            ) {
                val frac = (pct.coerceIn(0, 100)) / 100f
                if (frac > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .fillMaxHeight()
                            .clip(barShape)
                            .background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)))
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginActionsSection(
    plugin: PluginDetailSnapshot,
    actionInFlight: Boolean,
    downloading: Boolean,
    onOpen: () -> Unit,
    onUninstall: () -> Unit,
    onCheck: () -> Unit,
    onUpdate: () -> Unit,
    onFetchReleases: () -> java.util.concurrent.CompletableFuture<List<dev.saltupdater.core.ReleaseInfo>>,
    onSelectRelease: (dev.saltupdater.core.ReleaseInfo) -> Unit,
    onRelease: () -> Unit,
    onEditRepo: () -> Unit,
    onOpenReadme: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Primary row matching PluginDetailPanel.java:162-171
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SaltButton(
                text = "打开插件",
                primary = true,
                enabled = plugin.canOpen,
                onClick = onOpen,
                modifier = Modifier.weight(1f).height(42.dp)
            )
            SaltButton(
                text = "卸载插件",
                primary = false,
                enabled = plugin.canUninstall,
                onClick = onUninstall,
                modifier = Modifier.weight(1f).height(42.dp)
            )
        }

        // Secondary row matching PluginDetailPanel.java:173-188 + optional README entry
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SaltButton(
                text = "检查更新",
                enabled = plugin.canCheck && !actionInFlight,
                onClick = onCheck,
                modifier = Modifier.weight(1f).height(38.dp)
            )
            SaltReleaseSplitButton(
                identityKey = "detail-win:${plugin.pluginId}",
                text = plugin.updateButtonLabel.ifBlank { "更新" },
                installedVersion = plugin.installedVersion,
                onPrimaryClick = onUpdate,
                fetchReleases = onFetchReleases,
                onSelectRelease = onSelectRelease,
                primary = true,
                primaryEnabled = plugin.canUpdate && !actionInFlight,
                menuEnabled = plugin.repoUrl.isNotBlank() && !downloading && !actionInFlight,
                modifier = Modifier.weight(1.25f).height(38.dp),
                arrowWidth = 30.dp
            )
            SaltButton(
                text = "发布页",
                enabled = plugin.canOpenRelease,
                onClick = onRelease,
                modifier = Modifier.weight(1f).height(38.dp)
            )
            SaltButton(
                text = "设置仓库",
                enabled = plugin.canEditRepo,
                onClick = onEditRepo,
                modifier = Modifier.weight(1f).height(38.dp)
            )
            if (plugin.canOpenReadme) {
                SaltButton(
                    text = "README",
                    enabled = true,
                    onClick = onOpenReadme,
                    modifier = Modifier.weight(1f).height(38.dp)
                )
            }
        }
    }
}

@Composable
private fun PluginErrorSection(
    plugin: PluginDetailSnapshot,
    actionError: String
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)

    val codeLine = buildString {
        if (plugin.errorCode.isNotBlank()) {
            append(plugin.errorCode)
            if (plugin.errorHttpStatus > 0) {
                append(" | HTTP ").append(plugin.errorHttpStatus)
            }
        } else if (actionError.isNotBlank()) {
            append("操作异常")
        }
    }
    val combinedBody = buildString {
        if (plugin.errorMessage.isNotBlank()) append(plugin.errorMessage)
        if (plugin.errorSuggestion.isNotBlank()) {
            if (isNotEmpty()) append("\n")
            append(plugin.errorSuggestion)
        }
        if (actionError.isNotBlank() && !contains(actionError)) {
            if (isNotEmpty()) append("\n")
            append(actionError)
        }
    }
    val rawCopy = when {
        plugin.errorCopyText.isNotBlank() -> plugin.errorCopyText
        combinedBody.isNotBlank() -> combinedBody
        else -> codeLine
    }

    var expanded by remember(rawCopy) { mutableStateOf(false) }
    var overflowed by remember(rawCopy) { mutableStateOf(false) }
    var totalLines by remember(rawCopy) { mutableStateOf(0) }
    var copied by remember(rawCopy) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.danger.copy(alpha = 0.08f))
            .border(1.dp, colors.danger.copy(alpha = 0.30f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (codeLine.isNotBlank()) {
            BasicText(
                text = codeLine,
                style = typo.small.copy(color = colors.danger, fontWeight = FontWeight.Bold)
            )
        }
        if (combinedBody.isNotBlank()) {
            val displayBody = remember(combinedBody) { insertSoftBreaksForDisplay(combinedBody) }
            BasicText(
                text = displayBody,
                style = typo.meta.copy(color = colors.text),
                maxLines = if (expanded) Int.MAX_VALUE else DETAIL_ERROR_COLLAPSED_LINES,
                overflow = TextOverflow.Clip,
                onTextLayout = { layout ->
                    if (!expanded) {
                        if (layout.hasVisualOverflow) overflowed = true
                    } else {
                        totalLines = layout.lineCount
                        if (layout.lineCount > DETAIL_ERROR_COLLAPSED_LINES) overflowed = true
                    }
                }
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (overflowed) {
                val label = when {
                    expanded -> "收起"
                    totalLines > DETAIL_ERROR_COLLAPSED_LINES -> "展开完整错误（共 $totalLines 行）"
                    else -> "展开完整错误"
                }
                BasicText(
                    text = label,
                    style = typo.meta.copy(color = colors.accentBlue, fontWeight = FontWeight.Medium),
                    modifier = Modifier
                        .pointerHoverIcon(DetailHandCursor)
                        .clickable { expanded = !expanded }
                )
            }
            BasicText(
                text = if (copied) "已复制" else "复制错误",
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier
                    .pointerHoverIcon(DetailHandCursor)
                    .clickable {
                        try {
                            Toolkit.getDefaultToolkit().systemClipboard
                                .setContents(StringSelection(rawCopy), null)
                            copied = true
                        } catch (_: RuntimeException) {
                        }
                    }
            )
        }
    }
}

@Composable
private fun PluginChangelogSection(
    pluginId: String,
    version: String,
    markdown: String,
    repoUrl: String = "",
    mediaByteCache: MediaByteCache? = null,
    onOpenFullChangelog: (() -> Unit)? = null,
    onImageClick: (String, String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var expanded by remember { mutableStateOf(true) }
    val innerShape = RoundedCornerShape(14.dp)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(DetailHandCursor)
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "更新日志",
                style = typo.h4.copy(color = colors.text)
            )
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = version.ifBlank { "-" },
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier.weight(1f)
            )
            if (onOpenFullChangelog != null && markdown.isNotBlank()) {
                SaltButton(
                    text = "查看完整更新日志",
                    onClick = onOpenFullChangelog
                )
                Spacer(Modifier.width(10.dp))
            }
            BasicText(
                text = if (expanded) "收起 ▴" else "展开 ▾",
                style = typo.meta.copy(color = colors.muted)
            )
        }

        if (expanded) {
            val notesScrollKey = ContentScrollIdentity.standaloneChangelogKey(pluginId, version)
            val notesScroll = remember(notesScrollKey) { ScrollState(0) }
            val changelogTypo = remember(typo) { typo.forMarkdownContent() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 260.dp)
                    .clip(innerShape)
                    .background(colors.surfaceAlt)
                    .border(1.dp, colors.divider, innerShape)
                    .padding(12.dp)
            ) {
                if (markdown.isBlank()) {
                    BasicText(
                        text = "尚未检查更新。",
                        style = changelogTypo.contentBody.copy(color = colors.muted),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    val changelogDoc = remember(markdown) { MarkdownDocument.parse(markdown) }
                    CompositionLocalProvider(LocalSaltTypography provides changelogTypo) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(notesScroll)
                                .padding(end = 10.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val blocks = changelogDoc.blocks()
                            if (blocks.isEmpty() || mediaByteCache == null) {
                                BasicText(
                                    text = insertSoftBreaksForDisplay(markdown),
                                    style = changelogTypo.contentBody
                                )
                            } else {
                                for (blk in blocks) {
                                    MarkdownBlockItem(
                                        block = blk,
                                        repoHtmlUrl = repoUrl,
                                        mediaByteCache = mediaByteCache,
                                        onLinkClick = { url ->
                                            if (MarkdownDocument.clickKindForLink(url) == MarkdownDocument.ClickKind.IMAGE) {
                                                val resolvedImage = MarkdownDocument.resolveImage(url, repoUrl)
                                                if (resolvedImage.isNotBlank()) {
                                                    onImageClick(resolvedImage, markdownImageLinkAlt(url))
                                                }
                                            } else if (MarkdownDocument.isSafeExternalUri(url)) {
                                                DesktopUtil.open(url)
                                            }
                                        },
                                        onImageClick = onImageClick
                                    )
                                }
                            }
                        }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(notesScroll),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                )
            }
        }
    }
}
