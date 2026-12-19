package dev.saltupdater.ui;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.image.BufferedImage;

/** Draggable custom title bar used by the undecorated plugin center. */
public final class WindowTitleBar extends JPanel {
    private final JFrame window;
    private final Theme theme;
    private final JButton maximizeButton;
    private java.awt.Point dragOffset;

    public WindowTitleBar(JFrame window, Theme theme) {
        this.window = window;
        this.theme = theme;
        AppWindowIcon.apply(window, theme);
        setLayout(new BorderLayout());
        setOpaque(false);
        setPreferredSize(new Dimension(0, 44));
        setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 18, 0, 0));

        JPanel brand = new JPanel(new java.awt.GridBagLayout());
        brand.setOpaque(false);
        JLabel icon = new JLabel(new javax.swing.ImageIcon(puzzleIcon()));
        JLabel title = new JLabel("Salt Player 插件中心");
        title.setFont(theme.windowTitle.deriveFont(java.awt.Font.BOLD, 17f));
        title.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 0, 0, 10));
        title.setForeground(theme.text);
        java.awt.GridBagConstraints brandConstraints = new java.awt.GridBagConstraints();
        brandConstraints.gridy = 0;
        brandConstraints.anchor = java.awt.GridBagConstraints.WEST;
        brandConstraints.insets = new java.awt.Insets(0, 0, 0, 0);
        brandConstraints.gridx = 0;
        brand.add(icon, brandConstraints);
        brandConstraints.gridx = 1;
        brandConstraints.insets = new java.awt.Insets(0, 9, 0, 0);
        brand.add(title, brandConstraints);
        add(brand, BorderLayout.WEST);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        controls.setOpaque(false);
        JButton minimize = new WindowButton(WindowButton.Kind.MINIMIZE);
        maximizeButton = new WindowButton(WindowButton.Kind.MAXIMIZE);
        JButton close = new WindowButton(WindowButton.Kind.CLOSE);
        minimize.addActionListener(event -> window.setState(JFrame.ICONIFIED));
        maximizeButton.addActionListener(event -> toggleMaximize());
        close.addActionListener(event -> window.dispose());
        controls.add(minimize);
        controls.add(maximizeButton);
        controls.add(close);
        add(controls, BorderLayout.EAST);

        MouseAdapter drag = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) {
                    dragOffset = event.getPoint();
                }
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
                    toggleMaximize();
                }
            }
        };
        addMouseListener(drag);
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseDragged(MouseEvent event) {
                if (dragOffset != null && window.getExtendedState() != JFrame.MAXIMIZED_BOTH) {
                    java.awt.Point point = event.getLocationOnScreen();
                    window.setLocation(point.x - dragOffset.x, point.y - dragOffset.y);
                }
            }
        });
    }

    private void toggleMaximize() {
        if (window.getExtendedState() == JFrame.MAXIMIZED_BOTH) {
            window.setExtendedState(JFrame.NORMAL);
            maximizeButton.putClientProperty("kind", "max");
        } else {
            window.setExtendedState(JFrame.MAXIMIZED_BOTH);
            maximizeButton.putClientProperty("kind", "restore");
        }
        maximizeButton.repaint();
    }

    private BufferedImage puzzleIcon() {
        BufferedImage image = new BufferedImage(22, 22, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            Icons.puzzle(g, 0, 0, 22);
            sparkle(g, 17, 4, 4, new Color(0xFF, 0x9B, 0xC8));
            sparkle(g, 21, 9, 3, new Color(0xA4, 0x6B, 0xFF));
        } finally {
            g.dispose();
        }
        return image;
    }

    private void sparkle(Graphics2D g, int cx, int cy, int radius, Color color) {
        java.awt.geom.Path2D path = new java.awt.geom.Path2D.Double();
        path.moveTo(cx, cy - radius);
        path.quadTo(cx + radius * 0.18, cy - radius * 0.18, cx + radius, cy);
        path.quadTo(cx + radius * 0.18, cy + radius * 0.18, cx, cy + radius);
        path.quadTo(cx - radius * 0.18, cy + radius * 0.18, cx - radius, cy);
        path.quadTo(cx - radius * 0.18, cy - radius * 0.18, cx, cy - radius);
        path.closePath();
        g.setColor(color);
        g.fill(path);
    }
    private BufferedImage scale(java.awt.Image image, int width, int height) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            if (image != null) {
                g.drawImage(image, 0, 0, width, height, null);
            }
        } finally {
            g.dispose();
        }
        return result;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        // Transparent title bar: the page backdrop continues behind it and
        // there is no divider line.
    }

    private final class WindowButton extends JButton {
        enum Kind {
            MINIMIZE, MAXIMIZE, CLOSE
        }

        private final Kind kind;
        private boolean hover;

        WindowButton(Kind kind) {
            this.kind = kind;
            setPreferredSize(new Dimension(46, 42));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent event) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent event) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                if (hover) {
                    g.setColor(kind == Kind.CLOSE
                            ? new Color(0xE8, 0x4A, 0x4A)
                            : theme.alpha(theme.text, 18));
                    g.fillRoundRect(4, 4, getWidth() - 8, getHeight() - 8, 8, 8);
                }
                g.setColor(kind == Kind.CLOSE && hover ? Color.WHITE : theme.text);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                if (kind == Kind.MINIMIZE) {
                    g.drawLine(cx - 5, cy + 1, cx + 5, cy + 1);
                } else if (kind == Kind.MAXIMIZE) {
                    boolean restore = "restore".equals(getClientProperty("kind"));
                    if (restore) {
                        g.drawRect(cx - 5, cy - 5, 8, 8);
                        g.drawRect(cx - 2, cy - 2, 8, 8);
                    } else {
                        g.drawRect(cx - 5, cy - 5, 10, 10);
                    }
                } else {
                    g.drawLine(cx - 5, cy - 5, cx + 5, cy + 5);
                    g.drawLine(cx + 5, cy - 5, cx - 5, cy + 5);
                }
            } finally {
                g.dispose();
            }
        }
    }
}
