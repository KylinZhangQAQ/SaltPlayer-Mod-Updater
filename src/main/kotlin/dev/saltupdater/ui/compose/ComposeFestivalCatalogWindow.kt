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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.Settings
import dev.saltupdater.core.festival.FestivalCatalog
import dev.saltupdater.core.festival.FestivalDefinition
import dev.saltupdater.ui.Theme
import java.awt.Cursor
import java.awt.Window
import java.time.LocalDate
import javax.swing.SwingUtilities

private val CatalogHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Dedicated Compose window displaying the complete list of all 15 supported
 * festivals, their exact date rules (Gregorian / Lunar / Rule-based), next
 * occurrence date, visual theme preview, current enabled status, and an
 * on-demand "预览贺卡" preview action.
 */
object ComposeFestivalCatalogWindow {
    private const val WINDOW_KEY = "festival-catalog"

    @JvmStatic
    fun open(owner: Window?, theme: Theme, settings: Settings?): Window? {
        var opened: Window? = null
        val act = Runnable {
            val handle = ComposeWindowFactory.createOrFocus(
                key = WINDOW_KEY,
                title = "节日彩蛋 · 支持节日清单",
                owner = owner,
                theme = theme,
                width = 760,
                height = 640,
                minWidth = 640,
                minHeight = 520
            ) { h ->
                val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                SaltComposeTheme(state = themeState) {
                    FestivalCatalogScreen(
                        handle = h,
                        theme = theme,
                        enabledSupplier = {
                            val s = settings
                            s == null || (s.easterEggsMasterEnabled && s.festivalEasterEggsEnabled)
                        },
                        smallYearRegionSupplier = {
                            settings?.smallYearRegion ?: Settings.SmallYearRegion.SOUTHERN
                        }
                    )
                }
            }
            handle.focusWindow()
            opened = handle.window
        }
        if (SwingUtilities.isEventDispatchThread()) act.run() else SwingUtilities.invokeLater(act)
        return opened
    }
}

@Composable
private fun FestivalCatalogScreen(
    handle: ComposeWindowHandle,
    theme: Theme,
    enabledSupplier: () -> Boolean,
    smallYearRegionSupplier: () -> Settings.SmallYearRegion
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val enabled = enabledSupplier()
    val smallYearRegion = smallYearRegionSupplier()
    val allFestivals = remember { FestivalCatalog.all() }
    val today = remember { LocalDate.now() }
    var selectedCategory by remember { mutableStateOf<FestivalDefinition.Category?>(null) }
    var categorySwitchRevision by remember { mutableStateOf(0L) }

    // Warm all 15 festival artworks off-EDT as soon as catalog opens so clicking
    // any "预览贺卡" hits cache immediately on frame 0 with zero delay.
    LaunchedEffect(Unit) {
        FestivalArtworkLoader.preloadAllAsync()
    }

    val visibleFestivals = remember(selectedCategory, allFestivals) {
        if (selectedCategory == null) allFestivals
        else allFestivals.filter { it.category() == selectedCategory }
    }
    val listState = rememberLazyListState()

    // Deterministic post-layout scroll-to-top on every effective category switch.
    // Waiting one Compose frame via withFrameNanos ensures LazyColumn finishes
    // recomposing & key-anchoring the new category items before resetting to (0, 0).
    LaunchedEffect(selectedCategory, categorySwitchRevision) {
        if (categorySwitchRevision > 0L) {
            withFrameNanos { }
            listState.scrollToItem(0, 0)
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
                } else false
            }
    ) {
        ComposeWindowTitleBar(
            window = handle.window,
            title = "Salt Player 插件中心 · 节日彩蛋清单",
            onClose = { handle.close() }
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    BasicText(
                        text = "节日彩蛋支持清单（共 ${allFestivals.size} 个节日）",
                        style = typo.h2.copy(color = colors.text, fontWeight = FontWeight.Bold)
                    )
                    BasicText(
                        text = "所有节日均按节日当天离线精准计算（含除夕动态腊月天数与当前小年：${smallYearRegion.label}），每年每个节日仅自动弹出一次。",
                        style = typo.meta.copy(color = colors.muted)
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (enabled) colors.success.copy(alpha = 0.16f) else colors.surfaceAlt)
                        .border(
                            1.dp,
                            if (enabled) colors.success.copy(alpha = 0.35f) else colors.border,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    BasicText(
                        text = if (enabled) "自动祝福：已启用" else "自动祝福：已关闭（仍可手动预览）",
                        style = typo.meta.copy(
                            color = if (enabled) colors.success else colors.muted,
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Category filter pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tabs = listOf(
                    null to "全部 (${allFestivals.size})",
                    FestivalDefinition.Category.CHINESE_TRADITIONAL to "中国传统节日 (${allFestivals.count { it.category() == FestivalDefinition.Category.CHINESE_TRADITIONAL }})",
                    FestivalDefinition.Category.CHINESE_MODERN to "中国现代纪念日 (${allFestivals.count { it.category() == FestivalDefinition.Category.CHINESE_MODERN }})",
                    FestivalDefinition.Category.INTERNATIONAL to "国际及生活类节日 (${allFestivals.count { it.category() == FestivalDefinition.Category.INTERNATIONAL }})"
                )
                for ((cat, label) in tabs) {
                    val active = selectedCategory == cat
                    val shape = RoundedCornerShape(9.dp)
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(if (active) colors.accentSoft else colors.surfaceAlt)
                            .border(1.dp, if (active) colors.accentBlue else colors.border, shape)
                            .pointerHoverIcon(CatalogHandCursor)
                            .clickable {
                                if (selectedCategory != cat) {
                                    selectedCategory = cat
                                    categorySwitchRevision++
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        BasicText(
                            text = label,
                            style = typo.small.copy(
                                color = if (active) colors.accentBlue else colors.text,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 22.dp, end = 4.dp)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(end = 18.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items = visibleFestivals, key = { it.festivalId() }) { fest ->
                    val palette = FestivalThemePalettes.forFestival(fest.visualThemeId(), colors.dark)
                    val nextDate = remember(fest, today, smallYearRegion) {
                        FestivalCatalog.nextOccurrence(fest, today, smallYearRegion)
                    }
                    val ruleText = remember(fest, smallYearRegion) {
                        FestivalCatalog.effectiveRuleDisplayText(fest, smallYearRegion)
                    }
                    val cardShape = RoundedCornerShape(12.dp)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(colors.surfaceAlt)
                            .border(1.dp, colors.divider, cardShape)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // 16:9 offline artwork thumbnail keyed strictly by festivalId (graceful gradient fallback if missing)
                        val thumbKey = "thumb:festival:${fest.festivalId()}"
                        val artPath = fest.artworkResourcePath()
                        val hasBundledArt = remember(artPath) {
                            FestivalArtworkLoader.getCached(thumbKey) != null
                                || FestivalCatalog::class.java.getResource(artPath) != null
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 104.dp, height = 58.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, colors.border.copy(alpha = 0.6f), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            FestivalArtworkBannerImage(
                                themeId = fest.visualThemeId(),
                                contentDescription = fest.chineseName(),
                                palette = palette,
                                resourcePath = artPath,
                                cacheKey = thumbKey,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (!hasBundledArt) {
                                BasicText(
                                    text = fest.chineseName(),
                                    style = typo.meta.copy(
                                        color = Color.White.copy(alpha = 0.92f),
                                        fontWeight = FontWeight.Bold
                                    ),
                                    maxLines = 1
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                BasicText(
                                    text = if (fest.englishName().isNotBlank())
                                        "${fest.chineseName()} (${fest.englishName()})"
                                    else fest.chineseName(),
                                    style = typo.bodyBold.copy(color = colors.text)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(palette.chipBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    BasicText(
                                        text = fest.category().label,
                                        style = typo.meta.copy(color = palette.chipText, fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            BasicText(
                                text = "日期规则：$ruleText" +
                                        (if (nextDate != null) "  ·  下次触发：${nextDate.year}-${"%02d".format(nextDate.monthValue)}-${"%02d".format(nextDate.dayOfMonth)}" else ""),
                                style = typo.meta.copy(color = colors.muted)
                            )
                            BasicText(
                                text = fest.shortIntro(),
                                style = typo.meta.copy(
                                    color = colors.textFaint,
                                    lineHeight = typo.meta.fontSize * 1.45f
                                )
                            )
                        }

                        SaltButton(
                            text = "预览贺卡",
                            onClick = {
                                val previewDate = nextDate ?: today
                                ComposeFestivalCardDialog.show(
                                    owner = handle.window,
                                    theme = theme,
                                    festival = fest,
                                    date = previewDate,
                                    previewMode = true,
                                    onDismissed = null
                                )
                            }
                        )
                    }
                }
            }
            SaltAutoHideVerticalScrollbar(
                listState = listState,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            )
        }
    }
}
