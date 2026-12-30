package dev.saltupdater.ui.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.saltupdater.core.MediaByteCache
import dev.saltupdater.ui.MarkdownDocument
import dev.saltupdater.core.DesktopUtil
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

sealed interface MarkdownRenderItem {
    data class Single(val block: MarkdownDocument.Block) : MarkdownRenderItem
    data class BadgeRow(val badges: List<MarkdownDocument.ImageBlock>) : MarkdownRenderItem
}

fun looksLikeBadgeUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    return lower.contains("img.shields.io")
        || lower.contains("shields.io/")
        || lower.contains("badgen.net")
        || lower.contains("badge.fury.io")
        || lower.contains("/badge.svg")
        || lower.contains("/badges/")
        || (lower.contains("github.com/") && lower.contains("/actions/workflows/") && lower.contains("badge"))
}

fun groupMarkdownBlocksForRender(
    blocks: List<MarkdownDocument.Block>,
    repoHtmlUrl: String
): List<MarkdownRenderItem> {
    if (blocks.isEmpty()) return emptyList()
    val out = ArrayList<MarkdownRenderItem>(blocks.size)
    var i = 0
    while (i < blocks.size) {
        val blk = blocks[i]
        if (blk is MarkdownDocument.ImageBlock && looksLikeBadgeUrl(MarkdownDocument.resolveImage(blk.src(), repoHtmlUrl))) {
            val run = ArrayList<MarkdownDocument.ImageBlock>()
            run.add(blk)
            while (i + 1 < blocks.size) {
                val next = blocks[i + 1]
                if (next is MarkdownDocument.ImageBlock && looksLikeBadgeUrl(MarkdownDocument.resolveImage(next.src(), repoHtmlUrl))) {
                    run.add(next)
                    i++
                } else {
                    break
                }
            }
            if (run.size > 1) {
                out.add(MarkdownRenderItem.BadgeRow(run))
            } else {
                out.add(MarkdownRenderItem.Single(blk))
            }
        } else {
            out.add(MarkdownRenderItem.Single(blk))
        }
        i++
    }
    return out
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BadgeRowView(
    badges: List<MarkdownDocument.ImageBlock>,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: ((String, String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (badge in badges) {
            val resolvedSrc = remember(badge.src(), repoHtmlUrl) {
                MarkdownDocument.resolveImage(badge.src(), repoHtmlUrl)
            }
            val linkHref = badge.linkHref().orEmpty()
            val clickAction: (() -> Unit)? = when {
                linkHref.isNotBlank() -> { { onLinkClick(linkHref) } }
                resolvedSrc.isNotBlank() -> {
                    {
                        if (onImageClick != null) onImageClick(resolvedSrc, badge.alt() ?: "")
                        else if (MarkdownDocument.isSafeExternalUri(resolvedSrc)) DesktopUtil.open(resolvedSrc)
                    }
                }
                else -> null
            }
            SaltAsyncImage(
                url = resolvedSrc,
                alt = badge.alt() ?: "",
                mediaByteCache = mediaByteCache,
                inlineBadge = true,
                onClick = clickAction
            )
        }
    }
}

/**
 * Renders any [MarkdownDocument.Block] with full GFM parity against Swing MarkdownView:
 * H1-H6, paragraphs, inline styles/links/badges, code blocks with copy, blockquotes,
 * ordered/unordered/task/nested lists, aligned tables, images/linked images, and dividers.
 */
@Composable
fun MarkdownBlockItem(
    block: MarkdownDocument.Block,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: ((String, String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    when (block) {
        is MarkdownDocument.Heading -> HeadingBlockView(block, onLinkClick, modifier)
        is MarkdownDocument.Paragraph -> ParagraphBlockView(block, repoHtmlUrl, mediaByteCache, onLinkClick, onImageClick, modifier)
        is MarkdownDocument.CodeBlock -> CodeBlockView(block, modifier)
        is MarkdownDocument.BlockQuote -> BlockQuoteView(block, repoHtmlUrl, mediaByteCache, onLinkClick, onImageClick, modifier)
        is MarkdownDocument.ListBlock -> ListBlockView(block, onLinkClick, modifier)
        is MarkdownDocument.TableBlock -> TableBlockView(block, onLinkClick, modifier)
        is MarkdownDocument.ImageBlock -> ImageBlockView(block, repoHtmlUrl, mediaByteCache, onLinkClick, onImageClick, modifier)
        is MarkdownDocument.ThematicBreak -> ThematicBreakView(modifier)
    }
}

@Composable
private fun HeadingBlockView(
    block: MarkdownDocument.Heading,
    onLinkClick: (String) -> Unit,
    modifier: Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val style = when (block.level()) {
        1 -> typo.h1
        2 -> typo.h2
        3 -> typo.h3
        4 -> typo.h4
        5 -> typo.h5
        else -> typo.h6
    }
    val topPad = when (block.level()) {
        1 -> 8.dp
        2 -> 14.dp
        3 -> 10.dp
        else -> 6.dp
    }
    Column(modifier = modifier.fillMaxWidth().padding(top = topPad, bottom = 4.dp)) {
        SelectionContainer {
            InlineRichText(
                inlines = block.inlines(),
                baseStyle = style,
                onLinkClick = onLinkClick
            )
        }
        if (block.level() <= 2) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParagraphBlockView(
    block: MarkdownDocument.Paragraph,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: ((String, String) -> Unit)?,
    modifier: Modifier
) {
    val typo = LocalSaltTypography.current
    val inlines = block.inlines()
    val hasInlineImages = remember(inlines) {
        inlines.any { it is MarkdownDocument.InlineImage }
    }
    if (!hasInlineImages) {
        SelectionContainer {
            InlineRichText(
                inlines = inlines,
                baseStyle = typo.body,
                onLinkClick = onLinkClick,
                modifier = modifier.fillMaxWidth()
            )
        }
        return
    }

    // Badge / inline-image paragraph: flow items horizontally like GitHub README
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val textBuffer = mutableListOf<MarkdownDocument.Inline>()
        fun flushText(): List<MarkdownDocument.Inline> {
            val copy = ArrayList(textBuffer)
            textBuffer.clear()
            return copy
        }
        for (inline in inlines) {
            if (inline is MarkdownDocument.InlineImage) {
                if (textBuffer.isNotEmpty()) {
                    val seg = flushText()
                    if (MarkdownDocument.plainText(seg).isNotBlank()) {
                        InlineRichText(seg, typo.body, onLinkClick)
                    }
                }
                val resolved = remember(inline.src(), repoHtmlUrl) {
                    MarkdownDocument.resolveImage(inline.src(), repoHtmlUrl)
                }
                SaltAsyncImage(
                    url = resolved,
                    alt = inline.alt() ?: "",
                    mediaByteCache = mediaByteCache,
                    inlineBadge = true,
                    onClick = if (resolved.isNotBlank()) {
                        {
                            if (onImageClick != null) onImageClick(resolved, inline.alt() ?: "")
                            else if (MarkdownDocument.isSafeExternalUri(resolved)) DesktopUtil.open(resolved)
                        }
                    } else null
                )
            } else {
                textBuffer.add(inline)
            }
        }
        if (textBuffer.isNotEmpty() && MarkdownDocument.plainText(textBuffer).isNotBlank()) {
            InlineRichText(textBuffer, typo.body, onLinkClick)
        }
    }
}

@Composable
private fun CodeBlockView(
    block: MarkdownDocument.CodeBlock,
    modifier: Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val dims = LocalSaltDimensions.current
    val shape = RoundedCornerShape(dims.codeRadius)
    var copied by remember(block) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.logInner)
            .border(1.dp, colors.border, shape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceAlt)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = block.language().orEmpty().ifBlank { "text" },
                style = typo.meta.copy(color = colors.muted),
                modifier = Modifier.weight(1f)
            )
            BasicText(
                text = if (copied) "已复制" else "复制",
                style = typo.meta.copy(color = colors.accent),
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable {
                        try {
                            Toolkit.getDefaultToolkit().systemClipboard
                                .setContents(StringSelection(block.code() ?: ""), null)
                            copied = true
                        } catch (_: RuntimeException) {
                        }
                    }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        val hScroll = rememberScrollState()
        SelectionContainer {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(12.dp)
            ) {
                BasicText(
                    text = block.code() ?: "",
                    style = typo.code
                )
            }
        }
    }
}

@Composable
private fun BlockQuoteView(
    block: MarkdownDocument.BlockQuote,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: ((String, String) -> Unit)?,
    modifier: Modifier
) {
    val colors = LocalSaltColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(colors.surfaceAlt)
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(colors.accentBlue)
        )
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (child in block.children()) {
                MarkdownBlockItem(child, repoHtmlUrl, mediaByteCache, onLinkClick, onImageClick)
            }
        }
    }
}

@Composable
private fun ListBlockView(
    block: MarkdownDocument.ListBlock,
    onLinkClick: (String) -> Unit,
    modifier: Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        val items = block.items()
        for (i in items.indices) {
            val item = items[i]
            val indentDp = (item.indentLevel().coerceAtLeast(0) * 18).dp
            val marker = when {
                item.checked() != null -> if (item.checked()) "☑" else "☐"
                block.ordered() -> "${block.startNumber() + i}."
                else -> "•"
            }
            val markerColor = if (item.checked() == true) colors.success else colors.accent
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = indentDp),
                verticalAlignment = Alignment.Top
            ) {
                BasicText(
                    text = marker,
                    style = typo.bodyBold.copy(color = markerColor),
                    modifier = Modifier.widthIn(min = 22.dp).padding(end = 6.dp)
                )
                SelectionContainer(modifier = Modifier.weight(1f)) {
                    InlineRichText(item.inlines(), typo.body, onLinkClick)
                }
            }
        }
    }
}

@Composable
private fun TableBlockView(
    block: MarkdownDocument.TableBlock,
    onLinkClick: (String) -> Unit,
    modifier: Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val shape = RoundedCornerShape(8.dp)
    val hScroll = rememberScrollState()
    val headers = block.headers()
    val rows = block.rows()
    val aligns = block.alignments()
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount <= 0) return

    // Compute uniform per-column widths across header + all rows so columns align cleanly
    val colWidths = remember(headers, rows, colCount) {
        fun estimateCellDp(inlines: List<MarkdownDocument.Inline>): Float {
            val plain = MarkdownDocument.plainText(inlines)
            var px = 28f
            for (ch in plain) {
                px += if (ch.code > 127) 14.5f else 8.2f
            }
            return px.coerceIn(104f, 280f)
        }
        List(colCount) { c ->
            var maxW = if (c < headers.size) estimateCellDp(headers[c]) else 104f
            for (row in rows) {
                if (c < row.size) {
                    val w = estimateCellDp(row[c])
                    if (w > maxW) maxW = w
                }
            }
            maxW.dp
        }
    }

    fun textAlignFor(col: Int): TextAlign {
        val a = if (col < aligns.size) aligns[col] else MarkdownDocument.Align.LEFT
        return when (a) {
            MarkdownDocument.Align.CENTER -> TextAlign.Center
            MarkdownDocument.Align.RIGHT -> TextAlign.End
            else -> TextAlign.Start
        }
    }

    fun boxAlignFor(col: Int): Alignment {
        val a = if (col < aligns.size) aligns[col] else MarkdownDocument.Align.LEFT
        return when (a) {
            MarkdownDocument.Align.CENTER -> Alignment.Center
            MarkdownDocument.Align.RIGHT -> Alignment.CenterEnd
            else -> Alignment.CenterStart
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, colors.border, shape)
            .horizontalScroll(hScroll)
    ) {
        Column {
            // Header row
            Row(modifier = Modifier.background(colors.surfaceAlt)) {
                for (c in 0 until colCount) {
                    val cellInlines = if (c < headers.size) headers[c] else emptyList()
                    Box(
                        modifier = Modifier
                            .width(colWidths[c])
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = boxAlignFor(c)
                    ) {
                        InlineRichText(
                            inlines = cellInlines,
                            baseStyle = typo.bodyBold.copy(textAlign = textAlignFor(c)),
                            onLinkClick = onLinkClick
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
            // Data rows
            for (r in rows.indices) {
                val rowBg = if (r % 2 == 1) colors.rowHover else Color.Transparent
                Row(modifier = Modifier.background(rowBg)) {
                    val rowCells = rows[r]
                    for (c in 0 until colCount) {
                        val cellInlines = if (c < rowCells.size) rowCells[c] else emptyList()
                        Box(
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = boxAlignFor(c)
                        ) {
                            SelectionContainer {
                                InlineRichText(
                                    inlines = cellInlines,
                                    baseStyle = typo.contentSecondary.copy(
                                        color = colors.textBody,
                                        textAlign = textAlignFor(c)
                                    ),
                                    onLinkClick = onLinkClick
                                )
                            }
                        }
                    }
                }
                if (r < rows.lastIndex) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
                }
            }
        }
    }
}

@Composable
private fun ImageBlockView(
    block: MarkdownDocument.ImageBlock,
    repoHtmlUrl: String,
    mediaByteCache: MediaByteCache,
    onLinkClick: (String) -> Unit,
    onImageClick: ((String, String) -> Unit)?,
    modifier: Modifier
) {
    val resolvedSrc = remember(block.src(), repoHtmlUrl) {
        MarkdownDocument.resolveImage(block.src(), repoHtmlUrl)
    }
    val linkHref = block.linkHref().orEmpty()
    val clickAction: (() -> Unit)? = when {
        linkHref.isNotBlank() -> { { onLinkClick(linkHref) } }
        resolvedSrc.isNotBlank() -> {
            {
                if (onImageClick != null) onImageClick(resolvedSrc, block.alt() ?: "")
                else if (MarkdownDocument.isSafeExternalUri(resolvedSrc)) DesktopUtil.open(resolvedSrc)
            }
        }
        else -> null
    }

    SaltAsyncImage(
        url = resolvedSrc,
        alt = block.alt() ?: "",
        mediaByteCache = mediaByteCache,
        inlineBadge = looksLikeBadgeUrl(resolvedSrc),
        onClick = clickAction,
        modifier = modifier
    )
}

@Composable
private fun ThematicBreakView(modifier: Modifier) {
    val colors = LocalSaltColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .height(1.dp)
            .background(colors.divider)
    )
}

@Composable
fun InlineRichText(
    inlines: List<MarkdownDocument.Inline>,
    baseStyle: TextStyle,
    onLinkClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current
    val inlineCodeSize = typo.code.fontSize
    val annotated: AnnotatedString = remember(inlines, colors, baseStyle, inlineCodeSize) {
        buildAnnotatedString {
            for (inline in inlines) {
                when (inline) {
                    is MarkdownDocument.Text -> append(inline.value())
                    is MarkdownDocument.Bold -> {
                        pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = colors.text))
                        append(inline.value())
                        pop()
                    }
                    is MarkdownDocument.Italic -> {
                        pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                        append(inline.value())
                        pop()
                    }
                    is MarkdownDocument.Strike -> {
                        pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = colors.muted))
                        append(inline.value())
                        pop()
                    }
                    is MarkdownDocument.InlineCode -> {
                        pushStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = inlineCodeSize,
                                background = colors.logInner,
                                color = colors.accentViolet
                            )
                        )
                        append(" ${inline.value()} ")
                        pop()
                    }
                    is MarkdownDocument.Link -> {
                        val href = inline.href() ?: ""
                        pushLink(
                            LinkAnnotation.Clickable(
                                tag = href,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = colors.accentBlue,
                                        textDecoration = TextDecoration.Underline
                                    )
                                ),
                                linkInteractionListener = { onLinkClick(href) }
                            )
                        )
                        append(inline.label())
                        pop()
                    }
                    is MarkdownDocument.InlineImage -> {
                        val alt = inline.alt().orEmpty().ifBlank { "图片" }
                        pushStyle(SpanStyle(color = colors.muted))
                        append("[$alt]")
                        pop()
                    }
                }
            }
        }
    }
    BasicText(text = annotated, style = baseStyle, modifier = modifier)
}


/**
 * Unified internal Markdown image viewer overlay shared across Market README preview,
 * full README reader window, and Plugin Detail / Installed changelog views.
 *
 * Supports zoom in/out/reset (buttons + wheel), drag-to-pan while zoomed, safe in-flight
 * cancellation when closed mid-load or switched rapidly, error retry, and backdrop/Esc dismiss
 * without disturbing the underlying page's scroll state.
 */
@Composable
fun SaltImageLightboxOverlay(
    imageUrl: String,
    altText: String,
    mediaByteCache: MediaByteCache,
    onDismiss: () -> Unit
) {
    val colors = LocalSaltColors.current
    val typo = LocalSaltTypography.current

    var zoom by remember(imageUrl) { mutableStateOf(1f) }
    var panX by remember(imageUrl) { mutableStateOf(0f) }
    var panY by remember(imageUrl) { mutableStateOf(0f) }
    var retryNonce by remember(imageUrl) { mutableStateOf(0) }
    var bitmap by remember(imageUrl, retryNonce) {
        mutableStateOf<ImageBitmap?>(ComposeMediaLoader.getDecodedIfPresent(imageUrl))
    }
    var loading by remember(imageUrl, retryNonce) { mutableStateOf(bitmap == null && imageUrl.isNotBlank()) }
    var errorMsg by remember(imageUrl, retryNonce) { mutableStateOf<String?>(if (imageUrl.isBlank()) "图片地址无效" else null) }

    DisposableEffect(imageUrl, retryNonce, mediaByteCache) {
        if (bitmap != null || imageUrl.isBlank()) {
            loading = false
            onDispose {}
        } else {
            loading = true
            errorMsg = null
            val sub = ComposeMediaLoader.loadAsync(imageUrl, mediaByteCache) { loaded, err ->
                if (loaded != null) {
                    bitmap = loaded
                    errorMsg = null
                } else {
                    errorMsg = err?.takeIf { it.isNotBlank() } ?: "图片加载失败"
                }
                loading = false
            }
            onDispose { sub.cancel() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.80f))
            .clickable { onDismiss() }
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BasicText(
                    text = altText.ifBlank { "图片查看器" },
                    style = typo.bodyBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                SaltButton("−", onClick = {
                    zoom = (zoom - 0.25f).coerceIn(0.5f, 4.0f)
                    if (zoom <= 1.01f) { panX = 0f; panY = 0f }
                })
                BasicText(
                    text = "${(zoom * 100).toInt()}%",
                    style = typo.meta.copy(color = colors.muted)
                )
                SaltButton("+", onClick = {
                    zoom = (zoom + 0.25f).coerceIn(0.5f, 4.0f)
                })
                SaltButton("重置", onClick = {
                    zoom = 1f
                    panX = 0f
                    panY = 0f
                })
                if (MarkdownDocument.isSafeExternalUri(imageUrl)) {
                    SaltButton("浏览器打开", onClick = { DesktopUtil.open(imageUrl) })
                }
                SaltButton("关闭", primary = true, onClick = onDismiss)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp, max = 600.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceAlt)
                    .clipToBounds()
                    .pointerInput(imageUrl) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (ev.type == PointerEventType.Scroll) {
                                    val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                    if (dy != 0f) {
                                        val next = (zoom + if (dy < 0f) 0.2f else -0.2f).coerceIn(0.5f, 4.0f)
                                        zoom = next
                                        if (next <= 1.01f) { panX = 0f; panY = 0f }
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(imageUrl) {
                        detectDragGestures { change, dragAmount ->
                            if (zoom > 1.01f) {
                                change.consume()
                                panX += dragAmount.x
                                panY += dragAmount.y
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val cur = bitmap
                when {
                    cur != null -> {
                        Image(
                            bitmap = cur,
                            contentDescription = altText,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 580.dp)
                                .graphicsLayer(
                                    scaleX = zoom,
                                    scaleY = zoom,
                                    translationX = panX,
                                    translationY = panY
                                )
                        )
                    }
                    loading -> {
                        BasicText("正在加载图片…", style = typo.body.copy(color = colors.muted))
                    }
                    else -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            BasicText(
                                text = errorMsg ?: "图片加载失败",
                                style = typo.body.copy(color = colors.danger)
                            )
                            if (imageUrl.isNotBlank()) {
                                SaltButton("重试加载", onClick = { retryNonce++ })
                            }
                        }
                    }
                }
            }
        }
    }
}
