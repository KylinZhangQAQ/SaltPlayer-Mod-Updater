package dev.saltupdater.ui;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java GitHub-Flavored Markdown parser shared by the detail preview and
 * standalone README reader. Supports headings (H1-H6 + TOC anchors), paragraphs,
 * fenced code blocks, blockquotes, ordered/unordered/task lists, tables,
 * images/GIFs, links, inline formatting, horizontal rules, and common safe
 * GitHub README HTML tags.
 */
public final class MarkdownDocument {
    public enum Align {
        LEFT, CENTER, RIGHT
    }

    /** Click destination selected for a rendered Markdown image or hyperlink. */
    public enum ClickKind {
        NONE, IMAGE, LINK
    }

    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            ".png", ".jpg", ".jpeg", ".jfif", ".gif", ".webp", ".svg", ".bmp", ".ico", ".avif", ".tif", ".tiff"
    );

    public sealed interface Block permits Heading, Paragraph, CodeBlock, BlockQuote,
            ListBlock, TableBlock, ImageBlock, ThematicBreak {
    }

    public record Heading(int level, String plainText, List<Inline> inlines, String anchorId) implements Block {
    }

    public record Paragraph(List<Inline> inlines) implements Block {
    }

    public record CodeBlock(String language, String code) implements Block {
    }

    public record BlockQuote(List<Block> children) implements Block {
    }

    public record ListItem(Boolean checked, int indentLevel, List<Inline> inlines) {
    }

    public record ListBlock(boolean ordered, int startNumber, List<ListItem> items) implements Block {
    }

    public record TableBlock(List<List<Inline>> headers,
                             List<List<List<Inline>>> rows,
                             List<Align> alignments) implements Block {
    }

    public record ImageBlock(String alt, String src, String linkHref) implements Block {
    }

    public record ThematicBreak() implements Block {
    }

    public sealed interface Inline permits Text, Bold, Italic, Strike, InlineCode, Link, InlineImage {
    }

    public record Text(String value) implements Inline {
    }

    public record Bold(String value) implements Inline {
    }

    public record Italic(String value) implements Inline {
    }

    public record Strike(String value) implements Inline {
    }

    public record InlineCode(String value) implements Inline {
    }

    public record Link(String label, String href) implements Inline {
    }

    public record InlineImage(String alt, String src) implements Inline {
    }

    public record Preview(MarkdownDocument document, boolean truncated) {
    }

    public record RepoDocTarget(String path, String anchor, String rawUrl, String webUrl) {
    }

    private static final Pattern LINKED_IMAGE = Pattern.compile(
            "^\\[!\\[([^\\]]*)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)$");
    private static final Pattern STANDALONE_IMAGE = Pattern.compile(
            "^!\\[([^\\]]*)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)$");
    private static final Pattern HTML_IMG = Pattern.compile(
            "<img\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_A_BLOCK = Pattern.compile(
            "<a\\b[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_HEADING = Pattern.compile(
            "^<h([1-6])\\b[^>]*>(.*?)</h\\1>$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_ATTR = Pattern.compile(
            "([a-zA-Z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    private static final Pattern ORDERED_ITEM = Pattern.compile("^\\s*(\\d{1,4})[.)]\\s+(.*)$");
    private static final Pattern UNORDERED_ITEM = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern TASK_PREFIX = Pattern.compile("^\\[([ xX])]\\s+(.*)$");
    private static final Pattern TABLE_SEP = Pattern.compile("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?$");

    private static final Pattern INLINE_TOKEN = Pattern.compile(
            "`([^`]+)`"
                    + "|!\\[([^\\]]*)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)"
                    + "|\\[([^\\]]+)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)"
                    + "|\\*\\*([^*]+)\\*\\*"
                    + "|__([^_]+)__"
                    + "|~~([^~]+)~~"
                    + "|(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)"
                    + "|<a\\b[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>"
                    + "|<img\\b([^>]*)>"
                    + "|<(?:b|strong)>(.*?)</(?:b|strong)>"
                    + "|<(?:i|em)>(.*?)</(?:i|em)>"
                    + "|<code>(.*?)</code>"
                    + "|<(?:del|s)>(.*?)</(?:del|s)>"
                    + "|(https?://[^\\s<>()\\[\\]\"']+)",
            Pattern.CASE_INSENSITIVE);

    private final List<Block> blocks;
    private final List<Heading> headings;

    private MarkdownDocument(List<Block> blocks) {
        this.blocks = List.copyOf(blocks);
        List<Heading> found = new ArrayList<>();
        collectHeadings(this.blocks, found);
        this.headings = List.copyOf(found);
    }

    public List<Block> blocks() {
        return blocks;
    }

    public List<Heading> headings() {
        return headings;
    }

    public boolean isEmpty() {
        return blocks.isEmpty();
    }

    /** Builds a clean preview slice without breaking any block mid-structure. */
    public Preview preview(int maxBlocks, int maxChars) {
        if (blocks.size() <= maxBlocks && approxLength(blocks) <= maxChars) {
            return new Preview(this, false);
        }
        List<Block> slice = new ArrayList<>();
        int chars = 0;
        boolean truncated = false;
        for (Block block : blocks) {
            int cost = approxBlockLength(block);
            if (!slice.isEmpty() && (slice.size() >= maxBlocks || chars + cost > maxChars)) {
                truncated = true;
                break;
            }
            slice.add(block);
            chars += cost;
        }
        if (slice.size() < blocks.size()) {
            truncated = true;
        }
        return new Preview(new MarkdownDocument(slice), truncated);
    }

    public static MarkdownDocument parse(String markdown) {
        String source = markdown == null ? "" : markdown.replace("\r\n", "\n").replace('\r', '\n');
        // Strip dangerous HTML blocks up front.
        source = source.replaceAll("(?is)<(script|style|iframe|object|embed)[^>]*>.*?</\\1>", "");
        source = source.replaceAll("(?is)<!--.*?-->", "");
        String[] lines = source.split("\n", -1);
        Map<String, Integer> anchorCounts = new HashMap<>();
        List<Block> blocks = parseBlocks(lines, 0, lines.length, anchorCounts);
        return new MarkdownDocument(blocks);
    }

    private static List<Block> parseBlocks(String[] lines, int start, int end, Map<String, Integer> anchors) {
        List<Block> out = new ArrayList<>();
        int i = start;
        while (i < end) {
            String raw = lines[i];
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                i++;
                continue;
            }
            // Skip pure layout wrapper tags commonly used in GitHub README headers.
            if (trimmed.matches("(?i)</?(div|section|header|footer|details|center|picture|source|p)(\\s+[^>]*)?>")) {
                i++;
                continue;
            }
            // <summary>...</summary> -> treat as bold subheading line.
            if (trimmed.matches("(?i)^<summary\\b[^>]*>.*</summary>$")) {
                String inner = stripTags(trimmed);
                if (!inner.isBlank()) {
                    out.add(new Paragraph(List.of(new Bold(inner))));
                }
                i++;
                continue;
            }

            // Fenced code block (``` or ~~~).
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                String fence = trimmed.startsWith("```") ? "```" : "~~~";
                String lang = trimmed.substring(fence.length()).trim();
                int space = lang.indexOf(' ');
                if (space > 0) {
                    lang = lang.substring(0, space);
                }
                StringBuilder code = new StringBuilder();
                i++;
                while (i < end && !lines[i].trim().startsWith(fence)) {
                    if (code.length() > 0) {
                        code.append('\n');
                    }
                    code.append(lines[i]);
                    i++;
                }
                if (i < end) {
                    i++; // consume closing fence
                }
                out.add(new CodeBlock(lang, code.toString()));
                continue;
            }

            // Horizontal rule.
            if (trimmed.matches("^([-*_])(?:\\s*\\1){2,}$")) {
                out.add(new ThematicBreak());
                i++;
                continue;
            }

            // ATX heading (# .. ######).
            if (trimmed.startsWith("#")) {
                int level = 0;
                while (level < trimmed.length() && trimmed.charAt(level) == '#') {
                    level++;
                }
                if (level >= 1 && level <= 6
                        && (level == trimmed.length() || Character.isWhitespace(trimmed.charAt(level)))) {
                    String text = trimmed.substring(level).replaceAll("\\s+#+\\s*$", "").trim();
                    List<Inline> inlines = parseInlines(text);
                    String plain = plainText(inlines);
                    out.add(new Heading(level, plain, inlines, uniqueAnchor(plain, anchors)));
                    i++;
                    continue;
                }
            }

            // HTML heading <h1>..</h1>.
            Matcher htmlH = HTML_HEADING.matcher(trimmed);
            if (htmlH.matches()) {
                int level = Integer.parseInt(htmlH.group(1));
                List<Inline> inlines = parseInlines(htmlH.group(2).trim());
                String plain = plainText(inlines);
                out.add(new Heading(level, plain, inlines, uniqueAnchor(plain, anchors)));
                i++;
                continue;
            }

            // Linked standalone image [![alt](src)](href).
            Matcher linkedImg = LINKED_IMAGE.matcher(trimmed);
            if (linkedImg.matches()) {
                out.add(new ImageBlock(linkedImg.group(1), linkedImg.group(2), linkedImg.group(3)));
                i++;
                continue;
            }

            // Standalone image ![alt](src).
            Matcher singleImg = STANDALONE_IMAGE.matcher(trimmed);
            if (singleImg.matches()) {
                out.add(new ImageBlock(singleImg.group(1), singleImg.group(2), ""));
                i++;
                continue;
            }

            // Multi-line or single-line HTML <a ...>...<img ...>...</a> or <p ...><img ...></p>.
            if (trimmed.startsWith("<")) {
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (lower.startsWith("<a ") || lower.startsWith("<a\t") || lower.contains("<img")) {
                    StringBuilder htmlChunk = new StringBuilder(trimmed);
                    int j = i + 1;
                    // Collect multi-line <a ...>...</a> blocks so nested <img> / <span> keep outer href.
                    if (lower.startsWith("<a") && !lower.contains("</a>")) {
                        while (j < end) {
                            String next = lines[j].trim();
                            htmlChunk.append(' ').append(next);
                            j++;
                            if (next.toLowerCase(Locale.ROOT).contains("</a>")) {
                                break;
                            }
                        }
                    }
                    String chunk = htmlChunk.toString();
                    if (chunk.toLowerCase(Locale.ROOT).contains("<img")) {
                        List<Block> htmlBlocks = extractStandaloneHtmlBlocks(chunk);
                        if (!htmlBlocks.isEmpty()) {
                            out.addAll(htmlBlocks);
                            i = j;
                            continue;
                        }
                    }
                }
            }

            // Blockquote (> ...).
            if (trimmed.startsWith(">")) {
                List<String> quoteLines = new ArrayList<>();
                while (i < end && lines[i].trim().startsWith(">")) {
                    String q = lines[i].trim().substring(1);
                    if (q.startsWith(" ")) {
                        q = q.substring(1);
                    }
                    quoteLines.add(q);
                    i++;
                }
                String[] arr = quoteLines.toArray(new String[0]);
                List<Block> children = parseBlocks(arr, 0, arr.length, anchors);
                if (!children.isEmpty()) {
                    out.add(new BlockQuote(children));
                }
                continue;
            }

            // Pipe table (header row + separator row).
            if (trimmed.contains("|") && i + 1 < end && TABLE_SEP.matcher(lines[i + 1].trim()).matches()) {
                List<String> headerCells = splitTableRow(trimmed);
                List<Align> aligns = parseTableAlignments(lines[i + 1].trim(), headerCells.size());
                List<List<Inline>> headers = new ArrayList<>();
                for (String cell : headerCells) {
                    headers.add(parseInlines(cell));
                }
                i += 2;
                List<List<List<Inline>>> rows = new ArrayList<>();
                while (i < end) {
                    String rowLine = lines[i].trim();
                    if (rowLine.isEmpty() || !rowLine.contains("|")) {
                        break;
                    }
                    List<String> cells = splitTableRow(rowLine);
                    List<List<Inline>> parsedRow = new ArrayList<>();
                    for (int c = 0; c < Math.max(headerCells.size(), cells.size()); c++) {
                        String cell = c < cells.size() ? cells.get(c) : "";
                        parsedRow.add(parseInlines(cell));
                    }
                    rows.add(parsedRow);
                    i++;
                }
                out.add(new TableBlock(headers, rows, aligns));
                continue;
            }

            // Unordered list (-, *, +) or task list (- [x] / - [ ]).
            Matcher unordered = UNORDERED_ITEM.matcher(raw);
            if (unordered.matches()) {
                List<ListItem> items = new ArrayList<>();
                while (i < end) {
                    Matcher m = UNORDERED_ITEM.matcher(lines[i]);
                    if (!m.matches()) {
                        break;
                    }
                    String body = m.group(1).trim();
                    int indentLevel = leadingIndentLevel(lines[i]);
                    Boolean checked = null;
                    Matcher task = TASK_PREFIX.matcher(body);
                    if (task.matches()) {
                        checked = !" ".equals(task.group(1));
                        body = task.group(2).trim();
                    }
                    i++;
                    // Absorb indented continuation lines.
                    StringBuilder full = new StringBuilder(body);
                    while (i < end && isContinuationLine(lines[i])) {
                        full.append(' ').append(lines[i].trim());
                        i++;
                    }
                    items.add(new ListItem(checked, indentLevel, parseInlines(full.toString())));
                }
                out.add(new ListBlock(false, 1, items));
                continue;
            }

            // Ordered list (1. / 1)).
            Matcher ordered = ORDERED_ITEM.matcher(raw);
            if (ordered.matches()) {
                int startNum = 1;
                try {
                    startNum = Integer.parseInt(ordered.group(1));
                } catch (NumberFormatException ignored) {
                    startNum = 1;
                }
                List<ListItem> items = new ArrayList<>();
                while (i < end) {
                    Matcher m = ORDERED_ITEM.matcher(lines[i]);
                    if (!m.matches()) {
                        break;
                    }
                    String body = m.group(2).trim();
                    int indentLevel = leadingIndentLevel(lines[i]);
                    i++;
                    StringBuilder full = new StringBuilder(body);
                    while (i < end && isContinuationLine(lines[i])) {
                        full.append(' ').append(lines[i].trim());
                        i++;
                    }
                    items.add(new ListItem(null, indentLevel, parseInlines(full.toString())));
                }
                out.add(new ListBlock(true, startNum, items));
                continue;
            }

            // Paragraph: collect contiguous non-block lines.
            StringBuilder para = new StringBuilder();
            while (i < end) {
                String line = lines[i];
                String t = line.trim();
                if (t.isEmpty() || startsNewBlock(lines, i)) {
                    break;
                }
                if (para.length() > 0) {
                    // Preserve explicit Markdown line break (two trailing spaces or <br>).
                    if (para.toString().endsWith("  ") || t.matches("(?i)^<br\\s*/?>$")) {
                        para.append('\n');
                    } else {
                        para.append(' ');
                    }
                }
                para.append(t.replaceAll("(?i)<br\\s*/?>", "\n"));
                i++;
            }
            String content = para.toString().trim();
            if (!content.isEmpty()) {
                List<Inline> inlines = parseInlines(content);
                if (!inlines.isEmpty()) {
                    out.add(new Paragraph(inlines));
                }
            }
        }
        return out;
    }

    private static boolean isContinuationLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        if (!line.startsWith("  ") && !line.startsWith("\t")) {
            return false;
        }
        String t = line.trim();
        return !t.startsWith("```") && !t.startsWith("~~~")
                && !UNORDERED_ITEM.matcher(line).matches()
                && !ORDERED_ITEM.matcher(line).matches();
    }

    private static boolean startsNewBlock(String[] lines, int index) {
        String raw = lines[index];
        String t = raw.trim();
        if (t.startsWith("```") || t.startsWith("~~~") || t.startsWith(">")
                || t.matches("^([-*_])(?:\\s*\\1){2,}$")
                || t.matches("^#{1,6}(\\s+.*|$)")
                || UNORDERED_ITEM.matcher(raw).matches()
                || ORDERED_ITEM.matcher(raw).matches()
                || LINKED_IMAGE.matcher(t).matches()
                || STANDALONE_IMAGE.matcher(t).matches()
                || HTML_HEADING.matcher(t).matches()) {
            return true;
        }
        if (t.contains("|") && index + 1 < lines.length && TABLE_SEP.matcher(lines[index + 1].trim()).matches()) {
            return true;
        }
        return false;
    }

    /**
     * Extracts ImageBlocks (and linked text spans if present) from single-line
     * or multi-line HTML &lt;a&gt;/&lt;img&gt; blocks, preserving outer &lt;a href&gt;
     * for every nested &lt;img&gt; and text node.
     */
    private static List<Block> extractStandaloneHtmlBlocks(String html) {
        String stripped = html.replaceAll("(?i)</?(p|div|center)(\\s+[^>]*)?>", "").trim();
        List<Block> found = new ArrayList<>();
        Matcher aBlock = HTML_A_BLOCK.matcher(stripped);
        StringBuffer rest = new StringBuffer();
        while (aBlock.find()) {
            String href = unescapeHtml(aBlock.group(1));
            String inner = aBlock.group(2);
            Matcher innerImg = HTML_IMG.matcher(inner);
            StringBuffer innerRest = new StringBuffer();
            boolean hadImg = false;
            while (innerImg.find()) {
                Map<String, String> attrs = parseAttrs(innerImg.group(1));
                String src = attrs.getOrDefault("src", "");
                if (!src.isBlank()) {
                    found.add(new ImageBlock(attrs.getOrDefault("alt", ""), src, href));
                    hadImg = true;
                }
                innerImg.appendReplacement(innerRest, "");
            }
            innerImg.appendTail(innerRest);
            String labelText = unescapeHtml(stripTags(innerRest.toString())).trim();
            if (!labelText.isBlank()) {
                found.add(new Paragraph(List.of(new Link(labelText, href))));
            }
            if (hadImg || !labelText.isBlank()) {
                aBlock.appendReplacement(rest, "");
            } else {
                aBlock.appendReplacement(rest, Matcher.quoteReplacement(aBlock.group(0)));
            }
        }
        aBlock.appendTail(rest);

        Matcher img = HTML_IMG.matcher(rest.toString());
        StringBuffer rest2 = new StringBuffer();
        while (img.find()) {
            Map<String, String> attrs = parseAttrs(img.group(1));
            String src = attrs.getOrDefault("src", "");
            if (!src.isBlank()) {
                found.add(new ImageBlock(attrs.getOrDefault("alt", ""), src, ""));
            }
            img.appendReplacement(rest2, "");
        }
        img.appendTail(rest2);
        if (!stripTags(rest2.toString()).isBlank()) {
            return List.of();
        }
        return found;
    }

    public static List<Inline> parseInlines(String raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Inline> out = new ArrayList<>();
        Matcher m = INLINE_TOKEN.matcher(raw);
        int cursor = 0;
        while (m.find()) {
            if (m.start() > cursor) {
                addText(out, raw.substring(cursor, m.start()));
            }
            if (m.group(1) != null) {
                out.add(new InlineCode(unescapeHtml(m.group(1))));
            } else if (m.group(3) != null) {
                out.add(new InlineImage(unescapeHtml(m.group(2)), m.group(3)));
            } else if (m.group(5) != null) {
                out.add(new Link(unescapeHtml(stripTags(m.group(4))), m.group(5)));
            } else if (m.group(6) != null) {
                appendBoldWithLinks(out, m.group(6));
            } else if (m.group(7) != null) {
                appendBoldWithLinks(out, m.group(7));
            } else if (m.group(8) != null) {
                out.add(new Strike(unescapeHtml(stripTags(m.group(8)))));
            } else if (m.group(9) != null) {
                out.add(new Italic(unescapeHtml(stripTags(m.group(9)))));
            } else if (m.group(10) != null) {
                String label = unescapeHtml(stripTags(m.group(11)));
                out.add(new Link(label.isBlank() ? m.group(10) : label, m.group(10)));
            } else if (m.group(12) != null) {
                Map<String, String> attrs = parseAttrs(m.group(12));
                String src = attrs.getOrDefault("src", "");
                if (!src.isBlank()) {
                    out.add(new InlineImage(attrs.getOrDefault("alt", ""), src));
                }
            } else if (m.group(13) != null) {
                out.add(new Bold(unescapeHtml(stripTags(m.group(13)))));
            } else if (m.group(14) != null) {
                out.add(new Italic(unescapeHtml(stripTags(m.group(14)))));
            } else if (m.group(15) != null) {
                out.add(new InlineCode(unescapeHtml(m.group(15))));
            } else if (m.group(16) != null) {
                out.add(new Strike(unescapeHtml(stripTags(m.group(16)))));
            } else if (m.group(17) != null) {
                String url = trimTrailingPunctuation(m.group(17));
                out.add(new Link(url, url));
                if (url.length() < m.group(17).length()) {
                    addText(out, m.group(17).substring(url.length()));
                }
            }
            cursor = m.end();
        }
        if (cursor < raw.length()) {
            addText(out, raw.substring(cursor));
        }
        return out;
    }

    private static final Pattern INNER_LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");

    private static void appendBoldWithLinks(List<Inline> out, String boldBody) {
        if (boldBody == null || boldBody.isEmpty()) {
            return;
        }
        Matcher lm = INNER_LINK.matcher(boldBody);
        int cursor = 0;
        boolean matched = false;
        while (lm.find()) {
            matched = true;
            if (lm.start() > cursor) {
                String before = unescapeHtml(stripTags(boldBody.substring(cursor, lm.start())));
                if (!before.isEmpty()) {
                    out.add(new Bold(before));
                }
            }
            out.add(new Link(unescapeHtml(stripTags(lm.group(1))), lm.group(2)));
            cursor = lm.end();
        }
        if (!matched) {
            out.add(new Bold(unescapeHtml(stripTags(boldBody))));
        } else if (cursor < boldBody.length()) {
            String after = unescapeHtml(stripTags(boldBody.substring(cursor)));
            if (!after.isEmpty()) {
                out.add(new Bold(after));
            }
        }
    }

    private static int leadingIndentLevel(String line) {
        if (line == null) {
            return 0;
        }
        int spaces = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                spaces++;
            } else if (c == '\t') {
                spaces += 4;
            } else {
                break;
            }
        }
        return Math.min(4, spaces / 2);
    }

    private static void addText(List<Inline> out, String segment) {
        String clean = unescapeHtml(stripTags(segment));
        if (!clean.isEmpty()) {
            out.add(new Text(clean));
        }
    }

    private static String trimTrailingPunctuation(String url) {
        int end = url.length();
        while (end > 0) {
            char c = url.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?') {
                end--;
            } else {
                break;
            }
        }
        return url.substring(0, end);
    }

    private static List<String> splitTableRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) {
            s = s.substring(1);
        }
        if (s.endsWith("|")) {
            s = s.substring(0, s.length() - 1);
        }
        String[] parts = s.split("(?<!\\\\)\\|", -1);
        List<String> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(part.replace("\\|", "|").trim());
        }
        return cells;
    }

    private static List<Align> parseTableAlignments(String sepLine, int count) {
        List<String> parts = splitTableRow(sepLine);
        List<Align> aligns = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String p = i < parts.size() ? parts.get(i).trim() : "";
            boolean left = p.startsWith(":");
            boolean right = p.endsWith(":");
            if (left && right) {
                aligns.add(Align.CENTER);
            } else if (right) {
                aligns.add(Align.RIGHT);
            } else {
                aligns.add(Align.LEFT);
            }
        }
        return aligns;
    }

    private static Map<String, String> parseAttrs(String attrText) {
        Map<String, String> attrs = new HashMap<>();
        Matcher m = HTML_ATTR.matcher(attrText == null ? "" : attrText);
        while (m.find()) {
            String key = m.group(1).toLowerCase(Locale.ROOT);
            String val = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
            attrs.put(key, unescapeHtml(val == null ? "" : val));
        }
        return attrs;
    }

    private static String stripTags(String text) {
        return text == null ? "" : text.replaceAll("<[^>]+>", "");
    }

    private static String unescapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ");
    }

    private static void collectHeadings(List<Block> blocks, List<Heading> target) {
        for (Block block : blocks) {
            if (block instanceof Heading h) {
                target.add(h);
            } else if (block instanceof BlockQuote q) {
                collectHeadings(q.children(), target);
            }
        }
    }

    private static String uniqueAnchor(String title, Map<String, Integer> counts) {
        String base = slugify(title);
        int seen = counts.getOrDefault(base, 0);
        counts.put(base, seen + 1);
        return seen == 0 ? base : base + "-" + seen;
    }

    public static String slugify(String text) {
        if (text == null || text.isBlank()) {
            return "section";
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        boolean dash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_' || c >= 0x4E00) {
                sb.append(c);
                dash = false;
            } else if (Character.isWhitespace(c) || c == '-') {
                if (!dash && sb.length() > 0) {
                    sb.append('-');
                    dash = true;
                }
            }
        }
        String result = sb.toString().replaceAll("-+$", "");
        return result.isEmpty() ? "section" : result;
    }

    public static String plainText(List<Inline> inlines) {
        StringBuilder sb = new StringBuilder();
        for (Inline inline : inlines) {
            if (inline instanceof Text t) {
                sb.append(t.value());
            } else if (inline instanceof Bold b) {
                sb.append(b.value());
            } else if (inline instanceof Italic it) {
                sb.append(it.value());
            } else if (inline instanceof Strike s) {
                sb.append(s.value());
            } else if (inline instanceof InlineCode c) {
                sb.append(c.value());
            } else if (inline instanceof Link l) {
                sb.append(l.label());
            } else if (inline instanceof InlineImage img && !img.alt().isBlank()) {
                sb.append(img.alt());
            }
        }
        return sb.toString();
    }

    /** Validates that an external URI uses a safe scheme (http, https, or mailto). */
    public static boolean isSafeExternalUri(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim().replace(" ", "%20"));
            String scheme = uri.getScheme();
            if (scheme == null) {
                return false;
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            return "https".equals(lower) || "http".equals(lower) || "mailto".equals(lower);
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Returns whether a Markdown link target clearly points at an image resource
     * (by its path extension). Query strings and fragments are ignored, relative
     * repository paths are accepted, and non-HTTP schemes are rejected.
     */
    public static boolean isImageUrl(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.startsWith("#")) {
            return false;
        }
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        int fragment = value.indexOf('#');
        if (fragment >= 0) {
            value = value.substring(0, fragment);
        }
        value = value.trim();
        if (value.isEmpty() || value.endsWith("/") || value.endsWith("\\")) {
            return false;
        }
        String path = value;
        try {
            URI uri = URI.create(value.replace(" ", "%20"));
            String scheme = uri.getScheme();
            if (scheme != null) {
                String lowerScheme = scheme.toLowerCase(Locale.ROOT);
                if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                    return false;
                }
            }
            if (uri.getPath() != null && !uri.getPath().isEmpty()) {
                path = uri.getPath();
            }
        } catch (Exception ignored) {
            int schemeEnd = value.indexOf("://");
            if (schemeEnd > 0) {
                String lowerScheme = value.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
                if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                    return false;
                }
            }
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return false;
        }
        return IMAGE_EXTENSIONS.contains(name.substring(dot).toLowerCase(Locale.ROOT));
    }

    /**
     * Rendered image clicks always target the internal viewer while the image
     * source is present; an outer link never turns a displayed image into a
     * browser navigation.
     */
    public static ClickKind clickKindForRenderedImage(String resolvedSrc) {
        return resolvedSrc == null || resolvedSrc.isBlank() ? ClickKind.NONE : ClickKind.IMAGE;
    }

    /** Classifies a hyperlink click: clear image URLs use the internal viewer, everything else keeps the link handler. */
    public static ClickKind clickKindForLink(String rawHref) {
        return isImageUrl(rawHref) ? ClickKind.IMAGE : ClickKind.LINK;
    }

    /**
     * Resolves a relative Markdown link (such as {@code docs/usage.md} or
     * {@code docs/usage.md#section}) inside the current GitHub repository.
     * Returns {@code null} for external URLs or non-Markdown targets.
     */
    public static RepoDocTarget resolveRepoMarkdown(String rawHref, String repoHtmlUrl, String currentDocPath) {
        if (rawHref == null || rawHref.isBlank() || repoHtmlUrl == null || repoHtmlUrl.isBlank()) {
            return null;
        }
        String trimmed = rawHref.trim();
        if (trimmed.startsWith("#")) {
            return null;
        }
        String cleanRepo = repoHtmlUrl.replaceAll("/+$", "");
        if (!cleanRepo.startsWith("https://github.com/")) {
            return null;
        }
        String ownerRepo = cleanRepo.substring("https://github.com/".length());
        String anchor = "";
        int hash = trimmed.indexOf('#');
        String pathPart = hash >= 0 ? trimmed.substring(0, hash) : trimmed;
        if (hash >= 0) {
            anchor = trimmed.substring(hash + 1);
        }
        String lower = pathPart.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
            // Also recognize same-repo GitHub blob .md URLs.
            String blobPrefix = cleanRepo + "/blob/";
            if (pathPart.startsWith(blobPrefix) && lower.endsWith(".md")) {
                String afterBlob = pathPart.substring(blobPrefix.length());
                int slash = afterBlob.indexOf('/');
                if (slash > 0) {
                    String branch = afterBlob.substring(0, slash);
                    String rel = afterBlob.substring(slash + 1);
                    String rawUrl = "https://raw.githubusercontent.com/" + ownerRepo + "/" + branch + "/"
                            + rel.replace(" ", "%20");
                    return new RepoDocTarget(rel, anchor, rawUrl, pathPart);
                }
            }
            return null;
        }
        if (!lower.endsWith(".md") && !lower.endsWith(".markdown")) {
            return null;
        }
        // Resolve relative to the directory of currentDocPath (e.g. "docs/README.md" -> "docs/").
        String baseDir = "";
        if (currentDocPath != null && !currentDocPath.isBlank()) {
            int lastSlash = currentDocPath.lastIndexOf('/');
            if (lastSlash >= 0) {
                baseDir = currentDocPath.substring(0, lastSlash + 1);
            }
        }
        String resolvedPath;
        try {
            URI base = URI.create("https://example.invalid/" + baseDir.replace(" ", "%20"));
            URI target = base.resolve(pathPart.replaceFirst("^/+", "").replace(" ", "%20"));
            resolvedPath = target.getPath().replaceFirst("^/+", "");
        } catch (Exception ignored) {
            resolvedPath = pathPart.replaceFirst("^/+", "");
        }
        if (resolvedPath.isBlank()) {
            return null;
        }
        String encodedPath = resolvedPath.replace(" ", "%20");
        String rawUrl = "https://raw.githubusercontent.com/" + ownerRepo + "/HEAD/" + encodedPath;
        String webUrl = cleanRepo + "/blob/HEAD/" + encodedPath + (anchor.isBlank() ? "" : "#" + anchor);
        return new RepoDocTarget(resolvedPath, anchor, rawUrl, webUrl);
    }

    /** Resolves a Markdown link against the GitHub repository URL. */
    public static String resolveLink(String raw, String repoHtmlUrl) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("#")) {
            return trimmed;
        }
        if (trimmed.contains("://") || trimmed.toLowerCase(Locale.ROOT).startsWith("mailto:")) {
            return trimmed;
        }
        if (repoHtmlUrl == null || repoHtmlUrl.isBlank()) {
            return trimmed;
        }
        String base = repoHtmlUrl.replaceAll("/+$", "") + "/blob/HEAD/";
        try {
            return URI.create(base).resolve(trimmed.replaceFirst("^/+", "").replace(" ", "%20")).toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Resolves a Markdown image source against GitHub raw content URLs. */
    public static String resolveImage(String raw, String repoHtmlUrl) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            if (trimmed.contains("github.com/") && trimmed.contains("/blob/") && !trimmed.contains("raw=1")) {
                return trimmed + (trimmed.contains("?") ? "&raw=1" : "?raw=1");
            }
            return trimmed;
        }
        if (repoHtmlUrl == null || repoHtmlUrl.isBlank()) {
            return "";
        }
        String cleanRepo = repoHtmlUrl.replaceAll("/+$", "");
        String rawBase;
        if (cleanRepo.startsWith("https://github.com/")) {
            rawBase = "https://raw.githubusercontent.com/"
                    + cleanRepo.substring("https://github.com/".length()) + "/HEAD/";
        } else {
            rawBase = cleanRepo + "/raw/HEAD/";
        }
        try {
            return URI.create(rawBase).resolve(trimmed.replaceFirst("^/+", "").replace(" ", "%20")).toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static int approxLength(List<Block> blocks) {
        int total = 0;
        for (Block b : blocks) {
            total += approxBlockLength(b);
        }
        return total;
    }

    private static int approxBlockLength(Block block) {
        if (block instanceof Heading h) {
            return h.plainText().length() + 40;
        }
        if (block instanceof Paragraph p) {
            return plainText(p.inlines()).length() + 20;
        }
        if (block instanceof CodeBlock c) {
            return Math.min(600, c.code().length() + 80);
        }
        if (block instanceof BlockQuote q) {
            return approxLength(q.children()) + 30;
        }
        if (block instanceof ListBlock l) {
            int sum = 30;
            for (ListItem item : l.items()) {
                sum += plainText(item.inlines()).length() + 16;
            }
            return sum;
        }
        if (block instanceof TableBlock t) {
            return 120 + t.rows().size() * 60;
        }
        if (block instanceof ImageBlock) {
            return 220;
        }
        return 20;
    }
}
