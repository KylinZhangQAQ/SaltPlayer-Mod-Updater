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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import dev.saltupdater.core.solarterm.SolarTermCalculator
import dev.saltupdater.core.solarterm.SolarTermCatalog
import dev.saltupdater.core.solarterm.SolarTermDefinition
import dev.saltupdater.ui.Theme
import java.awt.Cursor
import java.awt.Window
import java.time.Clock
import java.time.format.DateTimeFormatter
import javax.swing.SwingUtilities

private val SolarTermHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
private val SOLAR_DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val SOLAR_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * Dedicated Compose window displaying all 24 traditional Chinese Solar Terms
 * grouped by Spring / Summer / Autumn / Winter, with real-time astronomically
 * computed Beijing-time dates, next occurrence, short intro, seasonal visual
 * swatch (automatically displaying future artwork when added), and manual preview.
 */
object ComposeSolarTermCatalogWindow {
    private const val WINDOW_KEY = "solar-term-catalog"

    @JvmStatic
    fun open(owner: Window?, theme: Theme, settings: Settings?): Window? {
        var opened: Window? = null
        val act = Runnable {
            val handle = ComposeWindowFactory.createOrFocus(
                key = WINDOW_KEY,
                title = "二十四节气 · 支持清单",
                owner = owner,
                theme = theme,
                width = 780,
                height = 650,
                minWidth = 660,
                minHeight = 520
            ) { h ->
                val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                SaltComposeTheme(state = themeState) {
                    SolarTermCatalogScreen(
                        handle = h,
                        theme = theme,
                        enabledSupplier = {
                            val s = settings
                            s == null || (s.easterEggsMasterEnabled && s.solarTermsEnabled)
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
private fun SolarTermCatalogScreen(
    handle: ComposeWindowHandle,
    theme: Theme,
    enabledSupplier: () -> Boolean
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val enabled = enabledSupplier()
    val allTerms = remember { SolarTermCatalog.all() }
    val beijingToday = remember { SolarTermCalculator.beijingToday(Clock.systemDefaultZone()) }
    var selectedSeason by remember { mutableStateOf<SolarTermDefinition.Season?>(null) }
    var seasonSwitchRevision by remember { mutableStateOf(0L) }

    LaunchedEffect(Unit) {
        FestivalArtworkLoader.preloadSolarTermThumbsAsync()
    }

    val visibleTerms = remember(selectedSeason, allTerms) {
        if (selectedSeason == null) allTerms
        else allTerms.filter { it.season() == selectedSeason }
    }
    val listState = rememberLazyListState()

    // Deterministic post-layout scroll-to-top on every effective season switch.
    LaunchedEffect(selectedSeason, seasonSwitchRevision) {
        if (seasonSwitchRevision > 0L) {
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
            title = "Salt Player 插件中心 · 二十四节气清单",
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
                        text = "中国二十四节气（共 ${allTerms.size} 个节气）",
                        style = typo.h2.copy(color = colors.text, fontWeight = FontWeight.Bold)
                    )
                    BasicText(
                        text = "基于太阳视黄经天文算法按北京时间（Asia/Shanghai）实时计算，每年每个节气仅自动弹出一次。",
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

            // Four-season filter tabs
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tabs = listOf(
                    null to "全部 (${allTerms.size})",
                    SolarTermDefinition.Season.SPRING to "春季 (6)",
                    SolarTermDefinition.Season.SUMMER to "夏季 (6)",
                    SolarTermDefinition.Season.AUTUMN to "秋季 (6)",
                    SolarTermDefinition.Season.WINTER to "冬季 (6)"
                )
                for ((season, label) in tabs) {
                    val active = selectedSeason == season
                    val shape = RoundedCornerShape(9.dp)
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(if (active) colors.accentSoft else colors.surfaceAlt)
                            .border(1.dp, if (active) colors.accentBlue else colors.border, shape)
                            .pointerHoverIcon(SolarTermHandCursor)
                            .clickable {
                                if (selectedSeason != season) {
                                    selectedSeason = season
                                    seasonSwitchRevision++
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
                items(items = visibleTerms, key = { it.solarTermId() }) { term ->
                    val palette = FestivalThemePalettes.forFestival(term.visualThemeId(), colors.dark)
                    val thisYearDt = remember(term, beijingToday) {
                        SolarTermCatalog.beijingDateTimeInYear(term, beijingToday.year)
                    }
                    val nextDate = remember(term, beijingToday) {
                        SolarTermCatalog.nextOccurrence(term, beijingToday)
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
                        // 16:9 offline solar-term artwork thumbnail (graceful seasonal gradient fallback if missing)
                        val thumbKey = "thumb:solarterm:${term.solarTermId()}"
                        val artPath = term.artworkResourcePath()
                        val hasBundledArt = remember(artPath) {
                            FestivalArtworkLoader.getCached(thumbKey) != null
                                || SolarTermCatalog::class.java.getResource(artPath) != null
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 104.dp, height = 58.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, colors.border.copy(alpha = 0.55f), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            FestivalArtworkBannerImage(
                                themeId = term.visualThemeId(),
                                contentDescription = term.chineseName(),
                                palette = palette,
                                resourcePath = artPath,
                                cacheKey = thumbKey,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (!hasBundledArt) {
                                BasicText(
                                    text = term.chineseName(),
                                    style = typo.small.copy(
                                        color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.92f),
                                        fontWeight = FontWeight.Bold
                                    )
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
                                    text = "${term.chineseName()} (${term.englishName()})",
                                    style = typo.bodyBold.copy(color = colors.text)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(palette.chipBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    BasicText(
                                        text = term.season().label,
                                        style = typo.meta.copy(color = palette.chipText, fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            BasicText(
                                text = buildString {
                                    if (thisYearDt != null) {
                                        append("${beijingToday.year} 年：${thisYearDt.format(SOLAR_DT_FMT)}（北京时间）")
                                    }
                                    if (nextDate != null) {
                                        append("  ·  下次触发：${nextDate.format(SOLAR_DATE_FMT)}")
                                    }
                                },
                                style = typo.meta.copy(color = colors.muted)
                            )
                            BasicText(
                                text = term.shortIntro(),
                                style = typo.meta.copy(color = colors.textFaint)
                            )
                        }

                        SaltButton(
                            text = "预览贺卡",
                            onClick = {
                                val targetDate = nextDate ?: beijingToday
                                val targetDt = SolarTermCatalog.beijingDateTimeInYear(term, targetDate.year)
                                ComposeFestivalCardDialog.showSolarTerm(
                                    owner = handle.window,
                                    theme = theme,
                                    solarTerm = term,
                                    beijingDate = targetDate,
                                    beijingDateTime = targetDt,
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
