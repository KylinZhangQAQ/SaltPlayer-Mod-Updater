package dev.saltupdater.ui;

import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Color;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Release-notes viewer with plain styled text: emoji and links, no images. */
public final class ReleaseNotesView extends JTextPane {
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)]\\(([^)]+)\\)");
    private static final Pattern BARE_URL = Pattern.compile("https?://[^\\s<]+");
    private static final Pattern IMAGE = Pattern.compile("!\\[([^\\]]*)]\\([^)]*\\)");
    private final Theme theme;
    private String raw = "";

    public ReleaseNotesView(Theme theme) {
        this.theme = theme;
        setEditable(false);
        setOpaque(false);
        setBorder(null);
        setFont(theme.body14);
        setForeground(theme.textBody);
        if (getCaret() instanceof javax.swing.text.DefaultCaret caret) {
            caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        }
        addHyperlinkListener(event -> {
            if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED
                    && event.getURL() != null) {
                UiUtil.open(event.getURL().toString());
            }
        });
        addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
                int offset = viewToModel2D(event.getPoint());
                if (offset < 0) {
                    return;
                }
                javax.swing.text.Element element = getStyledDocument().getCharacterElement(offset);
                Object href = element.getAttributes().getAttribute(
                        javax.swing.text.html.HTML.Attribute.HREF);
                if (href != null) {
                    UiUtil.open(String.valueOf(href));
                }
            }
        });
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    public void setMarkdown(String text) {
        setMarkdown(text, true);
    }

    public void setMarkdown(String text, boolean resetScroll) {
        this.raw = text == null ? "" : text;
        rebuild(resetScroll);
    }

    /** Called after Theme font size/family changes. */
    public void refreshTheme() {
        rebuild(false);
    }

    private void rebuild(boolean resetScroll) {
        StyledDocument document = getStyledDocument();
        try {
            document.remove(0, document.getLength());
            SimpleAttributeSet base = new SimpleAttributeSet();
            StyleConstants.setFontFamily(base, theme.body14.getFamily());
            StyleConstants.setFontSize(base, Math.max(11, Math.round(theme.body14.getSize2D())));
            StyleConstants.setForeground(base, theme.textBody);
            StyleConstants.setLineSpacing(base, 0.12f);

            String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
            // Keep image alt text, but remove image rendering.
            normalized = IMAGE.matcher(normalized).replaceAll("$1");
            normalized = normalized.replaceAll("!\\[[^\\]]*]\\([^)]*\\)", "");
            normalized = normalized.replaceAll("<[^>]+>", "");
            normalized = normalized.replace("**", "").replace("__", "").replace("`", "");
            String[] lines = normalized.split("\n", -1);
            boolean inCode = false;
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith("```")) {
                    inCode = !inCode;
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    int level = 0;
                    while (level < trimmed.length() && trimmed.charAt(level) == '#') {
                        level++;
                    }
                    String heading = trimmed.substring(Math.min(level, trimmed.length())).trim();
                    SimpleAttributeSet style = copy(base);
                    StyleConstants.setBold(style, true);
                    insertRich(document, heading + "\n", style);
                } else if (trimmed.startsWith("|")) {
                    if (!trimmed.matches("^\\|?\\s*:?-+:?.*")) {
                        String row = trimmed.replaceAll("^\\||\\|$", "").replace("|", "   ");
                        insertRich(document, row.trim() + "\n", base);
                    }
                } else if (trimmed.matches("^[-*+]\\s+.*")) {
                    insertRich(document, "•  " + trimmed.replaceFirst("^[-*+]\\s+", "") + "\n", base);
                } else if (trimmed.isEmpty()) {
                    document.insertString(document.getLength(), "\n", base);
                } else {
                    SimpleAttributeSet style = inCode ? copy(base) : base;
                    if (inCode) {
                        StyleConstants.setFontFamily(style, "Monospaced");
                    }
                    insertRich(document, trimmed + "\n", style);
                }
            }
        } catch (BadLocationException ignored) {
            // The document is rebuilt on the EDT.
        }
        if (resetScroll) {
            SwingUtilities.invokeLater(() -> {
                java.awt.Container parent = getParent();
                if (parent instanceof javax.swing.JViewport viewport) {
                    viewport.setViewPosition(new java.awt.Point(0, 0));
                }
            });
        }
    }

    private void insertRich(StyledDocument document, String text, SimpleAttributeSet base)
            throws BadLocationException {
        Matcher matcher = LINK.matcher(text);
        int cursor = 0;
        while (matcher.find()) {
            insertPlain(document, text.substring(cursor, matcher.start()), base);
            SimpleAttributeSet link = copy(base);
            StyleConstants.setForeground(link, theme.accentBlue);
            StyleConstants.setUnderline(link, true);
            link.addAttribute(javax.swing.text.html.HTML.Attribute.HREF, matcher.group(2));
            String label = matcher.group(1).isBlank() ? matcher.group(2) : matcher.group(1);
            document.insertString(document.getLength(), label, link);
            cursor = matcher.end();
        }
        insertPlain(document, text.substring(cursor), base);
    }

    private void insertPlain(StyledDocument document, String text, SimpleAttributeSet base)
            throws BadLocationException {
        Matcher matcher = BARE_URL.matcher(text);
        int cursor = 0;
        while (matcher.find()) {
            document.insertString(document.getLength(), text.substring(cursor, matcher.start()), base);
            SimpleAttributeSet link = copy(base);
            StyleConstants.setForeground(link, theme.accentBlue);
            StyleConstants.setUnderline(link, true);
            link.addAttribute(javax.swing.text.html.HTML.Attribute.HREF, matcher.group());
            document.insertString(document.getLength(), matcher.group(), link);
            cursor = matcher.end();
        }
        document.insertString(document.getLength(), text.substring(cursor), base);
    }

    private static SimpleAttributeSet copy(SimpleAttributeSet source) {
        return new SimpleAttributeSet(source.copyAttributes());
    }
}
