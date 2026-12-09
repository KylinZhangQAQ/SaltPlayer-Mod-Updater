package dev.saltupdater.ui;

import javax.swing.JTextField;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** JTextField with a painted placeholder. */
public final class HintTextField extends JTextField {
    private final Theme theme;
    private final String hint;

    public HintTextField(Theme theme, String hint) {
        this.theme = theme;
        this.hint = hint;
        setOpaque(false);
        setFont(theme.body);
        setForeground(theme.text);
        setCaretColor(theme.text);
        setBorder(javax.swing.BorderFactory.createEmptyBorder(7, 10, 7, 10));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(theme.surface);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 9, 9);
            g.setColor(theme.border);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 9, 9);
        } finally {
            g.dispose();
        }
        super.paintComponent(graphics);
        if (getText().isEmpty() && !hasFocus()) {
            Graphics2D g2 = (Graphics2D) graphics.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(theme.muted);
                g2.setFont(getFont());
                int y = (getHeight() - g2.getFontMetrics().getHeight()) / 2 + g2.getFontMetrics().getAscent();
                g2.drawString(hint, getInsets().left, y);
            } finally {
                g2.dispose();
            }
        }
    }
}
