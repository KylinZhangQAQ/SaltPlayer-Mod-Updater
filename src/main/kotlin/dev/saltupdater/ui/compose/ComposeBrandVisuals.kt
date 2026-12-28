package dev.saltupdater.ui.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private object BrandResourceCache {
    private val bitmaps = ConcurrentHashMap<String, ImageBitmap>()

    fun load(resourcePath: String): ImageBitmap? {
        bitmaps[resourcePath]?.let { return it }
        return runCatching {
            BrandResourceCache::class.java.getResourceAsStream(resourcePath)?.use { stream ->
                ImageIO.read(stream)?.toComposeImageBitmap()
            }
        }.getOrNull()?.also { loaded ->
            bitmaps.putIfAbsent(resourcePath, loaded)
        }
    }
    fun titlebarGridIcon(): ImageBitmap? {
        val key = "__legacy_window_titlebar_grid__"
        bitmaps[key]?.let { return it }
        return runCatching {
            // Single source of truth shared with AppWindowIcon (WM_SETICON / taskbar thumbnail / Alt+Tab)
            dev.saltupdater.ui.AppWindowIcon.renderBrandIcon(44).toComposeImageBitmap()
        }.getOrNull()?.also { loaded ->
            bitmaps.putIfAbsent(key, loaded)
        }
    }
}

@Composable
fun rememberHeroLogoBitmap(): ImageBitmap? = remember {
    BrandResourceCache.load("/dev/saltupdater/hero-logo.png")
}

@Composable
fun rememberTitlebarPuzzleBitmap(): ImageBitmap? = remember {
    // Exact 1.8.1 WindowTitleBar.puzzleIcon() 4-square purple/blue grid + sparkles
    BrandResourceCache.titlebarGridIcon()
        ?: BrandResourceCache.load("/dev/saltupdater/titlebar-puzzle.png")
}

/**
 * Exact Compose Canvas recreation of 1.8.1 [dev.saltupdater.ui.BackdropPanel]:
 * dual-stop vertical gradient, 4 radial glow blobs (including bottom decorative glow),
 * translucent diagonal white & violet ribbons, and the signature pink accent dot.
 */
@Composable
fun SaltBackdropBox(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LocalSaltColors.current
    val dark = colors.dark
    Box(
        modifier = modifier.drawBehind {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@drawBehind

            if (!dark) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color(0xFFE3EBFE),
                        0.45f to Color(0xFFF2EFFD),
                        1.0f to Color(0xFFFAF8FE)
                    )
                )
                drawGlowBlob(Offset(w * 0.42f, h * 0.04f), (w * 0.30f).coerceAtLeast(40f), Color(0x78C9D8FF))
                drawGlowBlob(Offset(w * 0.90f, h * 0.10f), (w * 0.30f).coerceAtLeast(40f), Color(0x6ED9C0FF))
                drawGlowBlob(Offset(w * 0.98f, h * 0.55f), (w * 0.22f).coerceAtLeast(40f), Color(0x50FFD1E6))
                drawGlowBlob(Offset(w * 0.55f, h), (w * 0.24f).coerceAtLeast(40f), Color(0x46C9D8FF))
                drawDecorativeRibbons(w, h, Color(0x37FFFFFF), Color(0x23B4A8FF))
                drawCircle(Color(0xBEFFC2DE), radius = 5f, center = Offset(w * 0.86f, h * 0.19f))
            } else {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color(0xFF0E0F14),
                        0.45f to Color(0xFF15121D),
                        1.0f to Color(0xFF18141F)
                    )
                )
                drawGlowBlob(Offset(w * 0.42f, h * 0.04f), (w * 0.30f).coerceAtLeast(40f), Color(0x461C2B4D))
                drawGlowBlob(Offset(w * 0.90f, h * 0.10f), (w * 0.30f).coerceAtLeast(40f), Color(0x402A1E45))
                drawGlowBlob(Offset(w * 0.98f, h * 0.55f), (w * 0.22f).coerceAtLeast(40f), Color(0x2A3A1B2B))
                drawGlowBlob(Offset(w * 0.55f, h), (w * 0.24f).coerceAtLeast(40f), Color(0x2A1C2B4D))
                drawDecorativeRibbons(w, h, Color(0x0AFFFFFF), Color(0x16B4A8FF))
                drawCircle(Color(0x64FFC2DE), radius = 5f, center = Offset(w * 0.86f, h * 0.19f))
            }
        },
        content = content
    )
}

private fun DrawScope.drawGlowBlob(center: Offset, radius: Float, color: Color) {
    drawCircle(
        brush = Brush.radialGradient(
            0.0f to color,
            0.55f to color,
            1.0f to color.copy(alpha = 0f),
            center = center,
            radius = radius
        ),
        radius = radius,
        center = center
    )
}

private fun DrawScope.drawDecorativeRibbons(w: Float, h: Float, bandColor: Color, violetColor: Color) {
    val band = Path().apply {
        moveTo(w * 0.55f, -20f)
        cubicTo(w * 0.72f, h * 0.10f, w * 0.93f, h * 0.18f, w + 30f, h * 0.42f)
        lineTo(w + 30f, h * 0.52f)
        cubicTo(w * 0.91f, h * 0.30f, w * 0.70f, h * 0.20f, w * 0.50f, h * 0.06f)
        close()
    }
    drawPath(band, color = bandColor)

    val violet = Path().apply {
        moveTo(w * 0.86f, -20f)
        cubicTo(w * 0.94f, h * 0.10f, w * 0.98f, h * 0.15f, w + 30f, h * 0.30f)
        lineTo(w + 30f, 0f)
        close()
    }
    drawPath(violet, color = violetColor)
}

// --- 1.8.1 Icons.java Vector Glyphs + GitHub / Steam Brand Marks ---

@Composable
fun GearVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = this.size.minDimension * 0.30f
        val stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(tint, radius = r, center = Offset(cx, cy), style = stroke)
        drawCircle(tint, radius = r * 0.34f, center = Offset(cx, cy))
        for (i in 0 until 8) {
            val a = PI * i / 4.0
            val x1 = cx + (cos(a) * r).toFloat()
            val y1 = cy + (sin(a) * r).toFloat()
            val x2 = cx + (cos(a) * (r + this.size.minDimension * 0.15f)).toFloat()
            val y2 = cy + (sin(a) * (r + this.size.minDimension * 0.15f)).toFloat()
            drawLine(tint, Offset(x1, y1), Offset(x2, y2), strokeWidth = 1.6f, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun RefreshVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val pad = this.size.minDimension * 0.18f
        val d = this.size.minDimension - pad * 2f
        val stroke = Stroke(width = 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawArc(
            color = tint,
            startAngle = -35f,
            sweepAngle = 285f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = Size(d, d),
            style = stroke
        )
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = d / 2f
        val a = -35.0 * PI / 180.0
        val ax = cx + (cos(a) * r).toFloat()
        val ay = cy + (sin(a) * r).toFloat()
        val arrow = Path().apply {
            moveTo(ax + 1.5f, ay - 3.5f)
            lineTo(ax + 3.0f, ay + 2.5f)
            lineTo(ax - 3.0f, ay + 1.0f)
            close()
        }
        drawPath(arrow, color = tint)
    }
}

@Composable
fun ChecklistVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val pad = this.size.minDimension * 0.14f
        val s = this.size.minDimension - pad * 2f
        val stroke = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(pad, pad),
            size = Size(s, s),
            cornerRadius = CornerRadius(3.5f, 3.5f),
            style = stroke
        )
        val check = Path().apply {
            moveTo(pad + s * 0.24f, pad + s * 0.50f)
            lineTo(pad + s * 0.44f, pad + s * 0.68f)
            lineTo(pad + s * 0.76f, pad + s * 0.34f)
        }
        drawPath(check, color = tint, style = stroke)
    }
}

@Composable
fun CubeVectorIcon(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = this.size.minDimension * 0.42f
        val stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val hex = Path().apply {
            moveTo(cx, cy - r)
            lineTo(cx + r, cy - r * 0.5f)
            lineTo(cx + r, cy + r * 0.5f)
            lineTo(cx, cy + r)
            lineTo(cx - r, cy + r * 0.5f)
            lineTo(cx - r, cy - r * 0.5f)
            close()
        }
        drawPath(hex, tint, style = stroke)
        drawLine(tint, Offset(cx, cy), Offset(cx, cy + r), strokeWidth = 1.5f, cap = StrokeCap.Round)
        drawLine(tint, Offset(cx, cy), Offset(cx + r, cy - r * 0.5f), strokeWidth = 1.5f, cap = StrokeCap.Round)
        drawLine(tint, Offset(cx, cy), Offset(cx - r, cy - r * 0.5f), strokeWidth = 1.5f, cap = StrokeCap.Round)
    }
}

@Composable
fun ShopVectorIcon(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.16f, h * 0.34f),
            size = Size(w * 0.68f, h * 0.54f),
            cornerRadius = CornerRadius(3.5f, 3.5f),
            style = stroke
        )
        drawArc(
            color = tint,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.31f, h * 0.14f),
            size = Size(w * 0.38f, h * 0.38f),
            style = stroke
        )
    }
}

@Composable
fun SearchVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val cx = this.size.width * 0.44f
        val cy = this.size.height * 0.44f
        val r = this.size.minDimension * 0.28f
        val stroke = Stroke(width = 1.7f, cap = StrokeCap.Round)
        drawCircle(tint, radius = r, center = Offset(cx, cy), style = stroke)
        drawLine(
            color = tint,
            start = Offset(cx + r * 0.72f, cy + r * 0.72f),
            end = Offset(this.size.width * 0.86f, this.size.height * 0.86f),
            strokeWidth = 1.8f,
            cap = StrokeCap.Round
        )
    }
}

/** Crisp GitHub Octocat-silhouette brand mark for Market filters & cards. */
@Composable
fun GitHubVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        // Outer GitHub circular badge + cat ears & shoulder silhouette
        drawCircle(tint, radius = w * 0.44f, center = Offset(w * 0.5f, h * 0.50f), style = Stroke(width = 1.4f))
        // Cat head
        val head = Path().apply {
            moveTo(w * 0.30f, h * 0.44f)
            lineTo(w * 0.28f, h * 0.26f)
            lineTo(w * 0.41f, h * 0.33f)
            lineTo(w * 0.59f, h * 0.33f)
            lineTo(w * 0.72f, h * 0.26f)
            lineTo(w * 0.70f, h * 0.44f)
            cubicTo(w * 0.76f, h * 0.56f, w * 0.68f, h * 0.70f, w * 0.58f, h * 0.72f)
            lineTo(w * 0.58f, h * 0.88f)
            lineTo(w * 0.42f, h * 0.88f)
            lineTo(w * 0.42f, h * 0.72f)
            cubicTo(w * 0.32f, h * 0.70f, w * 0.24f, h * 0.56f, w * 0.30f, h * 0.44f)
            close()
        }
        drawPath(head, color = tint)
    }
}

/** Crisp Steam crank/piston emblem brand mark for Market filters & cards. */
@Composable
fun SteamVectorIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = 1.5f, cap = StrokeCap.Round)
        // Outer circle
        drawCircle(tint, radius = w * 0.44f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
        // Upper-right wheel
        val topCenter = Offset(w * 0.62f, h * 0.38f)
        drawCircle(tint, radius = w * 0.14f, center = topCenter, style = Stroke(width = 1.5f))
        drawCircle(tint, radius = w * 0.055f, center = topCenter)
        // Lower-left wheel
        val botCenter = Offset(w * 0.42f, h * 0.66f)
        drawCircle(tint, radius = w * 0.11f, center = botCenter, style = Stroke(width = 1.5f))
        // Connecting piston rod
        drawLine(tint, topCenter, botCenter, strokeWidth = 2.0f, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.12f, h * 0.56f), botCenter, strokeWidth = 2.0f, cap = StrokeCap.Round)
    }
}
