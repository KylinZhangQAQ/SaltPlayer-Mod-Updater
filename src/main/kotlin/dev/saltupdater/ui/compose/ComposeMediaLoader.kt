package dev.saltupdater.ui.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.core.MediaRepository
import dev.saltupdater.ui.SvgRenderer
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import java.awt.Cursor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

/**
 * Compose image decoding & display adapter backed directly by the shared
 * UI-agnostic [MediaByteCache] (256 entries / 48MB LRU + disk cache + atomic in-flight dedup).
 *
 * Maintains a strictly bounded decoded [ImageBitmap] LRU (192 entries / 48MB) and
 * isolates lightweight avatar/icon fetches onto a dedicated [avatarPool] so heavy
 * README images or slow badges never head-of-line block plugin list avatars.
 */
object ComposeMediaLoader {
    enum class MediaPriority {
        AVATAR,
        NORMAL
    }

    private const val MAX_DECODED_ENTRIES = 192
    private const val MAX_DECODED_BYTES = 48L * 1024L * 1024L
    private const val MAX_RENDER_DIM = 1600
    private const val SLOW_LOAD_LOG_MS = 1_500L

    private val avatarPool: ExecutorService = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "spw-compose-avatar").apply { isDaemon = true }
    }

    private val ioPool: ExecutorService = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "spw-compose-media").apply { isDaemon = true }
    }

    private data class DecodedEntry(val bitmap: ImageBitmap, val estimatedBytes: Long)
    private data class DecodeOutcome(val bitmap: ImageBitmap?, val errorMessage: String?)

    private val lock = Any()
    private val decodedLru = LinkedHashMap<String, DecodedEntry>(32, 0.75f, true)
    private val inFlightDecodes = ConcurrentHashMap<String, CompletableFuture<DecodeOutcome>>()
    private val generation = AtomicLong(0L)
    private val decodedBytesTotal = AtomicLong(0L)
    private val decodeHits = AtomicLong(0L)
    private val decodeMisses = AtomicLong(0L)
    private val dedupedDecodes = AtomicLong(0L)

    fun decodedCount(): Int = synchronized(lock) { decodedLru.size }
    fun decodedBytes(): Long = decodedBytesTotal.get()
    fun decodeHits(): Long = decodeHits.get()
    fun decodeMisses(): Long = decodeMisses.get()
    fun dedupedDecodes(): Long = dedupedDecodes.get()
    fun inFlightCount(): Int = inFlightDecodes.size

    fun resetStatsForTests() {
        decodeHits.set(0L)
        decodeMisses.set(0L)
        dedupedDecodes.set(0L)
    }

    fun getDecodedIfPresent(url: String): ImageBitmap? {
        synchronized(lock) {
            val entry = decodedLru[url] ?: return null
            decodeHits.incrementAndGet()
            return entry.bitmap
        }
    }

    @JvmStatic
    fun clearDecodedCache(): Int {
        synchronized(lock) {
            val removed = decodedLru.size
            generation.incrementAndGet()
            decodedLru.clear()
            decodedBytesTotal.set(0L)
            inFlightDecodes.clear()
            return removed
        }
    }

    /**
     * Loads and decodes [url] asynchronously using [mediaByteCache] with atomic
     * per-URL in-flight decode deduplication.
     *
     * - Concurrent requests for the same [url] coalesce into a single L2 decode.
     * - Different URLs decode in parallel off the EDT on [ioPool].
     * - Cancelling one consumer's subscription suppresses only that consumer's UI
     *   callback and never cancels a shared decode needed by other waiters.
     */
    fun loadAsync(
        url: String,
        mediaByteCache: MediaByteCache,
        onResult: (ImageBitmap?, String?) -> Unit
    ): MediaByteCache.Subscription = loadAsync(url, mediaByteCache, MediaPriority.NORMAL, onResult)

    fun loadAsync(
        url: String,
        mediaByteCache: MediaByteCache,
        priority: MediaPriority,
        onResult: (ImageBitmap?, String?) -> Unit
    ): MediaByteCache.Subscription {
        val startMs = System.currentTimeMillis()
        val cancelled = AtomicBoolean(false)
        val sub = object : MediaByteCache.Subscription {
            override fun cancel() { cancelled.set(true) }
            override fun isCancelled(): Boolean = cancelled.get()
        }

        val future: CompletableFuture<DecodeOutcome>
        val owner: Boolean
        val requestGeneration = AtomicLong(0L)
        synchronized(lock) {
            requestGeneration.set(generation.get())
            val entry = decodedLru[url]
            if (entry != null) {
                decodeHits.incrementAndGet()
                if (!cancelled.get()) {
                    onResult(entry.bitmap, null)
                }
                return sub
            }
            val existing = inFlightDecodes[url]
            if (existing != null) {
                dedupedDecodes.incrementAndGet()
                future = existing
                owner = false
            } else {
                future = CompletableFuture()
                inFlightDecodes[url] = future
                owner = true
            }
        }

        // Attach this consumer's isolated EDT delivery
        future.whenComplete { outcome, throwable ->
            if (cancelled.get()) return@whenComplete
            val resolved = when {
                outcome != null -> outcome
                throwable != null -> DecodeOutcome(null, throwable.message ?: "图片解码失败")
                else -> DecodeOutcome(null, "图片解码失败")
            }
            dispatchOnEdt(cancelled) { onResult(resolved.bitmap, resolved.errorMessage) }
        }

        if (owner) {
            val targetPool = if (priority == MediaPriority.AVATAR) avatarPool else ioPool
            try {
                // Use an uncancelled internal fetch so cancelling the first consumer
                // never starves other concurrent waiters sharing [future].
                mediaByteCache.fetchAsync(url, targetPool) { fetchResult ->
                    val decodeStartMs = System.currentTimeMillis()
                    val outcome = try {
                        if (fetchResult == null || !fetchResult.isSuccess) {
                            val msg = fetchResult?.errorMessage?.ifBlank { "图片加载失败" } ?: "图片加载失败"
                            DecodeOutcome(null, msg)
                        } else {
                            val bitmap = decodeBytesSafe(url, fetchResult)
                            if (bitmap != null) {
                                DecodeOutcome(bitmap, null)
                            } else {
                                DecodeOutcome(null, "图片解码失败")
                            }
                        }
                    } catch (ex: Throwable) {
                        DecodeOutcome(null, ex.message ?: "图片解码失败")
                    }

                    val totalMs = System.currentTimeMillis() - startMs
                    val decodeMs = System.currentTimeMillis() - decodeStartMs
                    if (totalMs >= SLOW_LOAD_LOG_MS || outcome.bitmap == null) {
                        dev.saltupdater.core.Log.info(
                            "[MEDIA-LOAD] kind=$priority ok=${outcome.bitmap != null} totalMs=$totalMs " +
                                "decodeMs=$decodeMs inFlight=${inFlightDecodes.size} " +
                                "err=${outcome.errorMessage ?: "none"} url=${url.take(72)}"
                        )
                    }

                    // Atomically publish to L2 LRU and remove in-flight entry BEFORE completing future
                    synchronized(lock) {
                        if (outcome.bitmap != null && requestGeneration.get() == generation.get()) {
                            putDecodedLocked(url, outcome.bitmap)
                        }
                        inFlightDecodes.remove(url, future)
                    }
                    future.complete(outcome)
                }
            } catch (ex: Throwable) {
                synchronized(lock) {
                    inFlightDecodes.remove(url, future)
                }
                future.complete(DecodeOutcome(null, ex.message ?: "图片加载失败"))
            }
        }

        return sub
    }

    private fun dispatchOnEdt(cancelled: AtomicBoolean, action: () -> Unit) {
        if (cancelled.get()) return
        SwingUtilities.invokeLater {
            if (!cancelled.get()) action()
        }
    }

    private fun putDecodedLocked(url: String, bitmap: ImageBitmap) {
        val est = bitmap.width.toLong() * bitmap.height.toLong() * 4L
        if (est <= 0L || est > MAX_DECODED_BYTES / 2) return
        decodedLru.remove(url)?.let { old -> decodedBytesTotal.addAndGet(-old.estimatedBytes) }
        decodedLru[url] = DecodedEntry(bitmap, est)
        decodedBytesTotal.addAndGet(est)
        val it = decodedLru.entries.iterator()
        while (it.hasNext() && (decodedLru.size > MAX_DECODED_ENTRIES || decodedBytesTotal.get() > MAX_DECODED_BYTES)) {
            val eldest = it.next()
            decodedBytesTotal.addAndGet(-eldest.value.estimatedBytes)
            it.remove()
        }
    }

    internal fun decodeBytesSafe(url: String, result: MediaRepository.FetchResult): ImageBitmap? {
        decodeMisses.incrementAndGet()
        val bytes = result.bytes() ?: return null
        val ct = (result.contentType() ?: "").lowercase()
        val isSvg = ct.contains("svg") || url.lowercase().substringBefore('?').endsWith(".svg") || looksLikeSvg(bytes)
        return if (isSvg) decodeSvg(bytes) else decodeRaster(bytes)
    }

    private fun looksLikeSvg(bytes: ByteArray): Boolean {
        val len = minOf(bytes.size, 256)
        val head = String(bytes, 0, len, StandardCharsets.UTF_8).trimStart()
        return head.startsWith("<svg", ignoreCase = true) ||
            (head.startsWith("<?xml", ignoreCase = true) && head.contains("<svg", ignoreCase = true))
    }

    private fun decodeRaster(bytes: ByteArray): ImageBitmap? {
        return try {
            val skiaImg = SkiaImage.makeFromEncoded(bytes)
            try {
                if (skiaImg.width <= 0 || skiaImg.height <= 0 ||
                    skiaImg.width > 16384 || skiaImg.height > 16384 ||
                    skiaImg.width.toLong() * skiaImg.height.toLong() > 40_000_000L
                ) {
                    null
                } else {
                    skiaImg.toComposeImageBitmap()
                }
            } finally {
                skiaImg.close()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeSvg(bytes: ByteArray): ImageBitmap? {
        // First try our battle-tested SvgRenderer (handles shields.io & GitHub Actions badges reliably),
        // then fall back to native Skia SVGDOM.
        try {
            val nat = SvgRenderer.naturalSize(bytes, 320)
            val pw = (nat.width * 2).coerceIn(1, MAX_RENDER_DIM)
            val ph = (nat.height * 2).coerceIn(1, MAX_RENDER_DIM)
            val rendered: BufferedImage? = SvgRenderer.renderToSize(bytes, pw, ph)
            if (rendered != null && rendered.width > 0 && rendered.height > 0) {
                val baos = ByteArrayOutputStream()
                ImageIO.write(rendered, "png", baos)
                val skia = SkiaImage.makeFromEncoded(baos.toByteArray())
                return try {
                    skia.toComposeImageBitmap()
                } finally {
                    skia.close()
                }
            }
        } catch (_: Throwable) {
        }
        return try {
            val data = Data.makeFromBytes(bytes)
            val dom = SVGDOM(data)
            try {
                val size = dom.root?.let { root ->
                    val w = root.width.value.takeIf { it > 0f } ?: 320f
                    val h = root.height.value.takeIf { it > 0f } ?: 120f
                    w to h
                } ?: (320f to 120f)
                val scale = minOf(2f, MAX_RENDER_DIM / maxOf(size.first, size.second, 1f))
                val pw = (size.first * scale).toInt().coerceIn(1, MAX_RENDER_DIM)
                val ph = (size.second * scale).toInt().coerceIn(1, MAX_RENDER_DIM)
                dom.setContainerSize(pw.toFloat(), ph.toFloat())
                val surface = Surface.makeRasterN32Premul(pw, ph)
                try {
                    surface.canvas.scale(scale, scale)
                    dom.render(surface.canvas)
                    val snap = surface.makeImageSnapshot()
                    try {
                        snap.toComposeImageBitmap()
                    } finally {
                        snap.close()
                    }
                } finally {
                    surface.close()
                }
            } finally {
                dom.close()
                data.close()
            }
        } catch (_: Throwable) {
            null
        }
    }
}

private val ImageHandCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))

@Composable
fun SaltAsyncImage(
    url: String,
    alt: String,
    mediaByteCache: MediaByteCache,
    maxHeight: Dp = 440.dp,
    inlineBadge: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    var bitmap by remember(url) { mutableStateOf(ComposeMediaLoader.getDecodedIfPresent(url)) }
    var failedMsg by remember(url) { mutableStateOf<String?>(null) }

    DisposableEffect(url, mediaByteCache) {
        val sub = if (bitmap == null && url.isNotBlank()) {
            ComposeMediaLoader.loadAsync(url, mediaByteCache) { bmp, err ->
                if (bmp != null) {
                    bitmap = bmp
                    failedMsg = null
                } else {
                    failedMsg = err ?: "图片加载失败"
                }
            }
        } else null
        onDispose {
            sub?.cancel()
        }
    }

    val clickMod = if (onClick != null) {
        Modifier.pointerHoverIcon(ImageHandCursor).clickable(onClick = onClick)
    } else Modifier

    val currentBitmap = bitmap
    when {
        currentBitmap != null -> {
            val baseMod = if (inlineBadge) {
                modifier.heightIn(max = 28.dp).widthIn(max = 260.dp)
            } else {
                modifier.fillMaxWidth().heightIn(max = maxHeight)
            }
            Image(
                bitmap = currentBitmap,
                contentDescription = alt.ifBlank { null },
                contentScale = ContentScale.Fit,
                modifier = baseMod
                    .clip(RoundedCornerShape(if (inlineBadge) 4.dp else 8.dp))
                    .then(clickMod)
            )
        }
        failedMsg != null -> {
            val label = alt.ifBlank { failedMsg ?: "图片加载失败" }
            Row(
                modifier = modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceAlt)
                    .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                    .then(clickMod)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicText(
                    text = "[图片] $label",
                    style = typo.meta.copy(color = colors.muted)
                )
            }
        }
        else -> {
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceAlt)
                    .then(clickMod)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                BasicText(
                    text = if (alt.isBlank()) "正在加载图片…" else "正在加载图片：$alt",
                    style = typo.meta.copy(color = colors.textFaint)
                )
            }
        }
    }
}
