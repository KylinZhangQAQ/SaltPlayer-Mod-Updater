package dev.saltupdater.ui;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JComponent;
import javax.swing.SwingConstants;
import java.awt.Color;
import java.awt.Font;

/** Market row built on the shared PluginRowBase layout. */
public final class MarketRowPanel extends PluginRowBase {
    private final JLabel badge = new JLabel();

    public MarketRowPanel(Theme theme, Icon placeholder, String titleText, String subtitleText,
                          String metaText, String badgeText, Color badgeColor, Runnable onSelect) {
        super(theme, titleText, subtitleText, metaText, "P", onSelect);
        avatar.setPlaceholder(placeholder);

        badge.setText(badgeText);
        badge.setFont(theme.meta13.deriveFont(Font.BOLD));
        badge.setForeground(badgeColor);
        badge.setHorizontalAlignment(SwingConstants.CENTER);
        badge.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        badge.setAlignmentX(JComponent.RIGHT_ALIGNMENT);
        badge.setPreferredSize(new java.awt.Dimension(100, badge.getPreferredSize().height));
        badge.setMinimumSize(new java.awt.Dimension(100, badge.getPreferredSize().height));
        badge.setMaximumSize(new java.awt.Dimension(100, Integer.MAX_VALUE));
        addRightTop(badge);
    }

    public void setIcon(Icon icon) {
        avatar.setPlaceholder(icon);
    }

    public void setAvatar(ImageIcon image) {
        avatar.setImage(image);
    }
}
