package dev.saltupdater.ui.compose

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.zIndex
import dev.saltupdater.core.PendingRestartStore
import dev.saltupdater.core.WindowBoundsStore
import java.awt.Frame
import java.awt.event.WindowStateListener
import javax.swing.SwingUtilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.HttpReadmeRepository
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.core.ModRow
import dev.saltupdater.core.ReadmeRepository
import dev.saltupdater.ui.InstalledItemSnapshot
import dev.saltupdater.ui.InstalledListController
import dev.saltupdater.ui.InstalledListState
import dev.saltupdater.ui.MainWindowController
import dev.saltupdater.ui.MainWindowSnapshot
import dev.saltupdater.ui.MainWindowState
import dev.saltupdater.ui.MarkdownDocument
import dev.saltupdater.ui.MarketController
import dev.saltupdater.ui.MarketItemSnapshot
import dev.saltupdater.ui.MarketState
import dev.saltupdater.ui.PluginDetailController
import dev.saltupdater.ui.PluginDetailState
import dev.saltupdater.ui.ReadmePreviewCache
import dev.saltupdater.ui.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Cursor
import java.util.function.Consumer

private val MainHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Unified Compose Desktop Main Window for Salt Player Mod Updater v2.0.
 *
 * Replaces the Swing UpdateCenterWindow shell with a single opaque ComposeWindow
 * featuring unified navigation (Installed split view + Market view), global hero
 * toolbar, live download badge footer, and shared [ComposeThemeState] propagated
 * to all sub-windows (Settings, Download Manager, Plugin Detail, README).
 *
 * Closing this window detaches only window-level observers and NEVER shuts down
 * application-level UpdateService or background downloads.
 */
object ComposeMainWindow {
    const val DEFAULT_WIDTH = 1200
    const val DEFAULT_HEIGHT = 780
    const val MIN_WIDTH = 960
    const val MIN_HEIGHT = 640
    const val WINDOW_KEY = "update-center-main"

    /**
     * Global window reset entrypoint: restores the main window AND all currently open
     * secondary windows (settings, easter-egg settings, festival cards, catalogs, etc.)
     * to their own canonical default dimensions, centered on each window's currently
     * owned monitor (even if dragged completely off-screen), without closing or recreating
     * any window or losing state.
     */
    @JvmStatic
    fun resetWindowToDefaultBounds(): Boolean {
        ComposeWindowRegistry.resetAllOpenWindowsToDefault()
        return true
    }

    @JvmStatic
    fun openWithController(
        theme: Theme,
        controller: MainWindowController,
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
        controller.setWindowVisible(true)

        return ComposeWindowFactory.createOrFocus(
            key = key,
            title = "Salt Player 插件中心",
            owner = null,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 960,
            minHeight = 640,
            onDispose = Runnable {
                controller.setWindowVisible(false)
                onClosed?.run()
            }
        ) { handle ->
            SaltComposeTheme(themeState) {
                MainWindowScreen(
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
private fun MainWindowScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: MainWindowController,
    mediaByteCache: MediaByteCache?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current

    var mainState by remember { mutableStateOf(controller.state()) }
    var installedState by remember {
        mutableStateOf(controller.installedController()?.state() ?: InstalledListState.empty())
    }
    var detailState by remember {
        mutableStateOf(controller.detailController()?.state() ?: PluginDetailState.empty())
    }
    var marketState by remember {
        mutableStateOf(controller.marketController()?.state() ?: MarketState.empty())
    }

    // Preserve scroll positions across page switches without recreating controllers
    val installedListState = rememberLazyListState()
    val marketListState = rememberLazyListState()
    var lightboxImage by remember { mutableStateOf<Pair<String, String>?>(null) }

    // Window-level subscriptions: cleanly cancelled on dispose without affecting app services
    DisposableEffect(controller) {
        val sMain = controller.subscribe(Consumer<MainWindowState> { next ->
            if (!handle.isDisposed()) mainState = next
        })
        val sInst = controller.installedController()?.subscribe(Consumer<InstalledListState> { next ->
            if (!handle.isDisposed()) installedState = next
        })
        val sDet = controller.detailController()?.subscribe(Consumer<PluginDetailState> { next ->
            if (!handle.isDisposed()) detailState = next
        })
        val sMkt = controller.marketController()?.subscribe(Consumer<MarketState> { next ->
            if (!handle.isDisposed()) marketState = next
        })
        onDispose {
            sMain.cancel()
            sInst?.cancel()
            sDet?.cancel()
            sMkt?.cancel()
        }
    }

    val snap = mainState.snapshot

    val isAnyListScrolling = installedListState.isScrollInProgress || marketListState.isScrollInProgress
    val isWindowDragging = NativeWindowDrag.isWindowDraggingState(handle.window)
    var isMaximized by remember(handle.window) {
        mutableStateOf((handle.window.extendedState and Frame.MAXIMIZED_BOTH) != 0)
    }
    DisposableEffect(handle.window) {
        val wl = WindowStateListener { evt ->
            isMaximized = (evt.newState and Frame.MAXIMIZED_BOTH) != 0
        }
        handle.window.addWindowStateListener(wl)
        onDispose { handle.window.removeWindowStateListener(wl) }
    }
    val windowShape = if (isMaximized) RoundedCornerShape(0.dp) else RoundedCornerShape(8.dp)

    ProvideMarqueeClock(scrollPaused = isAnyListScrolling || isWindowDragging) {
    SaltBackdropBox(
        modifier = Modifier
            .fillMaxSize()
            .clip(windowShape)
            .border(1.dp, colors.windowBorder, windowShape)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && evt.key == Key.Escape) {
                    if (lightboxImage != null) {
                        lightboxImage = null
                    } else {
                        handle.close()
                    }
                    true
                } else false
            }
    ) {
    Column(modifier = Modifier.fillMaxSize()) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心",
            onClose = { handle.close() }
        )

        // Hero Header + Global Toolbar (1.8.1 HeroPanel parity)
        MainHeroHeader(
            snap = snap,
            onSettings = { controller.triggerOpenSettings() },
            onRefresh = { controller.triggerRefreshAll() },
            onCheckAll = { controller.triggerCheckAll() },
            onUpdateAll = { controller.triggerUpdateAll() }
        )

        // Navigation Strip (1.8.1 TabStrip folder tabs with cube/shop icons & 3dp active underline)
        MainNavStrip(
            activePage = snap.activePage,
            installedCount = snap.totalInstalledCount,
            marketCount = marketState.items.size,
            onNavigate = { page -> controller.navigate(page) }
        )

        // Unified Pending-Restart Banner (shown only when DIRECT installs are waiting for host restart)
        if (snap.pendingRestarts.isNotEmpty()) {
            PendingRestartBanner(
                entries = snap.pendingRestarts,
                onRestartNow = { controller.triggerRestartHostNow() }
            )
        }

        // Deduplicated GitHub Token Expired Banner (shown at most once per token generation)
        val tokenManager = remember { dev.saltupdater.MainPlugin.get()?.coordinator()?.tokenStateManager() }
        var tokenSnap by remember(tokenManager) { mutableStateOf(tokenManager?.snapshot()) }
        DisposableEffect(tokenManager) {
            if (tokenManager != null) {
                val listener = java.util.function.Consumer<dev.saltupdater.core.GitHubTokenStateManager.Snapshot> { next ->
                    SwingUtilities.invokeLater {
                        if (!handle.isDisposed()) tokenSnap = next
                    }
                }
                tokenManager.addStatusListener(listener)
                tokenSnap = tokenManager.snapshot()
                onDispose { tokenManager.removeStatusListener(listener) }
            } else {
                onDispose { }
            }
        }
        if (tokenSnap?.expiredPromptPending() == true) {
            GitHubTokenExpiredBanner(
                onReconfigure = {
                    val coord = dev.saltupdater.MainPlugin.get()?.coordinator()
                    if (coord != null) coord.openTokenGuideWindow() else controller.triggerOpenSettings()
                },
                onOpenGuide = {
                    val coord = dev.saltupdater.MainPlugin.get()?.coordinator()
                    if (coord != null) coord.openTokenGuideWindow() else controller.triggerOpenSettings()
                },
                onDismiss = { tokenManager?.dismissExpiredPrompt() }
            )
        }

        // Main Content Area (1.8.1: clean bottom margin, no permanent bottom status bar)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 0.dp, bottom = 14.dp)
        ) {
            when (snap.activePage) {
                MainWindowSnapshot.Page.INSTALLED -> {
                    MainInstalledSplitPane(
                        installedState = installedState,
                        detailState = detailState,
                        listState = installedListState,
                        installedController = controller.installedController(),
                        detailController = controller.detailController(),
                        mediaByteCache = mediaByteCache,
                        onOpenDetailWindow = { id -> controller.triggerOpenDetailWindow(id) },
                        onImageClick = { url, alt -> lightboxImage = url to alt }
                    )
                }
                MainWindowSnapshot.Page.MARKET -> {
                    MainMarketPane(
                        marketState = marketState,
                        listState = marketListState,
                        marketController = controller.marketController(),
                        mediaByteCache = mediaByteCache,
                        onImageClick = { url, alt -> lightboxImage = url to alt }
                    )
                }
            }
        }
    }

    // 1.8.1 DownloadDock floating overlay: ONLY shown while downloading or right after a download finishes
    var hadActiveDownload by remember { mutableStateOf(false) }
    var showCompletedDock by remember { mutableStateOf(false) }
    LaunchedEffect(snap.activeDownloadCount) {
        if (snap.activeDownloadCount > 0) {
            hadActiveDownload = true
            showCompletedDock = false
        } else if (hadActiveDownload) {
            hadActiveDownload = false
            showCompletedDock = true
        }
    }
    if (snap.activeDownloadCount > 0 || showCompletedDock) {
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 24.dp, bottom = 22.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface.copy(alpha = 0.94f))
                .border(1.dp, colors.accentBlue.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                .pointerHoverIcon(MainHandCursor)
                .clickable { controller.triggerOpenDownloadManager() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BasicText(
                text = if (snap.activeDownloadCount > 0) {
                    snap.activeDownloadSummary.ifBlank { "正在下载 ${snap.activeDownloadCount} 个任务 · 点击查看" }
                } else {
                    "下载已完成 · 点击查看下载管理"
                },
                style = typo.small.copy(color = colors.text, fontWeight = FontWeight.Medium)
            )
            if (snap.activeDownloadCount == 0) {
                BasicText(
                    text = "✕",
                    style = typo.meta.copy(color = colors.muted),
                    modifier = Modifier
                        .pointerHoverIcon(MainHandCursor)
                        .clickable { showCompletedDock = false }
                        .padding(horizontal = 4.dp)
                )
            }
        }
    }
    // Unified internal Markdown Image Lightbox Overlay (never steals scroll state of underlying tabs)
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
}

@Composable
private fun MainHeroHeader(
    snap: MainWindowSnapshot,
    onSettings: () -> Unit,
    onRefresh: () -> Unit,
    onCheckAll: () -> Unit,
    onUpdateAll: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val heroLogo = rememberHeroLogoBitmap()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 22.dp, top = 16.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (heroLogo != null) {
            Image(
                bitmap = heroLogo,
                contentDescription = "Salt Player 插件中心 Logo",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(92.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.linearGradient(listOf(colors.primaryFrom, colors.primaryTo))),
                contentAlignment = Alignment.Center
            ) {
                CubeVectorIcon(Color.White, size = 34.dp)
            }
        }
        Spacer(Modifier.width(18.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            // 1.8.1 HeroPanel exact typography (Theme.heroTitle = 40f, subtitle16 = 16f bold)
            BasicText(
                text = "插件市场",
                style = typo.heroTitle
            )
            BasicText(
                text = "发现更多好用的插件，让 Salt Player 更加丰富",
                style = typo.heroSubtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SaltButton(
                text = "设置",
                onClick = onSettings,
                modifier = Modifier.height(50.dp),
                textStyle = typo.pillButton,
                leadingIcon = { GearVectorIcon(colors.text, size = 17.dp) }
            )
            SaltButton(
                text = "刷新",
                enabled = !snap.batchRunning,
                onClick = onRefresh,
                modifier = Modifier.height(50.dp),
                textStyle = typo.pillButton,
                leadingIcon = { RefreshVectorIcon(if (snap.batchRunning) colors.textFaint else colors.text, size = 17.dp) }
            )
            SaltButton(
                text = "检查全部",
                enabled = !snap.batchRunning,
                onClick = onCheckAll,
                modifier = Modifier.height(50.dp),
                textStyle = typo.pillButton,
                leadingIcon = { ChecklistVectorIcon(if (snap.batchRunning) colors.textFaint else colors.text, size = 17.dp) }
            )
            val updateLabel = if (snap.updatableCount > 0) "全部更新 (${snap.updatableCount})" else "全部更新"
            SaltButton(
                text = updateLabel,
                primary = true,
                enabled = !snap.batchRunning,
                onClick = onUpdateAll,
                modifier = Modifier.height(50.dp),
                textStyle = typo.pillButton,
                leadingIcon = { RefreshVectorIcon(if (snap.batchRunning) colors.textFaint else Color.White, size = 17.dp) }
            )
        }
    }
}

@Composable
private fun MainNavStrip(
    activePage: MainWindowSnapshot.Page,
    installedCount: Int,
    marketCount: Int,
    onNavigate: (MainWindowSnapshot.Page) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    // Uniform 1dp overlap on the entire tab strip so both tabs share an identical baseline
    // flush with the content card's 1dp top border (zero per-tab offset jitter or height shift).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp)
            .offset(y = 1.dp)
            .zIndex(2f),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (page in MainWindowSnapshot.Page.values()) {
            val selected = page == activePage
            val interactionSource = remember(page) { MutableInteractionSource() }
            val hovered by interactionSource.collectIsHoveredAsState()
            val tabShape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
            val iconTint = if (selected) colors.accentBlue else if (hovered) colors.text else colors.textFaint
            val textColor = if (selected) colors.text else if (hovered) colors.text else colors.muted
            val bgColor = when {
                selected -> colors.surface
                hovered -> if (colors.dark) colors.surfaceAlt.copy(alpha = 0.85f) else colors.surface.copy(alpha = 0.78f)
                else -> if (colors.dark) colors.surfaceAlt.copy(alpha = 0.52f) else colors.surfaceAlt.copy(alpha = 0.88f)
            }
            val borderColor = if (selected) {
                colors.border
            } else {
                colors.border.copy(alpha = if (colors.dark) 0.60f else 0.85f)
            }
            val cardBorderColor = colors.border
            val surfaceFill = colors.surface

            Column(
                modifier = Modifier
                    .widthIn(min = 144.dp)
                    .zIndex(if (selected) 2f else 1f)
                    .clip(tabShape)
                    .background(bgColor)
                    .drawBehind {
                        val r = 14.dp.toPx()
                        val sw = 1.dp.toPx()
                        val half = sw / 2f
                        val w = size.width
                        val h = size.height
                        // Continuous top + left + right outline
                        val outline = Path().apply {
                            moveTo(half, h)
                            lineTo(half, r)
                            quadraticTo(half, half, r, half)
                            lineTo(w - r, half)
                            quadraticTo(w - half, half, w - half, r)
                            lineTo(w - half, h)
                        }
                        drawPath(outline, color = borderColor, style = Stroke(width = sw))
                        if (selected) {
                            // Erase card top border seam directly under the active tab
                            drawLine(
                                color = surfaceFill,
                                start = Offset(sw, h - half),
                                end = Offset(w - sw, h - half),
                                strokeWidth = sw * 2.5f
                            )
                        } else {
                            // Keep a crisp bottom border aligned with the content card's top edge
                            drawLine(
                                color = cardBorderColor,
                                start = Offset(0f, h - half),
                                end = Offset(w, h - half),
                                strokeWidth = sw
                            )
                        }
                    }
                    .hoverable(interactionSource)
                    .pointerHoverIcon(MainHandCursor)
                    .clickable(interactionSource = interactionSource, indication = null) { onNavigate(page) }
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (page == MainWindowSnapshot.Page.INSTALLED) {
                        CubeVectorIcon(iconTint, size = 17.dp)
                    } else {
                        ShopVectorIcon(iconTint, size = 17.dp)
                    }
                    BasicText(
                        text = page.label,
                        style = typo.tabLabel.copy(color = textColor),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.height(5.dp))
                // Fixed 74dp indicator box regardless of selection state so tab width/height never changes
                Box(
                    modifier = Modifier
                        .width(74.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (selected) colors.accentBlue else Color.Transparent)
                )
            }
        }
    }
}

/**
 * Shared category filter chip used identically by both Installed and Market tabs so height,
 * padding, typography, corner radius, spacing, and selected state match pixel-for-pixel.
 */
@Composable
private fun MainCategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .then(
                if (selected) Modifier.background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)), shape)
                else Modifier.background(colors.surfaceAlt, shape)
            )
            .pointerHoverIcon(MainHandCursor)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = label,
            style = typo.filterChip.copy(color = if (selected) Color.White else colors.text),
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Shared sort dropdown trigger button used identically by both Installed and Market tabs.
 */
@Composable
private fun MainSortTriggerButton(
    label: String,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(colors.surfaceAlt)
            .border(1.dp, if (expanded) colors.accentBlue else colors.border, shape)
            .pointerHoverIcon(MainHandCursor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        BasicText(label, style = typo.meta.copy(color = colors.text), maxLines = 1, softWrap = false)
        BasicText(if (expanded) "▴" else "▾", style = typo.meta.copy(color = colors.muted))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainInstalledSplitPane(
    installedState: InstalledListState,
    detailState: PluginDetailState,
    listState: LazyListState,
    installedController: InstalledListController?,
    detailController: PluginDetailController?,
    mediaByteCache: MediaByteCache?,
    onOpenDetailWindow: (String) -> Unit,
    onImageClick: (String, String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    SaltSortScrollResetEffect(installedState.sortMode, listState)
    val cardShape = RoundedCornerShape(20.dp)
    // Seamless folder-tab join: top-left corner is square so the active "已安装插件" tab merges directly into the card
    val leftCardShape = RoundedCornerShape(topStart = 0.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp)

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        // Left: Installed Plugins List Card (exact 1.8.1 UiSpec.SPLIT_RATIO = 58.4%)
        // Right margin split into 14dp inner content gutter + 4dp outer edge so auto-hide
        // scrollbar sits cleanly outside plugin cards without compressing card width.
        Column(
            modifier = Modifier
                .weight(0.584f)
                .fillMaxHeight()
                .clip(leftCardShape)
                .background(colors.surface)
                .border(1.dp, colors.border, leftCardShape)
                .padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchVectorIcon(colors.muted, size = 15.dp)
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (installedState.query.isEmpty()) {
                                BasicText(
                                    text = "筛选已安装插件…",
                                    style = typo.body.copy(color = colors.muted),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = installedState.query,
                                onValueChange = { installedController?.setQuery(it) },
                                singleLine = true,
                                textStyle = typo.body.copy(color = colors.text),
                                cursorBrush = SolidColor(colors.accentBlue),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                BasicText(
                    text = "${installedState.items.size} 个结果",
                    style = typo.meta.copy(color = colors.muted)
                )
            }

            // Unified category filter row + sort trigger shared with Market tab
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (cat in listOf("全部", "功能增强", "界面美化", "下载工具", "歌词增强", "其他")) {
                    MainCategoryChip(
                        label = cat,
                        selected = installedState.category == cat,
                        onClick = { installedController?.setCategory(cat) }
                    )
                }
                Spacer(Modifier.weight(1f))
                var instSortOpen by remember { mutableStateOf(false) }
                val instSortOptions = listOf("STATUS" to "按状态", "NAME" to "按名称", "VERSION" to "按版本")
                val instSortLabel = instSortOptions.firstOrNull { it.first == installedState.sortMode }?.second ?: "按状态"
                Box {
                    MainSortTriggerButton(
                        label = instSortLabel,
                        expanded = instSortOpen,
                        onClick = { instSortOpen = !instSortOpen }
                    )
                    if (instSortOpen) {
                        Popup(
                            alignment = Alignment.TopEnd,
                            offset = IntOffset(0, 42),
                            onDismissRequest = { instSortOpen = false },
                            properties = PopupProperties(focusable = true)
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(116.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                for ((sk, sl) in instSortOptions) {
                                    val sel = installedState.sortMode == sk
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (sel) colors.accentSoft else Color.Transparent)
                                            .pointerHoverIcon(MainHandCursor)
                                            .clickable {
                                                installedController?.setSortMode(sk)
                                                instSortOpen = false
                                            }
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        BasicText(
                                            text = sl,
                                            style = typo.meta.copy(
                                                color = if (sel) colors.accentBlue else colors.text,
                                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        )
                                        if (sel) {
                                            BasicText("✓", style = typo.meta.copy(color = colors.accentBlue))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (installedState.items.isEmpty()) {
                    SaltEmptyState("没有找到匹配的插件")
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().saltScrollSpeed(listState).padding(end = 14.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items = installedState.items, key = { it.pluginId }) { item ->
                            val repo = installedController?.resolveRepoUrl(item.pluginId).orEmpty()
                            MainInstalledRow(
                                item = item,
                                selected = item.pluginId == installedState.selectedPluginId,
                                mediaByteCache = mediaByteCache,
                                moreTooltip = if (repo.isNotBlank()) "在 GitHub 网页中查看 README" else "打开插件详情",
                                onSelect = { installedController?.selectPlugin(item.pluginId) },
                                onMore = {
                                    installedController?.selectPlugin(item.pluginId)
                                    if (repo.isNotBlank()) {
                                        DesktopUtil.open(DesktopUtil.githubReadmeUrl(repo))
                                    }
                                }
                            )
                        }
                    }
                    SaltAutoHideVerticalScrollbar(
                        listState = listState,
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    )
                }
            }
        }

        // Right: Inline Plugin Detail Card (exact 1.8.1 41.6%)
        Box(
            modifier = Modifier
                .weight(0.416f)
                .fillMaxHeight()
                .clip(cardShape)
                .background(colors.surface)
                .border(1.dp, colors.border, cardShape)
                .padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 4.dp)
        ) {
            val plugin = detailState.plugin
            if (plugin == null) {
                SaltEmptyState("从左侧选择一个插件查看详情")
            } else {
                val detailScrollKey = ContentScrollIdentity.installedDetailKey(plugin.pluginId, plugin.changelogVersion)
                val detailScroll = remember(detailScrollKey) { ScrollState(0) }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .saltScrollSpeed(detailScroll)
                        .verticalScroll(detailScroll)
                        .padding(end = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Two-layer structured detail header:
                    // Layer 1: Avatar + Full Title (up to 3 lines) + Fixed top-right "已安装" badge
                    // Layer 2: Independent package ID line + FlowRow(author · enabled status)
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        MainAvatar(plugin.avatarUrl, plugin.avatarInitial, 104, mediaByteCache)
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                BasicText(
                                    text = plugin.displayName,
                                    style = typo.detailTitle,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Box(
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.success.copy(alpha = 0.22f))
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) {
                                    BasicText(
                                        text = "已安装",
                                        style = typo.meta.copy(color = colors.success, fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                BasicText(
                                    text = plugin.pluginId,
                                    style = typo.meta.copy(color = colors.muted),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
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
                    if (plugin.description.isNotBlank()) {
                        BasicText(
                            text = insertSoftBreaksForDisplay(plugin.description),
                            style = typo.contentBody.copy(fontWeight = FontWeight.Medium, color = colors.text)
                        )
                    }
                    // 1.8.1 3-pill Metadata Row (版本 / 更新于 / 来源)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (chipText in listOf(
                            "版本: v${plugin.installedVersion}",
                            "更新于: ${plugin.checkedAtText.ifBlank { "尚未检查" }}",
                            "来源: ${plugin.sourceLabel.ifBlank { "GitHub" }}"
                        )) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(colors.surfaceAlt)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                BasicText(chipText, style = typo.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    // Synced Status Banner (1.8.1 icon + heading + detail)
                    val activeDl = detailState.activeDownload
                    val isDl = (activeDl != null && activeDl.status() == ModRow.Status.DOWNLOADING)
                        || plugin.status == ModRow.Status.DOWNLOADING
                    val pct = if (activeDl != null && activeDl.percent() >= 0) activeDl.percent() else plugin.percent
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (plugin.bannerPositive && !isDl) colors.success.copy(alpha = 0.10f) else colors.surfaceAlt)
                            .border(1.dp, colors.divider, RoundedCornerShape(12.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(colors.accentBlue.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                BasicText("✓", style = typo.bodyBold.copy(color = colors.accentBlue))
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText(
                                    text = if (isDl) (if (pct >= 0) "正在下载 $pct%" else "正在下载") else plugin.bannerHeading,
                                    style = typo.bodyBold
                                )
                                BasicText(
                                    text = if (activeDl != null && activeDl.metaText().isNotBlank()) activeDl.metaText() else plugin.bannerDetail,
                                    style = typo.meta.copy(color = colors.muted),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (isDl && pct >= 0) {
                            BoxWithConstraints(
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(colors.divider)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth((pct.coerceIn(0, 100)) / 100f)
                                        .fillMaxHeight()
                                        .background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)))
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SaltButton("▶  打开插件", primary = true, enabled = plugin.canOpen, onClick = { detailController?.triggerOpenPlugin() }, modifier = Modifier.weight(1f).height(46.dp), textStyle = typo.primaryButton)
                        SaltButton("卸载插件", enabled = plugin.canUninstall, onClick = { detailController?.triggerUninstall() }, modifier = Modifier.weight(1f).height(46.dp), textStyle = typo.primaryButton)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SaltButton("检查更新", enabled = plugin.canCheck && !detailState.actionInFlight, onClick = { detailController?.triggerCheck() }, modifier = Modifier.weight(1f).height(36.dp))
                        SaltReleaseSplitButton(
                            identityKey = "installed:${plugin.pluginId}",
                            text = plugin.updateButtonLabel.ifBlank { "更新" },
                            installedVersion = plugin.installedVersion,
                            onPrimaryClick = { detailController?.triggerUpdate() },
                            fetchReleases = {
                                detailController?.fetchReleasesForSelected()
                                    ?: java.util.concurrent.CompletableFuture.completedFuture(emptyList())
                            },
                            onSelectRelease = { rel -> detailController?.triggerInstallRelease(rel) },
                            primary = true,
                            primaryEnabled = plugin.canUpdate && !detailState.actionInFlight,
                            menuEnabled = plugin.repoUrl.isNotBlank() && !isDl && !detailState.actionInFlight,
                            modifier = Modifier.weight(1.25f).height(36.dp),
                            arrowWidth = 28.dp
                        )
                        SaltButton("发布页", onClick = { detailController?.triggerOpenRelease() }, modifier = Modifier.weight(1f).height(36.dp))
                        if (plugin.canOpenReadme) {
                            SaltButton("README", onClick = { detailController?.triggerOpenReadme() }, modifier = Modifier.weight(1f).height(36.dp))
                        } else if (plugin.canEditRepo) {
                            SaltButton("设置仓库", onClick = { detailController?.triggerEditRepo() }, modifier = Modifier.weight(1f).height(36.dp))
                        } else {
                            SaltButton("独立窗口", onClick = { onOpenDetailWindow(plugin.pluginId) }, modifier = Modifier.weight(1f).height(36.dp))
                        }
                    }
                    if (plugin.repoUrl.isNotBlank()) {
                        BasicText(
                            text = plugin.repoUrl,
                            style = typo.meta.copy(color = colors.accentBlue),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .pointerHoverIcon(MainHandCursor)
                                .clickable { DesktopUtil.open(plugin.repoUrl) }
                        )
                    }
                    if (plugin.changelogMarkdown.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceAlt)
                                .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    ChecklistVectorIcon(colors.accentBlue, size = 15.dp)
                                    BasicText("更新日志 ${plugin.changelogVersion}", style = typo.bodyBold)
                                }
                                SaltButton("查看完整更新日志", onClick = { detailController?.triggerOpenChangelog() })
                            }
                            val changelogDoc = remember(plugin.changelogMarkdown) {
                                MarkdownDocument.parse(plugin.changelogMarkdown)
                            }
                            val renderItems = remember(changelogDoc, plugin.repoUrl) {
                                groupMarkdownBlocksForRender(changelogDoc.blocks(), plugin.repoUrl)
                            }
                            val changelogTypo = remember(typo) { typo.forMarkdownContent() }
                            val openHref: (String) -> Unit = { href ->
                                if (MarkdownDocument.clickKindForLink(href) == MarkdownDocument.ClickKind.IMAGE) {
                                    val resolvedImage = MarkdownDocument.resolveImage(href, plugin.repoUrl)
                                    if (resolvedImage.isNotBlank()) {
                                        onImageClick(resolvedImage, markdownImageLinkAlt(href))
                                    }
                                } else {
                                    val resolved = MarkdownDocument.resolveLink(href, plugin.repoUrl)
                                    if (MarkdownDocument.isSafeExternalUri(resolved)) DesktopUtil.open(resolved)
                                }
                            }
                            CompositionLocalProvider(LocalSaltTypography provides changelogTypo) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (renderItems.isEmpty() || mediaByteCache == null) {
                                        BasicText(
                                            text = insertSoftBreaksForDisplay(plugin.changelogMarkdown),
                                            style = changelogTypo.contentBody
                                        )
                                    } else {
                                        for (ri in renderItems) {
                                            when (ri) {
                                                is MarkdownRenderItem.BadgeRow -> BadgeRowView(
                                                    badges = ri.badges,
                                                    repoHtmlUrl = plugin.repoUrl,
                                                    mediaByteCache = mediaByteCache,
                                                    onImageClick = onImageClick
                                                )
                                                is MarkdownRenderItem.Single -> MarkdownBlockItem(
                                                    block = ri.block,
                                                    repoHtmlUrl = plugin.repoUrl,
                                                    mediaByteCache = mediaByteCache,
                                                    onLinkClick = openHref,
                                                    onImageClick = onImageClick
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                SaltAutoHideVerticalScrollbar(
                    scrollState = detailScroll,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainMarketPane(
    marketState: MarketState,
    listState: LazyListState,
    marketController: MarketController?,
    mediaByteCache: MediaByteCache?,
    onImageClick: (String, String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    SaltSortScrollResetEffect(marketState.sortMode, listState)
    var input by remember { mutableStateOf(marketState.query) }
    var lastHandledSearchRevision by remember { mutableStateOf(marketState.searchRevision) }
    val latestMarketState by rememberUpdatedState(marketState)
    val submitSearch: () -> Unit = {
        marketController?.submitSearch(input)
    }
    // Single-key LaunchedEffect(searchRevision) + snapshotFlow:
    // - Never cancelled/restarted by intermediate loading/items changes; only superseded by a newer searchRevision.
    // - Waits via withFrameNanos for LazyColumn to finish layout (including key-anchoring) before scrollToItem(0, 0).
    // - Handles both live query changes (normalized query diff) and explicit Enter/icon submits (including same keyword).
    LaunchedEffect(marketState.searchRevision) {
        val targetRev = marketState.searchRevision
        if (targetRev <= lastHandledSearchRevision) return@LaunchedEffect
        snapshotFlow {
            val s = latestMarketState
            Triple(s.searchRevision, s.loading, s.items.size)
        }.collect { (rev, loading, count) ->
            if (lastHandledSearchRevision >= targetRev || rev != targetRev) return@collect
            if (count > 0) {
                withFrameNanos { }
                listState.scrollToItem(0, 0)
                if (!loading) {
                    lastHandledSearchRevision = targetRev
                }
            } else if (!loading) {
                listState.scrollToItem(0, 0)
                lastHandledSearchRevision = targetRev
            }
        }
    }
    val cardShape = RoundedCornerShape(20.dp)
    // Identical topStart = 0.dp to MainInstalledSplitPane so switching tabs never introduces a
    // left-edge corner notch or step beneath the first tab ("已安装插件").
    val leftCardShape = RoundedCornerShape(topStart = 0.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp)

    // Match 1.8.1 MarketPanel behavior: auto-select first visible item if current selection is absent
    val selectedItem: MarketItemSnapshot? = remember(marketState.items, marketState.selectedKey) {
        marketState.items.firstOrNull { it.itemKey == marketState.selectedKey }
            ?: marketState.items.firstOrNull()
    }
    val effectiveSelectedKey = selectedItem?.itemKey ?: ""

    // 1.8.1 MarketPanel exact 58.4% / 41.6% two-column split layout (UiSpec.SPLIT_DIVIDER = 17dp)
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        // Left Pane (58.4%): Search, Source Filters, Categories, Sort, Count & Plugin List
        // Right margin split into 14dp inner content gutter + 4dp outer edge so auto-hide
        // scrollbar sits cleanly outside plugin cards without compressing card width.
        Column(
            modifier = Modifier
                .weight(0.584f)
                .fillMaxHeight()
                .clip(leftCardShape)
                .background(colors.surface)
                .border(1.dp, colors.border, leftCardShape)
                .padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .pointerHoverIcon(MainHandCursor)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = submitSearch
                                )
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SearchVectorIcon(colors.muted, size = 15.dp)
                        }
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (input.isEmpty()) {
                                BasicText(
                                    text = "搜索插件名称、作者、功能介绍…",
                                    style = typo.body.copy(color = colors.muted),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = input,
                                onValueChange = { next ->
                                    input = next
                                    marketController?.setQuery(next)
                                },
                                singleLine = true,
                                textStyle = typo.body.copy(color = colors.text),
                                cursorBrush = SolidColor(colors.accentBlue),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onPreviewKeyEvent { evt ->
                                        if (evt.type == KeyEventType.KeyDown && (evt.key == Key.Enter || evt.key == Key.NumPadEnter)) {
                                            submitSearch()
                                            true
                                        } else false
                                    }
                            )
                        }
                    }
                }
                for (src in listOf("ALL" to "全部", "GITHUB" to "GitHub", "STEAM" to "Steam")) {
                    val sel = marketState.sourceFilter == src.first
                    val sh = RoundedCornerShape(14.dp)
                    val fg = if (sel) Color.White else colors.muted
                    Row(
                        modifier = Modifier
                            .clip(sh)
                            .then(
                                if (sel) Modifier.background(Brush.horizontalGradient(listOf(colors.primaryFrom, colors.primaryTo)), sh)
                                else Modifier
                            )
                            .pointerHoverIcon(MainHandCursor)
                            .clickable { marketController?.setSourceFilter(src.first) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        when (src.first) {
                            "GITHUB" -> GitHubVectorIcon(fg, size = 14.dp)
                            "STEAM" -> SteamVectorIcon(fg, size = 14.dp)
                        }
                        BasicText(src.second, style = typo.small.copy(color = fg, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal))
                    }
                }
            }

            // 1.8.1 Single-Row Categories + Real Floating Sort Dropdown ("推荐排序 ▾")
            var sortMenuOpen by remember { mutableStateOf(false) }
            val sortOptions = buildList {
                add("RECOMMENDED" to "推荐排序")
                if (marketState.sourceFilter != "STEAM") add("STARS" to "Star 最多")
                if (marketState.sourceFilter != "GITHUB") add("SUBSCRIPTIONS" to "订阅最多")
                add("UPDATED" to "最近更新")
                add("NAME" to "名称")
            }
            val currentSortLabel = sortOptions.firstOrNull { it.first == marketState.sortMode }?.second ?: "推荐排序"
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for ((key, label) in listOf("ALL" to "全部", "功能" to "功能增强", "界面" to "界面美化", "下载" to "下载工具", "歌词" to "歌词增强", "其他" to "其他")) {
                    MainCategoryChip(
                        label = label,
                        selected = marketState.category == key,
                        onClick = { marketController?.setCategory(key) }
                    )
                }
                Spacer(Modifier.weight(1f))
                Box {
                    MainSortTriggerButton(
                        label = currentSortLabel,
                        expanded = sortMenuOpen,
                        onClick = { sortMenuOpen = !sortMenuOpen }
                    )
                    if (sortMenuOpen) {
                        Popup(
                            alignment = Alignment.TopEnd,
                            offset = IntOffset(0, 42),
                            onDismissRequest = { sortMenuOpen = false },
                            properties = PopupProperties(focusable = true)
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(136.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                for ((sk, sl) in sortOptions) {
                                    val sel = marketState.sortMode == sk
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (sel) colors.accentSoft else Color.Transparent)
                                            .pointerHoverIcon(MainHandCursor)
                                            .clickable {
                                                marketController?.setSortMode(sk)
                                                sortMenuOpen = false
                                            }
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        BasicText(
                                            text = sl,
                                            style = typo.meta.copy(
                                                color = if (sel) colors.accentBlue else colors.text,
                                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        )
                                        if (sel) {
                                            BasicText("✓", style = typo.meta.copy(color = colors.accentBlue))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Status / Count + 1.8.1 Section Header Badge ("GitHub 插件  74 个")
            val ghCount = marketState.items.count { it.source == MarketItemSnapshot.Source.GITHUB }
            val stCount = marketState.items.count { it.source == MarketItemSnapshot.Source.STEAM }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val statusText = if (marketState.loading) "正在加载插件市场… (GitHub $ghCount | Steam $stCount)" else "GitHub $ghCount | Steam $stCount"
                BasicText(statusText, style = typo.meta.copy(color = colors.textFaint), modifier = Modifier.weight(1f))
                if (marketState.errorText.isNotBlank()) {
                    BasicText(marketState.errorText, style = typo.meta.copy(color = colors.danger), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (marketState.items.isNotEmpty()) {
                val isSteamOnly = marketState.sourceFilter == "STEAM"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.accentBlue)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isSteamOnly) SteamVectorIcon(Color.White, size = 13.dp) else GitHubVectorIcon(Color.White, size = 13.dp)
                        BasicText(if (isSteamOnly) "Steam 插件" else "GitHub 插件", style = typo.meta.copy(color = Color.White, fontWeight = FontWeight.SemiBold))
                    }
                    BasicText("${if (isSteamOnly) stCount else ghCount} 个", style = typo.meta.copy(color = colors.muted))
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    marketState.loading && marketState.items.isEmpty() -> SaltLoadingState("正在加载插件市场…")
                    marketState.items.isEmpty() -> SaltEmptyState("没有找到匹配的插件")
                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().saltScrollSpeed(listState).padding(end = 14.dp),
                            contentPadding = PaddingValues(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(items = marketState.items, key = { it.itemKey }) { item ->
                                val hasGh = item.source == MarketItemSnapshot.Source.GITHUB || item.repoSlug.isNotBlank()
                                MainMarketRow(
                                    item = item,
                                    selected = item.itemKey == effectiveSelectedKey,
                                    mediaByteCache = mediaByteCache,
                                    moreTooltip = if (hasGh) "在 GitHub 网页中查看 README" else "在 Steam 打开页面",
                                    onSelect = { marketController?.selectItem(item.itemKey) },
                                    onMore = {
                                        marketController?.selectItem(item.itemKey)
                                        val targetUrl = when {
                                            item.source == MarketItemSnapshot.Source.GITHUB && item.url.isNotBlank() ->
                                                DesktopUtil.githubReadmeUrl(item.url)
                                            item.repoSlug.isNotBlank() ->
                                                DesktopUtil.githubReadmeUrl("https://github.com/${item.repoSlug}")
                                            item.url.isNotBlank() -> item.url
                                            else -> ""
                                        }
                                        if (targetUrl.isNotBlank()) {
                                            DesktopUtil.open(targetUrl)
                                        }
                                    }
                                )
                            }
                        }
                        SaltAutoHideVerticalScrollbar(
                            listState = listState,
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                        )
                    }
                }
            }
        }

        // Right Pane (41.6%): 1.8.1 Market Right-Hand Preview Card with Inline README Preview
        Box(
            modifier = Modifier
                .weight(0.416f)
                .fillMaxHeight()
                .clip(cardShape)
                .background(colors.surface)
                .border(1.dp, colors.border, cardShape)
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 4.dp)
        ) {
            if (selectedItem == null) {
                SaltEmptyState("从左侧选择一个插件查看详情与 README 预览")
            } else {
                MarketPreviewCard(
                    item = selectedItem,
                    mediaByteCache = mediaByteCache,
                    onPrimary = { marketController?.triggerPrimaryAction(selectedItem.itemKey) },
                    onInstallGitHub = { marketController?.triggerInstallFromGitHub(selectedItem.itemKey) },
                    onOpenSteam = { marketController?.triggerOpenSteam(selectedItem.itemKey) },
                    onFetchReleases = {
                        marketController?.fetchReleasesForItem(selectedItem.itemKey)
                            ?: java.util.concurrent.CompletableFuture.completedFuture(emptyList())
                    },
                    onInstallRelease = { rel -> marketController?.triggerInstallRelease(selectedItem.itemKey, rel) },
                    onDetail = { marketController?.triggerOpenDetail(selectedItem.itemKey) },
                    onOpenFullReadme = { marketController?.triggerOpenReadme(selectedItem.itemKey) },
                    onImageClick = onImageClick
                )
            }
        }
    }
}

@Composable
private fun MarketPreviewCard(
    item: MarketItemSnapshot,
    mediaByteCache: MediaByteCache?,
    onPrimary: () -> Unit,
    onInstallGitHub: () -> Unit,
    onOpenSteam: () -> Unit,
    onFetchReleases: () -> java.util.concurrent.CompletableFuture<List<dev.saltupdater.core.ReleaseInfo>>,
    onInstallRelease: (dev.saltupdater.core.ReleaseInfo) -> Unit,
    onDetail: () -> Unit,
    onOpenFullReadme: () -> Unit,
    onImageClick: (String, String) -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val previewScrollKey = ContentScrollIdentity.marketPreviewKey(item.itemKey, item.repoSlug)
    val scroll = remember(previewScrollKey) { ScrollState(0) }
    val displayDescription = remember(item.detailDescription) {
        insertSoftBreaksForDisplay(item.detailDescription)
    }
    val readmeRepoUrl = item.readmeRepoHtmlUrl()

    var readmeCacheGeneration by remember { mutableStateOf(ReadmePreviewCache.generation()) }
    DisposableEffect(Unit) {
        val cacheListener = java.util.function.Consumer<Long> { nextGeneration ->
            SwingUtilities.invokeLater { readmeCacheGeneration = nextGeneration }
        }
        ReadmePreviewCache.addListener(cacheListener)
        onDispose { ReadmePreviewCache.removeListener(cacheListener) }
    }

    var previewDoc by remember(item.itemKey, readmeCacheGeneration) {
        mutableStateOf<MarkdownDocument?>(
            if (item.repoSlug.isNotBlank()) ReadmePreviewCache.get(item.repoSlug.lowercase()) else null
        )
    }
    var previewLoading by remember(item.itemKey) { mutableStateOf(false) }
    var previewError by remember(item.itemKey) { mutableStateOf("") }
    var reloadNonce by remember(item.itemKey) { mutableStateOf(0) }

    // Auto-recover failed inline README preview once user saves a new GitHub Token
    val tokenManager = remember { dev.saltupdater.MainPlugin.get()?.coordinator()?.tokenStateManager() }
    DisposableEffect(tokenManager, item.itemKey) {
        if (tokenManager != null) {
            val recoveryListener = java.util.function.Consumer<Long> { _ ->
                SwingUtilities.invokeLater {
                    if (previewError.isNotBlank() && previewDoc == null) {
                        reloadNonce += 1
                    }
                }
            }
            tokenManager.addRecoveryListener(recoveryListener)
            onDispose { tokenManager.removeRecoveryListener(recoveryListener) }
        } else {
            onDispose { }
        }
    }

    LaunchedEffect(item.itemKey, item.repoSlug, reloadNonce, readmeCacheGeneration) {
        if (!item.canInstallFromGitHub() || item.repoSlug.isBlank()) {
            previewLoading = false
            previewError = ""
            return@LaunchedEffect
        }
        val cacheKey = item.repoSlug.lowercase()
        val fetchGeneration = readmeCacheGeneration
        val cached = ReadmePreviewCache.get(cacheKey)
        if (cached != null) {
            previewDoc = cached
            previewLoading = false
            previewError = ""
            return@LaunchedEffect
        }
        // Leave the old README composition before refetching so nested images
        // also restart from the freshly cleared image caches.
        previewDoc = null
        previewLoading = true
        previewError = ""
        val fetched = withContext(Dispatchers.IO) {
            val coord = dev.saltupdater.MainPlugin.get()?.coordinator()
            val repo = coord?.readmeRepository()
                ?: HttpReadmeRepository(dev.saltupdater.MainPlugin.get()?.settings(), tokenManager)
            val slug = item.repoSlug.trim()
            val res = repo.fetchRepoReadme(slug, "market-preview")
            if (res != null && res.isSuccess) {
                val doc = MarkdownDocument.parse(res.rawMarkdown())
                val stored = ReadmePreviewCache.putIfGeneration(cacheKey, doc, fetchGeneration)
                Pair<MarkdownDocument?, String>(if (stored) doc else null, "")
            } else {
                val errMsg = if (res != null && res.errorMessage().isNotBlank()) res.errorMessage() else "未找到 README.md"
                Pair<MarkdownDocument?, String>(null, errMsg)
            }
        }
        if (fetchGeneration != ReadmePreviewCache.generation()) {
            return@LaunchedEffect
        }
        previewDoc = fetched.first
        previewError = fetched.second
        previewLoading = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .saltScrollSpeed(scroll)
                .verticalScroll(scroll)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Market Right Header aligned with Installed Detail Header: 92dp Avatar (Top) + Full Title (up to 3 lines) + Fixed top-right Source Badge + Slug
            val shortName = if (item.title.contains('/')) item.title.substringAfterLast('/') else item.title
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MainAvatar(item.avatarUrl, item.avatarInitial, 92, mediaByteCache)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        BasicText(
                            text = shortName,
                            style = typo.detailTitle,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.accentBlue)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (item.source == MarketItemSnapshot.Source.GITHUB) {
                                GitHubVectorIcon(Color.White, size = 13.dp)
                            } else {
                                SteamVectorIcon(Color.White, size = 13.dp)
                            }
                            BasicText(
                                text = item.source.label,
                                style = typo.meta.copy(color = Color.White, fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    BasicText(
                        text = item.repoSlug.ifBlank { item.author },
                        style = typo.meta.copy(color = colors.muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Two Equal-Width Primary Action Buttons aligned with Installed Detail primary buttons (46dp + primaryButton)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SaltButton(
                    text = when {
                        item.source == MarketItemSnapshot.Source.GITHUB -> "打开仓库"
                        item.hasLinkedGitHub() -> "打开创意工坊"
                        else -> "打开网页"
                    },
                    onClick = {
                        if (item.source == MarketItemSnapshot.Source.STEAM) {
                            onOpenSteam()
                        } else if (item.url.isNotBlank()) {
                            DesktopUtil.open(item.url)
                        } else {
                            onDetail()
                        }
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    textStyle = typo.primaryButton
                )
                val isGitHubInstallable = item.canInstallFromGitHub()
                val isInstalledNoUpdate = isGitHubInstallable && item.installed && !item.updateAvailable
                val canAction = !item.downloading && !isInstalledNoUpdate
                val primaryLabel = when {
                    item.downloading -> "下载中 ${item.downloadPercent}%"
                    !isGitHubInstallable -> "打开创意工坊"
                    item.installStatus == MarketItemSnapshot.InstallStatus.FAILED -> "重试安装"
                    item.installed && item.updateAvailable -> "更新"
                    item.installStatus == MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED -> "已安装 · 未启用"
                    item.installed -> "已安装 · 已启用"
                    item.hasLinkedGitHub() -> "从 GitHub 安装"
                    else -> "安装插件"
                }
                if (isGitHubInstallable) {
                    SaltReleaseSplitButton(
                        identityKey = "market:${item.itemKey}",
                        text = primaryLabel,
                        installedVersion = item.installedVersion,
                        onPrimaryClick = if (item.hasLinkedGitHub()) onInstallGitHub else onPrimary,
                        fetchReleases = onFetchReleases,
                        onSelectRelease = onInstallRelease,
                        primary = canAction,
                        primaryEnabled = canAction,
                        menuEnabled = !item.downloading,
                        modifier = Modifier.weight(1f).height(46.dp),
                        textStyle = typo.primaryButton,
                        arrowWidth = 36.dp
                    )
                } else {
                    SaltButton(
                        text = primaryLabel,
                        primary = canAction,
                        enabled = canAction,
                        onClick = onPrimary,
                        modifier = Modifier.weight(1f).height(46.dp),
                        textStyle = typo.primaryButton
                    )
                }
            }

            // 1.8.1 Bordered "插件介绍" Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceAlt)
                    .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CubeVectorIcon(colors.accentBlue, size = 15.dp)
                    BasicText("插件介绍", style = typo.meta.copy(color = colors.muted, fontWeight = FontWeight.SemiBold))
                }
                if (item.detailDescription.isNotBlank()) {
                    BasicText(
                        text = displayDescription,
                        style = typo.contentBody.copy(fontWeight = FontWeight.Medium, color = colors.text)
                    )
                }
                BasicText(
                    text = when {
                        item.source == MarketItemSnapshot.Source.GITHUB ->
                            "来源：GitHub Release 中的 .spmod。安装前会校验插件 ID、版本和包结构。"
                        item.hasLinkedGitHub() ->
                            "来源：Steam 创意工坊 · 已识别关联 GitHub 仓库（${item.repoSlug}），可直接从 GitHub Release 安装或前往创意工坊查看。"
                        else ->
                            "来源：Steam 创意工坊。可在 Steam 客户端订阅或前往工坊页面查看详情。"
                    },
                    style = typo.meta.copy(color = colors.textFaint)
                )
            }

            // 1.8.1 Bordered "README" Card with "查看完整 README" Pill Button
            if (item.canInstallFromGitHub()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChecklistVectorIcon(colors.accentBlue, size = 15.dp)
                            BasicText("README", style = typo.bodyBold)
                        }
                        SaltButton("查看完整 README", onClick = onOpenFullReadme)
                    }
                    when {
                        previewLoading -> {
                            BasicText("正在从 GitHub 加载 README 预览…", style = typo.meta.copy(color = colors.muted))
                        }
                        previewDoc != null -> {
                            val renderItems = groupMarkdownBlocksForRender(previewDoc!!.blocks(), readmeRepoUrl)
                            val limit = minOf(renderItems.size, 24)
                            val cache = mediaByteCache ?: MediaByteCache(dev.saltupdater.core.HttpMediaRepository(dev.saltupdater.MainPlugin.get()?.settings()))
                            val openHref: (String) -> Unit = { href ->
                                if (MarkdownDocument.clickKindForLink(href) == MarkdownDocument.ClickKind.IMAGE) {
                                    val resolvedImage = MarkdownDocument.resolveImage(href, readmeRepoUrl)
                                    if (resolvedImage.isNotBlank()) {
                                        onImageClick(resolvedImage, markdownImageLinkAlt(href))
                                    }
                                } else {
                                    val resolved = MarkdownDocument.resolveLink(href, readmeRepoUrl)
                                    if (MarkdownDocument.isSafeExternalUri(resolved)) {
                                        DesktopUtil.open(resolved)
                                    }
                                }
                            }
                            val markdownTypo = remember(typo) { typo.forMarkdownContent() }
                            CompositionLocalProvider(LocalSaltTypography provides markdownTypo) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    for (i in 0 until limit) {
                                        when (val ri = renderItems[i]) {
                                            is MarkdownRenderItem.BadgeRow -> BadgeRowView(
                                                badges = ri.badges,
                                                repoHtmlUrl = readmeRepoUrl,
                                                mediaByteCache = cache,
                                                onImageClick = onImageClick
                                            )
                                            is MarkdownRenderItem.Single -> MarkdownBlockItem(
                                                block = ri.block,
                                                repoHtmlUrl = readmeRepoUrl,
                                                mediaByteCache = cache,
                                                onLinkClick = openHref,
                                                onImageClick = onImageClick
                                            )
                                        }
                                    }
                                }
                            }
                            if (renderItems.size > limit) {
                                BasicText(
                                    text = "已展示前 $limit 段，点击上方「查看完整 README」阅读全部内容",
                                    style = typo.meta.copy(color = colors.accentBlue)
                                )
                            }
                        }
                        previewError.isNotBlank() -> {
                            BasicText("README 预览加载失败：$previewError", style = typo.meta.copy(color = colors.danger))
                            SaltButton("重试加载", onClick = { reloadNonce++ })
                        }
                        else -> {
                            BasicText("暂无 README 预览内容", style = typo.meta.copy(color = colors.muted))
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BasicText("Steam 创意工坊插件", style = typo.bodyBold)
                    BasicText(
                        text = "Steam 创意工坊内容由 Steam 客户端负责订阅与更新，点击上方按钮可在浏览器或 Steam 中打开。",
                        style = typo.meta.copy(color = colors.muted)
                    )
                }
            }
        }
        SaltAutoHideVerticalScrollbar(
            scrollState = scroll,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MorePillButton(
    tooltipText: String,
    onClick: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(14.dp)
    TooltipArea(
        tooltip = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceStrong)
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                BasicText(tooltipText, style = typo.meta.copy(color = colors.text))
            }
        },
        delayMillis = 320,
        tooltipPlacement = TooltipPlacement.CursorPoint(alignment = Alignment.BottomEnd)
    ) {
        Box(
            modifier = Modifier
                .size(width = 100.dp, height = 42.dp)
                .clip(shape)
                .background(colors.surface)
                .border(1.dp, colors.divider, shape)
                .pointerHoverIcon(MainHandCursor)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            BasicText(
                text = "更多  >",
                style = typo.bodyBold.copy(color = colors.text)
            )
        }
    }
}

/**
 * Shared horizontal-aligned row layout for both Installed and Market plugin lists.
 *
 * Places the plugin title, optional inline badges ("已安装", "下载中"), and the right-hand
 * 100dp status/source badge slot in ONE unified horizontal [Row] with [Alignment.CenterVertically],
 * guaranteeing identical vertical centers across both lists while keeping the right badge
 * strictly centered above the 100dp "更多 >" button.
 */
@Composable
private fun MainPluginRowLayout(
    avatarUrl: String,
    avatarInitial: String,
    selected: Boolean,
    mediaByteCache: MediaByteCache?,
    moreTooltip: String,
    onSelect: () -> Unit,
    onMore: () -> Unit,
    titleRow: @Composable RowScope.() -> Unit,
    rightBadge: @Composable () -> Unit,
    bodyLines: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalSaltColors.current
    val shape = RoundedCornerShape(14.dp)
    // Exact 1.8.1 PluginRowBase: 101dp row height, 64dp avatar, 100x42dp "更多 >" button
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(101.dp)
            .clip(shape)
            .background(if (selected) colors.selectedBg else colors.surfaceAlt)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) colors.selectedBorder else colors.divider, shape)
            .pointerHoverIcon(MainHandCursor)
            .clickable(onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MainAvatar(avatarUrl, avatarInitial, 64, mediaByteCache)
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Unified header row: plugin title + inline badges + right-column 100dp badge share one horizontal center line
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = titleRow
                )
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier.width(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    rightBadge()
                }
            }
            // Body lines + 100dp "更多 >" button aligned underneath the 100dp right badge slot
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    content = bodyLines
                )
                Spacer(Modifier.width(12.dp))
                MorePillButton(tooltipText = moreTooltip, onClick = onMore)
            }
        }
    }
}

@Composable
private fun MainInstalledRow(
    item: InstalledItemSnapshot,
    selected: Boolean,
    mediaByteCache: MediaByteCache?,
    moreTooltip: String,
    onSelect: () -> Unit,
    onMore: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val stColor = when (item.status) {
        ModRow.Status.DOWNLOADING, ModRow.Status.UPDATE_AVAILABLE -> colors.accentBlue
        ModRow.Status.UP_TO_DATE, ModRow.Status.INSTALLED, ModRow.Status.DOWNLOADED -> colors.success
        ModRow.Status.ERROR -> colors.danger
        else -> colors.muted
    }
    MainPluginRowLayout(
        avatarUrl = item.avatarUrl,
        avatarInitial = item.avatarInitial,
        selected = selected,
        mediaByteCache = mediaByteCache,
        moreTooltip = moreTooltip,
        onSelect = onSelect,
        onMore = onMore,
        titleRow = {
            SaltMarqueeText(
                text = item.displayName,
                style = typo.rowTitle,
                resetKey = "inst-title:${item.pluginId}",
                modifier = Modifier.weight(1f, fill = false)
            )
        },
        rightBadge = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(stColor)
                )
                BasicText(
                    text = item.statusLabel.ifBlank { "未检查" },
                    style = typo.status.copy(color = stColor),
                    maxLines = 1,
                    softWrap = false
                )
            }
        },
        bodyLines = {
            if (item.description.isNotBlank()) {
                SaltMarqueeText(
                    text = item.description,
                    style = typo.contentSummary.copy(color = colors.muted),
                    resetKey = "inst-desc:${item.pluginId}"
                )
            }
            val metaLine = buildString {
                append("v").append(item.installedVersion)
                val statusMsg = if (item.downloading && item.downloadPercent >= 0) {
                    "下载中 ${item.downloadPercent}%"
                } else {
                    item.message.ifBlank { item.statusLabel }
                }
                if (statusMsg.isNotBlank()) append(" | ").append(statusMsg)
                if (item.provider.isNotBlank()) append(" | 由 ").append(item.provider).append(" 发布")
            }
            SaltMarqueeText(
                text = metaLine,
                style = typo.meta,
                resetKey = "inst-meta:${item.pluginId}"
            )
        }
    )
}

@Composable
private fun MainMarketRow(
    item: MarketItemSnapshot,
    selected: Boolean,
    mediaByteCache: MediaByteCache?,
    moreTooltip: String,
    onSelect: () -> Unit,
    onMore: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    MainPluginRowLayout(
        avatarUrl = item.avatarUrl,
        avatarInitial = item.avatarInitial,
        selected = selected,
        mediaByteCache = mediaByteCache,
        moreTooltip = moreTooltip,
        onSelect = onSelect,
        onMore = onMore,
        titleRow = {
            SaltMarqueeText(
                text = item.title,
                style = typo.rowTitle,
                resetKey = "mkt-title:${item.itemKey}",
                modifier = Modifier.weight(1f, fill = false)
            )
            when (item.installStatus) {
                MarketItemSnapshot.InstallStatus.INSTALLED_STARTED -> {
                    val verSuffix = if (item.installedVersion.isNotBlank()) " v${item.installedVersion}" else ""
                    SaltBadgeChip("已安装 · 已启用$verSuffix")
                }
                MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED -> {
                    val verSuffix = if (item.installedVersion.isNotBlank()) " v${item.installedVersion}" else ""
                    SaltBadgeChip("已安装 · 未启用$verSuffix")
                }
                MarketItemSnapshot.InstallStatus.FAILED -> {
                    SaltBadgeChip("安装失败")
                }
                MarketItemSnapshot.InstallStatus.NOT_INSTALLED -> {
                    // Not installed
                }
            }
            if (item.downloading) SaltBadgeChip("下载中 ${item.downloadPercent}%")
        },
        rightBadge = {
            val isGitHub = item.source == MarketItemSnapshot.Source.GITHUB
            val badgeShape = RoundedCornerShape(7.dp)
            val badgeBg = when {
                isGitHub && colors.dark -> colors.accentSoft.copy(alpha = 0.72f)
                isGitHub -> colors.accentSoft
                colors.dark -> Color(0xFF1F3347)
                else -> Color(0xFFD8ECF8)
            }
            val badgeBorder = when {
                isGitHub -> colors.accentBlue.copy(alpha = if (colors.dark) 0.30f else 0.34f)
                colors.dark -> Color(0xFF3E6A94)
                else -> Color(0xFF7EB4D9)
            }
            val srcTint = when {
                isGitHub -> colors.accentBlue
                colors.dark -> Color(0xFF8CC8F5)
                else -> Color(0xFF1E5D8B)
            }
            Row(
                modifier = Modifier
                    .clip(badgeShape)
                    .background(badgeBg)
                    .border(1.dp, badgeBorder, badgeShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isGitHub) {
                    GitHubVectorIcon(srcTint, size = 12.dp)
                } else {
                    SteamVectorIcon(srcTint, size = 12.dp)
                }
                BasicText(
                    text = item.source.label,
                    style = typo.meta.copy(color = srcTint, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    softWrap = false
                )
            }
        },
        bodyLines = {
            SaltMarqueeText(
                text = item.description,
                style = typo.contentSummary.copy(color = colors.muted),
                resetKey = "mkt-desc:${item.itemKey}"
            )
            val mktMeta = buildString {
                val metricClean = item.metricText.replace("★ ", "Star:").trim()
                if (metricClean.isNotBlank()) append(metricClean)
                if (item.updatedText.isNotBlank()) {
                    if (isNotEmpty()) append(" | ")
                    append("更新于 ").append(item.updatedText)
                }
            }
            SaltMarqueeText(
                text = mktMeta,
                style = typo.meta,
                resetKey = "mkt-meta:${item.itemKey}"
            )
        }
    )
}

@Composable
private fun MainStatusFooter(
    mainState: MainWindowState,
    onOpenDownloadManager: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val snap = mainState.snapshot
    // 1.8.1 bottom breathing margin revealing the decorative bottom backdrop glow
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface.copy(alpha = 0.84f))
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val msg = when {
                mainState.globalError.isNotBlank() -> mainState.globalError
                mainState.globalNotice.isNotBlank() -> mainState.globalNotice
                else -> snap.statusText
            }
            val msgColor = if (mainState.globalError.isNotBlank()) colors.danger else colors.muted
            BasicText(
                text = msg,
                style = typo.meta.copy(color = msgColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (snap.openSubWindows.isNotEmpty()) {
                BasicText(
                    text = "子窗口：${snap.openSubWindows.size}",
                    style = typo.meta.copy(color = colors.textFaint)
                )
            }
            val dlLabel = if (snap.activeDownloadCount > 0) "下载管理 (${snap.activeDownloadCount})" else "下载管理"
            SaltButton(
                text = dlLabel,
                primary = snap.activeDownloadCount > 0,
                onClick = onOpenDownloadManager
            )
        }
    }
}

@Composable
private fun MainAvatar(url: String, initial: String, sizeDp: Int, mediaByteCache: MediaByteCache?) {
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)
    var bmp by remember(url) {
        mutableStateOf<ImageBitmap?>(if (url.isNotBlank()) ComposeMediaLoader.getDecodedIfPresent(url) else null)
    }
    DisposableEffect(url, mediaByteCache) {
        val sub = if (bmp == null && url.isNotBlank() && mediaByteCache != null) {
            ComposeMediaLoader.loadAsync(url, mediaByteCache, ComposeMediaLoader.MediaPriority.AVATAR) { loaded, _ ->
                if (loaded != null) bmp = loaded
            }
        } else null
        onDispose { sub?.cancel() }
    }
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF8AB4FF), Color(0xFFD3A9FF)))),
        contentAlignment = Alignment.Center
    ) {
        val cur = bmp
        if (cur != null) {
            Image(
                bitmap = cur,
                contentDescription = initial,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(shape)
            )
        } else {
            BasicText(initial.ifBlank { "?" }, style = typo.bodyBold.copy(color = Color.White))
        }
    }
}

@Composable
private fun GitHubTokenExpiredBanner(
    onReconfigure: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 8.dp)
            .clip(shape)
            .background(colors.danger.copy(alpha = 0.09f))
            .border(1.dp, colors.danger.copy(alpha = 0.35f), shape)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.danger)
        )
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = "GitHub Token 已失效",
                style = typo.bodyBold.copy(color = colors.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            BasicText(
                text = "当前配置的 GitHub 访问令牌已过期或被撤销，请重新配置以恢复高速配额和完整访问能力。",
                style = typo.small.copy(color = colors.muted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        val primaryShape = RoundedCornerShape(6.dp)
        Box(
            modifier = Modifier
                .clip(primaryShape)
                .background(colors.accent)
                .clickable { onReconfigure() }
                .padding(horizontal = 12.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(text = "重新配置 Token", style = typo.small.copy(color = Color.White, fontWeight = FontWeight.SemiBold))
        }
        val secondaryShape = RoundedCornerShape(6.dp)
        Box(
            modifier = Modifier
                .clip(secondaryShape)
                .background(colors.surface.copy(alpha = 0.85f))
                .border(1.dp, colors.border, secondaryShape)
                .clickable { onOpenGuide() }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(text = "查看获取教程", style = typo.small.copy(color = colors.text))
        }
        Box(
            modifier = Modifier
                .clip(secondaryShape)
                .background(colors.surface.copy(alpha = 0.85f))
                .border(1.dp, colors.border, secondaryShape)
                .clickable { onDismiss() }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(text = "暂时关闭", style = typo.small.copy(color = colors.muted))
        }
    }
}

@Composable
private fun PendingRestartBanner(
    entries: List<PendingRestartStore.Entry>,
    onRestartNow: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val previewNames = remember(entries) {
        val names = entries.take(3).map { it.pluginName() }
        if (entries.size > 3) names.joinToString("、") + " 等" else names.joinToString("、")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 8.dp)
            .clip(shape)
            .background(colors.accent.copy(alpha = 0.09f))
            .border(1.dp, colors.accent.copy(alpha = 0.32f), shape)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(colors.accent)
            )
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = "有 ${entries.size} 个插件等待重启后生效",
                    style = typo.bodyBold.copy(color = colors.text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!expanded && previewNames.isNotBlank()) {
                    BasicText(
                        text = previewNames,
                        style = typo.small.copy(color = colors.muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val listBtnShape = RoundedCornerShape(6.dp)
            Box(
                modifier = Modifier
                    .clip(listBtnShape)
                    .background(colors.surface.copy(alpha = 0.85f))
                    .border(1.dp, colors.border, listBtnShape)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    text = if (expanded) "收起列表" else "查看列表",
                    style = typo.small.copy(color = colors.text)
                )
            }
            val restartBtnShape = RoundedCornerShape(6.dp)
            Box(
                modifier = Modifier
                    .clip(restartBtnShape)
                    .background(colors.accent)
                    .clickable { onRestartNow() }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    text = "立即重启",
                    style = typo.small.copy(color = Color.White)
                )
            }
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.accent.copy(alpha = 0.20f))
            )
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                entries.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val opShape = RoundedCornerShape(4.dp)
                        Box(
                            modifier = Modifier
                                .clip(opShape)
                                .background(colors.accent.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            BasicText(
                                text = entry.operation().label,
                                style = typo.small.copy(color = colors.accent)
                            )
                        }
                        BasicText(
                            text = entry.pluginName(),
                            style = typo.body.copy(color = colors.text),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        BasicText(
                            text = entry.versionSummary(),
                            style = typo.small.copy(color = colors.muted),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
