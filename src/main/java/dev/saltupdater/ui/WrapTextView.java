package dev.saltupdater.ui;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;

/** Wrapped plain text that reports only height, never a width that can expand its parent. */
public class WrapTextView extends JComponent {
    private String text = "";
    private Font font;
    private Color color = Color.BLACK;
    private List<String> lines = List.of();
    private int laidOutWidth = -1;

    public WrapTextView() {
        setOpaque(false);
    }

    public void setTextContent(String text) {
        this.text = text == null ? "" : text;
        laidOutWidth = -1;
        revalidate();
        repaint();
    }

    public String textContent() {
        return text;
    }

    @Override
    public void setFont(Font font) {
        super.setFont(font);
        this.font = font;
        laidOutWidth = -1;
        revalidate();
    }

    public void setTextColor(Color color) {
        this.color = color;
        repaint();
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
        int width = availableWidth();
        int height = linesFor(width).size() * lineHeight();
        return new java.awt.Dimension(0, Math.max(lineHeight(), height));
    }

    @Override
    public java.awt.Dimension getMaximumSize() {
        return new java.awt.Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(effectiveFont());
            g.setColor(color);
            FontMetrics metrics = g.getFontMetrics();
            List<String> wrapped = linesFor(getWidth());
            int baseline = metrics.getAscent();
            for (String line : wrapped) {
                g.drawString(line, 0, baseline);
                baseline += lineHeight();
            }
        } finally {
            g.dispose();
        }
    }

    protected int lineHeight() {
        FontMetrics metrics = getFontMetrics(effectiveFont());
        return metrics.getHeight();
    }

    protected Font effectiveFont() {
        return font != null ? font : getFont();
    }

    protected int availableWidth() {
        int width = getWidth();
        if (width <= 0) {
            java.awt.Container parent = getParent();
            width = parent == null ? 0 : parent.getWidth();
        }
        return width > 0 ? width : 380;
    }

    protected List<String> linesFor(int width) {
        if (width <= 0) {
            width = 380;
        }
        if (width == laidOutWidth) {
            return lines;
        }
        laidOutWidth = width;
        FontMetrics metrics = getFontMetrics(effectiveFont());
        List<String> result = new ArrayList<>();
        for (String paragraph : text.split("\\n", -1)) {
            if (paragraph.isEmpty()) {
                result.add("");
                continue;
            }
            StringBuilder line = new StringBuilder();
            for (int index = 0; index < paragraph.length(); index++) {
                char ch = paragraph.charAt(index);
                if (metrics.stringWidth(line.toString() + ch) > width && line.length() > 0) {
                    result.add(line.toString());
                    line.setLength(0);
                }
                line.append(ch);
            }
            result.add(line.toString());
        }
        lines = result;
        return result;
    }
}
