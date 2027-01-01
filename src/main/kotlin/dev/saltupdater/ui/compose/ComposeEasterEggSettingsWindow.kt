package dev.saltupdater.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import dev.saltupdater.ui.SettingsController
import dev.saltupdater.ui.Theme
import java.awt.Cursor
import java.awt.Window
import javax.swing.SwingUtilities

private val EasterEggHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Unified Compose configuration window for Festival & 24 Solar Terms Easter Eggs.
 *
 * Structure:
 * 1. Top master switch ("启用节日与节气彩蛋") controlling the whole system.
 * 2. Festival Easter Eggs section: independent switch + 15-festival catalog/preview entry.
 * 3. 24 Solar Terms section: independent switch + 24-solar-term catalog/preview entry.
 *
 * Subscribes live to [SettingsController] so all three switches persist immediately
 * and remain 100% synchronized with [ComposeSettingsWindow] and runtime managers.
 */
object ComposeEasterEggSettingsWindow {
    private const val WINDOW_KEY = "easter-egg-settings"

    @JvmStatic
    fun open(owner: Window?, theme: Theme, controller: SettingsController): Window? {
        return open(owner, theme, controller, null)
    }

    @JvmStatic
    fun open(owner: Window?, theme: Theme, controller: SettingsController, onDispose: Runnable?): Window? {
        var opened: Window? = null
        val act = Runnable {
            val handle = ComposeWindowFactory.createOrFocus(
                key = WINDOW_KEY,
                title = "节日与节气彩蛋设置",
                owner = owner,
                theme = theme,
                width = 560,
                height = 532,
                minWidth = 500,
                minHeight = 480,
                onDispose = onDispose
            ) { h ->
                val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                SaltComposeTheme(state = themeState) {
                    EasterEggSettingsScreen(handle = h, controller = controller)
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
private fun EasterEggSettingsScreen(
    handle: ComposeWindowHandle,
    controller: SettingsController
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var state by remember(controller) { mutableStateOf(controller.state()) }

    DisposableEffect(controller) {
        val sub = controller.subscribe { s -> state = s }
        onDispose { sub.cancel() }
    }

    val snap = state.draft
    val masterOn = snap.easterEggsMasterEnabled
    val festivalOn = snap.festivalEasterEggsEnabled
    val solarOn = snap.solarTermsEnabled
    val smallYearRegion = snap.smallYearRegion ?: Settings.SmallYearRegion.SOUTHERN
    val scrollState = rememberScrollState()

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
            title = "Salt Player 插件中心 · 节日与节气彩蛋",
            onClose = { handle.close() }
        )

        // Scrollable middle content area so 110% / 125% font scaling and smaller window
        // sizes can always scroll smoothly to every card (including "二十四节气") while keeping
        // the title bar and bottom action bar fixed.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .saltScrollSpeed(scrollState)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
            // === 1. Top Master Switch ===
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = "节日与节气彩蛋",
                    style = typo.h2.copy(color = colors.text, fontWeight = FontWeight.Bold)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceAlt)
                        .border(1.dp, colors.divider, RoundedCornerShape(12.dp))
                        .pointerHoverIcon(EasterEggHandCursor)
                        .clickable { controller.setEasterEggsMasterEnabledImmediate(!masterOn) }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        BasicText(
                            text = "启用节日与节气彩蛋",
                            style = typo.bodyBold.copy(color = colors.text)
                        )
                        BasicText(
                            text = if (masterOn) {
                                "总开关已开启，按下方节日与节气各自开关自动展示专属祝福贺卡。"
                            } else {
                                "总开关已关闭，节日与二十四节气均不再自动弹出；仍可随时手动预览。"
                            },
                            style = typo.meta.copy(color = colors.textFaint)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText(
                            text = if (masterOn) "已启用" else "已关闭",
                            style = typo.meta.copy(
                                color = if (masterOn) colors.success else colors.muted,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        EasterEggSwitchPill(checked = masterOn)
                    }
                }
            }

            // Subtle divider between master section and sub-sections
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.divider)
            )

            // === 2. Festival Easter Eggs Section ===
            EasterEggSectionCard(
                sectionTitle = "节日彩蛋",
                switchLabel = "启用节日彩蛋",
                description = "覆盖除夕、春节、清明、中秋、圣诞等 35 个传统、现代与国际节日（含离线农历算法）。",
                checked = festivalOn,
                masterEnabled = masterOn,
                catalogButtonText = "查看全部 35 个节日",
                onToggle = { controller.setFestivalEasterEggsEnabledImmediate(!festivalOn) },
                onOpenCatalog = { controller.triggerOpenFestivalCatalog() },
                extraContent = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText(
                            text = "小年日期",
                            style = typo.small.copy(color = colors.text, fontWeight = FontWeight.Medium)
                        )
                        for (region in Settings.SmallYearRegion.values()) {
                            val selected = smallYearRegion == region
                            val chipShape = RoundedCornerShape(8.dp)
                            Box(
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(if (selected) colors.accentSoft else colors.surface)
                                    .border(1.dp, if (selected) colors.accentBlue else colors.border, chipShape)
                                    .pointerHoverIcon(EasterEggHandCursor)
                                    .clickable { controller.setSmallYearRegionImmediate(region) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                BasicText(
                                    text = region.label,
                                    style = typo.meta.copy(
                                        color = if (selected) colors.accentBlue else colors.text,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            )

            // === 3. 24 Solar Terms Section ===
            EasterEggSectionCard(
                sectionTitle = "二十四节气",
                switchLabel = "启用节气彩蛋",
                description = "覆盖立春至大寒全部 24 个节气，按太阳视黄经与北京时间精准匹配。",
                checked = solarOn,
                masterEnabled = masterOn,
                catalogButtonText = "查看全部 24 个节气",
                onToggle = { controller.setSolarTermsEnabledImmediate(!solarOn) },
                onOpenCatalog = { controller.triggerOpenSolarTermCatalog() }
            )
            }
            SaltAutoHideVerticalScrollbar(
                scrollState = scrollState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(end = 4.dp, top = 6.dp, bottom = 6.dp)
            )
        }

        // Bottom bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BasicText(
                text = when {
                    state.saveError.isNotBlank() -> state.saveError
                    state.saveNotice.isNotBlank() -> state.saveNotice
                    else -> "开关状态自动保存并实时生效"
                },
                style = typo.meta.copy(color = if (state.saveError.isNotBlank()) colors.danger else colors.textFaint)
            )
            SaltButton("关闭", onClick = { handle.close() })
        }
    }
}

@Composable
private fun EasterEggSectionCard(
    sectionTitle: String,
    switchLabel: String,
    description: String,
    checked: Boolean,
    masterEnabled: Boolean,
    catalogButtonText: String,
    onToggle: () -> Unit,
    onOpenCatalog: () -> Unit,
    extraContent: (@Composable () -> Unit)? = null
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceAlt)
            .border(1.dp, colors.divider, shape)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BasicText(
                text = sectionTitle,
                style = typo.bodyBold.copy(color = colors.text)
            )
            Row(
                modifier = Modifier
                    .alpha(if (masterEnabled) 1f else 0.62f)
                    .pointerHoverIcon(EasterEggHandCursor)
                    .clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BasicText(
                    text = switchLabel,
                    style = typo.small.copy(color = colors.text, fontWeight = FontWeight.Medium)
                )
                BasicText(
                    text = when {
                        !checked -> "已关闭"
                        !masterEnabled -> "总开关已暂停"
                        else -> "已启用"
                    },
                    style = typo.meta.copy(
                        color = if (checked && masterEnabled) colors.success else colors.muted
                    )
                )
                EasterEggSwitchPill(checked = checked)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BasicText(
                text = description,
                style = typo.meta.copy(color = colors.textFaint),
                modifier = Modifier.weight(1f).padding(end = 12.dp)
            )
            SaltButton(catalogButtonText, onClick = onOpenCatalog)
        }

        if (extraContent != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.divider.copy(alpha = 0.7f))
            )
            extraContent()
        }
    }
}

@Composable
private fun EasterEggSwitchPill(checked: Boolean) {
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
