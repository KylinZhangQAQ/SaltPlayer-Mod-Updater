package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UpdateService;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Persistent floating download card. Appears when a download starts, stays
 * until the user closes it, opens the centred download manager on click and
 * can be dragged inside the plugin window without jitter.
 */
public final class DownloadFloat extends JComponent {
    private static final int WIDTH = 282;
    private static final int HEIGHT = 68;

    private final Theme theme;
    private final UpdateService service;
    private final Runnable onChange;
    private final Runnable openManager;
    private ModRow row;
    private int percent = -1;
    private String detail = "";
    private boolean hover;
    private ModRow dismissedRow;
    private boolean managerHidden;

    private Point dragScreen;
    private Rectangle dragBounds;
    private boolean dragging;

    public DownloadFloat(Theme theme, UpdateService service, Runnable onChange, Runnable openManager) {
        this.theme = theme;
        this.service = service;
        this.onChange = onChange == null ? () -> { } : onChange;
        this.openManager = openManager == null ? () -> { } : openManager;
        setOpaque(false);
        setVisible(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setToolTipText("点击查看下载管理");
        ToolTipManager.sharedInstance().registerComponent(this);
        setPreferredSize(new Dimension(WIDTH, HEIGHT));

        MouseAdapter mouse = new MouseAdapter() {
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
            public void mousePressed(MouseEvent event) {
                dragScreen = event.getLocationOnScreen();
                dragBounds = getBounds();
                dragging = false;
            }

            @Override
            public void mouseDragged(MouseEvent event) {
                if (dragScreen == null || dragBounds == null) {
                    return;
                }
                Point current = event.getLocationOnScreen();
                int dx = current.x - dragScreen.x;
                int dy = current.y - dragScreen.y;
                if (Math.abs(dx) > 3 || Math.abs(dy) > 3) {
                    dragging = true;
                }
                if (!dragging) {
                    return;
                }
                java.awt.Container parent = getParent();
                int maxX = parent == null ? Integer.MAX_VALUE : parent.getWidth() - getWidth();
                int maxY = parent == null ? Integer.MAX_VALUE : parent.getHeight() - getHeight();
                int x = Math.max(0, Math.min(maxX, dragBounds.x + dx));
                int y = Math.max(0, Math.min(maxY, dragBounds.y + dy));
                setLocation(x, y);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                boolean wasDragging = dragging;
                dragScreen = null;
                dragBounds = null;
                dragging = false;
                if (!wasDragging) {
                    handleClick(event.getPoint());
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    public void shutdown() {
        ToolTipManager.sharedInstance().unregisterComponent(this);
    }

    public void showProgress(ModRow row, int percent, String detail) {
        if (row != null && row == dismissedRow) {
            return;
        }
        if (row != dismissedRow) {
            dismissedRow = null;
        }
        this.row = row;
        this.percent = percent;
        this.detail = detail == null ? "" : detail;
        if (!isVisible() && !managerHidden) {
            setVisible(true);
            onChange.run();
        }
        bringToFront();
        repaint();
    }

    public void update(ModRow row, int percent, String detail) {
        if (row != null && row == dismissedRow) {
            return;
        }
        if (row != dismissedRow) {
            dismissedRow = null;
        }
        this.row = row;
        this.percent = percent;
        this.detail = detail == null ? "" : detail;
        if (row != null && !isVisible() && !managerHidden) {
            setVisible(true);
            onChange.run();
        }
        repaint();
    }

    /** Hidden while the download manager is open; does not mark the card dismissed. */
    public void hideForManager() {
        managerHidden = true;
        if (isVisible()) {
            setVisible(false);
        }
    }

    /** Restores the card after the manager closes, unless the user closed it manually. */
    public void restoreAfterManager() {
        managerHidden = false;
        if (row != null && row != dismissedRow && !isVisible()) {
            setVisible(true);
        }
    }

    /** Updates the card when it is showing the same task, even if the row object was replaced. */
    public void updateIfTracking(ModRow row, int percent, String detail) {
        if (row == null || row == dismissedRow) {
            return;
        }
        boolean sameRow = row == this.row;
        boolean sameId = this.row != null && row.mod != null && this.row.mod != null
                && row.mod.id.equals(this.row.mod.id);
        if (!sameRow && !sameId) {
            return;
        }
        this.row = row;
        this.percent = percent;
        this.detail = detail == null ? "" : detail;
        repaint();
    }

    public void close() {
        managerHidden = false;
        dismissedRow = row;
        row = null;
        percent = -1;
        detail = "";
        setVisible(false);
        onChange.run();
    }

    public void hideIndicator() {
        close();
    }

    public ModRow activeRow() {
        return row;
    }

    private void bringToFront() {
        java.awt.Container parent = getParent();
        if (parent != null) {
            parent.setComponentZOrder(this, 0);
        }
    }

    private void handleClick(Point point) {
        if (closeRect().contains(point)) {
            close();
            return;
        }
        openManager.run();
    }

    private Rectangle closeRect() {
        return new Rectangle(getWidth() - 30, 8, 22, 22);
    }

    private String percentText() {
        if (row == null) {
            return "准备中";
        }
        return switch (row.status) {
            case ERROR -> "失败";
            case CANCELLED -> "已取消";
            case INSTALLING -> "安装中";
            default -> displayPercent() >= 0 ? displayPercent() + "%" : "准备中";
        };
    }

    private int displayPercent() {
        if (percent >= 0) {
            return percent;
        }
        if (row != null && (row.status == ModRow.Status.INSTALLED
                || row.status == ModRow.Status.DOWNLOADED
                || row.status == ModRow.Status.UP_TO_DATE)) {
            return 100;
        }
        return -1;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();

            g.setColor(theme.alpha(theme.text, 22));
            g.fillRoundRect(3, 6, w - 6, h - 9, 18, 18);
            g.setColor(theme.dark ? theme.surfaceStrong : Color.WHITE);
            g.fillRoundRect(2, 2, w - 4, h - 9, 18, 18);
            g.setColor(hover ? theme.accentBlue : theme.border);
            g.drawRoundRect(2, 2, w - 4, h - 9, 18, 18);

            paintRing(g, 12, 14, 40);
            g.setFont(theme.meta13.deriveFont(java.awt.Font.BOLD, 14f));
            g.setColor(theme.text);
            FontMetrics titleMetrics = g.getFontMetrics();
            g.drawString(clip(titleText(), titleMetrics, w - 128), 62, 27);

            String percentText = percentText();
            g.setFont(theme.meta13.deriveFont(java.awt.Font.BOLD, 13f));
            FontMetrics percentMetrics = g.getFontMetrics();
            g.setColor(theme.accentBlue);
            g.drawString(percentText, w - percentMetrics.stringWidth(percentText) - 38, 27);

            g.setFont(theme.meta13);
            g.setColor(theme.textFaint);
            FontMetrics small = g.getFontMetrics();
            g.drawString(clip(detail.isBlank() ? statusText() : detail, small, w - 80), 62, 47);

            paintClose(g);

            int barY = h - 10;
            g.setColor(theme.alpha(theme.accentBlue, 40));
            g.fillRoundRect(62, barY, w - 80, 4, 2, 2);
            if (displayPercent() >= 0) {
                g.setColor(theme.accentBlue);
                g.fillRoundRect(62, barY,
                        Math.max(4, (int) ((w - 80) * Math.min(100, displayPercent()) / 100f)),
                        4, 2, 2);
            }
        } finally {
            g.dispose();
        }
    }

    private void paintRing(Graphics2D g, int x, int y, int size) {
        g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(theme.alpha(theme.accentBlue, 46));
        g.drawOval(x, y, size, size);
        g.setColor(theme.accentBlue);
        g.drawArc(x, y, size, size, 90,
                displayPercent() >= 0 ? -Math.round(360 * Math.min(100, displayPercent()) / 100f) : -300);
    }

    private void paintClose(Graphics2D g) {
        Rectangle close = closeRect();
        if (hover) {
            g.setColor(theme.rowHover);
            g.fillRoundRect(close.x - 3, close.y - 2, close.width + 6, close.height + 4, 10, 10);
        }
        g.setColor(theme.textFaint);
        g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        int cx = close.x + close.width / 2;
        int cy = close.y + close.height / 2;
        g.drawLine(cx - 4, cy - 4, cx + 4, cy + 4);
        g.drawLine(cx + 4, cy - 4, cx - 4, cy + 4);
    }

    private String titleText() {
        return row == null ? "下载任务" : row.mod.displayName();
    }

    private String statusText() {
        return row == null ? "等待下载" : row.status.label;
    }

    private static String clip(String text, FontMetrics metrics, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (metrics.stringWidth(text) <= maxWidth) {
            return text;
        }
        String value = text;
        while (value.length() > 1 && metrics.stringWidth(value + "...") > maxWidth) {
            value = value.substring(0, value.length() - 1);
        }
        return value + "...";
    }

    public void place(int width, int height) {
        SwingUtilities.invokeLater(() -> {
            int x = Math.max(0, width - WIDTH - 28);
            int y = Math.max(0, height - HEIGHT - 28);
            setBounds(x, y, WIDTH, HEIGHT);
            if (isVisible()) {
                bringToFront();
            }
        });
    }
}
