package dev.saltupdater.ui;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Primary install action plus a vector-only release chooser segment. */
public final class SplitInstallButton extends JComponent {
    private static final int ARROW_WIDTH = 44;

    private final Theme theme;
    private final Runnable primary;
    private final Runnable menu;
    private String text;
    private boolean primaryEnabled = true;
    private boolean menuEnabled = true;
    private boolean mainHover;
    private boolean arrowHover;

    public SplitInstallButton(Theme theme, String text, Runnable primary, Runnable menu) {
        this.theme = theme;
        this.text = text == null ? "安装" : text;
        this.primary = primary == null ? () -> { } : primary;
        this.menu = menu == null ? () -> { } : menu;
        setFont(theme.button);
        setForeground(Color.WHITE);
        setOpaque(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                updateHover(event);
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                updateHover(event);
            }

            @Override
            public void mouseExited(MouseEvent event) {
                mainHover = false;
                arrowHover = false;
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if (!isEnabled()) {
                    return;
                }
                if (event.getX() >= getWidth() - ARROW_WIDTH) {
                    if (menuEnabled) {
                        menu.run();
                    }
                } else if (primaryEnabled) {
                    primary.run();
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    public void setText(String text) {
        this.text = text == null ? "" : text;
        revalidate();
        repaint();
    }

    public void setPrimaryEnabled(boolean enabled) {
        this.primaryEnabled = enabled;
        setEnabled(enabled || menuEnabled);
        repaint();
    }

    public void setMenuEnabled(boolean enabled) {
        this.menuEnabled = enabled;
        setEnabled(primaryEnabled || menuEnabled);
        repaint();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        cursorForState();
    }

    private void cursorForState() {
        setCursor(isEnabled() ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                : Cursor.getDefaultCursor());
    }

    private void updateHover(MouseEvent event) {
        boolean inArrow = event.getX() >= getWidth() - ARROW_WIDTH;
        if (inArrow != arrowHover || (inArrow == false && mainHover == false)) {
            arrowHover = inArrow && menuEnabled;
            mainHover = !inArrow && primaryEnabled;
            repaint();
        }
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(theme.button);
        return new Dimension(Math.max(120, metrics.stringWidth(text) + 76), 48);
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, 48);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int width = getWidth();
            int height = getHeight();
            int radius = 14;
            if (!isEnabled()) {
                g.setComposite(java.awt.AlphaComposite.getInstance(
                        java.awt.AlphaComposite.SRC_OVER, 0.45f));
            }
            int arrowX = Math.max(0, width - ARROW_WIDTH);
            g.setPaint(new GradientPaint(0, 0,
                    mainHover ? theme.mix(theme.primaryFrom, Color.WHITE, 0.05) : theme.primaryFrom,
                    width, height, theme.primaryTo));
            g.fillRoundRect(0, 0, width - 1, height - 1, radius, radius);
            if (arrowHover) {
                g.setColor(new Color(255, 255, 255, 28));
                g.fillRoundRect(arrowX, 0, ARROW_WIDTH, height - 1, radius, radius);
            }
            g.setColor(new Color(255, 255, 255, 70));
            g.drawLine(arrowX, 10, arrowX, height - 11);
            g.setFont(theme.button);
            g.setColor(Color.WHITE);
            FontMetrics metrics = g.getFontMetrics();
            int mainWidth = arrowX;
            int textX = Math.max(18, (mainWidth - metrics.stringWidth(text)) / 2);
            int baseline = (height - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, textX, baseline);
            // Vector chevron, independent of the selected UI font.
            int cx = arrowX + ARROW_WIDTH / 2;
            int cy = height / 2;
            g.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND,
                    java.awt.BasicStroke.JOIN_ROUND));
            g.drawLine(cx - 6, cy - 3, cx, cy + 3);
            g.drawLine(cx, cy + 3, cx + 6, cy - 3);
        } finally {
            g.dispose();
        }
    }
}
