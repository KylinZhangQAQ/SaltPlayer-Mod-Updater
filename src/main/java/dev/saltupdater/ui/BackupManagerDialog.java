package dev.saltupdater.ui;

import dev.saltupdater.core.BackupEntry;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UpdateService;
import dev.saltupdater.core.UpdateError;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Lists retained backups and lets the user restore an old plugin version. */
public final class BackupManagerDialog {
    private BackupManagerDialog() {
    }

    public static void show(Window owner, Theme theme, UpdateService service) {
        JDialog dialog = new JDialog(owner, "恢复备份", JDialog.ModalityType.APPLICATION_MODAL);
        AppWindowIcon.apply(dialog, theme);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(theme.background);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));

        JLabel heading = new JLabel("安装备份");
        heading.setFont(theme.title);
        heading.setForeground(theme.text);
        JLabel hint = new JLabel("选择一个备份恢复到旧版本；恢复前会先备份当前版本。");
        hint.setFont(theme.small);
        hint.setForeground(theme.muted);
        JPanel header = new JPanel();
        header.setOpaque(false);
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.add(heading);
        header.add(Box.createVerticalStrut(4));
        header.add(hint);
        root.add(header, BorderLayout.NORTH);

        JPanel list = new JPanel();
        list.setOpaque(false);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        List<BackupEntry> entries = service.backupEntries();
        if (entries.isEmpty()) {
            JLabel empty = new JLabel("当前没有可用备份。安装或更新插件后会自动保留。");
            empty.setFont(theme.body14);
            empty.setForeground(theme.muted);
            empty.setBorder(BorderFactory.createEmptyBorder(18, 4, 18, 4));
            list.add(empty);
        } else {
            for (BackupEntry entry : entries) {
                list.add(row(owner, theme, service, dialog, entry));
                list.add(Box.createVerticalStrut(8));
            }
        }
        JScrollPane scroll = new JScrollPane(list);
        ModernScrollBarUI.apply(scroll, theme);
        SmoothScrollController.install(scroll);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setOpaque(false);
        scroll.setPreferredSize(new Dimension(680, 350));
        root.add(scroll, BorderLayout.CENTER);

        FlatButton close = new FlatButton("关闭", theme, FlatButton.Variant.SECONDARY);
        close.addActionListener(event -> dialog.dispose());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setOpaque(false);
        footer.add(close);
        root.add(footer, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setMinimumSize(new Dimension(theme.scaled(700), theme.scaled(430)));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static JPanel row(Window owner, Theme theme, UpdateService service,
                              JDialog dialog, BackupEntry entry) {
        JPanel row = new JPanel(new BorderLayout(12, 4));
        row.setOpaque(true);
        row.setBackground(theme.surfaceStrong);
        row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(theme.border),
                BorderFactory.createEmptyBorder(theme.scaled(9), theme.scaled(12),
                        theme.scaled(9), theme.scaled(12))));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, theme.scaled(82)));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        JLabel name = new JLabel(displayName(entry));
        name.setFont(theme.bodyBold);
        name.setForeground(theme.text);
        JLabel versions = new JLabel("恢复 " + version(entry.oldVersion())
                + "  ←  " + version(entry.newVersion()) + "  ");
        versions.setFont(theme.small);
        versions.setForeground(theme.textBody);
        String statusText = (entry.restorable() ? "可恢复" : entry.reason())
                + "  ·  " + date(entry.createdAt());
        JLabel status = new JLabel(statusText + "  ");
        status.setToolTipText(statusText);
        status.setFont(theme.small);
        status.setForeground(entry.restorable() ? theme.mintText : theme.textFaint);
        text.add(name);
        text.add(Box.createVerticalStrut(3));
        text.add(versions);
        text.add(Box.createVerticalStrut(3));
        text.add(status);

        FlatButton restore = new FlatButton(entry.restorable() ? "恢复并重启" : "不可恢复",
                theme, entry.restorable() ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
        restore.setEnabled(entry.restorable());
        restore.addActionListener(event -> restore(owner, theme, service, dialog, entry));
        int buttonWidth = Math.max(theme.scaled(104), restore.getPreferredSize().width);
        Dimension buttonSize = new Dimension(buttonWidth, theme.scaled(34));
        restore.setPreferredSize(buttonSize);
        restore.setMinimumSize(buttonSize);
        restore.setMaximumSize(buttonSize);
        JPanel action = new JPanel(new java.awt.GridBagLayout());
        action.setOpaque(false);
        action.add(restore, new java.awt.GridBagConstraints());
        action.setPreferredSize(new Dimension(buttonWidth, theme.scaled(34)));

        row.add(text, BorderLayout.CENTER);
        row.add(action, BorderLayout.EAST);
        return row;
    }

    private static void restore(Window owner, Theme theme, UpdateService service,
                                JDialog dialog, BackupEntry entry) {
        if (!confirm(owner, theme, entry)) {
            return;
        }
        dialog.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        service.restoreBackup(entry, new UpdateService.Listener() {
            @Override
            public void onRowChanged(ModRow row) {
                // The service updates its own row; the main window refreshes after restart.
            }
        }).whenComplete((outcome, failure) -> SwingUtilities.invokeLater(() -> {
            dialog.setCursor(java.awt.Cursor.getDefaultCursor());
            if (failure != null) {
                info(owner, theme, "恢复失败", message(failure));
                return;
            }
            if (outcome.status() == InstallService.Status.DEFERRED) {
                dialog.dispose();
                exitForDeferredRestore(owner, theme, service);
                return;
            }
            if (outcome.status() == InstallService.Status.FAILED) {
                info(owner, theme, "恢复失败", outcome.message());
                return;
            }
            dialog.dispose();
            try {
                if (!service.restartAfterExit()) {
                    info(owner, theme, "恢复完成",
                            "插件已恢复到 " + entry.oldVersion()
                                    + "。为避免连续重启触发安全模式，本次没有自动重启，请手动打开 Salt Player。");
                    return;
                }
            } catch (IOException error) {
                info(owner, theme, "恢复完成",
                        "插件已恢复到 " + entry.oldVersion()
                                + "。自动重启失败，请手动打开 Salt Player。");
                return;
            }
            SwingUtilities.invokeLater(() -> System.exit(0));
        }));
    }

    private static void exitForDeferredRestore(Window owner, Theme theme, UpdateService service) {
        try {
            if (!service.restartAfterExit()) {
                info(owner, theme, "恢复已排队",
                        "恢复任务已排队。为避免连续重启触发安全模式，本次不自动重启；"
                                + "请手动关闭 Salt Player，后台助手会完成恢复。");
                return;
            }
        } catch (IOException failure) {
            info(owner, theme, "恢复已排队",
                    "恢复任务已排队。自动重启失败，请手动关闭 Salt Player 后等待恢复。");
            return;
        }
        SwingUtilities.invokeLater(() -> System.exit(0));
    }

    private static boolean confirm(Window owner, Theme theme, BackupEntry entry) {
        JDialog dialog = new JDialog(owner, "确认恢复", JDialog.ModalityType.APPLICATION_MODAL);
        AppWindowIcon.apply(dialog, theme);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(theme.background);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));
        JLabel title = new JLabel("恢复 " + displayName(entry) + " 到 " + version(entry.oldVersion()) + "？");
        title.setFont(theme.title.deriveFont(Font.BOLD, 17f));
        title.setForeground(theme.text);
        JTextArea detail = new JTextArea(
                "当前版本会先创建一个新的安全备份。\n"
                        + "恢复过程可能需要关闭并重启 Salt Player。\n\n"
                        + "当前版本：" + version(entry.newVersion()) + "\n"
                        + "目标版本：" + version(entry.oldVersion()));
        detail.setEditable(false);
        detail.setOpaque(false);
        detail.setForeground(theme.textBody);
        detail.setFont(theme.body14);
        detail.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        root.add(title, BorderLayout.NORTH);
        root.add(detail, BorderLayout.CENTER);

        boolean[] result = {false};
        FlatButton cancel = new FlatButton("取消", theme, FlatButton.Variant.SECONDARY);
        FlatButton ok = new FlatButton("恢复并重启", theme, FlatButton.Variant.PRIMARY);
        cancel.addActionListener(event -> dialog.dispose());
        ok.addActionListener(event -> {
            result[0] = true;
            dialog.dispose();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(cancel);
        buttons.add(ok);
        root.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        dialog.pack();
        dialog.setMinimumSize(new Dimension(560, 240));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    private static void info(Window owner, Theme theme, String title, String details) {
        JDialog dialog = new JDialog(owner, title, JDialog.ModalityType.APPLICATION_MODAL);
        AppWindowIcon.apply(dialog, theme);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(theme.background);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));
        JLabel heading = new JLabel(title);
        heading.setFont(theme.title.deriveFont(Font.BOLD, 17f));
        heading.setForeground(theme.text);
        JTextArea text = new JTextArea(details);
        text.setEditable(false);
        text.setOpaque(false);
        text.setForeground(theme.textBody);
        text.setFont(theme.body14);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        root.add(heading, BorderLayout.NORTH);
        root.add(text, BorderLayout.CENTER);
        FlatButton close = new FlatButton("知道了", theme, FlatButton.Variant.PRIMARY);
        close.addActionListener(event -> dialog.dispose());
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bottom.setOpaque(false);
        bottom.add(close);
        root.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        dialog.pack();
        dialog.setMinimumSize(new Dimension(520, 220));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static String message(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? "未知错误" : current.getMessage();
    }

    private static String displayName(BackupEntry entry) {
        return entry.pluginName() == null || entry.pluginName().isBlank()
                ? entry.pluginId() : entry.pluginName();
    }

    private static String version(String value) {
        return value == null || value.isBlank() ? "未知版本" : value;
    }

    private static String date(long millis) {
        if (millis <= 0) {
            return "时间未知";
        }
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(millis));
    }
}
