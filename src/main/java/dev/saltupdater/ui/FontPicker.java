package dev.saltupdater.ui;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import java.awt.BasicStroke;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

/** Themed font-family picker; replaces the light system JComboBox in dark mode. */
public final class FontPicker extends JComponent {
    private final Theme theme;
    private final List<String> fonts;
    private String selected;

    public FontPicker(Theme theme, List<String> fonts, String selected) {
        this.theme = theme;
        this.fonts = fonts;
        this.selected = selected;
        setFont(theme.body);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setPreferredSize(new Dimension(300, 32));
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                showMenu();
            }
        });
    }

    public String selected() {
        return selected;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(300, 32);
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    private void showMenu() {
        JList<String> list = new JList<>(fonts.toArray(new String[0]));
        list.setFont(theme.body14);
        list.setBackground(theme.surfaceStrong);
        list.setForeground(theme.text);
        list.setSelectionBackground(theme.selectedBg);
        list.setSelectionForeground(theme.text);
        list.setFixedCellHeight(28);
        list.setSelectedValue(selected, true);
        list.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(JList<?> source,
                    Object value, int index, boolean selectedCell, boolean focus) {
                javax.swing.JLabel label = (javax.swing.JLabel) super.getListCellRendererComponent(
                        source, value, index, selectedCell, focus);
                label.setFont(theme.body14);
                label.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                label.setBackground(selectedCell ? theme.selectedBg : theme.surfaceStrong);
                label.setForeground(theme.text);
                return label;
            }
        });
        JScrollPane scroll = new JScrollPane(list);
        ModernScrollBarUI.apply(scroll, theme);
        SmoothScrollController.install(scroll);
        scroll.setBorder(BorderFactory.createLineBorder(theme.border));
        scroll.setPreferredSize(new Dimension(310, 300));
        JPopupMenu menu = new JPopupMenu();
        menu.setBorder(BorderFactory.createLineBorder(theme.border));
        menu.setBackground(theme.surfaceStrong);
        menu.add(scroll);
        list.addListSelectionListener(event -> {
            if (event.getValueIsAdjusting()) {
                return;
            }
            String value = list.getSelectedValue();
            if (value != null) {
                selected = value;
                repaint();
                menu.setVisible(false);
            }
        });
        menu.show(this, 0, getHeight() + 2);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(theme.surfaceAlt);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g.setColor(theme.border);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g.setFont(theme.body14);
            g.setColor(theme.text);
            FontMetrics metrics = g.getFontMetrics();
            String text = selected == null || selected.isBlank() ? "思源黑体 VF" : selected;
            int baseline = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, 12, baseline);
            int cx = getWidth() - 17;
            int cy = getHeight() / 2;
            g.setColor(theme.textFaint);
            g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(cx - 4, cy - 2, cx, cy + 2);
            g.drawLine(cx, cy + 2, cx + 4, cy - 2);
        } finally {
            g.dispose();
        }
    }
}
