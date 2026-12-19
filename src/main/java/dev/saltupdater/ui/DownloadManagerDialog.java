package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Chrome-like download manager: one independent row per download, updated in place. */
public final class DownloadManagerDialog {
    private DownloadManagerDialog() {
    }

    public static void show(JFrame owner, Theme theme, List<ModRow> tasks,
                            Map<ModRow, String> details, Map<String, Long> startedAt,
                            UpdateService service, Runnable onClosed) {
        JDialog dialog = new JDialog(owner, "下载管理", false);
        AppWindowIcon.apply(dialog, theme);
        dialog.setUndecorated(true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(theme.surface);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));

        JLabel title = new JLabel("下载管理");
        title.setFont(theme.title.deriveFont(Font.BOLD, 20f));
        title.setForeground(theme.text);
        JLabel count = new JLabel();
        count.setFont(theme.meta13);
        count.setForeground(theme.textFaint);
        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        titleRow.setOpaque(false);
        titleRow.add(title);
        titleRow.add(count);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.add(titleRow, BorderLayout.WEST);
        header.add(new CloseButton(theme, dialog), BorderLayout.EAST);

        JPanel list = new JPanel();
        list.setOpaque(true);
        list.setBackground(theme.surface);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setScrollMode(javax.swing.JViewport.SIMPLE_SCROLL_MODE);
        scroll.setOpaque(true);
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(theme.surface);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        ModernScrollBarUI.apply(scroll, theme);
        SmoothScrollController.install(scroll);
        scroll.setOpaque(true);
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(theme.surface);

        JLabel hint = new JLabel("关闭本窗口不会关闭悬浮卡；下载任务会保留在这里。");
        hint.setFont(theme.meta13);
        hint.setForeground(theme.textFaint);

        root.add(header, BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        root.add(hint, BorderLayout.SOUTH);

        Map<ModRow, RowView> views = new LinkedHashMap<>();
        Runnable[] refreshRef = new Runnable[1];
        Runnable refresh = () -> {
            List<ModRow> snapshot;
            synchronized (tasks) {
                snapshot = new ArrayList<>(tasks);
            }
            snapshot.sort((left, right) -> Long.compare(
                    startedAt.getOrDefault(right.mod.id, 0L),
                    startedAt.getOrDefault(left.mod.id, 0L)));
            count.setText(snapshot.size() + " 个任务");
            if (!views.keySet().equals(new java.util.LinkedHashSet<>(snapshot))) {
                int value = scroll.getVerticalScrollBar().getValue();
                list.removeAll();
                views.clear();
                if (snapshot.isEmpty()) {
                    JLabel empty = new JLabel("暂无下载任务");
                    empty.setFont(theme.body14);
                    empty.setForeground(theme.muted);
                    empty.setBorder(BorderFactory.createEmptyBorder(36, 8, 0, 0));
                    list.add(empty);
                } else {
                    for (ModRow row : snapshot) {
                        RowView view = new RowView(theme, row, service, tasks, refreshRef[0]);
                        views.put(row, view);
                        list.add(view.card);
                        list.add(Box.createVerticalStrut(8));
                    }
                }
                list.revalidate();
                list.repaint();
                SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(value));
            }
            for (Map.Entry<ModRow, RowView> entry : views.entrySet()) {
                entry.getValue().update(entry.getKey(), details.get(entry.getKey()));
            }
        };
        refreshRef[0] = refresh;
        refresh.run();

        javax.swing.Timer timer = new javax.swing.Timer(700, event -> refresh.run());
        timer.setRepeats(true);
        timer.start();
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent event) {
                timer.stop();
                if (closed.compareAndSet(false, true) && onClosed != null) {
                    onClosed.run();
                }
            }
        });

        dialog.setContentPane(root);
        dialog.setSize(780, 520);
        dialog.setMinimumSize(new Dimension(680, 400));
        dialog.setLocation(owner.getX() + (owner.getWidth() - dialog.getWidth()) / 2,
                owner.getY() + (owner.getHeight() - dialog.getHeight()) / 2);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
                javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setVisible(true);
    }

    private static Color statusColor(Theme theme, ModRow row) {
        return switch (row.status) {
            case DOWNLOADING, INSTALLING -> theme.accentBlue;
            case INSTALLED, UP_TO_DATE -> theme.success;
            case ERROR -> theme.danger;
            case CANCELLED -> theme.warning;
            default -> theme.muted;
        };
    }

    private static final class RowView {
        private final Theme theme;
        private final JPanel card;
        private final JLabel percent;
        private final JLabel name;
        private final JLabel status;
        private final JLabel meta;
        private final JLabel error;
        private final RoundedProgressBar bar;
        private final FlatButton cancel;
        private final FlatButton remove;

        RowView(Theme theme, ModRow row, UpdateService service,
                List<ModRow> tasks, Runnable refresh) {
            this.theme = theme;
            card = new RoundedPanel(12, theme.surfaceAlt, theme.divider);
            card.setLayout(new BorderLayout(12, 0));
            card.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);
            card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));

            percent = new JLabel("-", SwingConstants.CENTER);
            percent.setFont(theme.title.deriveFont(Font.BOLD, 20f));
            percent.setPreferredSize(new Dimension(64, 54));
            card.add(percent, BorderLayout.WEST);

            JPanel center = new JPanel();
            center.setOpaque(false);
            center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
            name = new JLabel();
            name.setFont(theme.body14.deriveFont(Font.BOLD, 14f));
            name.setForeground(theme.text);
            status = new JLabel();
            status.setFont(theme.meta13);
            bar = new RoundedProgressBar(theme);
            bar.setPreferredSize(new Dimension(0, 6));
            bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 6));
            meta = new JLabel();
            meta.setFont(theme.meta13);
            meta.setForeground(theme.textFaint);
            error = new JLabel();
            error.setFont(theme.meta13);
            error.setForeground(theme.danger);
            error.setVisible(false);
            center.add(name);
            center.add(Box.createVerticalStrut(2));
            center.add(status);
            center.add(Box.createVerticalStrut(4));
            center.add(bar);
            center.add(Box.createVerticalStrut(3));
            center.add(meta);
            center.add(Box.createVerticalStrut(2));
            center.add(error);
            card.add(center, BorderLayout.CENTER);

            JPanel actions = new JPanel();
            actions.setOpaque(false);
            actions.setLayout(new BoxLayout(actions, BoxLayout.Y_AXIS));
            cancel = new FlatButton("取消", theme, FlatButton.Variant.SECONDARY);
            cancel.setPreferredSize(new Dimension(66, 30));
            cancel.setMaximumSize(new Dimension(66, 30));
            remove = new FlatButton("移除", theme, FlatButton.Variant.SECONDARY);
            remove.setPreferredSize(new Dimension(66, 30));
            remove.setMaximumSize(new Dimension(66, 30));
            cancel.setAlignmentX(Component.RIGHT_ALIGNMENT);
            remove.setAlignmentX(Component.RIGHT_ALIGNMENT);
            actions.add(cancel);
            actions.add(remove);
            card.add(actions, BorderLayout.EAST);

            cancel.addActionListener(event -> {
                service.cancel(row);
                meta.setText("正在取消...");
            });
            remove.addActionListener(event -> {
                synchronized (tasks) {
                    tasks.remove(row);
                }
                refresh.run();
            });
        }

        void update(ModRow row, String detail) {
            int value = row.percent >= 0 ? Math.min(100, row.percent)
                    : (row.status == ModRow.Status.INSTALLED ? 100 : -1);
            name.setText(row.mod.displayName());
            status.setText(row.status.label + " | v" + row.mod.version);
            status.setForeground(statusColor(theme, row));
            percent.setText(value >= 0 ? value + "%" : "-");
            percent.setForeground(value >= 0 ? theme.accentBlue : theme.textFaint);
            bar.setIndeterminate(row.status == ModRow.Status.DOWNLOADING && value < 0);
            bar.setValue(Math.max(0, value));
            String text = detail == null || detail.isBlank() ? row.message : detail;
            meta.setText(text == null ? "" : text);
            boolean failed = row.error != null;
            error.setVisible(failed);
            if (failed) {
                error.setText("错误码 " + row.error.code()
                        + (row.error.httpStatus() > 0 ? " | HTTP " + row.error.httpStatus() : "")
                        + " | " + row.error.userMessage());
            }
            boolean downloading = row.status == ModRow.Status.DOWNLOADING;
            cancel.setVisible(downloading);
            remove.setVisible(!downloading);
        }
    }

    /** Vector close button so the glyph does not depend on the UI font. */
    private static final class CloseButton extends JComponent {
        private final Theme theme;
        private final JDialog dialog;
        private boolean hover;

        CloseButton(Theme theme, JDialog dialog) {
            this.theme = theme;
            this.dialog = dialog;
            setPreferredSize(new Dimension(30, 30));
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

                @Override
                public void mouseClicked(MouseEvent event) {
                    dialog.dispose();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (hover) {
                    g.setColor(theme.rowHover);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                }
                g.setColor(theme.textFaint);
                g.setStroke(new java.awt.BasicStroke(1.8f, java.awt.BasicStroke.CAP_ROUND,
                        java.awt.BasicStroke.JOIN_ROUND));
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                g.drawLine(cx - 5, cy - 5, cx + 5, cy + 5);
                g.drawLine(cx + 5, cy - 5, cx - 5, cy + 5);
            } finally {
                g.dispose();
            }
        }
    }
}
