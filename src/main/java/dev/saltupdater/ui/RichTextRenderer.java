package dev.saltupdater.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts GitHub Markdown / Steam HTML fragments into safe HTML for JEditorPane. */
public final class RichTextRenderer {
    private static final Pattern IMAGE = Pattern.compile("!\\[([^\\]]*)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");
    private static final Pattern RAW_IMG = Pattern.compile("<img\\b[^>]*src=[\"']([^\"']+)[\"'][^>]*>",
            Pattern.CASE_INSENSITIVE);

    private RichTextRenderer() {
    }

    public static String markdownToHtml(String markdown) {
        String source = markdown == null ? "" : markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = source.split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean inCode = false;
        boolean inList = false;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                if (inCode) {
                    out.append("</pre>");
                    inCode = false;
                } else {
                    out.append("<pre>");
                    inCode = true;
                }
                continue;
            }
            if (inCode) {
                out.append(escape(line)).append('\n');
                continue;
            }
            // Layout-only HTML wrappers from GitHub README headers.
            if (trimmed.matches("(?i)</?div[^>]*>")) {
                continue;
            }
            if (trimmed.startsWith("<") && trimmed.contains(">")) {
                if (inList) {
                    out.append("</ul>");
                    inList = false;
                }
                out.append(sanitizeHtml(line)).append('\n');
                continue;
            }
            if (trimmed.startsWith("|")) {
                if (inList) {
                    out.append("</ul>");
                    inList = false;
                }
                List<String> rows = new ArrayList<>();
                while (index < lines.length && lines[index].trim().startsWith("|")) {
                    rows.add(lines[index]);
                    index++;
                }
                index--;
                out.append("<table width=\"100%\" cellspacing=\"0\" cellpadding=\"4\">");
                boolean header = true;
                for (String row : rows) {
                    if (row.matches("^\\s*\\|?\\s*:?-+:?.*")) {
                        continue;
                    }
                    String[] cells = row.trim().replaceAll("^\\||\\|$", "").split("\\|");
                    out.append("<tr>");
                    for (String cell : cells) {
                        String tag = header ? "th" : "td";
                        out.append('<').append(tag).append('>')
                                .append(inline(cell.trim())).append("</").append(tag).append('>');
                    }
                    out.append("</tr>");
                    header = false;
                }
                out.append("</table>");
                continue;
            }
            boolean listItem = line.matches("^\\s*[-*+]\\s+.*");
            if (listItem) {
                if (!inList) {
                    out.append("<ul>");
                    inList = true;
                }
                out.append("<li>").append(inline(line.replaceFirst("^\\s*[-*+]\\s+", ""))).append("</li>");
                continue;
            }
            if (inList) {
                out.append("</ul>");
                inList = false;
            }
            if (trimmed.startsWith("#")) {
                int level = 0;
                while (level < trimmed.length() && trimmed.charAt(level) == '#') {
                    level++;
                }
                String text = trimmed.substring(level).trim();
                level = Math.min(6, Math.max(1, level));
                out.append("<h").append(level).append('>').append(inline(text))
                        .append("</h").append(level).append('>');
            } else if (trimmed.isEmpty()) {
                out.append("<p></p>");
            } else if (trimmed.matches("^[-*_]{3,}$")) {
                out.append("<hr>");
            } else if (trimmed.startsWith(">")) {
                out.append("<blockquote>").append(inline(trimmed.substring(1).trim()))
                        .append("</blockquote>");
            } else {
                out.append("<p>").append(inline(trimmed)).append("</p>");
            }
        }
        if (inList) {
            out.append("</ul>");
        }
        if (inCode) {
            out.append("</pre>");
        }
        return out.toString();
    }

    public static String sanitizeHtml(String html) {
        String value = html == null ? "" : html;
        value = value.replaceAll("(?is)<(script|style|iframe|object|embed)[^>]*>.*?</\\1>", "");
        value = value.replaceAll("(?is)<(script|style|iframe|object|embed)[^>]*/?>", "");
        value = value.replaceAll("(?is)on\\w+\\s*=\\s*\"[^\"]*\"", "");
        value = value.replaceAll("(?is)on\\w+\\s*=\\s*'[^']*'", "");
        return value;
    }

    private static String inline(String raw) {
        List<String> rawImages = new ArrayList<>();
        Matcher rawImage = RAW_IMG.matcher(raw);
        StringBuffer protectedText = new StringBuffer();
        while (rawImage.find()) {
            String token = "@@RAWIMG" + rawImages.size() + "@@";
            rawImages.add(rawImage.group(1));
            rawImage.appendReplacement(protectedText, Matcher.quoteReplacement(token));
        }
        rawImage.appendTail(protectedText);
        String text = escape(protectedText.toString());
        for (int i = 0; i < rawImages.size(); i++) {
            text = text.replace("@@RAWIMG" + i + "@@",
                    "<img src=\"" + rawImages.get(i).replace("&amp;", "&").replace("\"", "%22") + "\">");
        }
        Matcher image = IMAGE.matcher(text);
        StringBuilder images = new StringBuilder();
        while (image.find()) {
            String src = image.group(2).replace("&amp;", "&");
            image.appendReplacement(images, Matcher.quoteReplacement(
                    "<img src=\"" + src + "\" alt=\"" + image.group(1) + "\">"));
        }
        image.appendTail(images);
        text = images.toString();
        Matcher link = LINK.matcher(text);
        StringBuilder links = new StringBuilder();
        while (link.find()) {
            String url = link.group(2).replace("&amp;", "&").replace("\"", "%22");
            link.appendReplacement(links, Matcher.quoteReplacement(
                    "<a href=\"" + url + "\">" + link.group(1) + "</a>"));
        }
        link.appendTail(links);
        text = links.toString();
        text = text.replaceAll("\\*\\*([^*]+)\\*\\*", "<b>$1</b>");
        text = text.replaceAll("__([^_]+)__", "<b>$1</b>");
        text = text.replaceAll("(?<!\\*)\\*([^*]+)\\*(?!\\*)", "<i>$1</i>");
        text = text.replaceAll("~~([^~]+)~~", "<strike>$1</strike>");
        text = text.replaceAll("`([^`]+)`", "<code>$1</code>");
        return text;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String document(String body, Theme theme) {
        String family = theme.body.getFamily();
        float size = Math.max(11f, theme.body.getSize2D());
        return "<html><head><style>"
                + "body{font-family:'" + family + "';font-size:" + size + "pt;color:#"
                + hex(theme.textBody) + ";margin:0;padding:0;text-align:left;}"
                + "h1,h2,h3,h4,h5,h6{color:#" + hex(theme.text) + ";margin:8px 0 4px 0;text-align:left;}"
                + "h1{font-size:1.30em;}h2{font-size:1.15em;}h3{font-size:1.05em;}"
                + "h4,h5,h6{font-size:1em;}"
                + "p{margin:4px 0;text-align:left;}"
                + "a{color:#" + hex(theme.accentBlue) + ";text-decoration:none;}"
                + "code,pre{font-family:monospace;background:#" + hex(theme.logInner) + ";}"
                + "blockquote{border-left:3px solid #" + hex(theme.accent) + ";margin:6px 0;padding-left:8px;}"
                + "ul{margin:4px 0 4px 18px;padding:0;}"
                + "table{border-collapse:collapse;width:100%;}"
                + "td,th{border:1px solid #" + hex(theme.divider) + ";padding:4px;vertical-align:top;}"
                + "img{max-width:100%;}"
                + "</style></head><body>" + body + "</body></html>";
    }

    private static String hex(java.awt.Color color) {
        return String.format("%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
    }
}
