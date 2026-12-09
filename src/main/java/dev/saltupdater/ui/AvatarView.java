package dev.saltupdater.ui;

import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.RoundRectangle2D;

/** Shared avatar: original image, drawn at component size, clipped to a 16px radius. */
public final class AvatarView extends JComponent {
    private final Theme theme;
    private ImageIcon image;
    private Icon placeholder;
    private String initial;
    private java.awt.image.BufferedImage roundedImage;
    private int roundedSize;

    public AvatarView(Theme theme, String initial) {
        this.theme = theme;
        this.initial = initial == null ? "?" : initial;
        setOpaque(false);
        setPreferredSize(new java.awt.Dimension(UiSpec.AVATAR_SIZE, UiSpec.AVATAR_SIZE));
        setMinimumSize(new java.awt.Dimension(UiSpec.AVATAR_SIZE, UiSpec.AVATAR_SIZE));
        setMaximumSize(new java.awt.Dimension(UiSpec.AVATAR_SIZE, UiSpec.AVATAR_SIZE));
    }

    public void setImage(ImageIcon image) {
        this.image = image;
        this.roundedImage = null;
        repaint();
    }

    public void setPlaceholder(Icon placeholder) {
        this.placeholder = placeholder;
        repaint();
    }

    public void setInitial(String initial) {
        this.initial = initial == null ? "?" : initial;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            int size = Math.min(getWidth(), getHeight());
            Shape old = g.getClip();
            Area area = new Area(new RoundRectangle2D.Float(0, 0, size, size,
                    UiSpec.AVATAR_RADIUS * 2f, UiSpec.AVATAR_RADIUS * 2f));
            if (old != null) {
                area.intersect(new Area(old));
            }
            g.setClip(area);
            if (image != null) {
                drawRounded(g, size);
            } else if (placeholder != null) {
                placeholder.paintIcon(this, g, 0, 0);
            } else {
                g.setPaint(new java.awt.GradientPaint(0, 0, new Color(0x8A, 0xB4, 0xFF),
                        size, size, new Color(0xD3, 0xA9, 0xFF)));
                g.fillRect(0, 0, size, size);
                g.setColor(Color.WHITE);
                g.setFont(theme.detailTitle);
                java.awt.FontMetrics metrics = g.getFontMetrics();
                g.drawString(initial, (size - metrics.stringWidth(initial)) / 2,
                        (size - metrics.getHeight()) / 2 + metrics.getAscent());
            }
            g.setClip(old);
        } finally {
            g.dispose();
        }
    }

    private void drawRounded(Graphics2D g, int size) {
        double scale = 1.0;
        try {
            scale = g.getDeviceConfiguration().getDefaultTransform().getScaleX();
        } catch (RuntimeException ignored) {
            // Fall back to logical pixels.
        }
        int pixelSize = Math.max(size * 3, (int) Math.round(size * scale));
        if (roundedImage == null || roundedSize != pixelSize) {
            roundedImage = buildRoundedImage(pixelSize);
            roundedSize = pixelSize;
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(roundedImage, 0, 0, size, size, null);
    }

    private java.awt.image.BufferedImage buildRoundedImage(int pixelSize) {
        java.awt.image.BufferedImage buffer = new java.awt.image.BufferedImage(
                pixelSize, pixelSize, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D bg = buffer.createGraphics();
        try {
            bg.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            bg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            float arc = UiSpec.avatarRadius(UiSpec.AVATAR_SIZE) * 2f
                    * pixelSize / (float) UiSpec.AVATAR_SIZE;
            bg.setColor(Color.WHITE);
            bg.fillRoundRect(0, 0, pixelSize, pixelSize, Math.round(arc), Math.round(arc));
            bg.setComposite(java.awt.AlphaComposite.SrcIn);
            bg.drawImage(image.getImage(), 0, 0, pixelSize, pixelSize, null);
        } finally {
            bg.dispose();
        }
        return buffer;
    }
}
