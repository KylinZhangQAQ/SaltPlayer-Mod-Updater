package dev.saltupdater.ui;

import javax.swing.JLabel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;

/**
 * JLabel that wraps its text at the current card width when content is set.
 * It deliberately does not take part in preferred-size calculation, so
 * GridBag/BoxLayout cannot feed a huge temporary width back into the card.
 */
public class AutoWrapLabel extends JLabel {
    private String plain = "";
    private int maxWidth = Integer.MAX_VALUE;

    public AutoWrapLabel() {
        setVerticalAlignment(TOP);
        setVerticalTextPosition(TOP);
    }

    public void setMaxWidth(int maxWidth) {
        this.maxWidth = Math.max(120, maxWidth);
    }

    public void setPlainText(String text) {
        this.plain = text == null ? "" : text;
        int width = availableWidth();
        if (width <= 0) {
            width = 360;
        }
        width = Math.min(width, maxWidth);
        super.setText(UiUtil.htmlBlock(plain, Math.max(120, width)));
        revalidate();
        repaint();
    }

    public String plainText() {
        return plain;
    }

    private int availableWidth() {
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(
                JViewport.class, this);
        int width = viewport == null ? 0 : viewport.getWidth();
        java.awt.Container parent = getParent();
        if (parent != null && parent.getWidth() > 0) {
            width = width <= 0 ? parent.getWidth() : Math.min(width, parent.getWidth());
        }
        if (width > 1200) {
            width = 420;
        }
        return width;
    }
}
