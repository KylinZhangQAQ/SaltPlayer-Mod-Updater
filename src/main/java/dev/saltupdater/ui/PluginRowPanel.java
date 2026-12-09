package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JComponent;
import javax.swing.SwingConstants;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.Locale;
import java.util.function.Consumer;

/** Installed-plugin row built on the shared PluginRowBase layout. */
public final class PluginRowPanel extends PluginRowBase {
    private final JLabel status = new JLabel();
    private final FlatButton ignoreButton;
    private final Consumer<ModRow> ignoreThis;
    private final Consumer<ModRow> ignorePermanent;
    private final Consumer<ModRow> restoreIgnore;
    private final ImageCache images;
    private String loadedOwner;
    private ModRow row;

    public PluginRowPanel(ModRow row, Theme theme, ImageCache images, Runnable onSelect,
                          Consumer<ModRow> ignoreThis, Consumer<ModRow> ignorePermanent,
                          Consumer<ModRow> restoreIgnore) {
        super(theme, row.mod.displayName(), description(row), meta(row),
                initial(row.mod.displayName()), onSelect);
        this.row = row;
        this.ignoreThis = ignoreThis == null ? ignored -> { } : ignoreThis;
        this.ignorePermanent = ignorePermanent == null ? ignored -> { } : ignorePermanent;
        this.restoreIgnore = restoreIgnore == null ? ignored -> { } : restoreIgnore;
        this.images = images;
        status.setFont(theme.status15);
        status.setHorizontalAlignment(SwingConstants.CENTER);
        status.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        status.setAlignmentX(JComponent.RIGHT_ALIGNMENT);
        status.setPreferredSize(new java.awt.Dimension(100, status.getPreferredSize().height));
        status.setMinimumSize(new java.awt.Dimension(100, status.getPreferredSize().height));
        status.setMaximumSize(new java.awt.Dimension(100, Integer.MAX_VALUE));
        addRightTop(status);
        rightPanel.remove(more);
        ignoreButton = new FlatButton("忽略", theme, FlatButton.Variant.SECONDARY);
        ignoreButton.setFont(theme.body14.deriveFont(java.awt.Font.BOLD));
        ignoreButton.setArc(21);
        ignoreButton.setPreferredSize(new Dimension(48, 42));
        ignoreButton.setMinimumSize(new Dimension(48, 42));
        ignoreButton.setMaximumSize(new Dimension(48, 42));
        ignoreButton.setVisible(false);
        ignoreButton.addActionListener(event -> showIgnoreMenu());
        more.setPreferredSize(new Dimension(72, 42));
        more.setMaximumSize(new Dimension(72, 42));
        JPanel actions = new JPanel();
        actions.setOpaque(false);
        actions.setLayout(new javax.swing.BoxLayout(actions, javax.swing.BoxLayout.X_AXIS));
        actions.setAlignmentX(JComponent.RIGHT_ALIGNMENT);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        actions.add(javax.swing.Box.createHorizontalGlue());
        actions.add(ignoreButton);
        actions.add(javax.swing.Box.createHorizontalStrut(2));
        actions.add(more);
        rightPanel.add(actions);
        String repo = row.repoUrl == null || row.repoUrl.isBlank()
                ? row.mod.repoCandidate() : row.repoUrl;
        if (repo != null && !repo.isBlank()) {
            setMoreAction(() -> UiUtil.open(UiUtil.githubReadmeUrl(repo)));
            setMoreTooltip("在 GitHub 网页中查看 README");
        } else {
            setMoreTooltip("打开插件详情");
        }
        loadAvatar(row.mod.repoCandidate());
        update(row);
    }

    public void update(ModRow row) {
        this.row = row;
        setTexts(row.mod.displayName(), description(row), meta(row));
        status.setText(row.ignored && row.hasUpdate() ? "已忽略更新" : row.status.label);
        status.setIcon(Icons.dot(statusColor(row), 8));
        status.setIconTextGap(5);
        status.setForeground(statusColor(row));
        String repo = row.repoUrl == null || row.repoUrl.isBlank()
                ? row.mod.repoCandidate() : row.repoUrl;
        loadAvatar(repo);
        avatar.setInitial(initial(row.mod.displayName()));
        boolean showIgnore = row.hasUpdate() || row.ignored;
        ignoreButton.setVisible(showIgnore);
        ignoreButton.setText(row.ignored ? "恢复" : "忽略");
        ignoreButton.setToolTipText(row.ignored
                ? "恢复该插件的更新提示" : "忽略本次或永久忽略更新提示");
        int moreWidth = showIgnore ? 80 : 100;
        more.setPreferredSize(new Dimension(moreWidth, 42));
        more.setMaximumSize(new Dimension(moreWidth, 42));
        int rightWidth = showIgnore ? 166 : 132;
        rightPanel.setPreferredSize(new Dimension(rightWidth, 70));
        rightPanel.setMaximumSize(new Dimension(rightWidth, 70));
        revalidate();
        repaint();
    }

    private void showIgnoreMenu() {
        if (row == null) {
            return;
        }
        if (row.ignored) {
            restoreIgnore.accept(row);
            return;
        }
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        menu.setBackground(theme.surfaceStrong);
        menu.setBorder(javax.swing.BorderFactory.createLineBorder(theme.border, 1));
        menu.add(ignoreMenuItem("忽略本次（v" + row.latestVersion() + "）",
                () -> ignoreThis.accept(row)));
        menu.add(ignoreMenuItem("永久忽略该插件", () -> ignorePermanent.accept(row)));
        menu.show(ignoreButton, Math.max(0, ignoreButton.getWidth() - menu.getPreferredSize().width),
                ignoreButton.getHeight() + 4);
    }

    private javax.swing.JMenuItem ignoreMenuItem(String text, Runnable action) {
        javax.swing.JMenuItem item = new javax.swing.JMenuItem(text) {
            @Override
            protected void paintComponent(java.awt.Graphics graphics) {
                java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
                try {
                    g.setColor(isArmed() ? theme.selection : theme.surfaceStrong);
                    g.fillRect(0, 0, getWidth(), getHeight());
                    g.setFont(getFont());
                    g.setColor(theme.text);
                    java.awt.FontMetrics metrics = g.getFontMetrics();
                    g.drawString(getText(), 10,
                            (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                } finally {
                    g.dispose();
                }
            }
        };
        item.setOpaque(false);
        item.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 6, 6, 12));
        item.setFont(theme.body14);
        item.addActionListener(event -> action.run());
        return item;
    }

    private void loadAvatar(String repo) {
        String owner = githubOwner(repo);
        if (owner != null && !owner.equals(loadedOwner)) {
            loadedOwner = owner;
            images.loadOriginal("https://avatars.githubusercontent.com/" + owner,
                    UiSpec.AVATAR_SIZE, UiSpec.AVATAR_SIZE, avatar::setImage);
        }
    }

    private static String description(ModRow row) {
        return row.mod.description == null || row.mod.description.isBlank()
                ? row.message : row.mod.description;
    }

    private static String meta(ModRow row) {
        String provider = row.mod.provider == null || row.mod.provider.isBlank()
                ? "本地" : row.mod.provider;
        return "v" + row.mod.version + "  |  " + row.checkedAtText() + "  |  由 " + provider + " 发布";
    }

    private static String initial(String name) {
        if (name == null || name.isBlank()) {
            return "?";
        }
        return name.trim().substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private static String githubOwner(String url) {
        if (url == null) {
            return null;
        }
        int index = url.indexOf("github.com/");
        if (index < 0) {
            return null;
        }
        String rest = url.substring(index + "github.com/".length());
        int slash = rest.indexOf('/');
        return slash > 0 ? rest.substring(0, slash) : null;
    }

    private Color statusColor(ModRow row) {
        if (row.ignored && row.hasUpdate()) {
            return theme.textFaint;
        }
        return switch (row.status) {
            case UPDATE_AVAILABLE, DOWNLOADING, DOWNLOADED, INSTALLING -> theme.accentBlue;
            case UP_TO_DATE, INSTALLED -> theme.success;
            case ERROR -> theme.danger;
            case CHECKING -> theme.warning;
            default -> theme.textFaint;
        };
    }
}
