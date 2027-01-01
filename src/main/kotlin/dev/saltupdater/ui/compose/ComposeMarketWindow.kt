package dev.saltupdater.ui.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.ui.MarketController
import dev.saltupdater.ui.MarketItemSnapshot
import dev.saltupdater.ui.MarketState
import dev.saltupdater.ui.Theme
import java.awt.Cursor
import java.awt.Window
import java.util.function.Consumer

private val MarketHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Compose Desktop implementation of the Plugin Market window.
 * Reuses [ComposeWindowFactory], [ComposeThemeState], [ComposeComponents],
 * [ComposeMediaLoader], and [MarketController].
 */
object ComposeMarketWindow {
    private const val DEFAULT_WIDTH = 940
    private const val DEFAULT_HEIGHT = 660
    private const val WINDOW_KEY = "plugin-market"

    @JvmStatic
    fun openWithController(
        owner: Window?,
        theme: Theme,
        controller: MarketController,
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
            title = "插件市场",
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 700,
            minHeight = 480,
            onDispose = Runnable { onClosed?.run() }
        ) { handle ->
            SaltComposeTheme(themeState) {
                MarketScreen(
                    handle = handle,
                    themeState = themeState,
                    controller = controller,
                    mediaByteCache = mediaByteCache
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarketScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: MarketController,
    mediaByteCache: MediaByteCache?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember { mutableStateOf(controller.state()) }
    var searchInput by remember { mutableStateOf(state.query) }
    var lastHandledSearchRevision by remember { mutableStateOf(state.searchRevision) }
    val latestState by rememberUpdatedState(state)
    val listState = rememberLazyListState()
    SaltSortScrollResetEffect(state.sortMode, listState)
    val submitSearch: () -> Unit = {
        controller.submitSearch(searchInput)
    }
    // Single-key LaunchedEffect(searchRevision) + snapshotFlow for deterministic post-layout scroll-to-top
    LaunchedEffect(state.searchRevision) {
        val targetRev = state.searchRevision
        if (targetRev <= lastHandledSearchRevision) return@LaunchedEffect
        snapshotFlow {
            val s = latestState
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

    DisposableEffect(controller) {
        val sub = controller.subscribe(Consumer<MarketState> { next ->
            if (!handle.isDisposed()) {
                state = next
            }
        })
        onDispose { sub.cancel() }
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
            title = "Salt Player 插件中心 · 插件市场",
            onClose = { handle.close() }
        )

        // Header + Search + Source filter
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    text = "插件市场",
                    style = typo.h2.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold)
                )
                Spacer(Modifier.width(12.dp))
                BasicText(
                    text = state.statusText,
                    style = typo.meta.copy(color = colors.textFaint),
                    modifier = Modifier.weight(1f)
                )
                SaltButton(
                    text = if (colors.dark) "浅色" else "深色",
                    onClick = { themeState.setDarkMode(!colors.dark) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (searchInput.isEmpty()) {
                        BasicText(
                            text = "搜索插件名称、作者、功能介绍…",
                            style = typo.body.copy(color = colors.textFaint)
                        )
                    }
                    BasicTextField(
                        value = searchInput,
                        onValueChange = { next ->
                            searchInput = next
                            controller.setQuery(next)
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
                SaltButton(text = "搜索", primary = true, onClick = submitSearch)
                MarketFilterPill("全部", state.sourceFilter == "ALL") { controller.setSourceFilter("ALL") }
                MarketFilterPill("GitHub", state.sourceFilter == "GITHUB") { controller.setSourceFilter("GITHUB") }
                MarketFilterPill("Steam", state.sourceFilter == "STEAM") { controller.setSourceFilter("STEAM") }
            }

            // Categories + Sort row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val cats = listOf(
                        "ALL" to "全部", "功能" to "功能增强", "界面" to "界面美化",
                        "下载" to "下载工具", "歌词" to "歌词增强", "其他" to "其他"
                    )
                    for ((key, label) in cats) {
                        MarketFilterPill(label, state.category == key) { controller.setCategory(key) }
                    }
                }
                Spacer(Modifier.width(8.dp))
                val nextSort = when (state.sortMode) {
                    "RECOMMENDED" -> "UPDATED"
                    "UPDATED" -> "NAME"
                    else -> "RECOMMENDED"
                }
                val sortLabel = when (state.sortMode) {
                    "STARS" -> "Star 最多"
                    "SUBSCRIPTIONS" -> "订阅最多"
                    "UPDATED" -> "最近更新"
                    "NAME" -> "按名称"
                    else -> "推荐排序"
                }
                SaltButton(text = "排序：$sortLabel", onClick = { controller.setSortMode(nextSort) })
            }

            if (state.errorText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.danger.copy(alpha = 0.08f))
                        .border(1.dp, colors.danger.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    BasicText(
                        text = insertSoftBreaksForDisplay(state.errorText),
                        style = typo.meta.copy(color = colors.danger)
                    )
                }
            }
        }

        // Main Market Results LazyColumn
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            when {
                state.loading && state.items.isEmpty() -> SaltLoadingState("正在搜索 GitHub 与 Steam 插件市场…")
                state.items.isEmpty() -> SaltEmptyState("没有找到匹配的插件")
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        contentPadding = PaddingValues(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items = state.items, key = { it.itemKey }) { item ->
                            MarketRowCard(
                                item = item,
                                selected = item.itemKey == state.selectedKey,
                                mediaByteCache = mediaByteCache,
                                onSelect = { controller.selectItem(item.itemKey) },
                                onPrimary = { controller.triggerPrimaryAction(item.itemKey) },
                                onInstallGitHub = { controller.triggerInstallFromGitHub(item.itemKey) },
                                onOpenSteam = { controller.triggerOpenSteam(item.itemKey) },
                                onFetchReleases = { controller.fetchReleasesForItem(item.itemKey) },
                                onInstallRelease = { rel -> controller.triggerInstallRelease(item.itemKey, rel) },
                                onDetail = { controller.triggerOpenDetail(item.itemKey) },
                                onReadme = { controller.triggerOpenReadme(item.itemKey) }
                            )
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
private fun MarketFilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.surfaceAlt)
            .border(1.dp, if (selected) colors.accentBlue else colors.divider, shape)
            .pointerHoverIcon(MarketHandCursor)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) {
        BasicText(
            text = label,
            style = typo.meta.copy(
                color = if (selected) colors.accentBlue else colors.text,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
            )
        )
    }
}

@Composable
private fun MarketRowCard(
    item: MarketItemSnapshot,
    selected: Boolean,
    mediaByteCache: MediaByteCache?,
    onSelect: () -> Unit,
    onPrimary: () -> Unit,
    onInstallGitHub: () -> Unit,
    onOpenSteam: () -> Unit,
    onFetchReleases: () -> java.util.concurrent.CompletableFuture<List<dev.saltupdater.core.ReleaseInfo>>,
    onInstallRelease: (dev.saltupdater.core.ReleaseInfo) -> Unit,
    onDetail: () -> Unit,
    onReadme: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.surfaceAlt)
            .border(1.dp, if (selected) colors.accentBlue else colors.divider, shape)
            .pointerHoverIcon(MarketHandCursor)
            .clickable(onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MarketAvatar(item.avatarUrl, item.avatarInitial, mediaByteCache)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = item.title,
                    style = typo.bodyBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                SaltBadgeChip(item.source.label)
                when (item.installStatus) {
                    MarketItemSnapshot.InstallStatus.INSTALLED_STARTED -> {
                        val instShape = RoundedCornerShape(6.dp)
                        Box(
                            modifier = Modifier
                                .clip(instShape)
                                .background(colors.success.copy(alpha = 0.14f))
                                .border(1.dp, colors.success.copy(alpha = 0.28f), instShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BasicText(
                                text = if (item.installedVersion.isNotBlank()) "已安装 · 已启用 v${item.installedVersion}" else "已安装 · 已启用",
                                style = typo.meta.copy(color = colors.success, fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED -> {
                        val instShape = RoundedCornerShape(6.dp)
                        Box(
                            modifier = Modifier
                                .clip(instShape)
                                .background(colors.warning.copy(alpha = 0.14f))
                                .border(1.dp, colors.warning.copy(alpha = 0.28f), instShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BasicText(
                                text = if (item.installedVersion.isNotBlank()) "已安装 · 未启用 v${item.installedVersion}" else "已安装 · 未启用",
                                style = typo.meta.copy(color = colors.warning, fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    MarketItemSnapshot.InstallStatus.FAILED -> {
                        val failShape = RoundedCornerShape(6.dp)
                        Box(
                            modifier = Modifier
                                .clip(failShape)
                                .background(colors.danger.copy(alpha = 0.14f))
                                .border(1.dp, colors.danger.copy(alpha = 0.28f), failShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BasicText(
                                text = if (item.installStatusDetail.isNotBlank()) "失败：${item.installStatusDetail}" else "安装失败",
                                style = typo.meta.copy(color = colors.danger, fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    MarketItemSnapshot.InstallStatus.NOT_INSTALLED -> Unit
                }
                if (item.downloading) {
                    SaltBadgeChip(if (item.downloadPercent >= 0) "下载中 ${item.downloadPercent}%" else "下载中")
                }
            }
            BasicText(
                text = insertSoftBreaksForDisplay(item.description),
                style = typo.contentSummary.copy(fontWeight = FontWeight.Normal, color = colors.muted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            BasicText(
                text = "${item.author}  ·  ${item.metricText}  ·  更新于 ${item.updatedText}",
                style = typo.meta.copy(color = colors.textFaint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.hasReadme) {
                SaltButton(text = "README", onClick = onReadme)
            }
            SaltButton(text = "详情", onClick = onDetail)
            if (item.hasLinkedGitHub()) {
                SaltButton(text = "Steam 打开", onClick = onOpenSteam)
            }
            val isGitHubInstallable = item.canInstallFromGitHub()
            val actionLabel = when {
                item.downloading -> "下载中"
                !isGitHubInstallable -> "Steam 打开"
                item.installStatus == MarketItemSnapshot.InstallStatus.FAILED -> "重试安装"
                item.installed -> "更新 / 重装"
                item.hasLinkedGitHub() -> "GitHub 安装"
                else -> "安装"
            }
            if (isGitHubInstallable) {
                SaltReleaseSplitButton(
                    identityKey = "market-win:${item.itemKey}",
                    text = actionLabel,
                    installedVersion = item.installedVersion,
                    onPrimaryClick = if (item.hasLinkedGitHub()) onInstallGitHub else onPrimary,
                    fetchReleases = onFetchReleases,
                    onSelectRelease = onInstallRelease,
                    primary = !item.downloading,
                    primaryEnabled = !item.downloading,
                    menuEnabled = !item.downloading,
                    modifier = Modifier.width(126.dp).height(34.dp),
                    arrowWidth = 28.dp
                )
            } else {
                SaltButton(
                    text = actionLabel,
                    primary = false,
                    enabled = !item.downloading,
                    onClick = onPrimary
                )
            }
        }
    }
}

@Composable
private fun MarketAvatar(url: String, initial: String, mediaByteCache: MediaByteCache?) {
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
            .size(48.dp)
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
            BasicText(
                text = initial.ifBlank { "?" },
                style = typo.h3.copy(color = Color.White, fontWeight = FontWeight.Bold)
            )
        }
    }
}
