package dev.saltupdater.ui;

import dev.saltupdater.core.Host;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Right-hand plugin detail card. */
public final class PluginDetailPanel extends JPanel {
    private final Theme theme;
    private final ImageCache images;
    private final java.util.function.Consumer<dev.saltupdater.core.ModRow> openAction;
    private final JLabel icon = new JLabel();
    private final MarqueeLabel title = new MarqueeLabel();
    private final WrapTextView idLine = new WrapTextView();
    private final WrapTextView description = new WrapTextView();
    private final MetaChip versionChip;
    private final MetaChip updatedChip;
    private final MetaChip sourceChip;
    private final LinkView repoLink;
    private final StatusBanner banner;
    private final DetailButton openButton;
    private final DetailButton uninstallButton;
    private final FlatButton checkButton;
    private final FlatButton updateButton;
    private final FlatButton releaseButton;
    private final FlatButton repoButton;
    private final RoundedPanel errorPanel;
    private final JLabel errorCode = new JLabel();
    private final JLabel errorMessage = new JLabel();
    private final JLabel errorSuggestion = new JLabel();
    private final ChangelogPanel changelog;
    private final boolean ownsImages;
    private ModRow row;
    private int avatarRequest;

    public PluginDetailPanel(Theme theme, ImageCache images, Runnable checkAction,
                             Runnable updateAction, Runnable repoAction,
                             java.util.function.Consumer<dev.saltupdater.core.ModRow> openAction,
                             Runnable uninstallAction) {
        this(theme, images, true, checkAction, updateAction, repoAction, openAction, uninstallAction);
    }

    public PluginDetailPanel(Theme theme, ImageCache images, boolean ownsImages, Runnable checkAction,
                             Runnable updateAction, Runnable repoAction,
                             java.util.function.Consumer<dev.saltupdater.core.ModRow> openAction,
                             Runnable uninstallAction) {
        this.openAction = openAction;
        this.theme = theme;
        this.images = images;
        this.ownsImages = ownsImages;
        setLayout(new java.awt.BorderLayout());
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        RoundedPanel card = new RoundedPanel(24, theme.surfaceStrong, theme.border);
        card.setLayout(new java.awt.BorderLayout());

        ScrollablePanel body = new ScrollablePanel(null, true);
        body.setLayout(new javax.swing.BoxLayout(body, javax.swing.BoxLayout.Y_AXIS));
        body.setOpaque(false);
        body.setBorder(BorderFactory.createEmptyBorder(24, 26, 22, 26));
        java.awt.GridBagConstraints gbc = new java.awt.GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.gridheight = 1;
        gbc.gridwidth = 1;
        gbc.weightx = 1;
        gbc.fill = java.awt.GridBagConstraints.HORIZONTAL;
        gbc.anchor = java.awt.GridBagConstraints.NORTHWEST;

        icon.setHorizontalAlignment(JLabel.CENTER);
        icon.setVerticalAlignment(JLabel.CENTER);
        IconTile tile = new IconTile();
        tile.setLayout(new java.awt.BorderLayout());
        tile.setPreferredSize(new Dimension(110, 110));
        tile.setMinimumSize(new Dimension(110, 110));
        tile.setMaximumSize(new Dimension(110, 110));
        tile.add(icon, java.awt.BorderLayout.CENTER);
        JPanel tileWrap = new JPanel();
        tileWrap.setOpaque(false);
        tileWrap.setLayout(new BoxLayout(tileWrap, BoxLayout.Y_AXIS));
        tile.setAlignmentX(0.5f);
        tileWrap.add(tile);
        tileWrap.add(Box.createVerticalGlue());
        tileWrap.setPreferredSize(new Dimension(110, 110));
        tileWrap.setMinimumSize(new Dimension(110, 110));
        tileWrap.setMaximumSize(new Dimension(110, 110));

        title.setFont(theme.detailTitle);
        title.setForeground(theme.text);
        JPanel titleRow = new TitleLine(title, new InstalledBadge());
        idLine.setFont(theme.meta13);
        idLine.setTextColor(theme.textFaint);
        idLine.setName("idLine");
        idLine.setMinimumSize(new java.awt.Dimension(0, 0));
        idLine.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        JPanel titleColumn = new JPanel();
        titleColumn.setOpaque(false);
        titleColumn.setLayout(new BoxLayout(titleColumn, BoxLayout.Y_AXIS));
        titleRow.setAlignmentX(LEFT_ALIGNMENT);
        idLine.setAlignmentX(LEFT_ALIGNMENT);
        titleColumn.add(Box.createVerticalStrut(16));
        titleColumn.add(titleRow);
        titleColumn.add(Box.createVerticalStrut(6));
        titleColumn.add(idLine);

        JPanel headRow = new JPanel(new java.awt.BorderLayout(20, 0));
        headRow.setOpaque(false);
        headRow.setAlignmentX(LEFT_ALIGNMENT);
        headRow.setMinimumSize(new Dimension(0, 0));
        headRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        headRow.add(tileWrap, java.awt.BorderLayout.WEST);
        headRow.add(titleColumn, java.awt.BorderLayout.CENTER);

        description.setFont(theme.sized(theme.body14, 16f));
        description.setTextColor(theme.textBody);
        description.setAlignmentX(LEFT_ALIGNMENT);

        versionChip = new MetaChip(theme);
        updatedChip = new MetaChip(theme);
        sourceChip = new MetaChip(theme);
        repoLink = new LinkView(theme);
        repoLink.setFont(theme.meta13);
        JPanel chips = new JPanel(new WrapLayout(java.awt.FlowLayout.LEFT, 10, 0));
        chips.setOpaque(false);
        chips.setAlignmentX(LEFT_ALIGNMENT);
        chips.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        chips.add(versionChip);
        chips.add(updatedChip);
        chips.add(sourceChip);

        banner = new StatusBanner(theme);
        banner.setAlignmentX(LEFT_ALIGNMENT);
        banner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 92));
        banner.setPreferredSize(new Dimension(0, 92));

        openButton = new DetailButton("打开插件", theme, DetailButton.Glyph.PLAY, true);
        uninstallButton = new DetailButton("卸载插件", theme, DetailButton.Glyph.TRASH, false);
        JPanel primaryRow = new JPanel(new GridLayout(1, 2, 14, 0));
        primaryRow.setOpaque(false);
        primaryRow.setAlignmentX(LEFT_ALIGNMENT);
        primaryRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));
        primaryRow.setPreferredSize(new Dimension(0, 56));
        primaryRow.setMinimumSize(new Dimension(0, 56));
        primaryRow.add(openButton);
        primaryRow.add(uninstallButton);

        checkButton = small("检查更新");
        updateButton = new FlatButton("更新", theme, FlatButton.Variant.PRIMARY);
        updateButton.setFont(theme.sized(theme.body14, 14f));
        updateButton.setArc(18);
        releaseButton = small("发布页");
        repoButton = small("设置仓库");
        JPanel secondaryRow = new JPanel(new java.awt.GridLayout(1, 4, 8, 0));
        secondaryRow.setOpaque(false);
        secondaryRow.setAlignmentX(LEFT_ALIGNMENT);
        secondaryRow.setPreferredSize(new java.awt.Dimension(0, theme.scaled(44)));
        secondaryRow.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, theme.scaled(44)));
        for (FlatButton button : new FlatButton[]{checkButton, updateButton, releaseButton, repoButton}) {
            button.setPreferredSize(new java.awt.Dimension(0, theme.scaled(44)));
            button.setMinimumSize(new java.awt.Dimension(0, theme.scaled(44)));
            secondaryRow.add(button);
        }
        JPanel repoRow = new JPanel(new java.awt.BorderLayout());
        repoRow.setOpaque(false);
        repoRow.setAlignmentX(LEFT_ALIGNMENT);
        repoRow.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        repoRow.add(repoLink, java.awt.BorderLayout.CENTER);

        errorPanel = new RoundedPanel(12, theme.alpha(theme.danger, 18), theme.alpha(theme.danger, 70));
        errorPanel.setLayout(new java.awt.BorderLayout(10, 4));
        errorPanel.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        errorCode.setFont(theme.smallBold);
        errorCode.setForeground(theme.danger);
        errorMessage.setFont(theme.body14);
        errorMessage.setForeground(theme.text);
        errorSuggestion.setFont(theme.small);
        errorSuggestion.setForeground(theme.muted);
        JPanel errorText = new JPanel();
        errorText.setOpaque(false);
        errorText.setLayout(new BoxLayout(errorText, BoxLayout.Y_AXIS));
        errorText.add(errorCode);
        errorText.add(Box.createVerticalStrut(2));
        errorText.add(errorMessage);
        errorText.add(Box.createVerticalStrut(3));
        errorText.add(errorSuggestion);
        FlatButton copy = new FlatButton("复制", theme, FlatButton.Variant.GHOST);
        copy.addActionListener(event -> {
            if (row != null && row.error != null) {
                UiUtil.copy(row.error.copyText());
                Host.toast("错误信息已复制", Host.ToastType.SUCCESS);
            }
        });
        errorPanel.add(errorText, java.awt.BorderLayout.CENTER);
        errorPanel.add(copy, java.awt.BorderLayout.EAST);
        errorPanel.setAlignmentX(LEFT_ALIGNMENT);
        errorPanel.setVisible(false);

        changelog = new ChangelogPanel(theme);
        changelog.setAlignmentX(LEFT_ALIGNMENT);

        addBodyRow(body, headRow, 0);
        addBodyRow(body, description, 18);
        addBodyRow(body, chips, 16);
        addBodyRow(body, banner, 20);
        addBodyRow(body, primaryRow, 20);
        addBodyRow(body, secondaryRow, 10);
        addBodyRow(body, repoRow, 4);
        addBodyRow(body, errorPanel, 14);
        addBodyRow(body, changelog, 14);
        changelog.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

        body.setOpaque(true);
        body.setBackground(theme.surfaceStrong);
        JScrollPane scroll = new JScrollPane(body);
        ModernScrollBarUI.apply(scroll, theme);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(theme.surfaceStrong);
        scroll.getViewport().setScrollMode(javax.swing.JViewport.BLIT_SCROLL_MODE);
        scroll.setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        ScrollSpec.apply(scroll);
        SmoothScrollController.install(scroll, SmoothScrollController.Profile.PREVIEW);
        card.add(scroll, java.awt.BorderLayout.CENTER);
        add(card, java.awt.BorderLayout.CENTER);

        openButton.addActionListener(event -> {
            if (row != null && openAction != null) {
                openAction.accept(row);
            }
        });
        uninstallButton.setToolTipText("跳转到 Salt Player 的模组管理页面");
        uninstallButton.addActionListener(event -> uninstallAction.run());
        checkButton.addActionListener(event -> {
            if (row != null) {
                checkButton.setEnabled(false);
                checkAction.run();
            }
        });
        updateButton.addActionListener(event -> {
            if (row != null) {
                updateAction.run();
            }
        });
        releaseButton.addActionListener(event -> {
            if (row != null) {
                String url = row.release != null && row.release.htmlUrl() != null
                        ? row.release.htmlUrl() : row.repoUrl;
                UiUtil.open(url);
            }
        });
        repoButton.addActionListener(event -> {
            if (row != null) {
                repoAction.run();
            }
        });

        setRow(null);
    }

    private static void addBodyRow(JPanel body, java.awt.Component row, int topGap) {
        if (topGap > 0) {
            body.add(Box.createVerticalStrut(topGap));
        }
        row.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE,
                row == null ? Integer.MAX_VALUE : row.getMaximumSize().height));
        if (row instanceof JComponent component) {
            component.setAlignmentX(LEFT_ALIGNMENT);
        }
        body.add(row);
    }

    /** Next full-width row of the detail body. */
    private static java.awt.GridBagConstraints row(java.awt.GridBagConstraints base, int topGap) {
        java.awt.GridBagConstraints next = (java.awt.GridBagConstraints) base.clone();
        next.gridy = base.gridy++;
        next.insets = new java.awt.Insets(topGap, 0, 0, 0);
        return next;
    }

    private FlatButton small(String text) {
        FlatButton button = new FlatButton(text, theme, FlatButton.Variant.SECONDARY);
        button.setFont(theme.sized(theme.body14, 14f));
        button.setArc(18);
        return button;
    }

    public void close() {
        if (ownsImages && images != null) {
            images.close();
        }
    }

    public void setRow(ModRow row) {
        this.row = row;
        int request = ++avatarRequest;
        icon.setIcon(null);
        icon.setText("?");
        if (row == null) {
            title.setText("选择一个插件");
            description.setTextContent("左侧列表会显示已安装的插件。");
            idLine.setTextContent(" ");
            versionChip.set("版本：-");
            updatedChip.set("更新于：-");
            sourceChip.set("来源：-");
            repoLink.setUrl("", "");
            banner.showRow(null);
            changelog.show(null, "尚未检查更新。");
            errorPanel.setVisible(false);
            UiUtil.setEnabledDeep(openButton, false);
            UiUtil.setEnabledDeep(checkButton, false);
            UiUtil.setEnabledDeep(updateButton, false);
            UiUtil.setEnabledDeep(releaseButton, false);
            UiUtil.setEnabledDeep(repoButton, false);
            uninstallButton.setEnabled(false);
            return;
        }
        String display = row.mod.displayName();
        icon.setText(display == null || display.isBlank() ? "?"
                : display.substring(0, 1).toUpperCase(java.util.Locale.ROOT));
        String effectiveRepo = row.repoUrl == null || row.repoUrl.isBlank()
                ? row.mod.repoCandidate() : row.repoUrl;
        String owner = githubOwner(effectiveRepo);
        if (owner != null) {
            images.loadOriginal("https://avatars.githubusercontent.com/" + owner, 110, 110,
                    loaded -> {
                        if (request != avatarRequest) {
                            return;
                        }
                        icon.setText("");
                        icon.setIcon(UiUtil.scaledRoundedIcon(loaded, 110, UiSpec.avatarRadius(110)));
                    });
        }
        title.setText(display);
        String provider = row.mod.provider == null || row.mod.provider.isBlank()
                ? "未知作者" : row.mod.provider;
        String idPart = row.mod.id + "  |  " + provider;
        String statePart = (row.mod.enabled ? "已启用" : "未启用")
                + (row.mod.packageOnly ? "  |  仅安装包" : "");
        idLine.setTextContent(idPart + "  |  " + statePart);
        description.setTextContent(row.mod.description);
        versionChip.set("版本：v" + row.mod.version);
        updatedChip.set("更新于：" + row.checkedAtText());
        sourceChip.set("来源：" + sourceLabel(row));
        String url = row.repoUrl.isBlank() ? row.mod.repoCandidate() : row.repoUrl;
        repoLink.setUrl(url, url.isBlank() ? "未设置仓库" : url);
        banner.showRow(row);
        changelog.show(row.release,
                        row.release == null ? "尚未检查更新。" : row.release.body());

        if (row.error != null) {
            errorCode.setText(row.error.code()
                    + (row.error.httpStatus() > 0 ? " | HTTP " + row.error.httpStatus() : ""));
            errorMessage.setText(UiUtil.htmlBlock(row.error.userMessage(), 280));
            errorSuggestion.setText(UiUtil.htmlBlock(row.error.suggestion(), 280));
            errorPanel.setVisible(true);
        } else {
            errorPanel.setVisible(false);
        }

        boolean available = row.status == ModRow.Status.UPDATE_AVAILABLE
                || row.status == ModRow.Status.DOWNLOADED
                || row.status == ModRow.Status.CANCELLED;
        updateButton.setEnabled(available || row.status == ModRow.Status.NO_REPO
                || row.status == ModRow.Status.ERROR);
        updateButton.setText(row.status == ModRow.Status.DOWNLOADED ? "安装更新"
                : row.status == ModRow.Status.DEFERRED ? "已排队" : "更新");
        checkButton.setEnabled(row.status != ModRow.Status.DOWNLOADING
                && row.status != ModRow.Status.INSTALLING);
        releaseButton.setEnabled(true);
        repoButton.setEnabled(true);
        openButton.setEnabled(row.mod.installDir != null);
        uninstallButton.setEnabled(true);
        revalidate();
        repaint();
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

    private static String sourceLabel(ModRow row) {
        String path = row.mod.installDir == null ? ""
                : row.mod.installDir.toString().toLowerCase(java.util.Locale.ROOT);
        if (path.contains("steamapps") || path.contains("workshop\\content\\3009140")
                || path.contains("workshop/content/3009140")) {
            return "Steam";
        }
        String repo = row.mod.repoCandidate().toLowerCase(java.util.Locale.ROOT);
        if (repo.contains("github.com") || !row.repoUrl.isBlank()) {
            return "GitHub";
        }
        return "本地";
    }

    /** 110px gradient tile behind the plugin initial. */
    private final class IconTile extends JPanel {
        IconTile() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (icon.getIcon() == null) {
                    g.setPaint(new GradientPaint(0, 0, new Color(0x8A, 0xB4, 0xFF),
                            getWidth(), getHeight(), new Color(0xD3, 0xA9, 0xFF)));
                    g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 24, 24);
                    g.setColor(new Color(255, 255, 255, 120));
                    g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 24, 24);
                }
                g.setClip(new java.awt.geom.RoundRectangle2D.Float(
                        1, 1, getWidth() - 2, getHeight() - 2, 24, 24));
            } finally {
                g.dispose();
            }
            icon.setFont(theme.title.deriveFont(Font.BOLD, 44f));
            icon.setForeground(Color.WHITE);
            super.paintComponent(graphics);
        }
    }

    /** Mint "已安装" badge. */
    /** Places the badge directly after a short title, or at the right edge while a long title scrolls. */
    private final class TitleLine extends JPanel {
        private final MarqueeLabel label;
        private final InstalledBadge badge;
        private static final int GAP = 10;

        TitleLine(MarqueeLabel label, InstalledBadge badge) {
            this.label = label;
            this.badge = badge;
            setOpaque(false);
            setLayout(null);
            int rowHeight = Math.max(theme.scaled(40),
                    getFontMetrics(theme.detailTitle).getHeight() + theme.scaled(4));
            setPreferredSize(new Dimension(0, rowHeight));
            setMinimumSize(new Dimension(0, rowHeight));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, rowHeight));
            add(label);
            add(badge);
        }

        @Override
        public void doLayout() {
            int height = getHeight();
            int badgeWidth = badge.getPreferredSize().width;
            int badgeHeight = badge.getPreferredSize().height;
            int gap = theme.scaled(GAP);
            int available = Math.max(40, getWidth() - badgeWidth - gap);
            int maxTitleWidth = Math.min(theme.scaled(320), available);
            String text = label.getText() == null ? "" : label.getText();
            Font base = theme.detailTitle;
            if (!base.equals(label.getFont())) {
                label.setFont(base);
            }
            int naturalWidth = label.getFontMetrics(base).stringWidth(text);
            int titleWidth = Math.min(naturalWidth + theme.scaled(4), maxTitleWidth);
            label.setBounds(0, 0, titleWidth, height);
            badge.setBounds(titleWidth + gap, (height - badgeHeight) / 2, badgeWidth, badgeHeight);
                }
    }

    private final class InstalledBadge extends JComponent {
        InstalledBadge() {
            setFont(theme.meta13);
            int height = theme.scaled(26);
            setMinimumSize(new Dimension(0, height));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics metrics = getFontMetrics(theme.meta13);
            int height = theme.scaled(26);
            return new Dimension(metrics.stringWidth("已安装") + height, height);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(theme.mintBg);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 13, 13);
                g.setFont(theme.meta13);
                g.setColor(theme.mintText);
                FontMetrics metrics = g.getFontMetrics();
                g.drawString("已安装", (getWidth() - metrics.stringWidth("已安装")) / 2,
                        (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
            } finally {
                g.dispose();
            }
        }
    }

    /** Small rounded meta chip. */
    private static final class MetaChip extends JComponent {
        private final Theme theme;
        private String text = "";

        MetaChip(Theme theme) {
            this.theme = theme;
            setFont(theme.meta13);
        }

        void set(String text) {
            this.text = text == null ? "" : text;
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics metrics = getFontMetrics(theme.meta13);
            return new Dimension(metrics.stringWidth(text) + 28, 30);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(theme.surfaceAlt);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 15, 15);
                g.setColor(theme.divider);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 15, 15);
                g.setFont(theme.meta13);
                g.setColor(theme.chipText);
                FontMetrics metrics = g.getFontMetrics();
                g.drawString(text, (getWidth() - metrics.stringWidth(text)) / 2,
                        (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
            } finally {
                g.dispose();
            }
        }
    }

    /** 92px status banner. */
    private static final class StatusBanner extends JComponent {
        private final Theme theme;
        private ModRow row;
    private int avatarRequest;
        private String heading = "";
        private String detail = "";

        StatusBanner(Theme theme) {
            this.theme = theme;
        }

        void showRow(ModRow row) {
            this.row = row;
            if (row == null) {
                heading = "尚未选择插件";
                detail = "从左侧列表选择后显示状态";
            } else if (row.ignored && row.hasUpdate()) {
                heading = "已忽略更新";
                detail = "新版本 v" + row.latestVersion() + " 仍可手动更新";
            } else {
                switch (row.status) {
                    case UP_TO_DATE, INSTALLED -> {
                        heading = "已是最新版本";
                        detail = "当前已是最新版本，无需更新";
                    }
                    case UPDATE_AVAILABLE -> {
                        heading = "可更新到 v" + row.latestVersion();
                        detail = "当前 v" + row.mod.version + "  ->  最新 v" + row.latestVersion();
                    }
                    case DOWNLOADING -> {
                        heading = "正在下载" + (row.percent >= 0 ? " " + row.percent + "%" : "");
                        detail = row.message;
                    }
                    case DOWNLOADED -> {
                        heading = "更新包已下载";
                        detail = "可以安装 v" + row.latestVersion() + "，安装前会自动备份";
                    }
                    case INSTALLING -> {
                        heading = "正在安装";
                        detail = row.message;
                    }
                    case CHECKING -> {
                        heading = "正在检查更新";
                        detail = "从 GitHub Releases 读取最新版本";
                    }
                    case NO_REPO -> {
                        heading = "未设置仓库";
                        detail = "设置 GitHub 仓库后才能检查更新";
                    }
                    case ERROR -> {
                        heading = "检查失败";
                        detail = row.message;
                    }
                    case DEFERRED -> {
                        heading = "已加入安装队列";
                        detail = row.message;
                    }
                    case CANCELLED -> {
                        heading = "已取消下载";
                        detail = row.message;
                    }
                    default -> {
                        heading = "尚未检查";
                        detail = row.message;
                    }
                }
            }
            revalidate();
            repaint();
        }

        private boolean positive() {
            return row != null && (row.status == ModRow.Status.UP_TO_DATE
                    || row.status == ModRow.Status.INSTALLED);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int width = getWidth();
                int height = getHeight();
                if (positive()) {
                    g.setPaint(new GradientPaint(0, 0, theme.successBg,
                            width, height, theme.mix(theme.successBg, theme.success, 0.08)));
                } else {
                    g.setPaint(new GradientPaint(0, 0, theme.surfaceAlt,
                            width, height, theme.mix(theme.surfaceAlt, theme.accentBlue, 0.06)));
                }
                g.fillRoundRect(0, 0, width - 1, height - 1, 20, 20);
                g.setColor(positive() ? theme.successBorder : theme.divider);
                g.drawRoundRect(0, 0, width - 1, height - 1, 20, 20);

                Color accentColor = positive() ? theme.success : theme.accentBlue;
                int cx = 44;
                int cy = height / 2;
                g.setColor(theme.alpha(accentColor, 46));
                g.fillOval(cx - 18, cy - 18, 36, 36);
                g.setColor(accentColor);
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx - 7, cy, cx - 1, cy + 6);
                g.drawLine(cx - 1, cy + 6, cx + 8, cy - 7);

                g.setFont(theme.body14.deriveFont(Font.BOLD, 16f));
                g.setColor(theme.text);
                g.drawString(heading, 76, cy - 4);
                g.setFont(theme.meta13);
                g.setColor(theme.muted);
                g.drawString(detail == null ? "" : detail, 76, cy + 16);

                if (row != null && row.status == ModRow.Status.DOWNLOADING && row.percent >= 0) {
                    int track = width - 152;
                    int filled = Math.max(2, Math.round(track * Math.min(100, row.percent) / 100f));
                    g.setColor(theme.alpha(theme.accentBlue, 40));
                    g.fillRoundRect(76, height - 18, track, 4, 2, 2);
                    g.setColor(theme.accentBlue);
                    g.fillRoundRect(76, height - 18, filled, 4, 2, 2);
                }
            } finally {
                g.dispose();
            }
        }
    }

    /** Collapsible changelog block. */
    private static final class ChangelogPanel extends JPanel {
        private final Theme theme;
        private final ToggleChevron chevron = new ToggleChevron();
        private final JLabel version = new JLabel("-");
        private final ReleaseNotesView notes;
        private final RoundedPanel inner;
        private final JScrollPane notesScroll;
        private boolean expanded = true;
        private String lastVersion = "";
        private String lastText = null;

        ChangelogPanel(Theme theme) {
            notes = new ReleaseNotesView(theme);
            this.theme = theme;
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

            JLabel heading = new JLabel("更新日志");
            heading.setFont(theme.sized(theme.body14, 16f));
            heading.setForeground(theme.text);
            version.setFont(theme.meta13);
            version.setForeground(theme.textFaint);
            JPanel left = new JPanel(new java.awt.BorderLayout(10, 0));
            left.setOpaque(false);
            left.add(heading, java.awt.BorderLayout.WEST);
            left.add(version, java.awt.BorderLayout.CENTER);
            version.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
            JPanel header = new JPanel(new java.awt.BorderLayout(10, 0)) {
                @Override
                public Dimension getMaximumSize() {
                    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                }
            };
            header.setOpaque(false);
            header.setAlignmentX(LEFT_ALIGNMENT);
            header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            header.add(left, java.awt.BorderLayout.CENTER);
            header.add(chevron, java.awt.BorderLayout.EAST);
            java.awt.event.MouseAdapter toggle = new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent event) {
                    setExpanded(!expanded);
                }
            };
            header.addMouseListener(toggle);
            chevron.addMouseListener(toggle);


            notes.setOpaque(true);
            notes.setBackground(theme.logInner);
            notesScroll = new JScrollPane(notes);
            ModernScrollBarUI.apply(notesScroll, theme);
            notesScroll.getViewport().setOpaque(true);
            notesScroll.getViewport().setBackground(theme.logInner);
            notesScroll.getViewport().setScrollMode(javax.swing.JViewport.BLIT_SCROLL_MODE);
            notesScroll.getVerticalScrollBar().setUnitIncrement(
                    Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3)));
            SmoothScrollController.install(notesScroll, SmoothScrollController.Profile.PREVIEW);
            notesScroll.setBorder(BorderFactory.createEmptyBorder());
            notesScroll.setPreferredSize(new Dimension(0, 190));
            notesScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
            notesScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

            inner = new RoundedPanel(14, theme.logInner, theme.divider);
            inner.setLayout(new java.awt.BorderLayout());
            inner.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
            inner.setAlignmentX(LEFT_ALIGNMENT);
            inner.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
            inner.add(notesScroll, java.awt.BorderLayout.CENTER);

            add(header);
            add(Box.createVerticalStrut(10));
            add(inner);
        }

        void show(ReleaseInfo release, String text) {
            String nextVersion = release == null ? "-" : "v" + release.displayVersion();
            String nextText = text == null ? "" : text;
            if (nextVersion.equals(lastVersion) && nextText.equals(lastText)) {
                return;
            }
            lastVersion = nextVersion;
            lastText = nextText;
            version.setText(nextVersion);
            notes.setMarkdown(nextText, true);
        }

        private void setExpanded(boolean value) {
            expanded = value;
            inner.setVisible(expanded);
            chevron.setExpanded(expanded);
            revalidate();
            repaint();
        }

        private final class ToggleChevron extends JComponent {
            private boolean open = true;
            private boolean hover;

            ToggleChevron() {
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
                });
            }

            void setExpanded(boolean open) {
                this.open = open;
                repaint();
            }

            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                            RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(hover ? theme.accentSoft : theme.surfaceAlt);
                    g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
                    g.setColor(theme.accentBlue);
                    g.setStroke(new java.awt.BasicStroke(2.2f,
                            java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                    int cx = getWidth() / 2;
                    int cy = getHeight() / 2;
                    if (open) {
                        g.drawLine(cx - 5, cy - 2, cx, cy + 3);
                        g.drawLine(cx, cy + 3, cx + 5, cy - 2);
                    } else {
                        g.drawLine(cx - 5, cy + 2, cx, cy - 3);
                        g.drawLine(cx, cy - 3, cx + 5, cy + 2);
                    }
                } finally {
                    g.dispose();
                }
            }
        }

        private String sanitize(String value) {
            java.awt.Font font = notes.getFont();
            StringBuilder builder = new StringBuilder(value.length());
            for (int i = 0; i < value.length(); ) {
                int cp = value.codePointAt(i);
                if (cp == '\n' || cp == '\t' || font.canDisplay(cp)) {
                    builder.appendCodePoint(cp);
                } else {
                    builder.append(' ');
                }
                i += Character.charCount(cp);
            }
            return builder.toString();
        }
    }
}
