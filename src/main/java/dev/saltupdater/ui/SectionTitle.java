package dev.saltupdater.ui;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Section heading that reserves icon/text height explicitly instead of relying on JLabel clipping. */
public final class SectionTitle extends JComponent {
    private String text = "";
    private Icon icon;
    private int gap = 6;
    private int padding = 4;
    private Color color = Color.WHITE;

    public SectionTitle(String text, Icon icon) {
        this.text = text == null ? "" : text;
        this.icon = icon;
        setOpaque(false);
        setAlignmentX(LEFT_ALIGNMENT);
    }

    public void setIcon(Icon icon) {
        this.icon = icon;
        revalidate();
        repaint();
    }

    public void setText(String text) {
        this.text = text == null ? "" : text;
        revalidate();
        repaint();
    }

    public void setIconTextGap(int gap) {
        this.gap = Math.max(0, gap);
        revalidate();
    }

    public void setPadding(int padding) {
        this.padding = Math.max(0, padding);
        revalidate();
    }

    public void setTextColor(Color color) {
        this.color = color;
        repaint();
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(effectiveFont());
        int iconWidth = icon == null ? 0 : icon.getIconWidth();
        int iconHeight = icon == null ? 0 : icon.getIconHeight();
        int width = iconWidth + (icon == null ? 0 : gap) + metrics.stringWidth(text);
        return new Dimension(Math.max(1, width),
                Math.max(iconHeight, metrics.getHeight()) + padding * 2);
    }

    @Override
    public Dimension getMaximumSize() {
        Dimension preferred = getPreferredSize();
        return new Dimension(Integer.MAX_VALUE, preferred.height);
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    private Font effectiveFont() {
        Font font = getFont();
        return font == null ? new Font(Font.SANS_SERIF, Font.PLAIN, 13) : font;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Font font = effectiveFont();
            g.setFont(font);
            FontMetrics metrics = g.getFontMetrics();
            int iconWidth = icon == null ? 0 : icon.getIconWidth();
            int iconHeight = icon == null ? 0 : icon.getIconHeight();
            int contentHeight = Math.max(iconHeight, metrics.getHeight());
            int top = Math.max(padding, (getHeight() - contentHeight) / 2);
            if (icon != null) {
                icon.paintIcon(this, g, 0, top + (contentHeight - iconHeight) / 2);
            }
            g.setColor(color);
            int baseline = top + (contentHeight - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, iconWidth + (icon == null ? 0 : gap), baseline);
        } finally {
            g.dispose();
        }
    }
}
