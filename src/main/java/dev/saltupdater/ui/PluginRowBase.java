package dev.saltupdater.ui;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Shared 101px row shell for installed and market lists. */
public abstract class PluginRowBase extends JPanel {
    protected final Theme theme;
    protected final AvatarView avatar;
    protected final MarqueeLabel title;
    protected final MarqueeLabel subtitle;
    protected final MarqueeLabel meta;
    protected final JPanel rightPanel;
    protected final FlatButton more;
    private final Runnable onSelect;
    private Runnable moreAction;
    private boolean selected;
    private boolean hover;

    protected PluginRowBase(Theme theme, String titleText, String subtitleText, String metaText,
                            String initial, Runnable onSelect) {
        super(new BorderLayout(14, 0));
        this.theme = theme;
        this.onSelect = onSelect == null ? () -> { } : onSelect;
        this.moreAction = this.onSelect;
        setOpaque(false);
        setPreferredSize(new Dimension(0, UiSpec.ROW_HEIGHT));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, UiSpec.ROW_HEIGHT));
        setBorder(BorderFactory.createEmptyBorder(8,
                UiSpec.ROW_PADDING_X, 6, UiSpec.ROW_PADDING_X));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        avatar = new AvatarView(theme, initial);
        avatar.setAlignmentX(0.5f);
        JPanel avatarWrap = new JPanel();
        avatarWrap.setOpaque(false);
        avatarWrap.setLayout(new BoxLayout(avatarWrap, BoxLayout.Y_AXIS));
        avatarWrap.add(avatar);
        avatarWrap.add(Box.createVerticalGlue());

        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        title = new MarqueeLabel();
        title.setText(titleText == null ? "" : titleText);
        title.setFont(theme.rowTitle);
        title.setForeground(theme.text);
        title.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
        title.setAlignmentX(LEFT_ALIGNMENT);
        subtitle = new MarqueeLabel();
        subtitle.setText(subtitleText == null ? "" : subtitleText);
        subtitle.setFont(theme.body14);
        subtitle.setForeground(theme.muted);
        subtitle.setAlignmentX(LEFT_ALIGNMENT);
        meta = new MarqueeLabel();
        meta.setText(metaText == null ? "" : metaText);
        meta.setFont(theme.meta13);
        meta.setForeground(theme.textFaint);
        meta.setAlignmentX(LEFT_ALIGNMENT);
        text.add(title);
        text.add(Box.createVerticalStrut(1));
        text.add(subtitle);
        text.add(Box.createVerticalStrut(1));
        text.add(meta);

        rightPanel = new JPanel();
        rightPanel.setOpaque(false);
        rightPanel.setLayout(new BoxLayout(rightPanel, BoxLayout.Y_AXIS));
        rightPanel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, UiSpec.RIGHT_INSET));
        rightPanel.setPreferredSize(new Dimension(UiSpec.RIGHT_WIDTH, 70));
        more = new FlatButton("更多  >", theme, FlatButton.Variant.SECONDARY);
        more.setArc(21);
        more.setFont(theme.body14.deriveFont(java.awt.Font.BOLD));
        more.setPreferredSize(new Dimension(100, 42));
        more.setMaximumSize(new Dimension(100, 42));
        more.setAlignmentX(JComponent.RIGHT_ALIGNMENT);
        more.addActionListener(event -> moreAction.run());
        rightPanel.add(more);

        add(avatarWrap, BorderLayout.WEST);
        add(text, BorderLayout.CENTER);
        add(rightPanel, BorderLayout.EAST);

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

            @Override
            public void mouseClicked(MouseEvent event) {
                PluginRowBase.this.onSelect.run();
            }
        });
    }

    /** Action for the 更多 button; row click still selects the row. */
    public void setMoreAction(Runnable action) {
        this.moreAction = action == null ? this.onSelect : action;
    }

    public void setMoreTooltip(String text) {
        more.setToolTipText(text);
    }

    protected final void addRightTop(JComponent component) {
        rightPanel.add(component, 0);
        rightPanel.add(Box.createVerticalStrut(8), 1);
    }

    protected final void setTexts(String nextTitle, String nextSubtitle, String nextMeta) {
        if (nextTitle != null) {
            title.setText(nextTitle);
        }
        if (nextSubtitle != null) {
            subtitle.setText(nextSubtitle);
        }
        if (nextMeta != null) {
            meta.setText(nextMeta);
        }
    }

    public void setSelectedRow(boolean selected) {
        this.selected = selected;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (selected) {
                g.setColor(theme.selectedBg);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1,
                        UiSpec.ROW_RADIUS * 2, UiSpec.ROW_RADIUS * 2);
                g.setColor(theme.selectedBorder);
                g.setStroke(new BasicStroke(1.5f));
                g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3,
                        UiSpec.ROW_RADIUS * 2, UiSpec.ROW_RADIUS * 2);
            } else if (hover) {
                g.setColor(theme.rowHover);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1,
                        UiSpec.ROW_RADIUS * 2, UiSpec.ROW_RADIUS * 2);
            }
            if (!selected) {
                g.setColor(theme.divider);
                g.drawLine(24, getHeight() - 1, getWidth() - 24, getHeight() - 1);
            }
            g.setColor(theme.divider);
            int dividerX = Math.max(getWidth() / 2, rightPanel.getX() - 18);
            g.drawLine(dividerX, 18, dividerX, getHeight() - 18);
        } finally {
            g.dispose();
        }
    }
}
