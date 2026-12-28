package dev.saltupdater.ui.compose

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font as PlatformFont
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.saltupdater.core.ScrollSpeedSpec
import dev.saltupdater.core.Settings
import dev.saltupdater.ui.FontCatalog
import dev.saltupdater.ui.Theme
import java.awt.Color as AwtColor
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/** Converts AWT [AwtColor] directly to Compose [Color] without re-hardcoding hex values. */
fun AwtColor.toComposeColor(): Color = Color(red, green, blue, alpha)

@Immutable
data class ComposeColors(
    val dark: Boolean,
    val background: Color,
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val surfaceStrong: Color,
    val border: Color,
    val windowBorder: Color,
    val divider: Color,
    val text: Color,
    val textBody: Color,
    val muted: Color,
    val textFaint: Color,
    val accent: Color,
    val accentBlue: Color,
    val accentViolet: Color,
    val accentSoft: Color,
    val primaryFrom: Color,
    val primaryTo: Color,
    val selectedBg: Color,
    val selectedBorder: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val logInner: Color,
    val scroll: Color,
    val pillFill: Color,
    val pillFillHover: Color,
    val rowHover: Color
) {
    companion object {
        @JvmStatic
        fun fromSwingTheme(theme: Theme): ComposeColors = ComposeColors(
            dark = theme.dark,
            background = theme.background.toComposeColor(),
            bgTop = theme.bgTop.toComposeColor(),
            bgMid = theme.bgMid.toComposeColor(),
            bgBottom = theme.bgBottom.toComposeColor(),
            surface = theme.surface.toComposeColor(),
            surfaceAlt = theme.surfaceAlt.toComposeColor(),
            surfaceStrong = theme.surfaceStrong.toComposeColor(),
            border = theme.border.toComposeColor(),
            windowBorder = if (theme.dark) Color(0xFF353840) else Color(0xFFC5D0EB),
            divider = theme.divider.toComposeColor(),
            text = theme.text.toComposeColor(),
            textBody = theme.textBody.toComposeColor(),
            muted = theme.muted.toComposeColor(),
            textFaint = theme.textFaint.toComposeColor(),
            accent = theme.accent.toComposeColor(),
            accentBlue = theme.accentBlue.toComposeColor(),
            accentViolet = theme.accentViolet.toComposeColor(),
            accentSoft = theme.accentSoft.toComposeColor(),
            primaryFrom = theme.primaryFrom.toComposeColor(),
            primaryTo = theme.primaryTo.toComposeColor(),
            selectedBg = theme.selectedBg.toComposeColor(),
            selectedBorder = theme.selectedBorder.toComposeColor(),
            success = theme.success.toComposeColor(),
            warning = theme.warning.toComposeColor(),
            danger = theme.danger.toComposeColor(),
            logInner = theme.logInner.toComposeColor(),
            scroll = theme.scroll.toComposeColor(),
            pillFill = theme.pillFill.toComposeColor(),
            pillFillHover = theme.pillFillHover.toComposeColor(),
            rowHover = theme.rowHover.toComposeColor()
        )

        /** Pre-built dark palette matching Theme.java dark tokens (zero reg-query / font-load overhead). */
        private val DARK_PALETTE = ComposeColors(
            dark = true,
            background = Color(0xFF16171B),
            bgTop = Color(0xFF141221),
            bgMid = Color(0xFF1A1729),
            bgBottom = Color(0xFF1A1729),
            surface = Color(0xFF202127),
            surfaceAlt = Color(0xFF282A31),
            surfaceStrong = Color(0xFF201C2E),
            border = Color(0xFF353840),
            windowBorder = Color(0xFF353840),
            divider = Color(0xFF322C46),
            text = Color(0xFFECEDF0),
            textBody = Color(0xFFF2EFFA),
            muted = Color(0xFF9A9FAB),
            textFaint = Color(0xFFA8A3BF),
            accent = Color(0xFF6DA8FF),
            accentBlue = Color(0xFF8AA8FF),
            accentViolet = Color(0xFFC4A0FF),
            accentSoft = Color(0xFF2A3B58),
            primaryFrom = Color(0xFF778CFF),
            primaryTo = Color(0xFFBE8AFF),
            selectedBg = Color(0xFF2B2748),
            selectedBorder = Color(0xFF5C649E),
            success = Color(0xFF5CD68A),
            warning = Color(0xFFF2B84B),
            danger = Color(0xFFFF7A7A),
            logInner = Color(0xFF262138),
            scroll = Color(0xFF4A4560),
            pillFill = Color(0xE82A2638),
            pillFillHover = Color(0xF5332E44),
            rowHover = Color(0xFF242033)
        )

        /** Pre-built light palette matching Theme.java light tokens (zero reg-query / font-load overhead). */
        private val LIGHT_PALETTE = ComposeColors(
            dark = false,
            background = Color(0xFFF2EFFD),
            bgTop = Color(0xFFDFE9FD),
            bgMid = Color(0xFFF2EFFD),
            bgBottom = Color(0xFFF8F7FE),
            surface = Color(0xFFFCFCFE),
            surfaceAlt = Color(0xFFF1F2FC),
            surfaceStrong = Color(0xFFFEFDFE),
            border = Color(0xFFD6DCF0),
            windowBorder = Color(0xFFC5D0EB),
            divider = Color(0xFFE5E9F6),
            text = Color(0xFF262B45),
            textBody = Color(0xFF3C425F),
            muted = Color(0xFF6F7590),
            textFaint = Color(0xFF9AA0B8),
            accent = Color(0xFF4F7DFB),
            accentBlue = Color(0xFF4F7DFB),
            accentViolet = Color(0xFFA277FC),
            accentSoft = Color(0xFFDCE4FF),
            primaryFrom = Color(0xFF5C7CFD),
            primaryTo = Color(0xFFA277FC),
            selectedBg = Color(0xFFF0F2FE),
            selectedBorder = Color(0xFFB9C7FF),
            success = Color(0xFF0AB553),
            warning = Color(0xFFB46A00),
            danger = Color(0xFFE5484D),
            logInner = Color(0xFFF4F4FD),
            scroll = Color(0xFFD9DCF0),
            pillFill = Color(0xCDFFFFFF),
            pillFillHover = Color(0xF0FFFFFF),
            rowHover = Color(0xFFF8F8FE)
        )

        @JvmStatic
        fun lightFallback(): ComposeColors = LIGHT_PALETTE

        /** Returns the pre-built dark or light palette in O(1) with zero Theme/registry/font overhead. */
        @JvmStatic
        fun forDarkMode(dark: Boolean): ComposeColors = if (dark) DARK_PALETTE else LIGHT_PALETTE
    }
}

@Immutable
data class ComposeTypography(
    val fontScale: Int = 100,
    val fontFamilyName: String = "",
    val windowTitle: TextStyle,
    val heroTitle: TextStyle,
    val heroSubtitle: TextStyle,
    val detailTitle: TextStyle,
    val marketPreviewTitle: TextStyle,
    val rowTitle: TextStyle,
    val title: TextStyle,
    val h1: TextStyle,
    val h2: TextStyle,
    val h3: TextStyle,
    val h4: TextStyle,
    val h5: TextStyle,
    val h6: TextStyle,
    val tabLabel: TextStyle,
    val pillButton: TextStyle,
    val primaryButton: TextStyle,
    val filterChip: TextStyle,
    val status: TextStyle,
    val body: TextStyle,
    val bodyBold: TextStyle,
    val contentBody: TextStyle,
    val contentSecondary: TextStyle,
    val contentSummary: TextStyle,
    val changelogBody: TextStyle,
    val marketDescription: TextStyle,
    val small: TextStyle,
    val meta: TextStyle,
    val badge: TextStyle,
    val code: TextStyle,
    val button: TextStyle
) {
    companion object {
        @JvmStatic
        fun create(scale: Int = 100, colors: ComposeColors, fontFamily: FontFamily = FontFamily.Default, fontFamilyName: String = ""): ComposeTypography {
            val clamped = scale.coerceIn(85, 125)
            val s = clamped / 100f
            fun spScaled(base: Float) = (base * s).sp
            return ComposeTypography(
                fontScale = clamped,
                fontFamilyName = fontFamilyName,
                // Balanced mid-point typography hierarchy between early Compose and upscaled 1.8.1,
                // scaled smoothly across 85%..125%.
                windowTitle = TextStyle(fontSize = spScaled(15.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text),
                heroTitle = TextStyle(fontSize = spScaled(34f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(42f), color = colors.text),
                heroSubtitle = TextStyle(fontSize = spScaled(16.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(23f), color = colors.muted),
                detailTitle = TextStyle(fontSize = spScaled(24f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(30f), color = colors.text),
                marketPreviewTitle = TextStyle(fontSize = spScaled(19.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(26f), color = colors.text),
                rowTitle = TextStyle(fontSize = spScaled(17.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(23f), color = colors.text),
                title = TextStyle(fontSize = spScaled(16.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text),
                h1 = TextStyle(fontSize = spScaled(21f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(29f), color = colors.text),
                h2 = TextStyle(fontSize = spScaled(18f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(25f), color = colors.text),
                h3 = TextStyle(fontSize = spScaled(16f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(23f), color = colors.text),
                h4 = TextStyle(fontSize = spScaled(14.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(21f), color = colors.text),
                h5 = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.text),
                h6 = TextStyle(fontSize = spScaled(12.5f), fontWeight = FontWeight.SemiBold, fontFamily = fontFamily, lineHeight = spScaled(18f), color = colors.muted),
                tabLabel = TextStyle(fontSize = spScaled(14.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text),
                pillButton = TextStyle(fontSize = spScaled(14.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text),
                primaryButton = TextStyle(fontSize = spScaled(15f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = Color.White),
                filterChip = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text),
                status = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.muted),
                body = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.textBody),
                bodyBold = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.text),
                contentBody = TextStyle(fontSize = spScaled(14.5f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(22f), color = colors.textBody),
                contentSecondary = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.muted),
                contentSummary = TextStyle(fontSize = spScaled(14f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.muted),
                changelogBody = TextStyle(fontSize = spScaled(14.5f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(22f), color = colors.textBody),
                marketDescription = TextStyle(fontSize = spScaled(14f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, lineHeight = spScaled(20f), color = colors.muted),
                small = TextStyle(fontSize = spScaled(12.5f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(18f), color = colors.muted),
                meta = TextStyle(fontSize = spScaled(12f), fontWeight = FontWeight.Normal, fontFamily = fontFamily, lineHeight = spScaled(17f), color = colors.textFaint),
                badge = TextStyle(fontSize = spScaled(11f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.accent),
                code = TextStyle(fontSize = spScaled(12.5f), fontFamily = FontFamily.Monospace, lineHeight = spScaled(18.5f), color = colors.text),
                button = TextStyle(fontSize = spScaled(13.5f), fontWeight = FontWeight.Bold, fontFamily = fontFamily, color = colors.text)
            )
        }
    }

    /**
     * Unified Markdown reading typography shared across README reader, Market README preview,
     * Installed detail changelog, and Standalone detail changelog. Leaves global UI tokens untouched.
     */
    fun forMarkdownContent(): ComposeTypography {
        val s = fontScale / 100f
        fun spScaled(base: Float) = (base * s).sp
        return copy(
            h1 = h1.copy(fontSize = spScaled(20f), lineHeight = spScaled(28f)),
            h2 = h2.copy(fontSize = spScaled(17.5f), lineHeight = spScaled(25f)),
            h3 = h3.copy(fontSize = spScaled(16f), lineHeight = spScaled(23f)),
            h4 = h4.copy(fontSize = spScaled(15f), lineHeight = spScaled(21f)),
            h5 = h5.copy(fontSize = spScaled(14.5f), lineHeight = spScaled(20f)),
            h6 = h6.copy(fontSize = spScaled(13.5f), lineHeight = spScaled(19f)),
            body = contentBody,
            bodyBold = contentBody.copy(fontWeight = FontWeight.Bold, color = bodyBold.color),
            code = code.copy(fontSize = spScaled(13f), lineHeight = spScaled(20f))
        )
    }

    /** Backward-compatible alias delegating to [forMarkdownContent]. */
    fun forChangelogMarkdown(): ComposeTypography = forMarkdownContent()
}

/**
 * Stable content-identity keys isolating scroll states across plugin switches and content changes
 * without resetting scroll position during normal intra-plugin recomposition.
 */
object ContentScrollIdentity {
    @JvmStatic
    fun installedDetailKey(pluginId: String?, changelogVersion: String?): String =
        "installed-detail:${pluginId.orEmpty().trim()}:${changelogVersion.orEmpty().trim()}"

    @JvmStatic
    fun marketPreviewKey(itemKey: String?, repoSlug: String?): String =
        "market-preview:${itemKey.orEmpty().trim()}:${repoSlug.orEmpty().trim()}"

    @JvmStatic
    fun standaloneDetailKey(pluginId: String?): String =
        "standalone-detail:${pluginId.orEmpty().trim()}"

    @JvmStatic
    fun standaloneChangelogKey(pluginId: String?, changelogVersion: String?): String =
        "standalone-changelog:${pluginId.orEmpty().trim()}:${changelogVersion.orEmpty().trim()}"
}

@Immutable
data class ComposeDimensions(
    val titleBarHeight: Dp = 36.dp,
    val toolbarHeight: Dp = 56.dp,
    val footerHeight: Dp = 44.dp,
    val tocWidth: Dp = 236.dp,
    val maxReadingWidth: Dp = 820.dp,
    val cardRadius: Dp = 14.dp,
    val buttonRadius: Dp = 10.dp,
    val codeRadius: Dp = 10.dp,
    val spacingXs: Dp = 4.dp,
    val spacingSm: Dp = 8.dp,
    val spacingMd: Dp = 14.dp,
    val spacingLg: Dp = 20.dp
)

@Stable
class ComposeThemeState(
    initialColors: ComposeColors,
    initialFontScale: Int = 100,
    initialFontFamilyName: String = "",
    initialScrollSpeed: Int = 72,
    initialThemeMode: Settings.ThemeMode = Settings.ThemeMode.SYSTEM
) {
    private var cachedLight: ComposeColors = if (!initialColors.dark) initialColors else ComposeColors.forDarkMode(false)
    private var cachedDark: ComposeColors = if (initialColors.dark) initialColors else ComposeColors.forDarkMode(true)
    private var cachedLightTypo: ComposeTypography? = null
    private var cachedDarkTypo: ComposeTypography? = null

    var themeMode by mutableStateOf(initialThemeMode)
        private set
    var colors by mutableStateOf(initialColors)
        private set
    var fontScale by mutableStateOf(initialFontScale.coerceIn(85, 125))
        private set
    var fontFamilyName by mutableStateOf(normalizeFontName(initialFontFamilyName))
        private set
    var scrollSpeed by mutableStateOf(initialScrollSpeed.coerceIn(ScrollSpeedSpec.MIN_SPEED, ScrollSpeedSpec.MAX_SPEED))
        private set
    var typography by mutableStateOf(
        typographyFor(initialColors, initialFontScale.coerceIn(85, 125), normalizeFontName(initialFontFamilyName))
    )
        private set
    val dimensions: ComposeDimensions = ComposeDimensions()

    val effectiveDark: Boolean
        get() = colors.dark

    private fun typographyFor(targetColors: ComposeColors, scale: Int, famName: String): ComposeTypography {
        val existing = if (targetColors.dark) cachedDarkTypo else cachedLightTypo
        if (existing != null && existing.fontScale == scale && existing.fontFamilyName == famName) return existing
        val resolvedFamily = resolveComposeFontFamily(famName)
        val created = ComposeTypography.create(scale, targetColors, resolvedFamily, famName)
        if (targetColors.dark) cachedDarkTypo = created else cachedLightTypo = created
        return created
    }

    fun applySwingTheme(theme: Theme) {
        val nextColors = ComposeColors.fromSwingTheme(theme)
        val nextScale = theme.fontScale.coerceIn(85, 125)
        if (nextColors.dark) {
            cachedDark = nextColors
            cachedDarkTypo = null
        } else {
            cachedLight = nextColors
            cachedLightTypo = null
        }
        colors = nextColors
        fontScale = nextScale
        typography = typographyFor(nextColors, nextScale, fontFamilyName)
    }

    fun updateThemeMode(mode: Settings.ThemeMode) {
        val targetMode = mode ?: Settings.ThemeMode.SYSTEM
        themeMode = targetMode
        val targetDark = when (targetMode) {
            Settings.ThemeMode.DARK -> true
            Settings.ThemeMode.LIGHT -> false
            Settings.ThemeMode.SYSTEM -> Theme.detectSystemDark()
        }
        setDarkMode(targetDark)
        if (this === sharedInstance) {
            ensureSystemThemeWatcher()
        }
    }

    fun setDarkMode(dark: Boolean) {
        val nextColors = if (dark) cachedDark else cachedLight
        if (colors == nextColors) return
        colors = nextColors
        typography = typographyFor(nextColors, fontScale, fontFamilyName)
        if (this === sharedInstance) {
            ComposeWindowRegistry.syncBackdropForAll(dark)
        }
    }

    fun updateFontScale(scale: Int) {
        val nextScale = scale.coerceIn(85, 125)
        if (fontScale == nextScale) return
        cachedLightTypo = null
        cachedDarkTypo = null
        fontScale = nextScale
        typography = typographyFor(colors, nextScale, fontFamilyName)
    }

    fun updateFontFamily(familyName: String?) {
        val nextName = normalizeFontName(familyName)
        if (fontFamilyName == nextName) return
        cachedLightTypo = null
        cachedDarkTypo = null
        fontFamilyName = nextName
        typography = typographyFor(colors, fontScale, nextName)
    }

    fun updateScrollSpeed(speed: Int) {
        val next = speed.coerceIn(ScrollSpeedSpec.MIN_SPEED, ScrollSpeedSpec.MAX_SPEED)
        if (scrollSpeed == next) return
        scrollSpeed = next
        ScrollSpeedSpec.setSpeed(next)
    }

    companion object {
        @Volatile
        private var sharedInstance: ComposeThemeState? = null
        private val fontFamilyCache = ConcurrentHashMap<String, FontFamily>()
        @Volatile
        private var systemWatcher: ScheduledExecutorService? = null

        private fun normalizeFontName(raw: String?): String {
            return dev.saltupdater.ui.SettingsSnapshot.normalizeFontFamily(raw)
        }

        private fun resolveComposeFontFamily(familyName: String): FontFamily {
            val key = familyName.lowercase()
            fontFamilyCache[key]?.let { return it }
            val resolved = runCatching {
                if (familyName.isNotBlank()) {
                    val file = FontCatalog.findFontFile(familyName)
                    if (file != null && file.toFile().isFile) {
                        return@runCatching FontFamily(PlatformFont(file.toFile()))
                    }
                }
                FontFamily.Default
            }.getOrDefault(FontFamily.Default)
            fontFamilyCache[key] = resolved
            return resolved
        }

        private fun ensureSystemThemeWatcher() {
            if (systemWatcher != null) return
            synchronized(this) {
                if (systemWatcher != null) return
                val exec = Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "spw-compose-sys-theme").apply { isDaemon = true }
                }
                exec.scheduleWithFixedDelay({
                    try {
                        val inst = sharedInstance ?: return@scheduleWithFixedDelay
                        if (inst.themeMode != Settings.ThemeMode.SYSTEM) return@scheduleWithFixedDelay
                        if (ComposeWindowRegistry.activeCount() <= 0) return@scheduleWithFixedDelay
                        val sysDark = Theme.detectSystemDark()
                        if (inst.colors.dark != sysDark) {
                            SwingUtilities.invokeLater {
                                if (inst.themeMode == Settings.ThemeMode.SYSTEM) {
                                    inst.setDarkMode(sysDark)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }, 3, 3, TimeUnit.SECONDS)
                systemWatcher = exec
            }
        }

        @JvmStatic
        fun fromSwingTheme(theme: Theme): ComposeThemeState =
            ComposeThemeState(ComposeColors.fromSwingTheme(theme), theme.fontScale, theme.fontFamily ?: "")

        /**
         * Returns the process-wide shared [ComposeThemeState] so theme/font/scroll updates
         * from Settings synchronize across all open Compose windows in real time.
         */
        @JvmStatic
        fun shared(theme: Theme): ComposeThemeState {
            val existing = sharedInstance
            if (existing != null) return existing
            synchronized(this) {
                val again = sharedInstance
                if (again != null) return again
                val settings = dev.saltupdater.MainPlugin.get()?.settings()
                val mode = settings?.themeMode ?: Settings.ThemeMode.SYSTEM
                val fam = settings?.fontFamily ?: (theme.fontFamily ?: "")
                val scale = settings?.fontScale ?: theme.fontScale
                val spd = settings?.scrollSpeed ?: ScrollSpeedSpec.speed()
                val effDark = when (mode) {
                    Settings.ThemeMode.DARK -> true
                    Settings.ThemeMode.LIGHT -> false
                    Settings.ThemeMode.SYSTEM -> Theme.detectSystemDark()
                }
                val created = ComposeThemeState(
                    initialColors = ComposeColors.forDarkMode(effDark),
                    initialFontScale = scale,
                    initialFontFamilyName = fam,
                    initialScrollSpeed = spd,
                    initialThemeMode = mode
                )
                sharedInstance = created
                ensureSystemThemeWatcher()
                return created
            }
        }

        @JvmStatic
        fun applyGlobalTheme(dark: Boolean, fontScale: Int) {
            applyGlobalSettings(
                if (dark) Settings.ThemeMode.DARK else Settings.ThemeMode.LIGHT,
                sharedInstance?.fontFamilyName ?: "",
                fontScale,
                sharedInstance?.scrollSpeed ?: ScrollSpeedSpec.speed()
            )
        }

        @JvmStatic
        fun applyGlobalSettings(mode: Settings.ThemeMode, fontFamily: String, fontScale: Int, scrollSpeed: Int) {
            val targetMode = mode ?: Settings.ThemeMode.SYSTEM
            val effDark = when (targetMode) {
                Settings.ThemeMode.DARK -> true
                Settings.ThemeMode.LIGHT -> false
                Settings.ThemeMode.SYSTEM -> Theme.detectSystemDark()
            }
            val state = sharedInstance ?: synchronized(this) {
                sharedInstance ?: ComposeThemeState(
                    ComposeColors.forDarkMode(effDark),
                    fontScale,
                    fontFamily,
                    scrollSpeed,
                    targetMode
                ).also { sharedInstance = it }
            }
            state.updateThemeMode(targetMode)
            state.updateFontFamily(fontFamily)
            state.updateFontScale(fontScale)
            state.updateScrollSpeed(scrollSpeed)
            ensureSystemThemeWatcher()
        }
    }
}

val LocalSaltColors = compositionLocalOf { ComposeColors.lightFallback() }
val LocalSaltTypography = compositionLocalOf {
    val c = ComposeColors.lightFallback()
    ComposeTypography.create(100, c)
}
val LocalSaltScrollSpeed = compositionLocalOf { 72 }
val LocalSaltDimensions = staticCompositionLocalOf { ComposeDimensions() }

/**
 * Theme-aware high-contrast scrollbar style for dark and light modes.
 * Solves Compose Desktop's default near-invisible black-on-dark thumb while providing
 * comfortable 9dp grab width, rounded pill ends, and clear hover/drag highlight.
 */
@JvmName("saltScrollbarStyle")
fun saltScrollbarStyle(colors: ComposeColors): ScrollbarStyle = ScrollbarStyle(
    minimalHeight = 28.dp,
    thickness = 9.dp,
    shape = RoundedCornerShape(5.dp),
    hoverDurationMillis = 180,
    unhoverColor = if (colors.dark) Color(0x88B4B8D8) else Color(0x66586085),
    hoverColor = if (colors.dark) Color(0xD99FA8FF) else Color(0xCC4F7DFB)
)

@Composable
fun SaltComposeTheme(
    state: ComposeThemeState,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalSaltColors provides state.colors,
        LocalSaltTypography provides state.typography,
        LocalSaltScrollSpeed provides state.scrollSpeed,
        LocalSaltDimensions provides state.dimensions,
        LocalScrollbarStyle provides saltScrollbarStyle(state.colors),
        content = content
    )
}
