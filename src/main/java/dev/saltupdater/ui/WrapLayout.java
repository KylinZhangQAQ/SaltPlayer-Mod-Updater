package dev.saltupdater.ui;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;

/** FlowLayout that wraps and reports a height based on the actual container width. */
public final class WrapLayout extends FlowLayout {
    public WrapLayout(int align, int hgap, int vgap) {
        super(align, hgap, vgap);
    }

    @Override
    public Dimension preferredLayoutSize(Container target) {
        return layoutSize(target, true);
    }

    @Override
    public Dimension minimumLayoutSize(Container target) {
        Dimension size = layoutSize(target, false);
        size.width -= (getHgap() + 1);
        return size;
    }

    private Dimension layoutSize(Container target, boolean preferred) {
        synchronized (target.getTreeLock()) {
            int targetWidth = target.getSize().width;
            if (targetWidth <= 0) {
                targetWidth = Integer.MAX_VALUE;
            }
            int hgap = getHgap();
            int vgap = getVgap();
            java.awt.Insets insets = target.getInsets();
            int horizontal = insets.left + insets.right + hgap * 2;
            int maxWidth = targetWidth - horizontal;
            Dimension dimension = new Dimension(0, 0);
            int rowWidth = 0;
            int rowHeight = 0;
            for (java.awt.Component component : target.getComponents()) {
                if (!component.isVisible()) {
                    continue;
                }
                Dimension size = preferred ? component.getPreferredSize() : component.getMinimumSize();
                if (rowWidth + size.width > maxWidth && rowWidth > 0) {
                    addRow(dimension, rowWidth, rowHeight, hgap, vgap);
                    rowWidth = 0;
                    rowHeight = 0;
                }
                if (rowWidth != 0) {
                    rowWidth += hgap;
                }
                rowWidth += size.width;
                rowHeight = Math.max(rowHeight, size.height);
            }
            addRow(dimension, rowWidth, rowHeight, hgap, vgap);
            dimension.width += horizontal;
            dimension.height += insets.top + insets.bottom + vgap * 2;
            return dimension;
        }
    }

    private void addRow(Dimension dimension, int rowWidth, int rowHeight, int hgap, int vgap) {
        dimension.width = Math.max(dimension.width, rowWidth + hgap * 2);
        if (dimension.height > 0) {
            dimension.height += vgap;
        }
        dimension.height += rowHeight;
    }
}
