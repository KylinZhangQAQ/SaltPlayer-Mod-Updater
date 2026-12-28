package dev.saltupdater.ui.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.festival.ChineseLunarCalendar
import dev.saltupdater.core.festival.FestivalCatalog
import dev.saltupdater.core.festival.FestivalDefinition
import dev.saltupdater.core.solarterm.SolarTermCatalog
import dev.saltupdater.core.solarterm.SolarTermDefinition
import dev.saltupdater.ui.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode as SkiaSamplingMode
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.Cursor
import java.awt.Window
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val ImmersiveHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

/**
 * Per-festival color palette tailored for both dark and light modes.
 */
data class FestivalVisualPalette(
    val bannerStart: Color,
    val bannerEnd: Color,
    val accent: Color,
    val secondary: Color,
    val chipBg: Color,
    val chipText: Color
)

object FestivalThemePalettes {
    @JvmStatic
    fun forFestival(themeId: String, dark: Boolean): FestivalVisualPalette = when (themeId) {
        "spring_festival" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF4A1016) else Color(0xFFC62828),
            bannerEnd = if (dark) Color(0xFF7A1C1C) else Color(0xFFE53935),
            accent = Color(0xFFFFD54F),
            secondary = Color(0xFFFF8A65),
            chipBg = if (dark) Color(0xFF5A1A1E) else Color(0xFFFFEBEE),
            chipText = if (dark) Color(0xFFFFD54F) else Color(0xFFC62828)
        )
        "lantern_festival" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF3E1828) else Color(0xFFD84315),
            bannerEnd = if (dark) Color(0xFF6B2832) else Color(0xFFFF7043),
            accent = Color(0xFFFFE082),
            secondary = Color(0xFFFFAB91),
            chipBg = if (dark) Color(0xFF4E232B) else Color(0xFFFBE9E7),
            chipText = if (dark) Color(0xFFFFE082) else Color(0xFFBF360C)
        )
        "dragon_boat" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF0E352A) else Color(0xFF1B7A5A),
            bannerEnd = if (dark) Color(0xFF185443) else Color(0xFF2E9E76),
            accent = Color(0xFFA7F3D0),
            secondary = Color(0xFFFDE68A),
            chipBg = if (dark) Color(0xFF143E32) else Color(0xFFE6F7F1),
            chipText = if (dark) Color(0xFF86EFAC) else Color(0xFF146C4E)
        )
        "qixi" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1B1948) else Color(0xFF3F3D9E),
            bannerEnd = if (dark) Color(0xFF3D246C) else Color(0xFF7B52C7),
            accent = Color(0xFFF9A8D4),
            secondary = Color(0xFFBFDBFE),
            chipBg = if (dark) Color(0xFF2D2152) else Color(0xFFF3E8FF),
            chipText = if (dark) Color(0xFFF9A8D4) else Color(0xFF6D28D9)
        )
        "mid_autumn" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF162044) else Color(0xFF253B7A),
            bannerEnd = if (dark) Color(0xFF253564) else Color(0xFF3B5998),
            accent = Color(0xFFFFE57F),
            secondary = Color(0xFFFDE68A),
            chipBg = if (dark) Color(0xFF233058) else Color(0xFFFEF9E7),
            chipText = if (dark) Color(0xFFFFE57F) else Color(0xFFB45309)
        )
        "double_ninth" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF432812) else Color(0xFFB45309),
            bannerEnd = if (dark) Color(0xFF6B3F1B) else Color(0xFFD97706),
            accent = Color(0xFFFDE047),
            secondary = Color(0xFFFDBA74),
            chipBg = if (dark) Color(0xFF4E3117) else Color(0xFFFFFBEB),
            chipText = if (dark) Color(0xFFFDE047) else Color(0xFFB45309)
        )
        "new_year" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1A1F4A) else Color(0xFF283593),
            bannerEnd = if (dark) Color(0xFF392B72) else Color(0xFF5C6BC0),
            accent = Color(0xFFFFD54F),
            secondary = Color(0xFF80DEEA),
            chipBg = if (dark) Color(0xFF292A5A) else Color(0xFFE8EAF6),
            chipText = if (dark) Color(0xFFFFD54F) else Color(0xFF283593)
        )
        "labor_day" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF183A2C) else Color(0xFF2E7D32),
            bannerEnd = if (dark) Color(0xFF2A583F) else Color(0xFF66BB6A),
            accent = Color(0xFFFFF176),
            secondary = Color(0xFFFFAB91),
            chipBg = if (dark) Color(0xFF1F4534) else Color(0xFFE8F5E9),
            chipText = if (dark) Color(0xFFA5D6A7) else Color(0xFF2E7D32)
        )
        "childrens_day" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1B3B5E) else Color(0xFF0288D1),
            bannerEnd = if (dark) Color(0xFF3B2D66) else Color(0xFF26C6DA),
            accent = Color(0xFFFFD54F),
            secondary = Color(0xFFFF80AB),
            chipBg = if (dark) Color(0xFF203E5E) else Color(0xFFE1F5FE),
            chipText = if (dark) Color(0xFF81D4FA) else Color(0xFF0277BD)
        )
        "national_day" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF561216) else Color(0xFFB71C1C),
            bannerEnd = if (dark) Color(0xFF881B20) else Color(0xFFD32F2F),
            accent = Color(0xFFFFD740),
            secondary = Color(0xFFFFAB40),
            chipBg = if (dark) Color(0xFF5E1B1F) else Color(0xFFFFEBEE),
            chipText = if (dark) Color(0xFFFFD740) else Color(0xFFB71C1C)
        )
        "valentines_day" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF4D1935) else Color(0xFFD81B60),
            bannerEnd = if (dark) Color(0xFF7A2450) else Color(0xFFF06292),
            accent = Color(0xFFFFCDD2),
            secondary = Color(0xFFFCE4EC),
            chipBg = if (dark) Color(0xFF591F3E) else Color(0xFFFCE4EC),
            chipText = if (dark) Color(0xFFF48FB1) else Color(0xFFC2185B)
        )
        "april_fools" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF3A245E) else Color(0xFF7B1FA2),
            bannerEnd = if (dark) Color(0xFF204B5A) else Color(0xFF00ACC1),
            accent = Color(0xFFFFEB3B),
            secondary = Color(0xFFFF80AB),
            chipBg = if (dark) Color(0xFF3D275C) else Color(0xFFF3E5F5),
            chipText = if (dark) Color(0xFFCE93D8) else Color(0xFF7B1FA2)
        )
        "halloween" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF23163B) else Color(0xFF4527A0),
            bannerEnd = if (dark) Color(0xFF4E2314) else Color(0xFFE65100),
            accent = Color(0xFFFFB74D),
            secondary = Color(0xFFCE93D8),
            chipBg = if (dark) Color(0xFF3A1E3D) else Color(0xFFFFF3E0),
            chipText = if (dark) Color(0xFFFFB74D) else Color(0xFFE65100)
        )
        "thanksgiving" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF4A2511) else Color(0xFFBF360C),
            bannerEnd = if (dark) Color(0xFF703B16) else Color(0xFFEF6C00),
            accent = Color(0xFFFFCC80),
            secondary = Color(0xFFFFAB40),
            chipBg = if (dark) Color(0xFF542C16) else Color(0xFFFFF3E0),
            chipText = if (dark) Color(0xFFFFCC80) else Color(0xFFBF360C)
        )
        "christmas" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF103426) else Color(0xFF1B5E20),
            bannerEnd = if (dark) Color(0xFF561820) else Color(0xFFC62828),
            accent = Color(0xFFFFE082),
            secondary = Color(0xFFFFFFFF),
            chipBg = if (dark) Color(0xFF193C2C) else Color(0xFFE8F5E9),
            chipText = if (dark) Color(0xFFA5D6A7) else Color(0xFF1B5E20)
        )
        // Subtle, refined seasonal placeholder palettes for the 24 Solar Terms
        "solar_spring" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF17352B) else Color(0xFF2E7D63),
            bannerEnd = if (dark) Color(0xFF285546) else Color(0xFF5CA98C),
            accent = Color(0xFFD8F3DC),
            secondary = Color(0xFFFFF3B0),
            chipBg = if (dark) Color(0xFF1C3F33) else Color(0xFFE6F6EE),
            chipText = if (dark) Color(0xFF95D5B2) else Color(0xFF1F6E52)
        )
        "solar_summer" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF142E47) else Color(0xFF256D99),
            bannerEnd = if (dark) Color(0xFF1F4B63) else Color(0xFF4798B8),
            accent = Color(0xFFBAE6FD),
            secondary = Color(0xFFFDE68A),
            chipBg = if (dark) Color(0xFF193852) else Color(0xFFE3F4FC),
            chipText = if (dark) Color(0xFF7DD3FC) else Color(0xFF1D5E87)
        )
        "solar_autumn" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF3F2618) else Color(0xFFA85426),
            bannerEnd = if (dark) Color(0xFF633A22) else Color(0xFFD48146),
            accent = Color(0xFFFDE68A),
            secondary = Color(0xFFFDBA74),
            chipBg = if (dark) Color(0xFF4A2C1B) else Color(0xFFFEF3E7),
            chipText = if (dark) Color(0xFFFCD34D) else Color(0xFF9A461B)
        )
        "solar_winter" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1A223A) else Color(0xFF394B75),
            bannerEnd = if (dark) Color(0xFF2B385C) else Color(0xFF5E73A3),
            accent = Color(0xFFE2E8F0),
            secondary = Color(0xFFBFDBFE),
            chipBg = if (dark) Color(0xFF232D4A) else Color(0xFFECF1FA),
            chipText = if (dark) Color(0xFFCBD5E1) else Color(0xFF334670)
        )
        // Refined placeholder palettes for newly added festivals (no bundled artwork yet)
        "festival_spring_gold" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF3B2A14) else Color(0xFFB8761A),
            bannerEnd = if (dark) Color(0xFF5A3F1B) else Color(0xFFD99A3B),
            accent = Color(0xFFFFE58F),
            secondary = Color(0xFFFDE68A),
            chipBg = if (dark) Color(0xFF473318) else Color(0xFFFFF8E1),
            chipText = if (dark) Color(0xFFFFE082) else Color(0xFF9A5B0B)
        )
        "festival_lantern_night" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1A1F38) else Color(0xFF2C365E),
            bannerEnd = if (dark) Color(0xFF2E3354) else Color(0xFF4B5585),
            accent = Color(0xFFFFE4A0),
            secondary = Color(0xFFCBD5E1),
            chipBg = if (dark) Color(0xFF252A47) else Color(0xFFEEF0FA),
            chipText = if (dark) Color(0xFFFFE4A0) else Color(0xFF394473)
        )
        "festival_winter_dusk" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF232634) else Color(0xFF474E68),
            bannerEnd = if (dark) Color(0xFF34384B) else Color(0xFF6B728E),
            accent = Color(0xFFE2E8F0),
            secondary = Color(0xFFCBD5E1),
            chipBg = if (dark) Color(0xFF2B2E3E) else Color(0xFFF1F2F7),
            chipText = if (dark) Color(0xFFCBD5E1) else Color(0xFF474E68)
        )
        "festival_warm_amber" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF422716) else Color(0xFFB4531A),
            bannerEnd = if (dark) Color(0xFF643B20) else Color(0xFFD97736),
            accent = Color(0xFFFFE0B2),
            secondary = Color(0xFFFFCC80),
            chipBg = if (dark) Color(0xFF4D2E1A) else Color(0xFFFFF3E6),
            chipText = if (dark) Color(0xFFFFCC80) else Color(0xFF9C4212)
        )
        "festival_festive_red" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF4B151A) else Color(0xFFB71C1C),
            bannerEnd = if (dark) Color(0xFF732127) else Color(0xFFD93838),
            accent = Color(0xFFFFD54F),
            secondary = Color(0xFFFFAB91),
            chipBg = if (dark) Color(0xFF571B20) else Color(0xFFFFEBEE),
            chipText = if (dark) Color(0xFFFFD54F) else Color(0xFFB71C1C)
        )
        "festival_rose_bloom" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF4A1D36) else Color(0xFFC23B72),
            bannerEnd = if (dark) Color(0xFF6E2B4E) else Color(0xFFE06D97),
            accent = Color(0xFFFFD6E5),
            secondary = Color(0xFFFCE4EC),
            chipBg = if (dark) Color(0xFF54223D) else Color(0xFFFCE8F0),
            chipText = if (dark) Color(0xFFF8BBD0) else Color(0xFFAD2960)
        )
        // Solemn, restrained palette for National Memorial Day (国家公祭日)
        "memorial_solemn" -> FestivalVisualPalette(
            bannerStart = if (dark) Color(0xFF1A1D24) else Color(0xFF2F3542),
            bannerEnd = if (dark) Color(0xFF262A34) else Color(0xFF444C5E),
            accent = Color(0xFFD1D5DB),
            secondary = Color(0xFF9CA3AF),
            chipBg = if (dark) Color(0xFF252932) else Color(0xFFECEEF2),
            chipText = if (dark) Color(0xFFD1D5DB) else Color(0xFF374151)
        )
        else -> FestivalVisualPalette(
            bannerStart = Color(0xFF3F51B5),
            bannerEnd = Color(0xFF7E57C2),
            accent = Color(0xFFFFD54F),
            secondary = Color(0xFFB3E5FC),
            chipBg = if (dark) Color(0xFF2A284A) else Color(0xFFEDE7F6),
            chipText = if (dark) Color(0xFFB39DDB) else Color(0xFF4527A0)
        )
    }
}

/**
 * Offline classpath loader + bounded LRU memory cache + priority off-EDT preloader for all
 * bundled 16:9 WebP festival (35 festivals / 37 artworks) and solar-term (24) illustrations.
 *
 * Performance & memory design:
 * - Single-stage native Skia decode (libwebp) + direct Skia MITCHELL downscale into a
 *   target-sized raster Surface — ZERO Java2D ImageIO, ZERO intermediate BufferedImage,
 *   ZERO JPEG re-encoding.
 * - Separate high-priority [previewExecutor] (2 threads) for interactive card previews and
 *   low-priority [bulkPreloadExecutor] (1 thread) for catalog thumbnail pre-warming so
 *   clicking "预览贺卡" is NEVER queued behind a 35-item bulk thumbnail scan.
 * - In-flight request deduplication prevents concurrent recompositions or rapid clicks from
 *   reading/decoding the same classpath resource more than once.
 * - Bounded LRU caches (max 16 cards @ 960px + max 64 thumbnails @ 240px) keep total heap
 *   well within Salt Player's -Xmx512M budget.
 */
object FestivalArtworkLoader {
    const val CARD_MAX_WIDTH = 960
    const val THUMB_MAX_WIDTH = 240
    private const val MAX_CARD_CACHE = 16
    private const val MAX_THUMB_CACHE = 64

    private val cardCacheLock = Any()
    private val cardCache = object : LinkedHashMap<String, ImageBitmap>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
            return size > MAX_CARD_CACHE
        }
    }

    private val thumbCacheLock = Any()
    private val thumbCache = object : LinkedHashMap<String, ImageBitmap>(72, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
            return size > MAX_THUMB_CACHE
        }
    }

    private val inFlight = ConcurrentHashMap<String, CompletableFuture<ImageBitmap?>>()
    private val decodeCountCounter = AtomicLong(0L)
    private val previewThreadSeq = AtomicInteger(0)

    private val previewExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "saltupdater-art-preview-" + previewThreadSeq.incrementAndGet()).apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    private val bulkPreloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "saltupdater-art-preload").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    private fun isThumbKey(cacheKey: String): Boolean = cacheKey.startsWith("thumb:")

    @JvmStatic
    fun getCached(cacheKey: String): ImageBitmap? {
        return if (isThumbKey(cacheKey)) {
            synchronized(thumbCacheLock) { thumbCache[cacheKey] }
        } else {
            synchronized(cardCacheLock) { cardCache[cacheKey] }
        }
    }

    private fun putCached(cacheKey: String, bitmap: ImageBitmap): ImageBitmap {
        return if (isThumbKey(cacheKey)) {
            synchronized(thumbCacheLock) {
                thumbCache[cacheKey] ?: bitmap.also { thumbCache[cacheKey] = it }
            }
        } else {
            synchronized(cardCacheLock) {
                cardCache[cacheKey] ?: bitmap.also { cardCache[cacheKey] = it }
            }
        }
    }

    @JvmStatic
    fun cardCacheSize(): Int = synchronized(cardCacheLock) { cardCache.size }

    @JvmStatic
    fun thumbCacheSize(): Int = synchronized(thumbCacheLock) { thumbCache.size }

    @JvmStatic
    fun totalDecodeCount(): Long = decodeCountCounter.get()

    @JvmStatic
    fun clearCaches() {
        synchronized(cardCacheLock) { cardCache.clear() }
        synchronized(thumbCacheLock) { thumbCache.clear() }
    }

    @JvmStatic
    fun loadBitmap(festivalId: String): ImageBitmap? {
        val def = FestivalCatalog.findById(festivalId)
        val path = def?.artworkResourcePath() ?: "/dev/saltupdater/festivals/$festivalId.webp"
        return loadResourceBitmap(path, "festival:$festivalId", CARD_MAX_WIDTH)
    }

    /**
     * Loads and caches an offline artwork resource by explicit classpath path
     * (e.g. {@code /dev/saltupdater/solarterms/lichun.webp}). Returns {@code null}
     * quietly when the resource is missing or unreadable, enabling clean fallback.
     */
    @JvmStatic
    fun loadResourceBitmap(resourcePath: String, cacheKey: String): ImageBitmap? {
        val maxW = if (isThumbKey(cacheKey)) THUMB_MAX_WIDTH else CARD_MAX_WIDTH
        return loadResourceBitmap(resourcePath, cacheKey, maxW)
    }

    @JvmStatic
    fun loadResourceBitmap(resourcePath: String, cacheKey: String, maxDecodeWidth: Int): ImageBitmap? {
        getCached(cacheKey)?.let { return it }
        val dedupKey = "$cacheKey@$maxDecodeWidth"
        val created = CompletableFuture<ImageBitmap?>()
        val existing = inFlight.putIfAbsent(dedupKey, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (_: Throwable) {
                null
            }
        }
        return try {
            val stream = FestivalCatalog::class.java.getResourceAsStream(resourcePath)
            if (stream == null) {
                created.complete(null)
                null
            } else {
                val bytes = stream.use { it.readBytes() }
                if (bytes.isEmpty()) {
                    created.complete(null)
                    null
                } else {
                    val bmp = decodeScaledBitmap(bytes, maxDecodeWidth)
                    val stored = if (bmp != null) putCached(cacheKey, bmp) else null
                    created.complete(stored)
                    stored
                }
            }
        } catch (_: Throwable) {
            created.complete(null)
            null
        } finally {
            inFlight.remove(dedupKey, created)
        }
    }

    /**
     * Loads [primaryPath] and automatically falls back through [fallbackPaths] if the primary
     * resource is missing or fails to decode (e.g. dual-artwork festivals).
     */
    @JvmStatic
    fun loadResourceBitmapWithFallback(
        primaryPath: String,
        fallbackPaths: List<String>,
        cacheKey: String,
        maxDecodeWidth: Int = CARD_MAX_WIDTH
    ): ImageBitmap? {
        loadResourceBitmap(primaryPath, cacheKey, maxDecodeWidth)?.let { return it }
        for (altPath in fallbackPaths) {
            val altKey = "$cacheKey:fallback:$altPath"
            loadResourceBitmap(altPath, altKey, maxDecodeWidth)?.let { return it }
        }
        return null
    }

    /**
     * Pure native Skia decode + single-pass MITCHELL downscale (zero Java2D ImageIO,
     * zero JPEG re-encode, full native WebP/JPEG/PNG support).
     */
    private fun decodeScaledBitmap(bytes: ByteArray, maxDecodeWidth: Int): ImageBitmap? {
        decodeCountCounter.incrementAndGet()
        val src = SkiaImage.makeFromEncoded(bytes)
        val sw = src.width
        val sh = src.height
        if (sw <= 0 || sh <= 0) {
            src.close()
            return null
        }
        if (maxDecodeWidth <= 0 || sw <= maxDecodeWidth) {
            return try {
                src.toComposeImageBitmap()
            } finally {
                src.close()
            }
        }
        val tw = maxDecodeWidth
        val th = maxOf(1, (sh.toLong() * tw / sw).toInt())
        val surface = SkiaSurface.makeRasterN32Premul(tw, th)
        try {
            surface.canvas.drawImageRect(
                src,
                SkiaRect.makeWH(sw.toFloat(), sh.toFloat()),
                SkiaRect.makeWH(tw.toFloat(), th.toFloat()),
                SkiaSamplingMode.MITCHELL,
                null,
                true
            )
            val snap = surface.makeImageSnapshot()
            return try {
                snap.toComposeImageBitmap()
            } finally {
                snap.close()
            }
        } finally {
            surface.close()
            src.close()
        }
    }

    /**
     * Ensures [festivalId] is decoded off-EDT on the high-priority preview pool before
     * delivering it to [onReady].
     */
    @JvmStatic
    fun preloadAsync(festivalId: String, onReady: (ImageBitmap?) -> Unit) {
        val def = FestivalCatalog.findById(festivalId)
        val path = def?.artworkResourcePath() ?: "/dev/saltupdater/festivals/$festivalId.webp"
        preloadResourceAsync(path, "festival:$festivalId", onReady)
    }

    @JvmStatic
    fun preloadResourceAsync(resourcePath: String, cacheKey: String, onReady: (ImageBitmap?) -> Unit) {
        preloadResourceWithFallbackAsync(resourcePath, emptyList(), cacheKey, onReady)
    }

    @JvmStatic
    fun preloadResourceWithFallbackAsync(
        resourcePath: String,
        fallbackPaths: List<String>,
        cacheKey: String,
        onReady: (ImageBitmap?) -> Unit
    ) {
        val cached = getCached(cacheKey)
        if (cached != null) {
            onReady(cached)
            return
        }
        previewExecutor.execute {
            val decoded = loadResourceBitmapWithFallback(resourcePath, fallbackPaths, cacheKey, CARD_MAX_WIDTH)
            onReady(decoded)
        }
    }

    /** Warms compact 240px thumbnails for all 35 festivals on the low-priority preload thread. */
    @JvmStatic
    fun preloadAllAsync() {
        bulkPreloadExecutor.execute {
            for (def in FestivalCatalog.all()) {
                val key = "thumb:festival:${def.festivalId()}"
                if (getCached(key) == null) {
                    loadResourceBitmap(def.artworkResourcePath(), key, THUMB_MAX_WIDTH)
                }
            }
        }
    }

    /** Warms compact 240px thumbnails for all 24 solar terms on the low-priority preload thread. */
    @JvmStatic
    fun preloadSolarTermThumbsAsync() {
        bulkPreloadExecutor.execute {
            for (term in SolarTermCatalog.all()) {
                val key = "thumb:solarterm:${term.solarTermId()}"
                if (getCached(key) == null) {
                    loadResourceBitmap(term.artworkResourcePath(), key, THUMB_MAX_WIDTH)
                }
            }
        }
    }
}

/**
 * Reusable offline festival/solar-term artwork banner image.
 * When [preloadedBitmap] is supplied (as in [ComposeFestivalCardDialog]), renders
 * on frame 0 with zero placeholder flash and zero EDT decoding.
 * When omitted (as in catalog thumbnails), reads from cache or decodes off-EDT.
 */
@Composable
fun FestivalArtworkBannerImage(
    themeId: String,
    contentDescription: String,
    palette: FestivalVisualPalette,
    modifier: Modifier = Modifier,
    preloadedBitmap: ImageBitmap? = null,
    resourcePath: String = "/dev/saltupdater/festivals/$themeId.webp",
    cacheKey: String = themeId
) {
    var bitmap by remember(cacheKey, preloadedBitmap) {
        mutableStateOf(preloadedBitmap ?: FestivalArtworkLoader.getCached(cacheKey))
    }
    if (bitmap == null) {
        LaunchedEffect(resourcePath, cacheKey) {
            bitmap = withContext(Dispatchers.IO) {
                FestivalArtworkLoader.loadResourceBitmap(resourcePath, cacheKey)
            }
        }
    }
    Box(
        modifier = modifier.background(Brush.linearGradient(listOf(palette.bannerStart, palette.bannerEnd)))
    ) {
        val ready = bitmap
        if (ready != null) {
            Image(
                bitmap = ready,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

internal data class GreetingCardDisplayModel(
    val titleChinese: String,
    val titleEnglish: String,
    val dateBadge: String,
    val greetingTitle: String,
    val greetingBody: String,
    val footerMeta: String,
    val paletteId: String,
    val animationId: String,
    val artworkResourcePath: String,
    val fallbackResourcePaths: List<String> = emptyList(),
    val artworkCacheKey: String,
    val closeButtonLabel: String? = null
)

/**
 * Immersive borderless Compose Festival & Solar Term Greeting Card dialog:
 * - Pre-decodes artwork off-EDT BEFORE showing the window so frame 0 is 100% complete
 *   (no blank window, no fade/scale expansion inside an opaque frame, no placeholder swap).
 * - Full-bleed edge-to-edge top illustration (or calm seasonal gradient placeholder when
 *   artwork is not yet bundled) with no separate title bar strip, native Win32 drag
 *   directly on the header, and a floating translucent top-right close button.
 * - Restrained per-theme ambient micro-animations that stop immediately on window dispose.
 */
object ComposeFestivalCardDialog {
    private const val WINDOW_KEY = "festival-greeting-card"
    const val DEFAULT_WIDTH = 500
    const val DEFAULT_HEIGHT = 484
    const val MIN_WIDTH = 460
    const val MIN_HEIGHT = 445
    const val MAX_WIDTH = 719
    const val MAX_HEIGHT = 696
    const val DESIGN_ASPECT_RATIO = DEFAULT_WIDTH.toDouble() / DEFAULT_HEIGHT.toDouble()
    private val BEIJING_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * Pure proportional resize calculator for the greeting card window.
     * Keeps window width/height coordinated along [DESIGN_ASPECT_RATIO] and strictly
     * bounded within [MIN_WIDTH..MAX_WIDTH] x [MIN_HEIGHT..MAX_HEIGHT].
     */
    @JvmStatic
    fun computeProportionalWindowSize(
        newWidth: Int,
        newHeight: Int,
        prevWidth: Int,
        prevHeight: Int
    ): java.awt.Dimension {
        val dw = kotlin.math.abs(newWidth - prevWidth)
        val dh = kotlin.math.abs(newHeight - prevHeight)
        var targetW: Int
        var targetH: Int
        if (dw >= dh) {
            targetW = newWidth.coerceIn(MIN_WIDTH, MAX_WIDTH)
            targetH = kotlin.math.round(targetW / DESIGN_ASPECT_RATIO).toInt().coerceIn(MIN_HEIGHT, MAX_HEIGHT)
            targetW = kotlin.math.round(targetH * DESIGN_ASPECT_RATIO).toInt().coerceIn(MIN_WIDTH, MAX_WIDTH)
        } else {
            targetH = newHeight.coerceIn(MIN_HEIGHT, MAX_HEIGHT)
            targetW = kotlin.math.round(targetH * DESIGN_ASPECT_RATIO).toInt().coerceIn(MIN_WIDTH, MAX_WIDTH)
            targetH = kotlin.math.round(targetW / DESIGN_ASPECT_RATIO).toInt().coerceIn(MIN_HEIGHT, MAX_HEIGHT)
        }
        return java.awt.Dimension(targetW, targetH)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @JvmStatic
    fun show(
        owner: Window?,
        theme: Theme,
        festival: FestivalDefinition,
        date: LocalDate,
        previewMode: Boolean,
        onDismissed: Runnable?
    ): Boolean {
        val lunarText = ChineseLunarCalendar.fromGregorian(date)?.displayText() ?: ""
        val isLunarBased = festival.dateType() == FestivalDefinition.DateType.LUNAR
                || festival.dateType() == FestivalDefinition.DateType.LUNAR_YEAR_EVE
                || festival.dateType() == FestivalDefinition.DateType.LUNAR_SMALL_YEAR
        val dateBadge = buildString {
            append("${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日")
            if (isLunarBased && lunarText.isNotBlank()) {
                append(" · ").append(lunarText)
            }
        }
        // Select artwork ONCE per greeting-card session (dual-artwork festivals such as
        // spring_festival and mid_autumn pick randomly across _1/_2 with equal priority;
        // once selected, the image remains 100% stable across recompositions/repaints).
        val selectedPath = festival.selectArtworkResourcePath(null)
        val fallbackPaths = festival.fallbackArtworkResourcePaths(selectedPath)
        val model = GreetingCardDisplayModel(
            titleChinese = festival.chineseName(),
            titleEnglish = festival.englishName(),
            dateBadge = dateBadge,
            greetingTitle = festival.greetingTitle(),
            greetingBody = festival.greetingBody(),
            footerMeta = festival.category().label + " · " + festival.ruleDisplayText(),
            paletteId = festival.visualThemeId(),
            animationId = festival.animationThemeId(),
            artworkResourcePath = selectedPath,
            fallbackResourcePaths = fallbackPaths,
            artworkCacheKey = "festival:${festival.festivalId()}:$selectedPath",
            closeButtonLabel = if (festival.festivalId() == "national_memorial_day") "铭记于心" else null
        )
        val windowKey = if (previewMode) "$WINDOW_KEY:preview:${festival.festivalId()}" else WINDOW_KEY
        return showModel(owner, theme, model, windowKey, "${festival.chineseName()} · 节日祝福", previewMode, onDismissed)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @JvmStatic
    fun showSolarTerm(
        owner: Window?,
        theme: Theme,
        solarTerm: SolarTermDefinition,
        beijingDate: LocalDate,
        beijingDateTime: ZonedDateTime?,
        previewMode: Boolean,
        onDismissed: Runnable?
    ): Boolean {
        val timePart = beijingDateTime?.let { " · 北京时间 ${it.format(BEIJING_TIME_FMT)}" } ?: ""
        val dateBadge = "${beijingDate.year} 年 ${beijingDate.monthValue} 月 ${beijingDate.dayOfMonth} 日$timePart"
        val model = GreetingCardDisplayModel(
            titleChinese = solarTerm.chineseName(),
            titleEnglish = solarTerm.englishName(),
            dateBadge = dateBadge,
            greetingTitle = solarTerm.greetingTitle(),
            greetingBody = solarTerm.greetingBody(),
            footerMeta = "二十四节气 · ${solarTerm.season().label} · ${solarTerm.ruleDisplayText()}",
            paletteId = solarTerm.visualThemeId(),
            animationId = solarTerm.animationThemeId(),
            artworkResourcePath = solarTerm.artworkResourcePath(),
            artworkCacheKey = "solarterm:${solarTerm.solarTermId()}"
        )
        val windowKey = if (previewMode) "$WINDOW_KEY:preview:solarterm:${solarTerm.solarTermId()}" else WINDOW_KEY
        return showModel(owner, theme, model, windowKey, "${solarTerm.chineseName()} · 二十四节气", previewMode, onDismissed)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun showModel(
        owner: Window?,
        theme: Theme,
        model: GreetingCardDisplayModel,
        windowKey: String,
        windowTitle: String,
        previewMode: Boolean,
        onDismissed: Runnable?
    ): Boolean {
        val dismissedOnce = AtomicBoolean(false)
        val notifyDismiss = Runnable {
            if (dismissedOnce.compareAndSet(false, true)) {
                onDismissed?.run()
            }
        }

        ComposeWindowRegistry.get(windowKey)?.let { existing ->
            existing.focusWindow()
            return true
        }

        FestivalArtworkLoader.preloadResourceWithFallbackAsync(
            model.artworkResourcePath,
            model.fallbackResourcePaths,
            model.artworkCacheKey
        ) { preloadedBitmap ->
            val openAction = Runnable {
                try {
                    val handle = ComposeWindowFactory.createOrFocus(
                        key = windowKey,
                        title = windowTitle,
                        owner = owner,
                        theme = theme,
                        width = DEFAULT_WIDTH,
                        height = DEFAULT_HEIGHT,
                        minWidth = MIN_WIDTH,
                        minHeight = MIN_HEIGHT,
                        onDispose = notifyDismiss
                    ) { h ->
                        val themeState = remember(theme) { ComposeThemeState.shared(theme) }
                        SaltComposeTheme(state = themeState) {
                            FestivalGreetingCardContent(
                                handle = h,
                                model = model,
                                preloadedBitmap = preloadedBitmap,
                                previewMode = previewMode,
                                onClose = {
                                    h.close()
                                    notifyDismiss.run()
                                }
                            )
                        }
                    }
                    handle.window.maximumSize = java.awt.Dimension(MAX_WIDTH, MAX_HEIGHT)
                    Win32AspectRatioResizeHook.install(
                        handle = handle,
                        aspectRatio = DESIGN_ASPECT_RATIO,
                        minWidthLogical = MIN_WIDTH,
                        minHeightLogical = MIN_HEIGHT,
                        maxWidthLogical = MAX_WIDTH,
                        maxHeightLogical = MAX_HEIGHT
                    )
                    // Keep greeting card at normal desktop z-order so other apps can cover it
                    // naturally and it never steals focus or feels like a topmost popup.
                    handle.window.isAlwaysOnTop = false
                    val darkNow = try {
                        ComposeThemeState.shared(theme).colors.dark
                    } catch (_: RuntimeException) {
                        theme.dark
                    }
                    val cardBg = if (darkNow) java.awt.Color(0x20, 0x21, 0x27) else java.awt.Color(0xFC, 0xFC, 0xFE)
                    ComposeWindowFactory.applyOpaqueBackdrop(handle.window, cardBg)
                    NativeWindowStyle.applyImmersiveCardBorder(handle.window, dark = darkNow)
                    try {
                        handle.window.renderImmediately()
                    } catch (_: Throwable) {
                    }
                    handle.focusWindow()
                } catch (_: Throwable) {
                    notifyDismiss.run()
                }
            }
            if (SwingUtilities.isEventDispatchThread()) {
                openAction.run()
            } else {
                SwingUtilities.invokeLater(openAction)
            }
        }
        return true
    }
}

@Composable
private fun FestivalGreetingCardContent(
    handle: ComposeWindowHandle,
    model: GreetingCardDisplayModel,
    preloadedBitmap: ImageBitmap?,
    previewMode: Boolean,
    onClose: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val palette = FestivalThemePalettes.forFestival(model.paletteId, colors.dark)

    // Keep native DWM border & AWT backdrop synchronized whenever theme toggles live
    LaunchedEffect(colors.dark) {
        val cardBg = if (colors.dark) java.awt.Color(0x20, 0x21, 0x27) else java.awt.Color(0xFC, 0xFC, 0xFE)
        ComposeWindowFactory.applyOpaqueBackdrop(handle.window, cardBg)
        NativeWindowStyle.applyImmersiveCardBorder(handle.window, dark = colors.dark)
    }

    // Three-zone adaptive layout:
    // 1) Top artwork banner: exact 16:9 ratio capped at 56% of window height (never pushes body/footer off-screen).
    // 2) Middle greeting body: weight(1f) + verticalScroll + auto-hide scrollbar for 100%/110%/125% font scales.
    // 3) Bottom action bar: permanently pinned footer metadata + close button.
    val bodyScroll = rememberScrollState()
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .onPreviewKeyEvent { evt ->
                if (evt.type == KeyEventType.KeyDown && (evt.key == Key.Escape || evt.key == Key.Enter)) {
                    onClose()
                    true
                } else false
            }
    ) {
        val idealBannerHeight = maxWidth * (9f / 16f)
        val maxAllowedBannerHeight = (maxHeight * 0.56f).coerceAtLeast(160.dp)
        val bannerHeight = minOf(idealBannerHeight, maxAllowedBannerHeight)

        Column(modifier = Modifier.fillMaxSize()) {
            // Zone 1: Immersive full-bleed top artwork banner (16:9 ContentScale.Crop, height-capped)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bannerHeight)
                    .festivalCardDraggable(handle.window)
            ) {
            FestivalArtworkBannerImage(
                themeId = model.paletteId,
                contentDescription = model.titleChinese,
                palette = palette,
                preloadedBitmap = preloadedBitmap,
                resourcePath = model.artworkResourcePath,
                cacheKey = model.artworkCacheKey,
                modifier = Modifier.fillMaxSize()
            )
            FestivalAmbientOverlayCanvas(
                themeId = model.animationId,
                palette = palette,
                modifier = Modifier.fillMaxSize()
            )
            // Subtle top-right corner vignette so the floating close button remains crisp on bright skies,
            // plus smooth bottom readability scrim for white date/title typography.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.14f),
                            0.24f to Color.Transparent,
                            0.50f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.68f)
                        )
                    )
            )

            // Floating translucent close button integrated into top-right of the artwork
            ImmersiveCardCloseButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp)
            )

            // Date badge + title nestled cleanly in the lower-left of the artwork
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 22.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.36f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        BasicText(
                            text = model.dateBadge,
                            style = typo.meta.copy(
                                color = Color.White.copy(alpha = 0.96f),
                                fontWeight = FontWeight.Medium
                            )
                        )
                    }
                    if (previewMode) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.36f))
                                .border(0.8.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            BasicText(
                                text = "预览模式",
                                style = typo.meta.copy(
                                    color = palette.accent,
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                    }
                }
                BasicText(
                    text = if (model.titleEnglish.isNotBlank())
                        "${model.titleChinese}  ·  ${model.titleEnglish}"
                    else model.titleChinese,
                    style = typo.h2.copy(color = Color.White, fontWeight = FontWeight.Bold)
                )
            }
        }

            // Zone 2: Scrollable middle greeting content (adapts to 100%/110%/125% font scale)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .saltScrollSpeed(bodyScroll)
                        .verticalScroll(bodyScroll)
                        .padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BasicText(
                        text = model.greetingTitle,
                        style = typo.h3.copy(color = colors.text, fontWeight = FontWeight.Bold)
                    )
                    BasicText(
                        text = model.greetingBody,
                        style = typo.body.copy(color = colors.textBody)
                    )
                }
                SaltAutoHideVerticalScrollbar(
                    scrollState = bodyScroll,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(end = 4.dp, top = 6.dp, bottom = 6.dp)
                )
            }

            // Zone 3: Permanently visible bottom action bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicText(
                    text = model.footerMeta,
                    style = typo.meta.copy(color = colors.textFaint),
                    modifier = Modifier.weight(1f)
                )
                SaltButton(
                    text = if (previewMode) "关闭预览" else (model.closeButtonLabel ?: "收下祝福"),
                    primary = true,
                    onClick = onClose
                )
            }
        }
    }
}

/**
 * Translucent circular floating close button overlaid on the top-right corner
 * of the immersive festival artwork. High-contrast white vector glyph over a
 * frosted dark pill ensures clarity on both bright and dark illustrations in
 * either light or dark app themes.
 */
@Composable
private fun ImmersiveCardCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()

    val bgColor = when {
        pressed -> Color.Black.copy(alpha = 0.68f)
        hovered -> Color.Black.copy(alpha = 0.54f)
        else -> Color.Black.copy(alpha = 0.34f)
    }
    val borderColor = when {
        hovered || pressed -> Color.White.copy(alpha = 0.42f)
        else -> Color.White.copy(alpha = 0.22f)
    }

    Box(
        modifier = modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, borderColor, CircleShape)
            .hoverable(interactionSource)
            .pointerHoverIcon(ImmersiveHandCursor)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(10.dp)) {
            val sw = 1.55.dp.toPx()
            val pad = 0.5.dp.toPx()
            val w = size.width
            val h = size.height
            drawLine(
                color = Color.White.copy(alpha = if (hovered || pressed) 1.0f else 0.92f),
                start = Offset(pad, pad),
                end = Offset(w - pad, h - pad),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White.copy(alpha = if (hovered || pressed) 1.0f else 0.92f),
                start = Offset(w - pad, pad),
                end = Offset(pad, h - pad),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * Attaches smooth Win32 native drag (3px threshold, with AWT fallback) to the immersive
 * festival artwork header without affecting any other Compose window.
 */
@Composable
private fun Modifier.festivalCardDraggable(window: JFrame): Modifier {
    return this.nativeWindowDragArea(window = window, dragThresholdPx = 3.0f, onDoubleTap = null)
}

/**
 * Restrained, translucent ambient overlay tailored to each of the 15 festivals.
 * Complements the bundled illustration with subtle drifting motes, snowfall,
 * starlight twinkle, or warm bokeh without obscuring the artwork.
 * Uses a single [rememberInfiniteTransition] scoped to this composable so
 * animation stops immediately when the dialog closes.
 */
@Composable
fun FestivalAmbientOverlayCanvas(
    themeId: String,
    palette: FestivalVisualPalette,
    modifier: Modifier = Modifier,
    animated: Boolean = true
) {
    val phase = if (animated) {
        val inf = rememberInfiniteTransition()
        val v by inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 6400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            )
        )
        v
    } else {
        0.25f
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val wave = sin(phase * 2.0 * PI).toFloat()
        val pulse = 0.5f + 0.5f * cos(phase * 2.0 * PI).toFloat()

        when (themeId) {
            "solemn_still" -> {
                // Intentionally still & restrained for solemn memorial days (e.g. 国家公祭日)
            }
            "spring_festival", "new_year", "national_day", "fireworks_lantern", "new_year_fireworks", "festive_fireworks" ->
                drawFestiveGoldSparks(w, h, phase, pulse, palette.accent, palette.secondary)
            "lantern_festival", "floating_lanterns" ->
                drawWarmLanternBokeh(w, h, phase, pulse, palette.accent, palette.secondary)
            "dragon_boat", "gentle_wave", "water_shimmer" ->
                drawWaterShimmer(w, h, phase, pulse, palette.accent, palette.secondary)
            "qixi", "starry_shimmer", "twinkling_stars" ->
                drawTwinklingStars(w, h, phase, pulse, palette.accent, palette.secondary)
            "mid_autumn", "moon_cloud_stars", "osmanthus_drift" ->
                drawOsmanthusDrift(w, h, phase, wave, pulse, palette.accent, palette.secondary)
            "double_ninth", "thanksgiving", "autumn_breeze", "falling_leaves", "autumn_leaves" ->
                drawAutumnLeafMotes(w, h, phase, wave, palette.accent, palette.secondary)
            "labor_day", "sunshine_glow", "sunlit_motes" ->
                drawSunlitMotes(w, h, phase, wave, pulse, palette.accent)
            "childrens_day", "april_fools", "floating_balloons", "confetti_burst" ->
                drawPlayfulSparkles(w, h, phase, wave, pulse, palette.accent, palette.secondary)
            "valentines_day", "floating_hearts" ->
                drawFloatingHeartBokeh(w, h, phase, wave, palette.accent, palette.secondary)
            "halloween", "spooky_float" ->
                drawCandlelightFlicker(w, h, phase, pulse, palette.accent, palette.secondary)
            "christmas", "snow_twinkle", "gentle_snow" ->
                drawGentleSnowfall(w, h, phase, pulse, palette.accent)
            else ->
                drawFestiveGoldSparks(w, h, phase, pulse, palette.accent, palette.secondary)
        }
    }
}

private fun DrawScope.drawTwinkleCross(cx: Float, cy: Float, r: Float, color: Color) {
    drawCircle(color.copy(alpha = color.alpha * 0.35f), r * 1.9f, Offset(cx, cy))
    drawLine(color, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = 1.4f)
    drawLine(color, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = 1.4f)
}

private fun DrawScope.drawMiniHeart(cx: Float, cy: Float, size: Float, color: Color) {
    val path = Path().apply {
        moveTo(cx, cy + size * 0.45f)
        cubicTo(cx - size * 0.78f, cy - size * 0.05f, cx - size * 0.52f, cy - size * 0.68f, cx, cy - size * 0.22f)
        cubicTo(cx + size * 0.52f, cy - size * 0.68f, cx + size * 0.78f, cy - size * 0.05f, cx, cy + size * 0.45f)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawFestiveGoldSparks(w: Float, h: Float, phase: Float, pulse: Float, c1: Color, c2: Color) {
    for (i in 0..11) {
        val x = w * (0.14f + (i * 0.075f) % 0.80f) + sin(phase * 2.0 * PI + i).toFloat() * 7f
        val y = h - ((h * (0.12f * i) + phase * h * 0.9f) % h)
        val a = (0.22f + 0.35f * sin((phase + i * 0.13f) * 2.0 * PI).toFloat().coerceAtLeast(0f))
        drawCircle(if (i % 3 == 0) c2.copy(alpha = a) else c1.copy(alpha = a), 2.1f + (i % 3) * 0.7f, Offset(x, y))
    }
    drawTwinkleCross(w * 0.72f, h * 0.24f, 6f, c1.copy(alpha = 0.28f + 0.42f * pulse))
    drawTwinkleCross(w * 0.86f, h * 0.36f, 5f, Color.White.copy(alpha = 0.24f + 0.38f * (1f - pulse)))
}

private fun DrawScope.drawWarmLanternBokeh(w: Float, h: Float, phase: Float, pulse: Float, c1: Color, c2: Color) {
    for (i in 0..9) {
        val x = w * (0.16f + i * 0.085f) + sin(phase * 2.0 * PI + i * 0.9).toFloat() * 6f
        val y = h - ((h * (0.15f * i) + phase * h * 0.65f) % h)
        val a = 0.14f + 0.18f * pulse
        drawCircle(if (i % 2 == 0) c1.copy(alpha = a) else c2.copy(alpha = a), 4.5f + (i % 3) * 2.5f, Offset(x, y))
    }
}

private fun DrawScope.drawWaterShimmer(w: Float, h: Float, phase: Float, pulse: Float, c1: Color, c2: Color) {
    for (i in 0..10) {
        val x = w * (0.12f + i * 0.08f) + sin(phase * 2.0 * PI + i).toFloat() * 10f
        val y = h * (0.66f + (i % 4) * 0.075f)
        val a = 0.18f + 0.26f * (if (i % 2 == 0) pulse else 1f - pulse)
        drawLine(
            if (i % 3 == 0) c2.copy(alpha = a) else c1.copy(alpha = a),
            Offset(x - 10f, y),
            Offset(x + 10f, y),
            strokeWidth = 1.6f
        )
    }
}

private fun DrawScope.drawTwinklingStars(w: Float, h: Float, phase: Float, pulse: Float, c1: Color, c2: Color) {
    val coords = listOf(
        0.22f to 0.22f, 0.38f to 0.18f, 0.52f to 0.28f, 0.66f to 0.16f,
        0.78f to 0.26f, 0.88f to 0.20f, 0.74f to 0.44f, 0.60f to 0.36f
    )
    coords.forEachIndexed { idx, (sx, sy) ->
        val a = 0.22f + 0.50f * (if (idx % 2 == 0) pulse else 1f - pulse)
        drawTwinkleCross(w * sx, h * sy, 4.5f + (idx % 3) * 1.4f, if (idx % 2 == 0) c1.copy(alpha = a) else c2.copy(alpha = a))
    }
}

private fun DrawScope.drawOsmanthusDrift(w: Float, h: Float, phase: Float, wave: Float, pulse: Float, c1: Color, c2: Color) {
    for (i in 0..11) {
        val x = w * (0.12f + i * 0.078f) + wave * (8f + (i % 4) * 2f)
        val y = ((h * (0.14f * i) + phase * h * 0.75f) % h)
        drawCircle(c1.copy(alpha = 0.28f + 0.25f * pulse), 2.2f + (i % 2) * 1.0f, Offset(x, y))
    }
    drawTwinkleCross(w * 0.78f, h * 0.22f, 5.5f, c2.copy(alpha = 0.25f + 0.35f * pulse))
}

private fun DrawScope.drawAutumnLeafMotes(w: Float, h: Float, phase: Float, wave: Float, c1: Color, c2: Color) {
    for (i in 0..10) {
        val x = w * (0.15f + i * 0.08f) + wave * (10f + i % 5 * 2f)
        val y = ((h * (0.17f * i) + phase * h * 0.80f) % h)
        val c = if (i % 2 == 0) c1 else c2
        drawCircle(c.copy(alpha = 0.30f), 2.8f + (i % 3) * 0.9f, Offset(x, y))
    }
}

private fun DrawScope.drawSunlitMotes(w: Float, h: Float, phase: Float, wave: Float, pulse: Float, c1: Color) {
    for (i in 0..10) {
        val x = w * (0.20f + i * 0.075f) + wave * 8f
        val y = h - ((h * (0.16f * i) + phase * h * 0.55f) % h)
        drawCircle(c1.copy(alpha = 0.16f + 0.20f * pulse), 3.2f + (i % 3) * 1.5f, Offset(x, y))
    }
}

private fun DrawScope.drawPlayfulSparkles(w: Float, h: Float, phase: Float, wave: Float, pulse: Float, c1: Color, c2: Color) {
    val palette = listOf(c1, c2, Color(0xFF80DEEA), Color.White)
    for (i in 0..11) {
        val x = w * (0.16f + i * 0.072f) + wave * (6f + i % 3 * 2f)
        val y = h - ((h * (0.15f * i) + phase * h * 0.7f) % h)
        val c = palette[i % palette.size]
        drawCircle(c.copy(alpha = 0.22f + 0.24f * (if (i % 2 == 0) pulse else 1f - pulse)), 2.8f + (i % 3) * 1.2f, Offset(x, y))
    }
}

private fun DrawScope.drawFloatingHeartBokeh(w: Float, h: Float, phase: Float, wave: Float, c1: Color, c2: Color) {
    for (i in 0..7) {
        val x = w * (0.26f + i * 0.09f) + wave * (5f + i % 3 * 2f)
        val y = h - ((h * (0.19f * i) + phase * h * 0.72f) % h)
        val col = if (i % 2 == 0) c1 else c2
        drawMiniHeart(x, y, 7.5f + (i % 3) * 2.5f, col.copy(alpha = 0.24f))
    }
}

private fun DrawScope.drawCandlelightFlicker(w: Float, h: Float, phase: Float, pulse: Float, c1: Color, c2: Color) {
    for (i in 0..9) {
        val x = w * (0.24f + i * 0.078f) + sin(phase * 2.0 * PI + i).toFloat() * 6f
        val y = h - ((h * (0.16f * i) + phase * h * 0.65f) % h)
        val a = 0.18f + 0.28f * (if (i % 2 == 0) pulse else 1f - pulse)
        drawCircle(if (i % 3 == 0) c2.copy(alpha = a) else c1.copy(alpha = a), 2.5f + (i % 3) * 1.2f, Offset(x, y))
    }
}

private fun DrawScope.drawGentleSnowfall(w: Float, h: Float, phase: Float, pulse: Float, accent: Color) {
    for (i in 0..16) {
        val sx = w * (0.06f + i * 0.056f) + sin(phase * 2.0 * PI + i * 0.8).toFloat() * 10f
        val sy = ((h * (0.11f * i) + phase * h) % h)
        drawCircle(Color.White.copy(alpha = 0.36f + (i % 3) * 0.14f), 1.8f + (i % 3) * 0.8f, Offset(sx, sy))
    }
    drawTwinkleCross(w * 0.78f, h * 0.25f, 5.5f, accent.copy(alpha = 0.26f + 0.40f * pulse))
    drawTwinkleCross(w * 0.88f, h * 0.42f, 4.5f, accent.copy(alpha = 0.26f + 0.40f * (1f - pulse)))
}
