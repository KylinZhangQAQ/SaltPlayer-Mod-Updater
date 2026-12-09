package dev.saltupdater.ui;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** P0 hero: logo, 40px title, subtitle, actions and tab strip on the page backdrop. */
public final class HeroPanel extends JPanel {
    private final Theme theme;
    private final JPanel actions;
    private final TabStrip tabs;

    public HeroPanel(Theme theme, JPanel actions, TabStrip tabs) {
        this.theme = theme;
        this.actions = actions;
        this.tabs = tabs;
        setOpaque(false);
        setLayout(null);
        add(actions);
        if (tabs != null) {
            add(tabs);
        }
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(1560, 154);
    }

    @Override
    public void doLayout() {
        Dimension actionSize = actions.getPreferredSize();
        actions.setBounds(getWidth() - 42 - actionSize.width, 42, actionSize.width, 56);
        if (tabs != null) {
            tabs.setBounds(18, 154, Math.max(0, getWidth() - 36), 78);
        }
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            java.awt.image.BufferedImage logo = heroLogo();
            if (logo != null) {
                g.drawImage(logo, 44, 24, 108, 108, null);
            } else {
                Icons.puzzle(g, 44, 24, 108);
            }
            g.setFont(theme.heroTitle);
            g.setColor(theme.text);
            g.drawString("插件市场", 170, 84);
            g.setFont(theme.subtitle16.deriveFont(19f));
            g.setColor(theme.muted);
            g.drawString("发现更多好用的插件，让 Salt Player 更加丰富", 170, 115);
            g.setColor(new Color(0xFF, 0x9B, 0xC8, 180));
            g.fillOval(845, 194 - 40, 8, 8);
        } finally {
            g.dispose();
        }
    }

    private java.awt.image.BufferedImage heroLogo() {
        try (java.io.InputStream input = getClass().getResourceAsStream(
                "/dev/saltupdater/hero-logo.png")) {
            return input == null ? null : javax.imageio.ImageIO.read(input);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void star(Graphics2D g, int x, int y, int radius, Color color) {
        g.setColor(color);
        java.awt.geom.Path2D path = new java.awt.geom.Path2D.Double();
        path.moveTo(x, y - radius);
        path.quadTo(x, y, x + radius, y);
        path.quadTo(x, y, x, y + radius);
        path.quadTo(x, y, x - radius, y);
        path.quadTo(x, y, x, y - radius);
        path.closePath();
        g.fill(path);
    }
}
