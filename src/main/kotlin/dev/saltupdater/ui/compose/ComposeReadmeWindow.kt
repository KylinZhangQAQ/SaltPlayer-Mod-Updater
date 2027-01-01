package dev.saltupdater.ui.compose

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.DesktopUtil
import dev.saltupdater.core.HttpReadmeRepository
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.core.ReadmeRepository
import dev.saltupdater.core.Settings
import dev.saltupdater.ui.MarkdownDocument
import dev.saltupdater.ui.ReadmeController
import dev.saltupdater.ui.ReadmeState
import dev.saltupdater.ui.Theme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.awt.Cursor
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.StringSelection
import java.util.function.Consumer
import javax.swing.SwingUtilities

private val TocHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Pure, UI-agnostic Back/Forward target tracker synchronized with [ReadmeController]'s
 * back stack so multi-step navigation (README -> A -> B -> Back -> Back -> Forward)
 * never loses intermediate entries or duplicates targets.
 */
class ReadmeNavHistory {
    private val backTargets = ArrayDeque<MarkdownDocument.RepoDocTarget?>()
    private val forwardTargets = ArrayDeque<MarkdownDocument.RepoDocTarget>()
    private var currentTarget: MarkdownDocument.RepoDocTarget? = null

    fun canGoForward(): Boolean = forwardTargets.isNotEmpty()
    fun forwardSize(): Int = forwardTargets.size
    fun backDepth(): Int = backTargets.size

    fun onOpen(target: MarkdownDocument.RepoDocTarget, clearForward: Boolean) {
        if (clearForward) {
            forwardTargets.clear()
        }
        backTargets.addLast(currentTarget)
        currentTarget = target
    }

    /** Called after [ReadmeController.goBack] returns true. */
    fun onDidGoBack() {
        val leaving = currentTarget
        if (leaving != null) {
            forwardTargets.addLast(leaving)
        }
        currentTarget = if (backTargets.isNotEmpty()) backTargets.removeLast() else null
    }

    /** Pops the next forward target, or null if forward stack is empty. */
    fun popForward(): MarkdownDocument.RepoDocTarget? {
        return if (forwardTargets.isNotEmpty()) forwardTargets.removeLast() else null
    }

    fun reset() {
        backTargets.clear()
        forwardTargets.clear()
        currentTarget = null
    }
}

/**
 * Compose Desktop implementation of the standalone README reader window.
 *
 * Reuses 100% of existing pure-Java business infrastructure:
 * - [ReadmeController] + [ReadmeState] + [ReadmeRepository]
 * - [MarkdownDocument]
 * - [MediaByteCache] (UI-agnostic media byte cache)
 * - [Theme] color/fontScale tokens via [ComposeThemeState]
 */
object ComposeReadmeWindow {
    private const val DEFAULT_WIDTH = 1140
    private const val DEFAULT_HEIGHT = 760

    @JvmStatic
    fun openWithRepository(
        owner: Window?,
        theme: Theme,
        mediaByteCache: MediaByteCache,
        repository: ReadmeRepository,
        pluginName: String?,
        repoFullName: String?,
        repoHtmlUrl: String?,
        document: MarkdownDocument?,
        windowKeyOverride: String? = null,
        themeStateOverride: ComposeThemeState? = null
    ): ComposeWindowHandle {
        val safeName = pluginName?.takeIf { it.isNotBlank() } ?: "插件"
        val safeRepoUrl = repoHtmlUrl ?: ""
        val key = windowKeyOverride ?: "readme:${safeRepoUrl.ifBlank { safeName }}"
        val initialWebUrl = DesktopUtil.githubReadmeUrl(safeRepoUrl)
        return openDocumentInternal(
            owner = owner,
            theme = theme,
            mediaByteCache = mediaByteCache,
            repository = repository,
            pluginName = safeName,
            repoFullName = repoFullName ?: "",
            repoHtmlUrl = safeRepoUrl,
            document = document,
            documentLabel = "README",
            windowTitle = "$safeName — README",
            initialWebUrl = initialWebUrl,
            windowKey = key,
            loadRemoteIfNull = true,
            emptyFallbackText = "该插件未配置 GitHub 仓库地址，无法加载 README。",
            themeStateOverride = themeStateOverride
        )
    }

    /**
     * Opens an installed plugin's release notes / changelog in the exact same
     * standalone Markdown reader window used by Market README, with an isolated
     * window key namespace ("changelog:...") so README and Changelog readers
     * can coexist without interfering with each other.
     */
    @JvmStatic
    fun openChangelog(
        owner: Window?,
        theme: Theme,
        mediaByteCache: MediaByteCache,
        repository: ReadmeRepository,
        pluginId: String?,
        pluginName: String?,
        version: String?,
        repoFullName: String?,
        repoHtmlUrl: String?,
        releaseUrl: String?,
        changelogMarkdown: String?,
        windowKeyOverride: String? = null,
        themeStateOverride: ComposeThemeState? = null
    ): ComposeWindowHandle {
        val safeName = pluginName?.takeIf { it.isNotBlank() } ?: "插件"
        val safeId = pluginId?.takeIf { it.isNotBlank() } ?: safeName
        val safeVersion = version?.trim().orEmpty()
        val label = if (safeVersion.isNotBlank()) "更新日志 $safeVersion" else "更新日志"
        val key = windowKeyOverride ?: "changelog:$safeId"
        val safeRepoUrl = repoHtmlUrl ?: ""
        val webUrl = releaseUrl?.takeIf { it.isNotBlank() }
            ?: DesktopUtil.githubReadmeUrl(safeRepoUrl)
        val parsedDoc = if (changelogMarkdown != null && changelogMarkdown.isNotBlank()) {
            MarkdownDocument.parse(changelogMarkdown)
        } else {
            MarkdownDocument.parse("当前版本暂无更新日志内容。")
        }
        // If a changelog window for this plugin is already open, refresh its document
        // by closing the stale handle before opening so updated versions never show stale text.
        ComposeWindowRegistry.get(key)?.let { existing ->
            existing.close()
        }
        return openDocumentInternal(
            owner = owner,
            theme = theme,
            mediaByteCache = mediaByteCache,
            repository = repository,
            pluginName = safeName,
            repoFullName = repoFullName ?: "",
            repoHtmlUrl = safeRepoUrl,
            document = parsedDoc,
            documentLabel = label,
            windowTitle = "$safeName — $label",
            initialWebUrl = webUrl,
            windowKey = key,
            loadRemoteIfNull = false,
            emptyFallbackText = "当前版本暂无更新日志内容。",
            themeStateOverride = themeStateOverride
        )
    }

    private fun openDocumentInternal(
        owner: Window?,
        theme: Theme,
        mediaByteCache: MediaByteCache,
        repository: ReadmeRepository,
        pluginName: String,
        repoFullName: String,
        repoHtmlUrl: String,
        document: MarkdownDocument?,
        documentLabel: String,
        windowTitle: String,
        initialWebUrl: String,
        windowKey: String,
        loadRemoteIfNull: Boolean,
        emptyFallbackText: String,
        themeStateOverride: ComposeThemeState?
    ): ComposeWindowHandle {
        ComposeWindowRegistry.get(windowKey)?.let { existing ->
            existing.focusWindow()
            return existing
        }

        val controller = ReadmeController(repository, { action ->
            SwingUtilities.invokeLater(action)
        })
        if (document != null) {
            controller.setInitialDocument(document, repoHtmlUrl, initialWebUrl)
        } else if (loadRemoteIfNull && (repoFullName.isNotBlank() || repoHtmlUrl.isNotBlank())) {
            controller.loadRootReadme(repoFullName, repoHtmlUrl, initialWebUrl)
        } else {
            controller.setInitialDocument(MarkdownDocument.parse(emptyFallbackText), repoHtmlUrl, initialWebUrl)
        }

        val tokenManager = dev.saltupdater.MainPlugin.get()?.coordinator()?.tokenStateManager()
        val recoveryListener: Consumer<Long>? = if (loadRemoteIfNull && tokenManager != null) {
            val l = Consumer<Long> { _ -> controller.reloadIfError() }
            tokenManager.addRecoveryListener(l)
            l
        } else {
            null
        }

        val themeState = themeStateOverride ?: ComposeThemeState.shared(theme)

        return ComposeWindowFactory.createOrFocus(
            key = windowKey,
            title = windowTitle,
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 760,
            minHeight = 520,
            onDispose = Runnable {
                if (tokenManager != null && recoveryListener != null) {
                    tokenManager.removeRecoveryListener(recoveryListener)
                }
                controller.dispose()
            }
        ) { handle ->
            SaltComposeTheme(themeState) {
                ReadmeReaderScreen(
                    handle = handle,
                    themeState = themeState,
                    controller = controller,
                    mediaByteCache = mediaByteCache,
                    pluginName = pluginName,
                    repoFullName = repoFullName,
                    repoHtmlUrl = repoHtmlUrl,
                    documentLabel = documentLabel
                )
            }
        }
    }
}

@Composable
private fun ReadmeReaderScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: ReadmeController,
    mediaByteCache: MediaByteCache,
    pluginName: String,
    repoFullName: String,
    repoHtmlUrl: String,
    documentLabel: String = "README"
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    val uiScope = rememberCoroutineScope()

    var state by remember { mutableStateOf(controller.state()) }
    var lastFailedTarget by remember { mutableStateOf<MarkdownDocument.RepoDocTarget?>(null) }
    val navHistory = remember { ReadmeNavHistory() }
    var canGoForward by remember { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    var activeAnchorId by remember { mutableStateOf("") }

    // Subscribe to ReadmeController safely; unsubscribe on composition disposal
    DisposableEffect(controller) {
        val listener = Consumer<ReadmeState> { next ->
            if (!handle.isDisposed()) {
                state = next
            }
        }
        controller.addListener(listener)
        state = controller.state()
        onDispose {
            controller.removeListener(listener)
        }
    }

    val document = state.document()
    val blocks = remember(document) { document?.blocks() ?: emptyList() }
    val renderItems = remember(blocks, repoHtmlUrl) { groupMarkdownBlocksForRender(blocks, repoHtmlUrl) }
    val headings = remember(document) { document?.headings() ?: emptyList() }
    var lightboxImage by remember { mutableStateOf<Pair<String, String>?>(null) }
    val headingIndexMap = remember(renderItems) {
        val map = LinkedHashMap<String, Int>()
        renderItems.forEachIndexed { idx, item ->
            if (item is MarkdownRenderItem.Single) {
                val blk = item.block
                if (blk is MarkdownDocument.Heading && !blk.anchorId().isNullOrBlank()) {
                    map.putIfAbsent(blk.anchorId(), idx)
                }
            }
        }
        map
    }

    // Handle scroll restoration or target anchor jump when document changes
    LaunchedEffect(state.requestId(), state.status()) {
        if (state.status() == ReadmeState.Status.READY) {
            val anchor = state.targetAnchor().orEmpty()
            if (anchor.isNotBlank() && headingIndexMap.containsKey(anchor)) {
                val idx = headingIndexMap[anchor] ?: 0
                listState.scrollToItem(idx)
                activeAnchorId = anchor
            } else if (state.fromHistory()) {
                val restoredIdx = state.restoredScrollY().coerceIn(0, maxOf(0, renderItems.lastIndex))
                listState.scrollToItem(restoredIdx)
            } else {
                listState.scrollToItem(0)
                activeAnchorId = headings.firstOrNull()?.anchorId() ?: ""
            }
        }
    }

    // Bidirectional scroll-spy: track current heading as user scrolls
    LaunchedEffect(listState, renderItems) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { firstIdx ->
                var current = ""
                for (i in minOf(firstIdx, renderItems.lastIndex) downTo 0) {
                    val item = renderItems[i]
                    if (item is MarkdownRenderItem.Single) {
                        val b = item.block
                        if (b is MarkdownDocument.Heading && !b.anchorId().isNullOrBlank()) {
                            current = b.anchorId()
                            break
                        }
                    }
                }
                if (current.isEmpty() && headings.isNotEmpty()) {
                    current = headings.first().anchorId()
                }
                activeAnchorId = current
            }
    }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1800)
            copiedFeedback = false
        }
    }

    fun navigateToRepoDoc(target: MarkdownDocument.RepoDocTarget, clearForward: Boolean = true) {
        navHistory.onOpen(target, clearForward)
        canGoForward = navHistory.canGoForward()
        lastFailedTarget = target
        controller.openRepoDoc(target, listState.firstVisibleItemIndex)
    }

    fun handleBack() {
        if (controller.goBack()) {
            navHistory.onDidGoBack()
            canGoForward = navHistory.canGoForward()
        } else {
            handle.close()
        }
    }

    fun handleForward() {
        val next = navHistory.popForward()
        if (next != null) {
            navigateToRepoDoc(next, clearForward = false)
        } else {
            canGoForward = false
        }
    }

    fun handleLinkClick(rawHref: String) {
        val href = rawHref.trim()
        if (href.isEmpty()) return
        if (href.startsWith("#")) {
            val slug = MarkdownDocument.slugify(href.substring(1))
            val targetIdx = headingIndexMap[slug] ?: headingIndexMap[href.substring(1)]
            if (targetIdx != null) {
                uiScope.launch { listState.animateScrollToItem(targetIdx) }
            }
            return
        }
        if (MarkdownDocument.clickKindForLink(href) == MarkdownDocument.ClickKind.IMAGE) {
            val resolvedImage = MarkdownDocument.resolveImage(href, repoHtmlUrl)
            if (resolvedImage.isNotBlank()) {
                lightboxImage = resolvedImage to markdownImageLinkAlt(href)
            }
            return
        }
        val repoTarget = MarkdownDocument.resolveRepoMarkdown(href, repoHtmlUrl, state.docPath())
        if (repoTarget != null) {
            navigateToRepoDoc(repoTarget)
            return
        }
        val resolved = MarkdownDocument.resolveLink(href, repoHtmlUrl)
        if (MarkdownDocument.isSafeExternalUri(resolved)) {
            DesktopUtil.open(resolved)
        }
    }

    val currentWebUrl = state.webUrl().orEmpty().ifBlank { DesktopUtil.githubReadmeUrl(repoHtmlUrl) }
    val headerTitle = if (state.isRootReadme()) "$pluginName · $documentLabel" else "$pluginName · ${state.docPath()}"

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .border(1.dp, colors.windowBorder)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown) {
                    when {
                        evt.key == Key.Escape && lightboxImage != null -> { lightboxImage = null; true }
                        evt.key == Key.Escape -> { handleBack(); true }
                        evt.isAltPressed && evt.key == Key.DirectionLeft -> { handleBack(); true }
                        evt.isAltPressed && evt.key == Key.DirectionRight -> { handleForward(); true }
                        else -> false
                    }
                } else false
            }
    ) {
        // 1. Undecorated Window Title Bar
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · $pluginName",
            onClose = { handle.close() }
        )

        // 2. Top Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(dims.toolbarHeight)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SaltButton(
                text = if (state.canGoBack()) "← 返回上一页" else "← 返回",
                onClick = { handleBack() }
            )
            if (canGoForward) {
                SaltButton(text = "前进 →", onClick = { handleForward() })
            }
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = headerTitle,
                    style = typo.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (repoFullName.isNotBlank()) {
                    BasicText(
                        text = repoFullName,
                        style = typo.meta.copy(color = colors.muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            SaltButton(
                text = if (copiedFeedback) "已复制" else "复制链接",
                onClick = {
                    if (currentWebUrl.isNotBlank()) {
                        try {
                            Toolkit.getDefaultToolkit().systemClipboard
                                .setContents(StringSelection(currentWebUrl), null)
                            copiedFeedback = true
                        } catch (_: RuntimeException) {
                        }
                    }
                }
            )
            SaltButton(
                text = "在 GitHub 打开",
                primary = true,
                enabled = currentWebUrl.isNotBlank(),
                onClick = {
                    if (MarkdownDocument.isSafeExternalUri(currentWebUrl)) {
                        DesktopUtil.open(currentWebUrl)
                    }
                }
            )
        }

        // 3. Main Body: Left TOC + Centered Reading Area
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Left TOC card (shown when headings exist)
            if (headings.isNotEmpty()) {
                TocSidebar(
                    headings = headings,
                    activeAnchorId = activeAnchorId,
                    onSelectHeading = { anchorId ->
                        val idx = headingIndexMap[anchorId]
                        if (idx != null) {
                            activeAnchorId = anchorId
                            uiScope.launch { listState.animateScrollToItem(idx) }
                        }
                    },
                    modifier = Modifier.width(dims.tocWidth).fillMaxHeight()
                )
            }

            // Right Markdown reading card
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(dims.cardRadius))
                    .background(colors.surfaceStrong)
                    .border(1.dp, colors.border, RoundedCornerShape(dims.cardRadius))
            ) {
                when (state.status()) {
                    ReadmeState.Status.LOADING -> SaltLoadingState("正在加载 ${state.docPath()}…")
                    ReadmeState.Status.ERROR -> SaltErrorState(
                        title = "文档加载失败",
                        message = state.errorMessage().orEmpty().ifBlank { "无法读取该文档" },
                        onRetry = lastFailedTarget?.let { target -> { navigateToRepoDoc(target, clearForward = false) } },
                        onOpenExternal = currentWebUrl.takeIf { it.isNotBlank() }?.let { url ->
                            { if (MarkdownDocument.isSafeExternalUri(url)) DesktopUtil.open(url) }
                        }
                    )
                    else -> {
                        if (renderItems.isEmpty()) {
                            SaltEmptyState("暂无 README 内容")
                        } else {
                            MarkdownScrollBody(
                                renderItems = renderItems,
                                listState = listState,
                                repoHtmlUrl = repoHtmlUrl,
                                mediaByteCache = mediaByteCache,
                                onLinkClick = ::handleLinkClick,
                                onImageClick = { url, alt -> lightboxImage = url to alt }
                            )
                        }
                    }
                }
            }
        }

        // 4. Footer Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(dims.footerHeight)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val footerText = if (headings.isEmpty()) {
                "完整 README 阅读视图 · 支持滚轮平滑滚动与链接跳转"
            } else {
                "共 ${headings.size} 个章节 · 点击左侧目录可快速跳转"
            }
            BasicText(
                text = footerText,
                style = typo.meta.copy(color = colors.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            SaltButton(
                text = "回到顶部",
                onClick = {
                    uiScope.launch { listState.animateScrollToItem(0) }
                }
            )
        }
    }

    // Unified internal Markdown Image Lightbox Overlay
    val activeImg = lightboxImage
    if (activeImg != null) {
        SaltImageLightboxOverlay(
            imageUrl = activeImg.first,
            altText = activeImg.second,
            mediaByteCache = mediaByteCache,
            onDismiss = { lightboxImage = null }
        )
    }
    }
}

@Composable
private fun TocSidebar(
    headings: List<MarkdownDocument.Heading>,
    activeAnchorId: String,
    onSelectHeading: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    val tocListState = rememberLazyListState()
    val shape = RoundedCornerShape(dims.cardRadius)

    // Keep the active TOC heading visible inside the sidebar when scrolling long documents
    LaunchedEffect(activeAnchorId, headings) {
        if (activeAnchorId.isBlank()) return@LaunchedEffect
        val idx = headings.indexOfFirst { it.anchorId() == activeAnchorId }
        if (idx < 0) return@LaunchedEffect
        val visible = tocListState.layoutInfo.visibleItemsInfo
        val isVisible = visible.any { it.index == idx }
        if (!isVisible) {
            tocListState.animateScrollToItem(maxOf(0, idx - 2))
        }
    }

    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape)
            .padding(12.dp)
    ) {
        BasicText(
            text = "章节目录",
            style = typo.small.copy(fontWeight = FontWeight.SemiBold, color = colors.muted),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        )
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = tocListState,
                modifier = Modifier.fillMaxSize().padding(end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(headings, key = { idx, h -> "${h.anchorId()}_$idx" }) { _, heading ->
                    val isActive = heading.anchorId() == activeAnchorId && activeAnchorId.isNotBlank()
                    val indent = when (heading.level()) {
                        1 -> 8.dp
                        2 -> 18.dp
                        else -> 28.dp
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isActive) colors.selectedBg else colors.surface)
                            .pointerHoverIcon(TocHandCursor)
                            .clickable { onSelectHeading(heading.anchorId()) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (isActive) colors.accentBlue else colors.surface)
                        )
                        Spacer(Modifier.width(indent))
                        BasicText(
                            text = heading.plainText(),
                            style = typo.small.copy(
                                color = if (isActive) colors.accentBlue else colors.textBody,
                                fontWeight = if (isActive || heading.level() == 1) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(tocListState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            )
        }
    }
}

@Composable
private fun MarkdownScrollBody(
    renderItems: List<MarkdownRenderItem>,
    listState: LazyListState,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: (String, String) -> Unit
) {
    val dims = LocalSaltDimensions.current
    val typo = LocalSaltTypography.current
    val markdownTypo = remember(typo) { typo.forMarkdownContent() }
    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalSaltTypography provides markdownTypo) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().saltScrollSpeed(listState).padding(end = 10.dp),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(
                items = renderItems,
                key = { idx, item -> "${idx}_${item.javaClass.simpleName}" }
            ) { _, item ->
                Box(modifier = Modifier.fillMaxWidth().widthIn(max = dims.maxReadingWidth)) {
                    when (item) {
                        is MarkdownRenderItem.BadgeRow -> BadgeRowView(
                            badges = item.badges,
                            repoHtmlUrl = repoHtmlUrl,
                            mediaByteCache = mediaByteCache,
                            onImageClick = onImageClick
                        )
                        is MarkdownRenderItem.Single -> MarkdownBlockItem(
                            block = item.block,
                            repoHtmlUrl = repoHtmlUrl,
                            mediaByteCache = mediaByteCache,
                            onLinkClick = onLinkClick,
                            onImageClick = onImageClick
                        )
                    }
                }
            }
        }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 3.dp)
        )
    }
}
