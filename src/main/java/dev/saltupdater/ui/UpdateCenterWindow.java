package dev.saltupdater.ui;

import dev.saltupdater.core.AppPaths;
import dev.saltupdater.core.Downloader;
import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.Host;
import dev.saltupdater.core.InstallService;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.UpdateError;
import dev.saltupdater.core.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** Standalone update center window opened from the plugin configuration page. */
public final class UpdateCenterWindow extends JFrame {
    private final UpdateService service;
    private final Theme theme;
    private final ImageCache sharedImages;
    private final InstalledListPanel installedList;
    private final JLabel statusLabel = new JLabel("就绪 | 选择模组查看详情");
    private final JLabel progressDetail = new JLabel("支持 GitHub Releases；下载完成后会再次确认安装");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final FlatButton cancelButton;
    private final PillButton checkAllButton;
    private final PillButton updateAllButton;
    private final PillButton refreshButton;
    private final PillButton settingsButton;
    private final PluginDetailPanel detailPanel;
    private final DownloadFloat downloadFloat;
    private final java.util.List<ModRow> downloadTasks =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.Map<ModRow, String> downloadDetails =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Long> downloadStartedAt =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final MarketPanel marketPanel;
    private final JSplitPane installedContent;
    private final TabStrip tabStrip;
    private JPanel installedCard;
    private TabCardOutline cardOutline;
    private PagePanel pagePanel;
    private final CardLayout centerLayout = new CardLayout();
    private final JPanel centerCards = new JPanel(centerLayout);
    private final UpdateService.Listener listener = new UiListener();
    private ModRow activeRow;
    private boolean batchRunning;
    private boolean downloadManagerOpen;
    private boolean cleanupCheckDone;

    public UpdateCenterWindow(UpdateService service) {
        super("Salt Player 插件中心");
        this.service = service;
        this.theme = new Theme(service.settings().fontFamily, service.settings().fontScale);
        theme.applyGlobalDefaults();
        ThemeHolder.set(this.theme);
        this.sharedImages = new ImageCache(service.settings(), theme);
        this.installedList = new InstalledListPanel(theme, sharedImages);
        this.installedList.setIgnoreHandlers(this::ignoreRowThis, this::ignoreRowPermanent,
                this::restoreRowIgnore);
        this.cancelButton = new FlatButton("取消下载", theme, FlatButton.Variant.SECONDARY);
        this.checkAllButton = new PillButton("检查全部", theme, PillButton.Glyph.CHECK, false);
        this.updateAllButton = new PillButton("全部更新", theme, PillButton.Glyph.UPDATE, true);
        this.refreshButton = new PillButton("刷新", theme, PillButton.Glyph.REFRESH, false);
        this.settingsButton = new PillButton("设置", theme, PillButton.Glyph.SETTINGS, false);
        this.tabStrip = new TabStrip(theme, this::switchTab);
        this.detailPanel = new PluginDetailPanel(theme, sharedImages, false,
                this::checkSelected, this::updateSelected, this::editSelectedRepo,
                this::openPlugin, this::openModManagement);
        this.downloadFloat = new DownloadFloat(theme, service, this::placeDownloadFloat, this::openDownloadManager);
        getLayeredPane().add(downloadFloat, Integer.valueOf(javax.swing.JLayeredPane.POPUP_LAYER));
        this.installedContent = buildSplit();
        ScrollSpec.apply(service.settings());
        addWindowFocusListener(new java.awt.event.WindowFocusListener() {
            @Override
            public void windowGainedFocus(java.awt.event.WindowEvent event) {
                MarqueeAnimator.setActive(true);
            }

            @Override
            public void windowLostFocus(java.awt.event.WindowEvent event) {
                MarqueeAnimator.setActive(false);
            }
        });
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent event) {
                MarqueeAnimator.setActive(false);
            }
        });
        MarketPanel.ThemeHolder.set(theme);
        this.marketPanel = new MarketPanel(service, theme, sharedImages, this::installMarketRepo, this::switchTab);

        setUndecorated(true);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        java.awt.Rectangle screen = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        int minWidth = Math.min(screen.width, Math.max(1120, theme.scaled(1120)));
        int minHeight = Math.min(screen.height, Math.max(720, theme.scaled(720)));
        int targetWidth = Math.min(screen.width,
                Math.max(minWidth, Math.min(1280, (int) (screen.width * 0.90))));
        int targetHeight = Math.min(860, Math.max(minHeight, (int) (screen.height * 0.90)));
        setMinimumSize(new Dimension(minWidth, minHeight));
        setSize(targetWidth, targetHeight);
        setLocationRelativeTo(null);
        AppWindowIcon.apply(this, theme);
        setBackground(new Color(0, 0, 0, 0));
        try {
            setShape(new java.awt.geom.RoundRectangle2D.Double(0, 0, targetWidth, targetHeight, 12, 12));
        } catch (Throwable ignored) {
            // Shape is optional on unsupported window systems.
        }
        BackdropPanel backdrop = new BackdropPanel(theme);
        backdrop.setLayout(new BorderLayout());
        backdrop.add(new WindowTitleBar(this, theme), BorderLayout.NORTH);
        backdrop.add(buildContent(), BorderLayout.CENTER);
        setContentPane(backdrop);
        theme.enforceFont(backdrop);
        WindowEdgeResizer.install(this);
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                try {
                    setShape(new java.awt.geom.RoundRectangle2D.Double(
                            0, 0, getWidth(), getHeight(), 12, 12));
                } catch (Throwable ignored) {
                    // Ignore unsupported shape updates.
                }
                placeDownloadFloat();
            }
        });
        wireActions();
        reloadRows();
        switchTab(true);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent event) {
                installedList.requestFocusInWindow();
                placeDownloadFloat();
            }
        });
    }

    public void open(boolean checkNow) {
        MarqueeAnimator.setActive(true);
        marketPanel.requestReloadOnOpen();
        switchTab(true);
        setVisible(true);
        toFront();
        requestFocus();
        SwingUtilities.invokeLater(this::maybeCleanupDownloads);
        placeDownloadFloat();
        restoreDownloadFloat();
        if (checkNow) {
            SwingUtilities.invokeLater(this::checkAll);
        }
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                if (pagePanel != null) {
                    pagePanel.repaint();
                }
            }
        });
    }

    private void switchTab(boolean installed) {
        centerLayout.show(centerCards, installed ? "installed" : "market");
        tabStrip.setSelected(installed);
        if (marketPanel != null) {
            marketPanel.setTabSelected(installed);
        }
        if (pagePanel != null) {
            pagePanel.repaint();
        }
        updateAllButton.setVisible(true);
        if (installed) {
            statusLabel.setText("已安装模组");
            progressDetail.setText("检查本地模组的 GitHub Releases");
        } else {
            statusLabel.setText("插件市场");
            progressDetail.setText("GitHub 与 Steam 分组展示；Steam 内容由 Steam 客户端下载");
            marketPanel.ensureLoaded();
        }
    }

    public void openMarket() {
        marketPanel.requestReloadOnOpen();
        switchTab(false);
        setVisible(true);
        toFront();
        requestFocus();
    }

    public void searchMarket(String query) {
        switchTab(false);
        marketPanel.searchNow(query);
    }

    public void searchSteamMarket(String query) {
        switchTab(false);
        marketPanel.showSteam(query);
    }

    public void openSettings() {
        setVisible(true);
        toFront();
        showSettings();
    }

    public void openTokenGuide() {
        setVisible(true);
        toFront();
        TokenGuideDialog.show(this, theme);
    }

    private final class PagePanel extends JPanel {
        PagePanel(java.awt.LayoutManager layout) {
            super(layout);
        }

        @Override
        public void paint(java.awt.Graphics graphics) {
            super.paint(graphics);
            if (cardOutline != null) {
                cardOutline.paintOn(graphics, this);
            }
        }
    }

    private JPanel buildContent() {
        PagePanel content = new PagePanel(new BorderLayout());
        content.setOpaque(false);
        pagePanel = content;
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        actions.setOpaque(false);
        actions.add(settingsButton);
        actions.add(refreshButton);
        actions.add(checkAllButton);
        actions.add(updateAllButton);
        content.add(new HeroPanel(theme, actions, null), BorderLayout.NORTH);
        centerCards.setOpaque(false);
        centerCards.add(installedContent, "installed");
        centerCards.add(marketPanel, "market");
        content.add(centerCards, BorderLayout.CENTER);
        return content;
    }

    private JSplitPane buildSplit() {
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, buildListCard(), detailPanel);
        split.setBorder(BorderFactory.createEmptyBorder(0, UiSpec.PAGE_MARGIN, UiSpec.PAGE_MARGIN, UiSpec.PAGE_MARGIN));
        split.setResizeWeight(UiSpec.SPLIT_RATIO);
        split.setContinuousLayout(true);
        split.setOpaque(false);
        split.setBackground(theme.bgMid);
        split.setUI(new javax.swing.plaf.basic.BasicSplitPaneUI() {
            @Override
            public javax.swing.plaf.basic.BasicSplitPaneDivider createDefaultDivider() {
                return new javax.swing.plaf.basic.BasicSplitPaneDivider(this) {
                    @Override
                    public void paint(java.awt.Graphics graphics) {
                        // Transparent 17px gutter; the page backdrop shows through.
                    }
                };
            }
        });
        split.setDividerSize(UiSpec.SPLIT_DIVIDER);
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                split.setDividerLocation(UiSpec.SPLIT_RATIO);
            }
        });
        javax.swing.SwingUtilities.invokeLater(() -> split.setDividerLocation(0.584));
        return split;
    }

    private JPanel buildListCard() {
        JPanel content = new JPanel(new BorderLayout());
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(UiSpec.CARD_PADDING, UiSpec.CARD_PADDING,
                UiSpec.CARD_BOTTOM, UiSpec.CARD_PADDING));
        content.add(installedList, BorderLayout.CENTER);
        TabbedLeftCard card = new TabbedLeftCard(theme, tabStrip, content);
        installedCard = card;
        JPanel holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        holder.add(card, BorderLayout.CENTER);
        return holder;
    }

    private void wireActions() {
        checkAllButton.addActionListener(event -> checkAll());
        updateAllButton.addActionListener(event -> updateAll());
        refreshButton.addActionListener(event -> {
            reloadRows();
            marketPanel.refreshAll();
            statusLabel.setText("已刷新本地模组与插件市场");
        });
        settingsButton.addActionListener(event -> showSettings());
        installedList.setSelectionListener(row -> onSelection());
    }

    /** Keeps the floating download button anchored to the bottom-right corner. */
    private void placeDownloadFloat() {
        downloadFloat.place(getWidth(), getHeight());
    }
    private void trackDownload(ModRow row, String detail) {
        if (row == null || !isDownloadTask(row)) {
            return;
        }
        downloadStartedAt.putIfAbsent(row.mod.id, System.currentTimeMillis());
        downloadTasks.removeIf(existing -> existing != row
                && existing.mod.id.equals(row.mod.id));
        if (!downloadTasks.contains(row)) {
            downloadTasks.add(0, row);
        }
        if (detail != null && !detail.isBlank()) {
            downloadDetails.put(row, detail);
        }
    }

    private boolean isDownloadTask(ModRow row) {
        if (row == null) {
            return false;
        }
        return switch (row.status) {
            case DOWNLOADING, DOWNLOADED, INSTALLING, DEFERRED -> true;
            case ERROR, CANCELLED -> downloadTasks.stream()
                    .anyMatch(existing -> existing.mod.id.equals(row.mod.id));
            default -> false;
        };
    }

    private void removeDownloadTask(ModRow row) {
        if (row == null) {
            return;
        }
        downloadTasks.removeIf(existing -> existing.mod.id.equals(row.mod.id));
        downloadDetails.keySet().removeIf(existing -> existing.mod.id.equals(row.mod.id));
        downloadStartedAt.remove(row.mod.id);
    }

    private void openDownloadManager() {
        if (downloadManagerOpen) {
            return;
        }
        downloadManagerOpen = true;
        downloadFloat.hideForManager();
        DownloadManagerDialog.show(this, theme, downloadTasks, downloadDetails,
                downloadStartedAt, service, () -> {
            downloadManagerOpen = false;
            downloadFloat.restoreAfterManager();
        });
    }

    private void reloadRows() {
        service.refresh();
        restoreDownloadFloat();
        installedList.setRows(service.rows());
        installedList.selectFirst();
        updateCount();
        onSelection();
        marketPanel.installedStateChanged();
    }

    /** Re-attaches the floating download card if the window was reopened mid-download. */
    private void restoreDownloadFloat() {
        for (ModRow row : installedList.rows()) {
            if (row.status == ModRow.Status.DOWNLOADING) {
                downloadFloat.update(row, row.percent, row.message);
                return;
            }
        }
        // Keep the last visible card; it is closed only by the user.
    }
    private void ignoreSelectedThis() {
        ignoreRowThis(selectedRow());
    }

    private void ignoreSelectedPermanent() {
        ignoreRowPermanent(selectedRow());
    }

    private void restoreSelectedIgnore() {
        restoreRowIgnore(selectedRow());
    }

    private void ignoreRowThis(ModRow row) {
        if (row == null) {
            return;
        }
        service.ignoreThisVersion(row);
        installedList.refreshRow(row);
        if (row == selectedRow()) {
            detailPanel.setRow(row);
        }
        updateCount();
    }

    private void ignoreRowPermanent(ModRow row) {
        if (row == null) {
            return;
        }
        service.ignorePermanently(row);
        installedList.refreshRow(row);
        if (row == selectedRow()) {
            detailPanel.setRow(row);
        }
        updateCount();
    }

    private void restoreRowIgnore(ModRow row) {
        if (row == null) {
            return;
        }
        service.restoreIgnore(row);
        installedList.refreshRow(row);
        if (row == selectedRow()) {
            detailPanel.setRow(row);
        }
        updateCount();
    }

    private void updateCount() {
        int total = installedList.rows().size();
        long updates = installedList.rows().stream().filter(ModRow::hasUpdate)
                .filter(r -> !r.ignored).count();
        updateAllButton.setBadge((int) updates);
        if (total == 0) {
            statusLabel.setText("没有找到已安装的模组");
            progressDetail.setText("确认 Salt Player 的 workshop/plugins 目录中存在模组。");
        }
    }

    private void onSelection() {
        ModRow row = selectedRow();
        detailPanel.setRow(row);
        if (row != null) {
            if (row.status == ModRow.Status.DOWNLOADING && row.percent >= 0) {
                showProgress(row);
            } else if (!batchRunning) {
                progressBar.setVisible(false);
                cancelButton.setVisible(false);
                statusLabel.setText(row.mod.displayName() + " | " + row.status.label);
                progressDetail.setText(row.message);
            }
        }
    }

    private ModRow selectedRow() {
        return installedList.selectedRow();
    }

    private void checkAll() {
        if (batchRunning) {
            return;
        }
        switchTab(true);
        checkAllButton.setEnabled(false);
        statusLabel.setText("正在检查全部模组...");
        progressDetail.setText("并发读取 GitHub Releases，最多同时 3 个请求");
        progressBar.setVisible(false);
        service.checkAll(listener, true).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            checkAllButton.setEnabled(true);
            long updates = installedList.rows().stream().filter(ModRow::hasUpdate)
                .filter(r -> !r.ignored).count();
            statusLabel.setText("检查完成 | " + updates + " 个可更新");
            progressDetail.setText(updates == 0 ? "所有已设置仓库的模组都是最新版本" : "选择模组查看 Release 说明");
            updateCount();
            if (failure != null) {
                showUnexpected("检查全部更新失败", failure);
            }
        }));
    }

    private void installMarketRepo(GitHubRepoItem item, ReleaseInfo selectedRelease) {
        String target = selectedRelease == null ? "最新 Release"
                : "Release " + selectedRelease.displayVersion();
        boolean ok = ConfirmDialog.show(this, theme, "从 GitHub 安装插件",
                item.fullName(),
                "将通过该仓库的 " + target + " 下载安装包并安装。Steam 源不参与这个操作。",
                "仓库：" + item.htmlUrl() + "\n"
                        + "目标：" + target + "\n"
                        + "说明：" + item.shortDescription(260) + "\n\n"
                        + "如果插件已经安装，会走更新流程；新插件安装完成后需要重启 Salt Player 才会加载。",
                "下载并安装", "取消");
        if (!ok) {
            return;
        }
        statusLabel.setText("正在准备安装 " + item.fullName());
        progressDetail.setText(selectedRelease == null ? "读取最新 Release 信息..." : "读取 Release " + selectedRelease.displayVersion() + "...");
        progressBar.setVisible(true);
        progressBar.setIndeterminate(true);
        cancelButton.setVisible(false);
        boolean restart = askRestart("安装 " + item.fullName());
        boolean previousRestart = service.settings().autoRestart;
        service.settings().autoRestart = restart;
        service.installFromRepo(item, selectedRelease, listener).whenComplete((result, failure) -> SwingUtilities.invokeLater(() -> {
            service.settings().autoRestart = previousRestart;
            progressBar.setIndeterminate(false);
            progressBar.setVisible(false);
            if (failure != null) {
                showError(null, toUpdateError(failure));
                return;
            }
            InstallService.InstallOutcome outcome = result.outcome();
            if (result.pluginId() != null && !result.pluginId().isBlank()) {
                service.repos().put(result.pluginId(), item.htmlUrl());
            }
            switch (outcome.status()) {
                case DIRECT -> {
                    reloadRows();
                    if (restart) {
                        restartApplication("安装完成，正在重启 Salt Player...");
                    } else {
                        Host.toast(result.name() + " " + result.version() + " 已安装",
                                Host.ToastType.SUCCESS);
                    }
                }
                case DEFERRED -> {
                    statusLabel.setText("已加入安装队列");
                    progressDetail.setText(outcome.message());
                    if (restart) {
                        exitForDeferredInstall();
                    } else {
                        ConfirmDialog.info(this, theme, "已加入安装队列", outcome.message());
                    }
                }
                case FAILED -> showError(null, outcome.error() == null
                        ? UpdateError.of("MARKET-INSTALL", "安装失败", "查看日志并重试。")
                        : outcome.error());
            }
        }));
    }

    private UpdateError toUpdateError(Throwable failure) {
        Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                ? failure.getCause() : failure;
        return cause instanceof UpdateError error ? error
                : UpdateError.of("MARKET-INSTALL", "市场安装失败: " + cause.getMessage(),
                "检查网络/代理、GitHub API 限额，或查看日志。", cause);
    }

    @Override
    public void dispose() {
        downloadFloat.shutdown();
        if (marketPanel != null) {
            marketPanel.close();
        }
        installedList.close();
        detailPanel.close();
        sharedImages.close();
        super.dispose();
    }

    private void checkSelected() {
        ModRow row = selectedRow();
        if (row == null) {
            return;
        }
        statusLabel.setText("正在检查 " + row.mod.displayName() + "...");
        progressDetail.setText("读取 GitHub Release 信息");
        progressBar.setVisible(false);
        service.checkOne(row, listener).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            detailPanel.setRow(row);
            if (failure != null) {
                showUnexpected("检查更新失败", failure);
            } else if (row.error != null) {
                showError(row, row.error);
            } else if (row.status == ModRow.Status.NO_REPO) {
                editRepo(row);
            } else if (row.status == ModRow.Status.UPDATE_AVAILABLE) {
                statusLabel.setText((row.ignored ? "已忽略更新 | " : "发现新版本 | ")
                        + row.mod.displayName());
                progressDetail.setText(row.mod.version + " -> " + row.release.displayVersion());
            } else {
                statusLabel.setText(row.mod.displayName() + " 已是最新版本");
                progressDetail.setText(row.message);
            }
        }));
    }

    /**
     * 卸载入口：把宿主 Salt Player 唤到前台，由玩家在自己的「模组管理」页面卸载。
     * Workshop API 0.1.0-dev22 没有提供直接跳转到该页面的接口，因此这里只做
     * 应用激活；激活失败时退回打开 workshop/plugins 目录，并给出文字提示。
     */
    private void openPlugin(ModRow row) {
        if (row == null || row.mod.installDir == null) {
            UiUtil.openFolder(service.paths().physicalPluginsRoot);
            return;
        }
        java.nio.file.Path name = row.mod.installDir.getFileName();
        java.nio.file.Path physical = service.paths().physicalPluginsRoot.resolve(name.toString());
        if (java.nio.file.Files.isDirectory(physical)) {
            UiUtil.openFolder(physical);
            return;
        }
        if (java.nio.file.Files.isDirectory(row.mod.installDir)) {
            UiUtil.openFolder(row.mod.installDir);
            return;
        }
        UiUtil.openFolder(service.paths().physicalPluginsRoot);
    }

    private void openModManagement() {
        String family = "";
        try {
            family = service.paths().packageFamilyName();
        } catch (Throwable failure) {
            Log.warn("无法读取宿主包名: " + failure);
        }
        boolean laueched = false;
        if (family != null && !family.isBlank()) {
            for (String appId : new String[]{"!SaltPlayerforWindows", "!App"}) {
                try {
                    new ProcessBuilder("explorer.exe", "shell:AppsFolder\\" + family + appId).start();
                    laueched = true;
                    Log.info("已尝试激活宿主: " + family + appId);
                    break;
                } catch (Throwable failure) {
                    Log.warn("激活宿主失败: " + family + appId + " (" + failure + ")");
                }
            }
        }
        if (!laueched) {
            try {
                UiUtil.openFolder(service.paths().pluginsRoot);
            } catch (Throwable failure) {
                Log.warn("打开插件目录失败: " + failure);
            }
        }
        Host.toast("请在 Salt Player 的「设置 -> 模组管理」中卸载该插件", Host.ToastType.WARNING);
    }
    private void editSelectedRepo() {
        ModRow row = selectedRow();
        if (row != null) {
            editRepo(row);
        }
    }

    private void updateSelected() {
        ModRow row = selectedRow();
        if (row == null) {
            return;
        }
        if (row.status == ModRow.Status.DOWNLOADED && row.downloaded != null) {
            confirmInstall(row);
            return;
        }
        if (row.status == ModRow.Status.NO_REPO) {
            editRepo(row);
            return;
        }
        if (row.status == ModRow.Status.ERROR && row.error != null) {
            showError(row, row.error);
            return;
        }
        if (row.release == null || row.status != ModRow.Status.UPDATE_AVAILABLE) {
            statusLabel.setText("正在检查 " + row.mod.displayName() + "...");
            service.checkOne(row, listener).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
                if (row.status == ModRow.Status.UPDATE_AVAILABLE) {
                    startDownload(row);
                } else if (row.error != null) {
                    showError(row, row.error);
                } else if (row.status == ModRow.Status.NO_REPO) {
                    editRepo(row);
                } else {
                    Host.toast(row.mod.displayName() + " 已经是最新版本", Host.ToastType.SUCCESS);
                }
            }));
            return;
        }
        startDownload(row);
    }

    private void startDownload(ModRow row) {
        if (row.release == null) {
            return;
        }
        StringBuilder details = new StringBuilder();
        details.append("仓库：").append(row.repo == null ? row.repoUrl : row.repo.htmlUrl()).append('\n');
        details.append("版本：").append(row.mod.version).append("  ->  ").append(row.release.displayVersion()).append('\n');
        if (row.release.prerelease()) {
            details.append("这是一个预发布版本（Pre-release）。\n");
        }
        if (row.release.assets().isEmpty()) {
            details.append("Release 中没有可下载资产。\n");
        }
        details.append('\n');
        details.append(releaseNotes(row.release));
        boolean ok = ConfirmDialog.show(this, theme, "确认下载更新",
                row.mod.displayName() + "  " + row.mod.version + " -> " + row.release.displayVersion(),
                "将从 GitHub 下载最新 .spmod，下载完成后还会再次确认是否安装。",
                details.toString(), "下载更新", "取消");
        if (!ok) {
            return;
        }
        activeRow = row;
        batchRunning = false;
        statusLabel.setText("正在下载 " + row.mod.displayName());
        progressDetail.setText("准备连接 GitHub...");
        progressBar.setVisible(true);
        progressBar.setValue(0);
        cancelButton.setVisible(true);
        service.download(row, listener).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            cancelButton.setVisible(false);
            if (row.status == ModRow.Status.DOWNLOADED) {
                statusLabel.setText("下载完成 | " + row.mod.displayName());
                progressDetail.setText(row.message);
                confirmInstall(row);
            } else if (row.status == ModRow.Status.ERROR && row.error != null) {
                showError(row, row.error);
            } else if (row.status == ModRow.Status.CANCELLED) {
                statusLabel.setText("下载已取消");
                progressDetail.setText("可以重新点击更新。");
            }
        }));
    }

    private void confirmInstall(ModRow row) {
        StringBuilder details = new StringBuilder();
        details.append("模组：").append(row.mod.displayName()).append(" (").append(row.mod.id).append(")\n");
        details.append("版本：").append(row.mod.version).append("  ->  ")
                .append(row.release == null ? "?" : row.release.displayVersion()).append('\n');
        if (row.downloaded != null) {
            details.append("安装包：").append(row.downloaded.getFileName()).append('\n');
            try {
                details.append("大小：").append(UiUtil.formatBytes(Files.size(row.downloaded))).append('\n');
            } catch (Exception ignored) {
                // Ignore.
            }
        }
        if (row.asset != null && row.asset.digest() != null && !row.asset.digest().isBlank()) {
            details.append("SHA-256：").append(row.asset.digest()).append('\n');
        }
        details.append('\n');
        details.append("点击“确认安装”后，插件会先尝试直接替换文件；")
                .append("如果文件被 Salt Player 占用，会自动转为关闭播放器后安装。\n");
        boolean ok = ConfirmDialog.show(this, theme, "下载完成，是否确认安装？",
                row.mod.displayName() + " 已下载完成",
                "安装包已通过 ZIP 与插件 ID 校验。",
                details.toString(), "确认安装", "稍后安装");
        if (!ok) {
            statusLabel.setText("已保留下载文件");
            progressDetail.setText("稍后可在右侧点击“安装已下载的更新”。");
            return;
        }
        install(row);
    }

    private void install(ModRow row) {
        boolean restart = askRestart("安装 " + row.mod.displayName());
        boolean previousRestart = service.settings().autoRestart;
        service.settings().autoRestart = restart;
        activeRow = row;
        statusLabel.setText("正在安装 " + row.mod.displayName());
        progressDetail.setText("尝试直接替换模组文件...");
        progressBar.setVisible(false);
        service.install(row, listener).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            service.settings().autoRestart = previousRestart;
            if (row.status == ModRow.Status.INSTALLED) {
                statusLabel.setText("安装完成 | " + row.mod.displayName());
                progressDetail.setText(restart ? "文件已更新，正在重启..." : row.message);
                reloadRows();
                if (restart) {
                    restartApplication("安装完成，正在重启 Salt Player...");
                }
            } else if (row.status == ModRow.Status.DEFERRED) {
                statusLabel.setText("已加入安装队列");
                progressDetail.setText(row.message);
                if (restart) {
                    exitForDeferredInstall();
                } else {
                    ConfirmDialog.info(this, theme, "已加入退出后安装",
                            "关闭 Salt Player 后会自动安装；如不重启，可稍后手动启动。\n" + row.message);
                }
            } else if (row.status == ModRow.Status.ERROR && row.error != null) {
                showError(row, row.error);
            }
        }));
    }

    private boolean askRestart(String title) {
        return ConfirmDialog.show(this, theme, title,
                "安装完成后是否重启 Salt Player？",
                "选择“安装并重启”会在安装任务完成后自动启动播放器；选择“仅安装”则只提示，不自动重启。",
                "安装过程中请勿手动再次启动 Salt Player。",
                "安装并重启", "仅安装");
    }

    private void restartApplication(String message) {
        try {
            if (!service.restartAfterExit()) {
                Host.toast("已暂停自动重启，避免连续重启触发安全模式", Host.ToastType.WARNING);
                ConfirmDialog.info(this, theme, "安装完成",
                        "插件文件已安装。\n"
                                + "检测到短时间内已多次自动重启，为避免 Salt Player 进入安全模式，"
                                + "本次没有继续自动重启。\n请手动关闭并重新打开 Salt Player。");
                return;
            }
            Host.toast(message, Host.ToastType.SUCCESS);
            SwingUtilities.invokeLater(() -> {
                dispose();
                System.exit(0);
            });
        } catch (Exception failure) {
            Log.warn("启动重启助手失败: " + failure);
            ConfirmDialog.info(this, theme, "安装完成",
                    "插件文件已安装，但自动重启失败。请手动关闭并重新打开 Salt Player。");
        }
    }

    private void exitForDeferredInstall() {
        Host.toast("安装任务已就绪，正在退出并安装...", Host.ToastType.SUCCESS);
        SwingUtilities.invokeLater(() -> {
            dispose();
            System.exit(0);
        });
    }

    private void updateAll() {
        if (batchRunning) {
            return;
        }
        switchTab(true);
        List<ModRow> targets = installedList.rows().stream()
                .filter(row -> row.status == ModRow.Status.UPDATE_AVAILABLE
                        || row.status == ModRow.Status.DOWNLOADED
                        || row.status == ModRow.Status.CANCELLED)
                .collect(Collectors.toList());
        if (targets.isEmpty()) {
            Host.toast("没有可更新的模组，请先点击“检查全部”", Host.ToastType.WARNING);
            return;
        }
        boolean ok = ConfirmDialog.show(this, theme, "全部更新",
                "准备处理 " + targets.size() + " 个模组",
                "将依次下载所有可用更新，下载完成后统一确认安装。",
                targets.stream().map(row -> "- " + row.mod.displayName() + "  " + row.mod.version
                        + " -> " + (row.release == null ? "?" : row.release.displayVersion()))
                        .collect(Collectors.joining("\n")),
                "开始下载", "取消");
        if (!ok) {
            return;
        }
        batchRunning = true;
        updateAllButton.setEnabled(false);
        progressBar.setVisible(true);
        cancelButton.setVisible(false);
        CompletableFuture.runAsync(() -> {
            List<ModRow> downloaded = new ArrayList<>();
            int index = 0;
            for (ModRow row : targets) {
                index++;
                if (row.status == ModRow.Status.DOWNLOADED && row.downloaded != null) {
                    downloaded.add(row);
                    continue;
                }
                int current = index;
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("正在下载 " + current + "/" + targets.size() + " | " + row.mod.displayName());
                    progressDetail.setText("等待 GitHub 响应...");
                });
                service.download(row, listener).join();
                if (row.status == ModRow.Status.DOWNLOADED) {
                    downloaded.add(row);
                }
            }
            List<ModRow> ready = downloaded;
            SwingUtilities.invokeLater(() -> {
                batchRunning = false;
                updateAllButton.setEnabled(true);
                progressBar.setVisible(false);
                if (ready.isEmpty()) {
                    statusLabel.setText("批量下载完成 | 没有成功下载的更新");
                    progressDetail.setText("查看各模组状态或日志。");
                    showBatchResult(targets, ready);
                    return;
                }
                boolean install = ConfirmDialog.show(this, theme, "批量下载完成",
                        ready.size() + " 个安装包已下载",
                        "是否现在安装这些更新？",
                        ready.stream().map(row -> "- " + row.mod.displayName() + "  "
                                + row.mod.version + " -> " + (row.release == null ? "?" : row.release.displayVersion()))
                                .collect(Collectors.joining("\n")),
                        "全部安装", "稍后安装");
                if (install) {
                    installBatch(ready);
                } else {
                    statusLabel.setText("安装包已保留");
                    progressDetail.setText("可在右侧逐个确认安装。");
                }
            });
        });
    }

    private void installBatch(List<ModRow> rows) {
        boolean restart = askRestart("批量安装 " + rows.size() + " 个更新");
        boolean previousRestart = service.settings().autoRestart;
        service.settings().autoRestart = restart;
        batchRunning = true;
        updateAllButton.setEnabled(false);
        statusLabel.setText("正在安装 " + rows.size() + " 个更新...");
        progressDetail.setText("优先直接替换，被占用时自动转为关闭后安装");
        CompletableFuture.runAsync(() -> {
            for (ModRow row : rows) {
                service.install(row, listener).join();
            }
            SwingUtilities.invokeLater(() -> {
                service.settings().autoRestart = previousRestart;
                batchRunning = false;
                updateAllButton.setEnabled(true);
                reloadRows();
                long installed = rows.stream().filter(row -> row.status == ModRow.Status.INSTALLED).count();
                long deferred = rows.stream().filter(row -> row.status == ModRow.Status.DEFERRED).count();
                long failed = rows.stream().filter(row -> row.status == ModRow.Status.ERROR).count();
                statusLabel.setText("批量安装完成 | 成功 " + installed + "，排队 " + deferred + "，失败 " + failed);
                progressDetail.setText("关闭 Salt Player 后，排队的更新会自动安装。");
                if (deferred > 0 && restart) {
                    exitForDeferredInstall();
                    return;
                }
                if (installed > 0 && restart) {
                    restartApplication("批量安装完成，正在重启 Salt Player...");
                    return;
                }
                showBatchResult(rows, rows.stream()
                        .filter(row -> row.status == ModRow.Status.INSTALLED || row.status == ModRow.Status.DEFERRED)
                        .toList());
            });
        });
    }

    private void showBatchResult(List<ModRow> all, List<ModRow> success) {
        StringBuilder text = new StringBuilder();
        for (ModRow row : all) {
            text.append("- ").append(row.mod.displayName()).append("：").append(row.status.label);
            if (row.message != null && !row.message.isBlank()) {
                text.append(" - ").append(UiUtil.truncate(row.message, 160));
            }
            text.append('\n');
        }
        ConfirmDialog.info(this, theme, "批量更新结果", text.toString());
    }

    private void editRepo(ModRow row) {
        String raw = RepoDialog.show(this, theme,
                row.repoUrl.isBlank() ? row.mod.repoCandidate() : row.repoUrl);
        if (raw == null) {
            return;
        }
        if (!raw.isEmpty() && RepoStore.normalize(raw) == null) {
            showError(row, UpdateError.of("REPO-INVALID", "仓库地址无法识别: " + raw,
                    "填写 https://github.com/作者/仓库 这种地址，或 作者/仓库。"));
            return;
        }
        service.repos().put(row.mod.id, raw);
        row.repoUrl = raw;
        row.status = ModRow.Status.UNKNOWN;
        row.message = "已更新仓库地址，正在重新检查...";
        installedList.refreshRow(row);
        statusLabel.setText("正在检查 " + row.mod.displayName() + "...");
        service.checkOne(row, listener).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            if (row.error != null) {
                showError(row, row.error);
            }
        }));
    }

    private void maybeCleanupDownloads() {
        if (cleanupCheckDone) {
            return;
        }
        cleanupCheckDone = true;
        String version = service.paths().pluginVersion();
        if (version == null || version.isBlank()
                || version.equals(service.settings().downloadCleanupVersion)) {
            return;
        }
        java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> candidates =
                dev.saltupdater.core.DownloadCacheCleanup.find(service.paths(), service.rows());
        service.settings().downloadCleanupVersion = version;
        if (!service.settings().save(Host.config())) {
            Log.warn("下载缓存清理标记保存失败");
        }
        if (candidates.isEmpty()) {
            return;
        }
        java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> uninstalled =
                candidates.stream().filter(candidate -> !candidate.installed()).toList();
        java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> installed =
                candidates.stream().filter(dev.saltupdater.core.DownloadCacheCleanup.Candidate::installed)
                        .toList();
        if (!uninstalled.isEmpty()) {
            boolean install = ConfirmDialog.show(this, theme, "发现未安装下载包",
                    "发现 " + uninstalled.size() + " 个未安装插件的下载包",
                    "这些文件对应的插件尚未安装。是否现在安装？安装成功后会立即清理对应缓存。"
                            + "选择“暂不安装”会保留文件。",
                    cleanupDetails(uninstalled),
                    "安装插件", "暂不安装");
            if (install) {
                installCachedThenCleanup(uninstalled, installed);
                return;
            }
        }
        if (!installed.isEmpty()) {
            promptDeleteInstalledCache(installed);
        }
    }

    private void installCachedThenCleanup(
            java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> uninstalled,
            java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> installed) {
        statusLabel.setText("正在安装下载缓存...");
        progressDetail.setText("不重新下载，直接使用已校验的缓存包");
        java.util.List<java.util.concurrent.CompletableFuture<InstallService.InstallOutcome>> futures =
                new java.util.ArrayList<>();
        for (dev.saltupdater.core.DownloadCacheCleanup.Candidate candidate : uninstalled) {
            futures.add(service.installCachedPackage(candidate.file()));
        }
        java.util.concurrent.CompletableFuture.allOf(
                futures.toArray(new java.util.concurrent.CompletableFuture[0]))
                .whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
                    int success = 0;
                    StringBuilder result = new StringBuilder();
                    for (int i = 0; i < futures.size(); i++) {
                        InstallService.InstallOutcome outcome;
                        try {
                            outcome = futures.get(i).join();
                        } catch (Exception error) {
                            result.append("- ").append(uninstalled.get(i).file().getFileName())
                                    .append("：安装失败\n");
                            continue;
                        }
                        if (outcome.ok()) {
                            success++;
                            result.append("- ").append(uninstalled.get(i).file().getFileName())
                                    .append("：已安装，缓存已清理\n");
                        } else {
                            result.append("- ").append(uninstalled.get(i).file().getFileName())
                                    .append("：").append(outcome.message()).append('\n');
                        }
                    }
                    reloadRows();
                    ConfirmDialog.info(this, theme, "缓存安装完成",
                            "成功安装 " + success + " 个。\n\n" + result);
                    if (!installed.isEmpty()) {
                        promptDeleteInstalledCache(installed);
                    }
                }));
    }

    private void promptDeleteInstalledCache(
            java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> candidates) {
        boolean ok = ConfirmDialog.show(this, theme, "清理下载缓存",
                "发现 " + candidates.size() + " 个已安装插件的旧下载缓存",
                "这些包对应的插件已经安装，且包内版本不高于当前版本。"
                        + "确认后只删除下列文件，不影响已安装插件。",
                cleanupDetails(candidates),
                "删除缓存", "暂不删除");
        if (!ok) {
            return;
        }
        int deleted = 0;
        StringBuilder failed = new StringBuilder();
        for (dev.saltupdater.core.DownloadCacheCleanup.Candidate candidate : candidates) {
            if (dev.saltupdater.core.DownloadCacheCleanup.delete(
                    service.paths().downloadsDir, candidate)) {
                deleted++;
            } else {
                failed.append(candidate.displayPath()).append('\n');
            }
        }
        String root = service.paths().physicalDownloadsDir == null
                ? service.paths().downloadsDir.toString()
                : service.paths().physicalDownloadsDir.toString();
        String message = "已删除 " + deleted + " 个下载缓存。\n\n目录：\n" + root;
        if (failed.length() > 0) {
            message += "\n\n以下文件删除失败，请手动检查：\n" + failed;
        }
        ConfirmDialog.info(this, theme, "下载缓存清理完成", message);
    }

    private String cleanupDetails(
            java.util.List<dev.saltupdater.core.DownloadCacheCleanup.Candidate> candidates) {
        StringBuilder paths = new StringBuilder();
        for (dev.saltupdater.core.DownloadCacheCleanup.Candidate candidate : candidates) {
            Path display = service.paths().physicalDownloadsDir == null
                    ? candidate.file()
                    : service.paths().physicalDownloadsDir.resolve(candidate.file().getFileName());
            paths.append("- ").append(candidate.file().getFileName())
                    .append("  [").append(candidate.pluginId()).append(" ")
                    .append(candidate.version()).append("]\n")
                    .append("  ").append(display.toString()).append("\n");
        }
        return paths.toString();
    }

    private void showSettings() {
        SettingsDialog.show(this, theme, service, () -> {
            reloadRows();
            marketPanel.refreshThemeLayout();
            statusLabel.setText("设置已保存");
            progressDetail.setText("自动检查模式：" + service.settings().autoCheckMode.label);
        });
    }

    private void showError(ModRow row, UpdateError error) {
        ErrorDialog.show(this, theme, error, service.paths());
    }

    private void showUnexpected(String title, Throwable failure) {
        Log.error(title, failure);
        ErrorDialog.show(this, theme, UpdateError.of("UI-UNEXPECTED", title + ": " + failure.getMessage(),
                "查看日志并把错误代码反馈给插件作者。", failure), service.paths());
    }

    private void showProgress(ModRow row) {
        String floatDetail = row.message + (row.bytesPerSecond > 0
                ? " | " + UiUtil.formatBytes((long) row.bytesPerSecond) + "/s" : "");
        trackDownload(row, floatDetail);
        downloadFloat.showProgress(row, row.percent, floatDetail);
        progressBar.setVisible(true);
        cancelButton.setVisible(row.status == ModRow.Status.DOWNLOADING);
        if (row.percent >= 0) {
            progressBar.setIndeterminate(false);
            progressBar.setValue(row.percent);
        } else {
            progressBar.setIndeterminate(true);
        }
        String speed = row.bytesPerSecond > 0
                ? " | " + UiUtil.formatBytes((long) row.bytesPerSecond) + "/s" : "";
        progressDetail.setText(row.message + speed);
        statusLabel.setText("正在下载 " + row.mod.displayName());
    }

    private BufferedImage createIcon() {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(theme.accent);
            g.fillRoundRect(1, 1, 30, 30, 9, 9);
            g.setColor(Color.WHITE);
            g.setStroke(new java.awt.BasicStroke(2.4f, java.awt.BasicStroke.CAP_ROUND,
                    java.awt.BasicStroke.JOIN_ROUND));
            g.drawLine(16, 7, 16, 20);
            g.drawLine(10, 15, 16, 21);
            g.drawLine(22, 15, 16, 21);
            g.drawLine(8, 25, 24, 25);
        } finally {
            g.dispose();
        }
        return image;
    }

    private final class UiListener implements UpdateService.Listener {
        @Override
        public void onRowChanged(ModRow row) {
            SwingUtilities.invokeLater(() -> {
                installedList.refreshRow(row);
                if (row == selectedRow()) {
                    detailPanel.setRow(row);
                }
                if (row.status == ModRow.Status.INSTALLED
                        || row.status == ModRow.Status.UP_TO_DATE) {
                    removeDownloadTask(row);
                } else {
                    trackDownload(row, row.message);
                }
                if (row.status == ModRow.Status.DOWNLOADING) {
                    showProgress(row);
                } else {
                    String speed = row.bytesPerSecond > 0
                            ? " | " + UiUtil.formatBytes((long) row.bytesPerSecond) + "/s" : "";
                    downloadFloat.updateIfTracking(row, row.percent, row.message + speed);
                }
                if (row == activeRow || row.status == ModRow.Status.DOWNLOADING) {
                    if (row.status == ModRow.Status.DOWNLOADING) {
                        showProgress(row);
                    } else if (!batchRunning) {
                        cancelButton.setVisible(false);
                        progressBar.setVisible(row.status == ModRow.Status.DOWNLOADED);
                        if (row.status == ModRow.Status.DOWNLOADED) {
                            progressBar.setIndeterminate(false);
                            progressBar.setValue(100);
                        }
                        statusLabel.setText(row.mod.displayName() + " | " + row.status.label);
                        progressDetail.setText(row.message);
                    }
                }
                updateCount();
            });
        }

        @Override
        public void onProgress(ModRow row, Downloader.Progress progress) {
            SwingUtilities.invokeLater(() -> {
                row.percent = progress.percent();
                row.done = progress.done();
                row.total = progress.total();
                row.bytesPerSecond = progress.bytesPerSecond();
                String speed = progress.humanSpeed();
                String floatDetail = progress.percent() >= 0
                        ? progress.humanBytes() + " / " + progress.humanTotal()
                                + (speed.isBlank() ? "" : " | " + speed)
                        : "准备中";
                if (isDownloadTask(row)) {
                    trackDownload(row, floatDetail);
                }
                downloadFloat.showProgress(row, progress.percent(), floatDetail);
                if (row == selectedRow() || row == activeRow) {
                    showProgress(row);
                }
                if (progress.percent() >= 0) {
                    progressBar.setIndeterminate(false);
                    progressBar.setValue(progress.percent());
                    if (progressBar.isVisible()) {
                        String text = progress.humanBytes() + " / " + progress.humanTotal()
                                + (speed.isBlank() ? "" : " | " + speed);
                        progressDetail.setText(text);
                    }
                }
            });
        }

        @Override
        public void onStatus(String status) {
            SwingUtilities.invokeLater(() -> {
                if (!batchRunning) {
                    statusLabel.setText(status);
                }
            });
        }
    }

    private static String sourceLabel(dev.saltupdater.core.ModInfo mod) {
        String path = mod.installDir == null ? "" : mod.installDir.toString().toLowerCase(Locale.ROOT);
        if (path.contains("steamapps") || path.contains("workshop\\content\\3009140")
                || path.contains("workshop/content/3009140")) {
            return "Steam";
        }
        String repo = mod.repoCandidate().toLowerCase(Locale.ROOT);
        if (repo.contains("github.com")) {
            return "GitHub";
        }
        return "本地";
    }

    private static String colorHex(Color color) {
        return String.format("#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
    }

    /** Themed replacement for JOptionPane input dialogs. */
    private static final class RepoDialog {
        static String show(JFrame owner, Theme theme, String current) {
            JDialog dialog = new JDialog(owner, "设置 GitHub 仓库", true);
            JPanel root = new JPanel(new BorderLayout(0, 14));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));
            JLabel title = new JLabel("设置 GitHub 仓库");
            title.setFont(theme.title.deriveFont(Font.BOLD, 18f));
            title.setForeground(theme.text);
            JLabel hint = new JLabel("<html><div style='width:560px'>"
                    + "支持 <b>https://github.com/作者/仓库</b>、<b>作者/仓库</b> 或 SSH 地址。"
                    + "留空则使用插件清单里的 Plugin-Open-Source-Url。</div></html>");
            hint.setFont(theme.small);
            hint.setForeground(theme.muted);
            JTextField input = new JTextField(current == null ? "" : current);
            input.setFont(theme.body);
            input.setForeground(theme.text);
            input.setCaretColor(theme.text);
            input.setBackground(theme.surfaceAlt);
            input.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(theme.border, 1, true),
                    BorderFactory.createEmptyBorder(9, 11, 9, 11)));
            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
            top.add(title);
            top.add(Box.createVerticalStrut(6));
            top.add(hint);
            top.add(Box.createVerticalStrut(12));
            top.add(input);
            FlatButton cancel = new FlatButton("取消", theme, FlatButton.Variant.SECONDARY);
            FlatButton ok = new FlatButton("确定", theme, FlatButton.Variant.PRIMARY);
            String[] result = {null};
            cancel.addActionListener(event -> dialog.dispose());
            ok.addActionListener(event -> {
                result[0] = input.getText().trim();
                dialog.dispose();
            });
            input.addActionListener(event -> ok.doClick());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(cancel);
            buttons.add(ok);
            root.add(top, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setMinimumSize(new Dimension(640, 245));
            dialog.setLocationRelativeTo(owner);
            SwingUtilities.invokeLater(input::requestFocusInWindow);
            dialog.setVisible(true);
            return result[0];
        }
    }

    /** Confirmation and information dialogs used by the update center. */
    private static final class ConfirmDialog {
        static boolean show(JFrame owner, Theme theme, String title, String heading, String message,
                            String details, String primary, String secoedary) {
            JDialog dialog = new JDialog(owner, title, true);
            dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            JPanel root = new JPanel(new BorderLayout(0, 14));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));
            JLabel head = new JLabel("<html><b>" + UiUtil.escapeHtml(heading) + "</b></html>");
            head.setFont(theme.title.deriveFont(Font.BOLD, 18f));
            head.setForeground(theme.text);
            JLabel sub = new JLabel("<html><div style='width:520px'>" + UiUtil.html(message) + "</div></html>");
            sub.setFont(theme.body);
            sub.setForeground(theme.muted);
            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
            top.add(head);
            top.add(Box.createVerticalStrut(6));
            top.add(sub);
            JTextArea area = new JTextArea(details);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setFont(theme.small);
            area.setForeground(theme.text);
            area.setBackground(theme.surface);
            area.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
            JScrollPane scroll = new JScrollPane(area);
            ModernScrollBarUI.apply(scroll, theme);
            SmoothScrollController.install(scroll);
            scroll.setBorder(BorderFactory.createLineBorder(theme.border));
            scroll.setPreferredSize(new Dimension(560, 220));
            FlatButton cancel = new FlatButton(secoedary, theme, FlatButton.Variant.SECONDARY);
            FlatButton ok = new FlatButton(primary, theme, FlatButton.Variant.PRIMARY);
            final boolean[] result = {false};
            cancel.addActionListener(event -> dialog.dispose());
            ok.addActionListener(event -> {
                result[0] = true;
                dialog.dispose();
            });
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(cancel);
            buttons.add(ok);
            root.add(top, BorderLayout.NORTH);
            root.add(scroll, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setMinimumSize(new Dimension(620, 400));
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
            return result[0];
        }

        static void info(JFrame owner, Theme theme, String title, String details) {
            JDialog dialog = new JDialog(owner, title, true);
            JPanel root = new JPanel(new BorderLayout(0, 12));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));
            JTextArea area = new JTextArea(details);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setFont(theme.small);
            area.setForeground(theme.text);
            area.setBackground(theme.surface);
            area.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
            JScrollPane scroll = new JScrollPane(area);
            ModernScrollBarUI.apply(scroll, theme);
            SmoothScrollController.install(scroll);
            scroll.setBorder(BorderFactory.createLineBorder(theme.border));
            scroll.setPreferredSize(new Dimension(540, 260));
            FlatButton close = new FlatButton("关闭", theme, FlatButton.Variant.PRIMARY);
            close.addActionListener(event -> dialog.dispose());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            buttons.setOpaque(false);
            buttons.add(close);
            root.add(scroll, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
        }
    }

    /** Error details with code, suggestion and copyable diagnostics. */
    private static final class ErrorDialog {
        static void show(JFrame owner, Theme theme, UpdateError error, AppPaths paths) {
            JDialog dialog = new JDialog(owner, "更新失败", true);
            JPanel root = new JPanel(new BorderLayout(0, 12));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));

            JLabel code = new JLabel(error.code());
            code.setOpaque(true);
            code.setBackground(theme.alpha(theme.danger, 28));
            code.setForeground(theme.danger);
            code.setFont(theme.smallBold);
            code.setBorder(BorderFactory.createEmptyBorder(4, 9, 4, 9));

            JLabel message = new JLabel("<html><div style='width:520px'><b>"
                    + UiUtil.escapeHtml(error.userMessage()) + "</b></div></html>");
            message.setFont(theme.body.deriveFont(Font.BOLD, 15f));
            message.setForeground(theme.text);
            JLabel suggestion = new JLabel("<html><div style='width:520px'>"
                    + UiUtil.html(error.suggestion()) + "</div></html>");
            suggestion.setFont(theme.small);
            suggestion.setForeground(theme.muted);

            JPanel heading = new JPanel();
            heading.setOpaque(false);
            heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
            JPanel codeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            codeRow.setOpaque(false);
            codeRow.add(code);
            heading.add(codeRow);
            heading.add(Box.createVerticalStrut(8));
            heading.add(message);
            heading.add(Box.createVerticalStrut(6));
            heading.add(suggestion);

            JTextArea detail = new JTextArea(error.detail().isBlank() ? "无更多技术细节。" : error.detail());
            detail.setEditable(false);
            detail.setLineWrap(true);
            detail.setWrapStyleWord(true);
            detail.setFont(theme.mono);
            detail.setForeground(theme.text);
            detail.setBackground(theme.surface);
            detail.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
            JScrollPane scroll = new JScrollPane(detail);
            ModernScrollBarUI.apply(scroll, theme);
            SmoothScrollController.install(scroll);
            scroll.setBorder(BorderFactory.createLineBorder(theme.border));
            scroll.setPreferredSize(new Dimension(560, 180));

            FlatButton copy = new FlatButton("复制错误信息", theme, FlatButton.Variant.SECONDARY);
            copy.addActionListener(event -> {
                UiUtil.copy(error.copyText());
                Host.toast("错误信息已复制", Host.ToastType.SUCCESS);
            });
            FlatButton logs = new FlatButton("打开日志目录", theme, FlatButton.Variant.GHOST);
            logs.addActionListener(event -> UiUtil.openFolder(paths.openableLogsDir()));
            FlatButton close = new FlatButton("关闭", theme, FlatButton.Variant.PRIMARY);
            close.addActionListener(event -> dialog.dispose());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(logs);
            buttons.add(copy);
            buttons.add(close);

            root.add(heading, BorderLayout.NORTH);
            root.add(scroll, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setMinimumSize(new Dimension(620, 420));
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
        }
    }

    /** Shows when the direct swap was blocked and a post-exit job was queued. */
    private static final class DeferredDialog {
        static void show(JFrame owner, Theme theme, ModRow row, AppPaths paths) {
            JDialog dialog = new JDialog(owner, "已排队安装", true);
            JPanel root = new JPanel(new BorderLayout(0, 12));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));
            JLabel heading = new JLabel("<html><b>" + UiUtil.escapeHtml(row.mod.displayName())
                    + " 已加入安装队列</b></html>");
            heading.setFont(theme.title.deriveFont(Font.BOLD, 17f));
            heading.setForeground(theme.text);
            JLabel body = new JLabel("<html><div style='width:520px'>"
                    + UiUtil.html("插件文件正在被 Salt Player 占用，无法在运行中替换。"
                    + "后台助手会等待播放器退出，然后备份旧版、解压新版本并自动重启。"
                    + "如果不想现在安装，可以直接关闭播放器后手动处理。")
                    + "</div></html>");
            body.setFont(theme.body);
            body.setForeground(theme.muted);
            JTextArea detail = new JTextArea(row.message + "\n\n任务目录："
                    + paths.updatesDir.resolve("jobs"));
            detail.setEditable(false);
            detail.setLineWrap(true);
            detail.setWrapStyleWord(true);
            detail.setFont(theme.small);
            detail.setForeground(theme.text);
            detail.setBackground(theme.surface);
            detail.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
            JScrollPane scroll = new JScrollPane(detail);
            ModernScrollBarUI.apply(scroll, theme);
            SmoothScrollController.install(scroll);
            scroll.setBorder(BorderFactory.createLineBorder(theme.border));
            scroll.setPreferredSize(new Dimension(540, 120));
            FlatButton folder = new FlatButton("打开任务目录", theme, FlatButton.Variant.SECONDARY);
            folder.addActionListener(event -> UiUtil.openFolder(paths.physicalJobsDir));
            FlatButton close = new FlatButton("知道了", theme, FlatButton.Variant.PRIMARY);
            close.addActionListener(event -> dialog.dispose());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(folder);
            buttons.add(close);
            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
            top.add(heading);
            top.add(Box.createVerticalStrut(8));
            top.add(body);
            root.add(top, BorderLayout.NORTH);
            root.add(scroll, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
        }
    }

    /** Step-by-step GitHub Token guide. */
    private static final class TokenGuideDialog {
        static void show(java.awt.Window owner, Theme theme) {
            JDialog dialog = new JDialog(owner, "获取 GitHub Token", JDialog.ModalityType.APPLICATION_MODAL);
            JPanel root = new JPanel(new BorderLayout(0, 12));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));
            JLabel title = new JLabel("如何获取 GitHub Token");
            title.setFont(theme.title.deriveFont(Font.BOLD, 18f));
            title.setForeground(theme.text);
            JLabel subtitle = new JLabel("<html><div style='width:560px'>"
                    + "匿名访问 GitHub API 只有 <b>60 次/小时</b>，批量检查多个模组时很容易触发 "
                    + "<font color='#d13a3a'>GH-403-RATE</font>。填写 Token 后限额会提高到 5000 次/小时。"
                    + "</div></html>");
            subtitle.setFont(theme.body);
            subtitle.setForeground(theme.muted);
            JTextArea steps = new JTextArea("""
                    1. 打开 GitHub -> Settings -> Developer settings
                       -> Personal access tokens -> Tokens (classic)
                    2. 点击 Generate new token (classic)
                    3. Note 填 SaltPlayer-Mod-Updater
                       Expiration 建议选 30 days
                    4. 在 Select scopes 中勾选 public_repo
                       （只有需要访问私有仓库时才勾选 repo）
                    5. 点击绿色 Generate token，复制以 ghp_ 开头的 Token
                    6. 回到本插件的“设置”，粘贴到 GitHub Token，点击保存

                    注意：
                    - Token 只保存在本机插件数据目录，不会上传到任何服务器
                    - 不要截图或分享 Token；如果泄露，请到 GitHub 立即撤销
                    - Token 不是必需的；只检查一两个模组时匿名访问通常够用
                    """);
            steps.setEditable(false);
            steps.setLineWrap(true);
            steps.setWrapStyleWord(true);
            steps.setFont(theme.body);
            steps.setForeground(theme.text);
            steps.setBackground(theme.surface);
            steps.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
            JScrollPane scroll = new JScrollPane(steps);
            ModernScrollBarUI.apply(scroll, theme);
            SmoothScrollController.install(scroll);
            scroll.setBorder(BorderFactory.createLineBorder(theme.border));
            scroll.setPreferredSize(new Dimension(580, 330));
            FlatButton open = new FlatButton("打开 GitHub 创建页", theme, FlatButton.Variant.PRIMARY);
            open.addActionListener(event -> UiUtil.open(
                    "https://github.com/settings/tokens/new?scopes=public_repo&description=SaltPlayer-Mod-Updater"));
            FlatButton close = new FlatButton("我已了解", theme, FlatButton.Variant.SECONDARY);
            close.addActionListener(event -> dialog.dispose());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(close);
            buttons.add(open);
            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
            top.add(title);
            top.add(Box.createVerticalStrut(6));
            top.add(subtitle);
            root.add(top, BorderLayout.NORTH);
            root.add(scroll, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setMinimumSize(new Dimension(640, 500));
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
        }
    }

    /** Settings dialog mirroring the config page options. */
    private static final class SettingsDialog {
        static void show(JFrame owner, Theme theme, UpdateService service, Runnable onSaved) {
            JDialog dialog = new JDialog(owner, "更新中心设置", true);
            JPanel root = new JPanel(new BorderLayout(0, 14));
            root.setBackground(theme.background);
            root.setBorder(BorderFactory.createEmptyBorder(20, 22, 18, 22));
            JPanel form = new JPanel(new GridBagLayout());
            form.setOpaque(false);
            GridBagConstraints labels = new GridBagConstraints();
            labels.gridx = 0;
            labels.gridy = 0;
            labels.anchor = GridBagConstraints.WEST;
            labels.insets = new Insets(7, 0, 7, 18);
            GridBagConstraints fields = new GridBagConstraints();
            fields.gridx = 1;
            fields.gridy = 0;
            fields.weightx = 1;
            fields.fill = GridBagConstraints.HORIZONTAL;
            fields.insets = new Insets(7, 0, 7, 0);

            int[] autoChoice = {service.settings().autoCheckMode.ordinal()};
            JPanel autoSeg = segmented(theme, new String[]{"启动时检查", "每日检查", "仅手动"}, autoChoice, null);
            FlatSwitch prerelease = new FlatSwitch("包含预发布版本（Pre-release）", theme);
            prerelease.setSelected(service.settings().includePrerelease);
            FlatSwitch restart = new FlatSwitch("关闭后安装完成后自动重启 Salt Player", theme);
            restart.setSelected(service.settings().autoRestart);
            FlatSwitch openOnStart = new FlatSwitch("Salt Player 启动时自动打开更新中心", theme);
            openOnStart.setSelected(service.settings().openOnStart);
            FlatSwitch titlebarButton = new FlatSwitch("显示标题栏悬浮按钮（实验性）", theme);
            titlebarButton.setSelected(service.settings().titlebarButton);
            FlatSwitch backupEnabled = new FlatSwitch("保留安装备份", theme);
            backupEnabled.setSelected(service.settings().backupEnabled);
            String[] backupValues = {"1", "2", "3", "5"};
            int[] backupChoice = {1};
            for (int i = 0; i < backupValues.length; i++) {
                if (backupValues[i].equals(String.valueOf(service.settings().maxBackups))) {
                    backupChoice[0] = i;
                }
            }
            JPanel backupSeg = segmented(theme, backupValues, backupChoice, null);
            UiUtil.setEnabledDeep(backupSeg, service.settings().backupEnabled);
            backupEnabled.addActionListener(event -> UiUtil.setEnabledDeep(backupSeg, backupEnabled.isSelected()));
            JPasswordField token = new JPasswordField(service.settings().githubToken);
            UiUtil.styleField(token, theme);
            token.setPreferredSize(new Dimension(300, 32));
            FlatButton tokenGuide = new FlatButton("如何获取", theme, FlatButton.Variant.GHOST);
            tokenGuide.addActionListener(event -> TokenGuideDialog.show(owner, theme));
            JPanel tokenRow = new JPanel(new BorderLayout(8, 0));
            tokenRow.setOpaque(false);
            tokenRow.add(token, BorderLayout.CENTER);
            tokenRow.add(tokenGuide, BorderLayout.EAST);
            JTextField proxy = new JTextField(service.settings().proxy);
            UiUtil.styleField(proxy, theme);
            proxy.setPreferredSize(new Dimension(420, 32));
            java.util.List<String> fontNames = new java.util.ArrayList<>();
            fontNames.add("思源黑体 VF");
            for (String family : FontCatalog.familyNames()) {
                if (!fontNames.contains(family)) {
                    fontNames.add(family);
                }
            }
            String savedFont = service.settings().fontFamily;
            FontPicker fontBox = new FontPicker(theme, fontNames,
                    savedFont == null || savedFont.isBlank() ? "思源黑体 VF" : savedFont);

            javax.swing.JSlider scrollSlider = new javax.swing.JSlider(
                    ScrollSpec.MIN_SPEED, ScrollSpec.MAX_SPEED,
                    service.settings().scrollSpeed);
            scrollSlider.setOpaque(false);
            scrollSlider.setMajorTickSpacing(40);
            scrollSlider.setMinorTickSpacing(10);
            scrollSlider.setPaintTicks(true);
            scrollSlider.setPreferredSize(new Dimension(300, 36));
            JLabel scrollValue = new JLabel(service.settings().scrollSpeed + " px");
            scrollValue.setFont(theme.meta13);
            scrollValue.setForeground(theme.muted);
            JPanel scrollRow = new JPanel(new BorderLayout(8, 0));
            scrollRow.setOpaque(false);
            scrollRow.add(scrollSlider, BorderLayout.CENTER);
            scrollRow.add(scrollValue, BorderLayout.EAST);
            scrollSlider.addChangeListener(event -> {
                int value = scrollSlider.getValue();
                scrollValue.setText(value + " px");
                ScrollSpec.setSpeed(value);
                ScrollSpec.applyToAllWindows();
            });

            javax.swing.JSlider fontScaleSlider = new javax.swing.JSlider(85, 125,
                    service.settings().fontScale);
            fontScaleSlider.setOpaque(false);
            fontScaleSlider.setMajorTickSpacing(20);
            fontScaleSlider.setMinorTickSpacing(5);
            fontScaleSlider.setPaintTicks(true);
            fontScaleSlider.setPreferredSize(new Dimension(300, 36));
            JLabel fontScaleValue = new JLabel(service.settings().fontScale + "%");
            fontScaleValue.setFont(theme.meta13);
            fontScaleValue.setForeground(theme.muted);
            JPanel fontScaleRow = new JPanel(new BorderLayout(8, 0));
            fontScaleRow.setOpaque(false);
            fontScaleRow.add(fontScaleSlider, BorderLayout.CENTER);
            fontScaleRow.add(fontScaleValue, BorderLayout.EAST);
            fontScaleSlider.addChangeListener(event ->
                    fontScaleValue.setText(fontScaleSlider.getValue() + "%"));

            InstallService.BackupStats stats = service.backupStats();
            JLabel backupInfo = new JLabel("当前备份：" + stats.entries() + " 个 | "
                    + UiUtil.formatBytes(stats.bytes()));
            backupInfo.setFont(theme.small);
            backupInfo.setForeground(theme.muted);
            FlatButton restoreBackups = new FlatButton("恢复备份", theme, FlatButton.Variant.SECONDARY);
            restoreBackups.addActionListener(event -> BackupManagerDialog.show(owner, theme, service));
            FlatButton clearBackups = new FlatButton("清理全部备份", theme, FlatButton.Variant.SECONDARY);
            clearBackups.addActionListener(event -> {
                boolean ok = ConfirmDialog.show(owner, theme, "清理全部备份",
                        "确定删除所有安装备份？",
                        "这会删除插件数据目录中已经保存的旧版本备份，但不会影响当前已安装的模组。",
                        "当前备份：" + service.backupStats().entries() + " 个\n"
                                + "占用空间：" + UiUtil.formatBytes(service.backupStats().bytes()),
                        "全部删除", "取消");
                if (ok) {
                    int count = service.clearBackups();
                    backupInfo.setText("当前备份：" + service.backupStats().entries() + " 个 | "
                            + UiUtil.formatBytes(service.backupStats().bytes()));
                    Host.toast("已清理 " + count + " 个备份", Host.ToastType.SUCCESS);
                }
            });
            FlatButton openBackups = new FlatButton("打开备份文件夹", theme, FlatButton.Variant.SECONDARY);
            openBackups.addActionListener(event -> {
                boolean opened = UiUtil.openFolderRobust(
                        service.paths().physicalBackupsDir, service.paths().physicalUpdatesDir);
                if (!opened) {
                    Host.toast("无法打开备份文件夹：" + service.paths().physicalBackupsDir,
                            Host.ToastType.WARNING);
                }
            });
            JPanel backupRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            backupRow.setOpaque(false);
            backupRow.add(restoreBackups);
            backupRow.add(clearBackups);
            backupRow.add(openBackups);
            backupRow.add(backupInfo);

            addRow(form, labels, fields, "自动检查", autoSeg);
            addRow(form, labels, fields, "", prerelease);
            addRow(form, labels, fields, "", restart);
            addRow(form, labels, fields, "", openOnStart);
            addRow(form, labels, fields, "", titlebarButton);
            addRow(form, labels, fields, "", backupEnabled);
            addRow(form, labels, fields, "保留备份数", backupSeg);
            addRow(form, labels, fields, "备份管理", backupRow);
            addRow(form, labels, fields, "GitHub Token", tokenRow);
            addRow(form, labels, fields, "代理", proxy);
            addRow(form, labels, fields, "界面字体", fontBox);
            addRow(form, labels, fields, "字体大小", fontScaleRow);
            addRow(form, labels, fields, "滚动速度", scrollRow);

            JLabel hint = new JLabel("<html><div style='width:520px'>"
                    + "Token 只保存在本机插件数据目录；匿名访问 GitHub API 限额为 60 次/小时。"
                    + "代理留空会自动使用 Windows 系统代理；填 direct 强制直连。</div></html>");
            hint.setFont(theme.small);
            hint.setForeground(theme.muted);

            FlatButton cancel = new FlatButton("取消", theme, FlatButton.Variant.SECONDARY);
            FlatButton save = new FlatButton("保存", theme, FlatButton.Variant.PRIMARY);
            cancel.addActionListener(event -> dialog.dispose());
            save.addActionListener(event -> {
                Settings settings = service.settings();
                settings.autoCheckMode = switch (autoChoice[0]) {
                    case 1 -> Settings.AutoCheckMode.DAILY;
                    case 2 -> Settings.AutoCheckMode.MANUAL;
                    default -> Settings.AutoCheckMode.STARTUP;
                };
                settings.includePrerelease = prerelease.isSelected();
                settings.autoRestart = restart.isSelected();
                settings.openOnStart = openOnStart.isSelected();
                settings.titlebarButton = titlebarButton.isSelected();
                settings.backupEnabled = backupEnabled.isSelected();
                settings.maxBackups = Integer.parseInt(backupValues[backupChoice[0]]);
                settings.githubToken = new String(token.getPassword()).trim();
                settings.proxy = proxy.getText().trim();
                String pickedFont = fontBox.selected();
                settings.fontFamily = "思源黑体 VF".equals(pickedFont) ? "" : pickedFont;
                settings.scrollSpeed = scrollSlider.getValue();
                int newFontScale = fontScaleSlider.getValue();
                settings.fontScale = newFontScale;
                boolean saved = settings.save(Host.config());
                ScrollSpec.apply(settings);
                ScrollSpec.applyToAllWindows();
                int oldFontScale = theme.fontScale;
                String oldFontFamily = theme.fontFamily;
                String newFontFamily = service.settings().fontFamily;
                if (newFontScale != oldFontScale || !java.util.Objects.equals(oldFontFamily, newFontFamily)) {
                    theme.setFontFamily(newFontFamily);
                    theme.setFontScale(newFontScale);
                    double ratio = newFontScale / (double) oldFontScale;
                    String family = theme.body.getFamily();
                    for (java.awt.Window window : java.awt.Window.getWindows()) {
                        Theme.applyFontTree(window, family, ratio);
                    }
                }
                service.settingsChanged();
                dialog.dispose();
                if (saved) {
                    Host.toast("设置已保存", Host.ToastType.SUCCESS);
                } else {
                    Host.toast("设置已在本次运行生效，但写入配置文件失败", Host.ToastType.WARNING);
                }
                onSaved.run();
            });
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.setOpaque(false);
            buttons.add(cancel);
            buttons.add(save);
            JPanel top = new JPanel(new BorderLayout(0, 10));
            top.setOpaque(false);
            JLabel title = new JLabel("更新中心设置");
            title.setFont(theme.title.deriveFont(Font.BOLD, 18f));
            title.setForeground(theme.text);
            top.add(title, BorderLayout.NORTH);
            top.add(form, BorderLayout.CENTER);
            root.add(top, BorderLayout.NORTH);
            root.add(hint, BorderLayout.CENTER);
            root.add(buttons, BorderLayout.SOUTH);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setMinimumSize(new Dimension(640, 420));
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
        }

        private static JPanel segmented(Theme theme, String[] labels, int[] choice, Runnable onChange) {
            JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
            panel.setOpaque(false);
            FlatButton[] buttons = new FlatButton[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int index = i;
                FlatButton button = new FlatButton(labels[i], theme,
                        i == choice[0] ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
                button.addActionListener(event -> {
                    choice[0] = index;
                    for (int j = 0; j < buttons.length; j++) {
                        buttons[j].setVariant(j == index ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
                    }
                    if (onChange != null) {
                        onChange.run();
                    }
                });
                buttons[i] = button;
                panel.add(button);
            }
            return panel;
        }

        private static void addRow(JPanel form, GridBagConstraints labels, GridBagConstraints fields,
                                   String label, Component field) {
            JLabel text = new JLabel(label);
            text.setFont(ThemeHolder.theme().body);
            text.setForeground(ThemeHolder.theme().text);
            form.add(text, labels);
            form.add(field, fields);
            labels.gridy++;
            fields.gridy++;
        }
    }

    /** Small helper so static dialogs can reach the active theme. */
    static final class ThemeHolder {
        private static Theme current;

        static Theme theme() {
            if (current == null) {
                current = new Theme();
            }
            return current;
        }

        static void set(Theme theme) {
            current = theme;
        }
    }

    /** Detail panel showing repo, versions, release notes and errors. */
    static String releaseNotes(ReleaseInfo release) {
        String body = release.body() == null ? "" : release.body().trim();
        if (body.isEmpty()) {
            return "这个 Release 没有填写说明。";
        }
        // Keep the notes readable in a plain JTextArea: drop the most common
        // Markdown markers and turn inline links into "text (url)".
        body = body.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        body = body.replace("**", "").replace("__", "").replace("`", "");
        body = body.replaceAll("\\[([^\\]]+)]\\((https?://[^)]+)\\)", "$1 ($2)");
        body = body.replaceAll("(?m)^\\s*[-*+]\\s+", "- ");
        body = body.replaceAll("\\n{3,}", "\n\n");
        if (body.length() > 8000) {
            body = body.substring(0, 8000) + "\n...（已截断）";
        }
        return body;
    }

    static {
        // Keep the static dialogs on the same palette as the window.
        ThemeHolder.set(new Theme());
    }
}
