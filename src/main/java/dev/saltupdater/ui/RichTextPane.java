package dev.saltupdater.ui;

import javax.imageio.ImageIO;
import javax.swing.JEditorPane;
import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only HTML pane with clickable links and downloaded PNG/SVG images. */
public final class RichTextPane extends JEditorPane {
    private static final Pattern IMG_SRC = Pattern.compile(
            "<img\\b[^>]*src=[\"']([^\"']+)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private final Theme theme;
    private final ImageCache images;
    private String baseUrl = "";
    private String lastBody = "";

    public RichTextPane(Theme theme, ImageCache images) {
        this.theme = theme;
        this.images = images;
        setContentType("text/html");
        setEditable(false);
        setOpaque(false);
        setBorder(null);
        setFont(theme.body14);
        setForeground(theme.textBody);
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        addHyperlinkListener(event -> {
            if (event.getEventType() == javax.swing.event.HyperlinkEvent.EventType.ACTIVATED
                    && event.getURL() != null) {
                UiUtil.open(event.getURL().toString());
            }
        });
    }

    public void setMarkdown(String markdown, String baseUrl) {
        this.baseUrl = baseUrl == null ? "" : baseUrl;
        this.lastBody = RichTextRenderer.markdownToHtml(markdown);
        setRichHtml(lastBody);
    }

    /** Rebuilds the HTML using the current Theme font after a scale/family change. */
    public void refreshDocument() {
        if (lastBody == null || lastBody.isBlank()) {
            return;
        }
        setRichHtml(lastBody);
    }

    public void setHtmlFragment(String html, String baseUrl) {
        this.baseUrl = baseUrl == null ? "" : baseUrl;
        this.lastBody = RichTextRenderer.sanitizeHtml(html);
        setRichHtml(lastBody);
    }

    private void setRichHtml(String body) {
        List<String> urls = new ArrayList<>();
        Matcher matcher = IMG_SRC.matcher(body);
        while (matcher.find()) {
            String src = matcher.group(1);
            if (!src.startsWith("data:") && !urls.contains(src)) {
                urls.add(src);
            }
        }
        if (urls.isEmpty()) {
            setText(RichTextRenderer.document(body, theme));
            setCaretPosition(0);
            SwingUtilities.invokeLater(() -> scrollRectToVisible(new java.awt.Rectangle(0, 0, 1, 1)));
            return;
        }
        AtomicInteger pending = new AtomicInteger(urls.size());
        String[] result = {body};
        for (String src : urls) {
            String resolved = resolve(src);
            images.loadOriginal(resolved, 600, 240, icon -> {
                try {
                    if (icon.getIconWidth() == 600 && icon.getIconHeight() == 240) {
                        synchronized (result) {
                            result[0] = result[0].replaceAll(
                                    "<img\\b[^>]*src=[\"']" + Pattern.quote(src) + "[\"'][^>]*>",
                                    "");
                        }
                        if (pending.decrementAndGet() == 0) {
                            SwingUtilities.invokeLater(() -> {
                                setText(RichTextRenderer.document(result[0], theme));
                                setCaretPosition(0);
                            });
                        }
                        return;
                    }
                    BufferedImage image = new BufferedImage(
                            Math.max(1, icon.getIconWidth()), Math.max(1, icon.getIconHeight()),
                            BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D g = image.createGraphics();
                    try {
                        g.drawImage(icon.getImage(), 0, 0, null);
                    } finally {
                        g.dispose();
                    }
                    Path temp = Files.createTempFile("spw-readme-", ".png");
                    ImageIO.write(image, "png", temp.toFile());
                    String file = temp.toUri().toString();
                    synchronized (result) {
                        result[0] = result[0].replace(src, file);
                    }
                } catch (Exception ignored) {
                    // Keep the original URL if conversion fails.
                }
                if (pending.decrementAndGet() == 0) {
                    SwingUtilities.invokeLater(() -> {
                        setText(RichTextRenderer.document(result[0], theme));
                        setCaretPosition(0);
                        scrollRectToVisible(new java.awt.Rectangle(0, 0, 1, 1));
                    });
                }
            });
        }
    }

    private String resolve(String value) {
        try {
            if (baseUrl == null || baseUrl.isBlank()) {
                return value;
            }
            return java.net.URI.create(baseUrl).resolve(value).toString();
        } catch (Exception ignored) {
            return value;
        }
    }
}
