package dev.saltupdater.ui;

import javax.swing.JTextField;
import java.awt.BasicStroke;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Rounded search field with a leading magnifier and placeholder. */
public final class SearchField extends JTextField {
    private final Theme theme;
    private final String hint;

    public SearchField(Theme theme, String hint) {
        this.theme = theme;
        this.hint = hint;
        setOpaque(false);
        setFont(theme.body);
        setForeground(theme.text);
        setCaretColor(theme.text);
        setBorder(javax.swing.BorderFactory.createEmptyBorder(7, 36, 7, 12));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(theme.dark ? theme.surfaceAlt : theme.surface);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 24, 24);
            g.setColor(hasFocus() ? theme.accentBlue : theme.border);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 24, 24);
            int cy = getHeight() / 2;
            g.setColor(theme.muted);
            g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawOval(14, cy - 6, 10, 10);
            g.drawLine(22, cy + 2, 27, cy + 7);
        } finally {
            g.dispose();
        }
        super.paintComponent(graphics);
        if (getText().isEmpty() && !hasFocus()) {
            Graphics2D g2 = (Graphics2D) graphics.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(theme.muted);
                g2.setFont(getFont());
                int y = (getHeight() - g2.getFontMetrics().getHeight()) / 2
                        + g2.getFontMetrics().getAscent();
                g2.drawString(hint, getInsets().left, y);
            } finally {
                g2.dispose();
            }
        }
    }
}
