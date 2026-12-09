package dev.saltupdater.ui;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Locale;

/** Minimal SVG renderer for shields.io-style badges (rect/text) and simple paths. */
public final class SvgRenderer {
    private SvgRenderer() {
    }

    public static BufferedImage render(byte[] svg, int fallbackWidth) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            Document document = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(svg));
            Element root = document.getDocumentElement();
            int width = parseInt(root.getAttribute("width"), fallbackWidth);
            int height = parseInt(root.getAttribute("height"), 20);
            if (width <= 0 || height <= 0) {
                return null;
            }
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                draw(g, root, 0, 0);
            } finally {
                g.dispose();
            }
            return image;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void draw(Graphics2D g, Element element, int offsetX, int offsetY) {
        String name = element.getTagName().toLowerCase(Locale.ROOT);
        int x = parseInt(element.getAttribute("x"), 0) + offsetX;
        int y = parseInt(element.getAttribute("y"), 0) + offsetY;
        switch (name) {
            case "rect" -> {
                int width = parseInt(element.getAttribute("width"), 0);
                int height = parseInt(element.getAttribute("height"), 0);
                Color fill = color(element.getAttribute("fill"));
                if (fill != null && width > 0 && height > 0) {
                    g.setColor(fill);
                    g.fillRect(x, y, width, height);
                }
            }
            case "circle" -> {
                int r = parseInt(element.getAttribute("r"), 0);
                Color fill = color(element.getAttribute("fill"));
                if (fill != null && r > 0) {
                    g.setColor(fill);
                    g.fillOval(x - r, y - r, r * 2, r * 2);
                }
            }
            case "text" -> {
                String text = element.getTextContent();
                if (text == null || text.isBlank()) {
                    return;
                }
                Color fill = color(element.getAttribute("fill"));
                if (fill == null) {
                    fill = Color.BLACK;
                }
                int size = parseInt(element.getAttribute("font-size"), 11);
                String family = element.getAttribute("font-family");
                if (family == null || family.isBlank()) {
                    family = "SansSerif";
                }
                g.setFont(new Font(family, Font.BOLD, Math.max(6, size)));
                g.setColor(fill);
                java.awt.FontMetrics metrics = g.getFontMetrics();
                int drawX = x;
                if ("middle".equalsIgnoreCase(element.getAttribute("text-anchor"))) {
                    drawX = x - metrics.stringWidth(text) / 2;
                } else if ("end".equalsIgnoreCase(element.getAttribute("text-anchor"))) {
                    drawX = x - metrics.stringWidth(text);
                }
                int drawY = y;
                if (element.hasAttribute("dominant-baseline")) {
                    drawY = y + metrics.getAscent() / 2;
                }
                g.drawString(text, drawX, drawY);
            }
            default -> {
                NodeList children = element.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node node = children.item(i);
                    if (node instanceof Element child) {
                        draw(g, child, offsetX, offsetY);
                    }
                }
            }
        }
        NodeList children = element.getChildNodes();
        if (!name.equals("text")) {
            for (int i = 0; i < children.getLength(); i++) {
                Node node = children.item(i);
                if (node instanceof Element child) {
                    draw(g, child, offsetX, offsetY);
                }
            }
        }
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            String cleaned = value.replace("px", "").trim();
            return (int) Math.round(Double.parseDouble(cleaned));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Color color(String value) {
        if (value == null || value.isBlank() || "none".equalsIgnoreCase(value)) {
            return null;
        }
        try {
            if (value.startsWith("#")) {
                return Color.decode(value);
            }
            if (value.startsWith("rgb(")) {
                String[] parts = value.substring(4, value.length() - 1).split(",");
                return new Color(Integer.parseInt(parts[0].trim()),
                        Integer.parseInt(parts[1].trim()),
                        Integer.parseInt(parts[2].trim()));
            }
            return switch (value.toLowerCase(Locale.ROOT)) {
                case "white" -> Color.WHITE;
                case "black" -> Color.BLACK;
                case "red" -> Color.RED;
                case "green" -> Color.GREEN;
                case "blue" -> Color.BLUE;
                case "gray", "grey" -> Color.GRAY;
                default -> null;
            };
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
