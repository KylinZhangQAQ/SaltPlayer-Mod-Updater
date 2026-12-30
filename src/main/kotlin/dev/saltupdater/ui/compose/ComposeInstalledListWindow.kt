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
import dev.saltupdater.core.ModRow
import dev.saltupdater.ui.InstalledItemSnapshot
import dev.saltupdater.ui.InstalledListController
import dev.saltupdater.ui.InstalledListState
import dev.saltupdater.ui.Theme
import java.awt.Cursor
import java.awt.Window
import java.util.function.Consumer

private val InstalledHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Compose Desktop implementation of the Installed Plugins List window.
 */
object ComposeInstalledListWindow {
    private const val DEFAULT_WIDTH = 860
    private const val DEFAULT_HEIGHT = 640
    private const val WINDOW_KEY = "installed-plugins"

    @JvmStatic
    fun openWithController(
        owner: Window?,
        theme: Theme,
        controller: InstalledListController,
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
            title = "已安装插件",
            owner = owner,
            theme = theme,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            minWidth = 640,
            minHeight = 460,
            onDispose = Runnable { onClosed?.run() }
        ) { handle ->
            SaltComposeTheme(themeState) {
                InstalledListScreen(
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
private fun InstalledListScreen(
    handle: ComposeWindowHandle,
    themeState: ComposeThemeState,
    controller: InstalledListController,
    mediaByteCache: MediaByteCache?
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember { mutableStateOf(controller.state()) }
    val listState = rememberLazyListState()
    SaltSortScrollResetEffect(state.sortMode, listState)

    DisposableEffect(controller) {
        val sub = controller.subscribe(Consumer<InstalledListState> { next ->
            if (!handle.isDisposed()) state = next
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
            title = "Salt Player 插件中心 · 已安装插件",
            onClose = { handle.close() }
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = "已安装插件",
                    style = typo.h2.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold)
                )
                BasicText(
                    text = "共 ${state.totalInstalledCount} 个 · ${state.updatableCount} 个可更新",
                    style = typo.meta.copy(color = colors.textFaint),
                    modifier = Modifier.weight(1f)
                )
                SaltButton(text = "刷新", onClick = { controller.triggerRefreshAll() })
                SaltButton(text = "检查全部", primary = true, onClick = { controller.triggerCheckAll() })
                SaltButton(
                    text = if (colors.dark) "浅色" else "深色",
                    onClick = { themeState.setDarkMode(!colors.dark) }
                )
            }

            // Search box + sort toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (state.query.isEmpty()) {
                        BasicText("筛选已安装插件（名称、ID、作者）…", style = typo.body.copy(color = colors.textFaint))
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = { controller.setQuery(it) },
                        singleLine = true,
                        textStyle = typo.body.copy(color = colors.text),
                        cursorBrush = SolidColor(colors.accentBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                val nextSort = when (state.sortMode) {
                    "STATUS" -> "NAME"
                    "NAME" -> "CHECKED"
                    else -> "STATUS"
                }
                val sortLabel = when (state.sortMode) {
                    "NAME" -> "按名称"
                    "CHECKED" -> "最近检查"
                    else -> "按状态"
                }
                SaltButton(text = "排序：$sortLabel", onClick = { controller.setSortMode(nextSort) })
            }

            // Category chips matching InstalledListPanel.java
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (cat in listOf("全部", "功能增强", "界面美化", "下载工具", "歌词增强", "其他")) {
                    val selected = state.category == cat
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(if (selected) colors.accentSoft else colors.surfaceAlt)
                            .border(1.dp, if (selected) colors.accentBlue else colors.divider, shape)
                            .pointerHoverIcon(InstalledHandCursor)
                            .clickable { controller.setCategory(cat) }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    ) {
                        BasicText(
                            text = cat,
                            style = typo.meta.copy(
                                color = if (selected) colors.accentBlue else colors.text,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                            )
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            when {
                state.loading && state.items.isEmpty() -> SaltLoadingState("正在扫描已安装插件…")
                state.items.isEmpty() -> SaltEmptyState("没有找到匹配的已安装插件")
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        contentPadding = PaddingValues(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items = state.items, key = { it.pluginId }) { item ->
                            InstalledPluginRowCard(
                                item = item,
                                selected = item.pluginId == state.selectedPluginId,
                                mediaByteCache = mediaByteCache,
                                onSelect = { controller.selectPlugin(item.pluginId) },
                                onDetail = { controller.triggerOpenDetail(item.pluginId) },
                                onUpdate = { controller.triggerUpdate(item.pluginId) },
                                onUninstall = { controller.triggerUninstall(item.pluginId) }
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
private fun InstalledPluginRowCard(
    item: InstalledItemSnapshot,
    selected: Boolean,
    mediaByteCache: MediaByteCache?,
    onSelect: () -> Unit,
    onDetail: () -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)

    val statusColor = when (item.status) {
        ModRow.Status.UPDATE_AVAILABLE, ModRow.Status.DOWNLOADING, ModRow.Status.INSTALLING -> colors.accentBlue
        ModRow.Status.UP_TO_DATE, ModRow.Status.INSTALLED, ModRow.Status.DOWNLOADED -> colors.success
        ModRow.Status.ERROR -> colors.danger
        ModRow.Status.CANCELLED -> colors.warning
        else -> colors.muted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.surfaceAlt)
            .border(1.dp, if (selected) colors.accentBlue else colors.divider, shape)
            .pointerHoverIcon(InstalledHandCursor)
            .clickable(onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        InstalledAvatar(item.avatarUrl, item.avatarInitial, mediaByteCache)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = item.displayName,
                    style = typo.bodyBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                BasicText(
                    text = "v${item.installedVersion}",
                    style = typo.meta.copy(color = colors.textFaint),
                    maxLines = 1,
                    softWrap = false
                )
                BasicText(
                    text = if (item.downloading && item.downloadPercent >= 0)
                        "下载中 ${item.downloadPercent}%"
                    else item.statusLabel,
                    style = typo.meta.copy(color = statusColor, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    softWrap = false
                )
            }
            BasicText(
                text = "${item.pluginId}  ·  ${item.provider}  ·  ${if (item.enabled) "已启用" else "未启用"}",
                style = typo.meta.copy(color = colors.textFaint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.errorText.isNotBlank()) {
                BasicText(
                    text = insertSoftBreaksForDisplay(item.errorText),
                    style = typo.meta.copy(color = colors.danger),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (item.message.isNotBlank()) {
                BasicText(
                    text = insertSoftBreaksForDisplay(item.message),
                    style = typo.meta.copy(color = colors.muted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SaltButton(text = "详情", onClick = onDetail)
            if (item.hasUpdate || item.status == ModRow.Status.DOWNLOADED) {
                SaltButton(
                    text = if (item.status == ModRow.Status.DOWNLOADED) "安装" else "更新",
                    primary = true,
                    enabled = !item.downloading,
                    onClick = onUpdate
                )
            }
            SaltButton(text = "卸载", onClick = onUninstall)
        }
    }
}

@Composable
private fun InstalledAvatar(url: String, initial: String, mediaByteCache: MediaByteCache?) {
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
            .size(46.dp)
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
