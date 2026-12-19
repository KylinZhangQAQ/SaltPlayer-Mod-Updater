package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.SteamItem;
import dev.saltupdater.core.SteamWorkshopClient;
import dev.saltupdater.core.UpdateError;
import dev.saltupdater.core.UpdateService;
import dev.saltupdater.core.Version;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import javax.swing.JSplitPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Plugin market: GitHub and Steam are always rendered in separate sections. */
public final class MarketPanel extends JPanel {
    public interface InstallHandler {
        void install(GitHubRepoItem item, ReleaseInfo release);
    }

    private final UpdateService service;
    private final Theme theme;
    private final InstallHandler installHandler;
    private final GitHubClient github;
    private final SteamWorkshopClient steam;
    private final ImageCache images;
    private final boolean ownsImages;
    private final SearchField search;
    private final JPanel results = new JPanel();
    private final ScrollablePanel detail = new ScrollablePanel();
    private final JLabel status = new JLabel("输入关键词搜索 GitHub 与 Steam 插件");
    private final FlatButton all = new FlatButton("全部", ThemeHolder.theme(), FlatButton.Variant.SECONDARY);
    private final FlatButton githubFilter = new FlatButton("GitHub", ThemeHolder.theme(), FlatButton.Variant.GHOST);
    private final FlatButton steamFilter = new FlatButton("Steam", ThemeHolder.theme(), FlatButton.Variant.GHOST);
    private final FlatButton searchButton = new FlatButton("搜索", ThemeHolder.theme(), FlatButton.Variant.PRIMARY);
    private final java.util.concurrent.atomic.AtomicBoolean closed =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "spw-market-search");
        thread.setDaemon(true);
        return thread;
    });
    private String filter = "ALL";
    private String sortMode = "RECOMMENDED";
    private SortButton sortButton;
    private String category = "ALL";
    private List<GitHubRepoItem> githubItems = List.of();
    private List<SteamItem> steamItems = List.of();
    private JScrollPane resultsScroll;
    private boolean restoreScrollOnRender;
    private boolean reloadOnOpen;
    private boolean githubPending;
    private boolean steamPending;
    private int searchSequence;
    private final java.util.Map<GitHubRepoItem, MarketRowPanel> githubRows =
            new java.util.LinkedHashMap<>();
    private final java.util.Map<SteamItem, MarketRowPanel> steamRows =
            new java.util.LinkedHashMap<>();
    private final java.util.List<FilterChip> categoryChips = new java.util.ArrayList<>();
    private int pendingScrollValue;
    private int detailRequest;
    private Throwable githubError;
    private Throwable steamError;
    private GitHubRepoItem selectedGithub;
    private SteamItem selectedSteam;
    private boolean searching;
    private boolean detailResizeScheduled;
    private JScrollPane detailScroll;
    private RoundedPanel readmeCard;
    private MarkdownView readmePreviewView;
    private FlatButton openFullReadmeButton;
    private MarkdownDocument currentFullReadmeDoc;
    private final java.util.Map<String, String> readmeCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, ReadmeReaderWindow> openReaders = new java.util.concurrent.ConcurrentHashMap<>();
    private SplitInstallButton githubInstallButton;
    private final java.util.function.Consumer<Boolean> tabSwitch;
    private final TabStrip tabStrip;

    public MarketPanel(UpdateService service, Theme theme, InstallHandler installHandler,
                       java.util.function.Consumer<Boolean> tabSwitch) {
        this(service, theme, new ImageCache(service.settings(), theme), true, installHandler, tabSwitch);
    }

    public MarketPanel(UpdateService service, Theme theme, ImageCache sharedImages,
                       InstallHandler installHandler, java.util.function.Consumer<Boolean> tabSwitch) {
        this(service, theme, sharedImages, false, installHandler, tabSwitch);
    }

    private MarketPanel(UpdateService service, Theme theme, ImageCache images, boolean ownsImages,
                        InstallHandler installHandler, java.util.function.Consumer<Boolean> tabSwitch) {
        this.service = service;
        this.theme = theme;
        this.installHandler = installHandler;
        this.tabSwitch = tabSwitch;
        this.tabStrip = new TabStrip(theme, value -> tabSwitch.accept(value));
        this.tabStrip.setSelected(false);
        this.github = new GitHubClient(service.settings());
        this.steam = new SteamWorkshopClient(service.settings());
        this.images = images;
        this.ownsImages = ownsImages;
        this.search = new SearchField(theme, "搜索插件名称、作者、功能介绍...");
        setLayout(new BorderLayout());
        setOpaque(false);
        add(buildContent(), BorderLayout.CENTER);
        detail.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                scheduleDetailWidth();
            }
        });
        all.setVariant(FlatButton.Variant.PRIMARY);
        githubFilter.setVariant(FlatButton.Variant.GHOST);
        steamFilter.setVariant(FlatButton.Variant.GHOST);
    }

    private JPanel buildTop() {
        JPanel wrapper = new JPanel();
        wrapper.setOpaque(false);
        wrapper.setLayout(new BoxLayout(wrapper, BoxLayout.Y_AXIS));

        JPanel searchRow = new JPanel(new BorderLayout(12, 0));
        searchRow.setOpaque(false);
        searchRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        search.setPreferredSize(new Dimension(0, UiSpec.SEARCH_HEIGHT));
        searchRow.add(search, BorderLayout.CENTER);

        JPanel sources = new JPanel();
        sources.setOpaque(false);
        sources.setLayout(new javax.swing.BoxLayout(sources, javax.swing.BoxLayout.X_AXIS));
        sources.setPreferredSize(new Dimension(280, UiSpec.SEARCH_HEIGHT));
        sources.setMinimumSize(new Dimension(280, UiSpec.SEARCH_HEIGHT));
        sources.setMaximumSize(new Dimension(280, UiSpec.SEARCH_HEIGHT));
        for (FlatButton button : new FlatButton[]{all, githubFilter, steamFilter}) {
            button.setArc(20);
            button.setFont(theme.body.deriveFont(15f));
            button.setPreferredSize(new Dimension(button == all ? 72 : 92, 40));
            button.setMaximumSize(new Dimension(button == all ? 72 : 92, 40));
            button.setAlignmentY(CENTER_ALIGNMENT);
            sources.add(button);
            sources.add(javax.swing.Box.createHorizontalStrut(8));
        }
        all.addActionListener(event -> setFilter("ALL"));
        githubFilter.addActionListener(event -> setFilter("GITHUB"));
        steamFilter.addActionListener(event -> setFilter("STEAM"));
        searchRow.add(sources, BorderLayout.EAST);
        wrapper.add(searchRow);
        wrapper.add(Box.createVerticalStrut(19));
        wrapper.add(buildCategories());
        wrapper.add(Box.createVerticalStrut(10));

        status.setFont(theme.meta13);
        status.setForeground(theme.textFaint);
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        status.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        status.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        wrapper.add(status);

        search.addActionListener(event -> search(false));
        searchButton.setVisible(false);
        searchButton.addActionListener(event -> search(false));
        return wrapper;
    }

    private JPanel buildHero() {
        JPanel hero = new JPanel(new BorderLayout(16, 0)) {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                            RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setPaint(new GradientPaint(0, 0,
                            theme.mix(theme.surface, theme.accent, 0.10),
                            getWidth(), getHeight(),
                            theme.mix(theme.surface, new Color(0xC9, 0x8B, 0xFF), 0.12)));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 18, 18);
                    g.setColor(theme.alpha(theme.accent, 30));
                    g.fillOval(getWidth() - 170, -60, 230, 230);
                    g.setColor(theme.alpha(new Color(0xC9, 0x8B, 0xFF), 26));
                    g.fillOval(getWidth() - 250, 50, 150, 150);
                    g.setStroke(new BasicStroke(1.4f));
                    g.drawLine(getWidth() - 210, 34, getWidth() - 195, 12);
                    g.drawLine(getWidth() - 210, 34, getWidth() - 228, 20);
                } finally {
                    g.dispose();
                }
            }
        };
        hero.setOpaque(false);
        hero.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        ImageIcon heroIcon = loadHeroIcon();
        if (heroIcon == null) {
            heroIcon = fallbackHeroIcon();
        }
        JLabel icon = new JLabel(heroIcon);
        hero.add(icon, BorderLayout.WEST);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("插件市场");
        title.setFont(theme.sized(theme.title, 28f));
        title.setForeground(theme.text);
        JLabel subtitle = new JLabel("发现更多好用的插件，让 Salt Player 更加丰富");
        subtitle.setFont(theme.body);
        subtitle.setForeground(theme.muted);
        text.add(title);
        text.add(Box.createVerticalStrut(5));
        text.add(subtitle);
        hero.add(text, BorderLayout.CENTER);
        hero.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));
        hero.setAlignmentX(Component.LEFT_ALIGNMENT);
        return hero;
    }

    private ImageIcon loadHeroIcon() {
        try (InputStream input = getClass().getResourceAsStream("/dev/saltupdater/titlebar-icon.png")) {
            if (input != null) {
                BufferedImage image = ImageIO.read(input);
                return new ImageIcon(image.getScaledInstance(64, 64, java.awt.Image.SCALE_SMOOTH));
            }
        } catch (Exception ignored) {
            // Use the text-only hero.
        }
        return null;
    }

    private ImageIcon fallbackHeroIcon() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0, 0, new Color(0x6E, 0xA8, 0xFF),
                    64, 64, new Color(0xC9, 0x8B, 0xFF)));
            g.fillRoundRect(2, 2, 60, 60, 18, 18);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(32, 17, 32, 40);
            g.drawLine(21, 30, 32, 41);
            g.drawLine(43, 30, 32, 41);
            g.drawLine(20, 49, 44, 49);
        } finally {
            g.dispose();
        }
        return new ImageIcon(image);
    }

    private JPanel buildCategories() {
        JPanel categories = new JPanel(new java.awt.GridLayout(1, 6, 6, 0));
        categories.setOpaque(false);
        categories.setPreferredSize(new Dimension(0, 44));
        categories.setMinimumSize(new Dimension(0, 44));
        categories.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        for (String[] entry : new String[][]{
                {"ALL", "全部"}, {"功能", "功能增强"}, {"界面", "界面美化"},
                {"下载", "下载工具"}, {"歌词", "歌词增强"}, {"其他", "其他"}}) {
            FilterChip chip = new FilterChip(entry[1], theme);
            categoryChips.add(chip);
            chip.setSelectedChip("ALL".equals(entry[0]) && "ALL".equals(category)
                    || entry[0].equals(category));
            chip.addActionListener(event -> {
                category = entry[0];
                for (Component child : categories.getComponents()) {
                    if (child instanceof FilterChip other) {
                        other.setSelectedChip(other == chip);
                    }
                }
                render();
            });
            categories.add(chip);
        }

        JPanel sortPanel = new JPanel(new java.awt.GridBagLayout());
        sortPanel.setOpaque(false);
        sortButton = new SortButton(theme, sortLabel(sortMode), this::showSortMenu);
        sortButton.setToolTipText("切换排序");
        java.awt.GridBagConstraints sortSlot = new java.awt.GridBagConstraints();
        sortSlot.gridx = 0;
        sortSlot.gridy = 0;
        sortSlot.anchor = java.awt.GridBagConstraints.CENTER;
        sortPanel.add(sortButton, sortSlot);
        refreshSortOptions();

        JPanel row = new JPanel(new java.awt.BorderLayout(theme.scaled(8), 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(categories, java.awt.BorderLayout.CENTER);
        row.add(sortPanel, java.awt.BorderLayout.EAST);
        return row;
    }

    private void refreshSortOptions() {
        if ("STARS".equals(sortMode) && "STEAM".equals(filter)) {
            sortMode = "RECOMMENDED";
        }
        if ("SUBSCRIPTIONS".equals(sortMode) && "GITHUB".equals(filter)) {
            sortMode = "RECOMMENDED";
        }
        if (sortButton != null) {
            sortButton.setText(sortLabel(sortMode));
        }
    }

    private void showSortMenu() {
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        menu.setBackground(theme.surfaceStrong);
        menu.setBorder(BorderFactory.createLineBorder(theme.border));
        menu.setLayout(new BoxLayout(menu, BoxLayout.Y_AXIS));
        java.util.List<String[]> options = new java.util.ArrayList<>();
        options.add(new String[]{"RECOMMENDED", "推荐排序"});
        if (!"STEAM".equals(filter)) {
            options.add(new String[]{"STARS", "Star 最多"});
        }
        if (!"GITHUB".equals(filter)) {
            options.add(new String[]{"SUBSCRIPTIONS", "订阅最多"});
        }
        options.add(new String[]{"UPDATED", "最近更新"});
        options.add(new String[]{"NAME", "名称"});

        int width = Math.max(sortButton.getWidth(), sortButton.getPreferredSize().width);
        int itemHeight = theme.scaled(38);
        for (String[] option : options) {
            boolean selected = option[0].equals(sortMode);
            JMenuItem item = new JMenuItem(option[1]) {
                @Override
                protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    try {
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                                RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                        g.setColor(isArmed() ? theme.selection : theme.surfaceStrong);
                        g.fillRect(0, 0, getWidth(), getHeight());
                        g.setFont(getFont());
                        g.setColor(isEnabled() ? getForeground() : theme.textFaint);
                        FontMetrics metrics = g.getFontMetrics();
                        int centerY = getHeight() / 2;
                        if (selected) {
                            int x = theme.scaled(10);
                            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND,
                                    BasicStroke.JOIN_ROUND));
                            g.drawLine(x, centerY, x + theme.scaled(4), centerY + theme.scaled(4));
                            g.drawLine(x + theme.scaled(4), centerY + theme.scaled(4),
                                    x + theme.scaled(11), centerY - theme.scaled(5));
                        }
                        g.drawString(getText(), theme.scaled(34),
                                (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                    } finally {
                        g.dispose();
                    }
                }
            };
            item.setFont(theme.meta13);
            item.setForeground(selected ? theme.text : theme.textBody);
            item.setOpaque(false);
            item.setBorder(BorderFactory.createEmptyBorder());
            item.setPreferredSize(new Dimension(width, itemHeight));
            item.setMinimumSize(new Dimension(width, itemHeight));
            item.setMaximumSize(new Dimension(width, itemHeight));
            item.addActionListener(event -> {
                sortMode = option[0];
                refreshSortOptions();
                render();
            });
            menu.add(item);
        }
        int popupHeight = options.size() * itemHeight + 2;
        menu.setPopupSize(width + 2, popupHeight);
        menu.show(sortButton, 0, sortButton.getHeight() + theme.scaled(2));
    }

    private static String sortKey(String label) {
        return switch (label) {
            case "Star 最多" -> "STARS";
            case "订阅最多" -> "SUBSCRIPTIONS";
            case "最近更新" -> "UPDATED";
            case "名称" -> "NAME";
            default -> "RECOMMENDED";
        };
    }

    private static String sortLabel(String key) {
        return switch (key) {
            case "STARS" -> "Star 最多";
            case "SUBSCRIPTIONS" -> "订阅最多";
            case "UPDATED" -> "最近更新";
            case "NAME" -> "名称";
            default -> "推荐排序";
        };
    }

    private void sortGithub(java.util.List<GitHubRepoItem> items) {
        java.util.Comparator<GitHubRepoItem> comparator = switch (sortMode) {
            case "STARS" -> java.util.Comparator.comparingInt(GitHubRepoItem::stars).reversed();
            case "UPDATED" -> java.util.Comparator.comparing(
                    (GitHubRepoItem item) -> item.updatedAt() == null ? "" : item.updatedAt()).reversed();
            case "NAME" -> java.util.Comparator.comparing(GitHubRepoItem::fullName,
                    String.CASE_INSENSITIVE_ORDER);
            default -> java.util.Comparator.comparingInt(GitHubRepoItem::stars).reversed();
        };
        items.sort(comparator.thenComparing(GitHubRepoItem::fullName, String.CASE_INSENSITIVE_ORDER));
    }

    private void sortSteam(java.util.List<SteamItem> items) {
        java.util.Comparator<SteamItem> comparator = switch (sortMode) {
            case "SUBSCRIPTIONS" -> java.util.Comparator.comparingLong(SteamItem::subscriptions).reversed();
            case "UPDATED" -> java.util.Comparator.comparingLong(SteamItem::updatedAt).reversed();
            case "NAME" -> java.util.Comparator.comparing(SteamItem::title, String.CASE_INSENSITIVE_ORDER);
            default -> java.util.Comparator.comparingLong(SteamItem::subscriptions).reversed();
        };
        items.sort(comparator.thenComparing(SteamItem::title, String.CASE_INSENSITIVE_ORDER));
    }

    private boolean matchesCategory(String title, String description) {
        if ("ALL".equals(category)) {
            return true;
        }
        String text = (title + " " + description).toLowerCase(Locale.ROOT);
        return switch (category) {
            case "歌词" -> text.contains("歌词") || text.contains("lyric") || text.contains("amll");
            case "下载" -> text.contains("下载") || text.contains("download") || text.contains("webdav")
                    || text.contains("音乐库");
            case "界面" -> text.contains("界面") || text.contains("美化") || text.contains("主题")
                    || text.contains("封面") || text.contains("频谱");
            case "功能" -> text.contains("增强") || text.contains("功能") || text.contains("控制")
                    || text.contains("统计") || text.contains("runtime");
            default -> !matchesCategoryForOther(text);
        };
    }

    private boolean matchesCategoryForOther(String text) {
        return text.contains("歌词") || text.contains("lyric") || text.contains("amll")
                || text.contains("下载") || text.contains("download") || text.contains("webdav")
                || text.contains("音乐库") || text.contains("界面") || text.contains("美化")
                || text.contains("主题") || text.contains("封面") || text.contains("频谱")
                || text.contains("增强") || text.contains("功能") || text.contains("控制")
                || text.contains("统计") || text.contains("runtime");
    }

    private JScrollPane buildResults() {
        results.setOpaque(true);
        results.setBackground(theme.surfaceStrong);
        results.setLayout(new BoxLayout(results, BoxLayout.Y_AXIS));
        results.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        JScrollPane scroll = new JScrollPane(results);
        ModernScrollBarUI.apply(scroll, theme);
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(theme.surfaceStrong);
        scroll.getViewport().setScrollMode(javax.swing.JViewport.BLIT_SCROLL_MODE);
        ScrollSpec.apply(scroll);
        SmoothScrollController.install(scroll, SmoothScrollController.Profile.LIST);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        resultsScroll = scroll;
        return scroll;
    }

    public void setTabSelected(boolean installed) {
        if (tabStrip != null) {
            tabStrip.setSelected(installed);
        }
    }

    private JComponent buildContent() {
        JPanel left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(buildTop(), BorderLayout.NORTH);
        left.add(buildResults(), BorderLayout.CENTER);

        left.setBorder(BorderFactory.createEmptyBorder(UiSpec.CARD_PADDING, UiSpec.CARD_PADDING,
                UiSpec.CARD_BOTTOM, UiSpec.CARD_PADDING));
        TabbedLeftCard leftCard = new TabbedLeftCard(theme, tabStrip, left);
        JPanel leftHolder = new JPanel(new BorderLayout());
        leftHolder.setOpaque(false);
        leftHolder.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        leftHolder.add(leftCard, BorderLayout.CENTER);

        detail.setOpaque(true);
        detail.setBackground(theme.surfaceStrong);
        detail.setLayout(new BoxLayout(detail, BoxLayout.Y_AXIS));
        detail.setBorder(BorderFactory.createEmptyBorder(14, 14, 16, 10));
        detailScroll = new JScrollPane(detail);
        ModernScrollBarUI.apply(detailScroll, theme);
        detailScroll.getViewport().setOpaque(true);
        detailScroll.getViewport().setBackground(theme.surfaceStrong);
        detailScroll.getViewport().setScrollMode(javax.swing.JViewport.BLIT_SCROLL_MODE);
        detailScroll.getVerticalScrollBar().setUnitIncrement(
                Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3)));
        SmoothScrollController.install(detailScroll, SmoothScrollController.Profile.PREVIEW);
        detailScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        detailScroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                scheduleDetailWidth();
            }
        });
        RoundedPanel rightCard = new RoundedPanel(24, theme.surfaceStrong, theme.border);
        rightCard.setLayout(new BorderLayout());
        rightCard.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        rightCard.add(detailScroll, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftHolder, rightCard);
        split.setBorder(BorderFactory.createEmptyBorder(0, UiSpec.PAGE_MARGIN, UiSpec.PAGE_MARGIN, UiSpec.PAGE_MARGIN));
        split.setOpaque(false);
        split.setResizeWeight(UiSpec.SPLIT_RATIO);
        split.setDividerSize(UiSpec.SPLIT_DIVIDER);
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
        split.setContinuousLayout(true);
        return split;
    }

    /** Converts the most common Markdown syntax to readable plain text. */
    private static String markdownToText(String markdown) {
        String text = markdown == null ? "" : markdown;
        text = text.replace("\r\n", "\n");
        text = text.replaceAll("(?s)```.*?```", "");
        text = text.replaceAll("!\\[[^\\]]*]\\([^)]*\\)", "");
        text = text.replaceAll("\\[([^\\]]+)]\\([^)]*\\)", "$1");
        text = text.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        text = text.replaceAll("(?m)^\\s*[-*+]\\s+", " |  ");
        text = text.replaceAll("(?m)^\\s*>\\s?", "");
        text = text.replace("**", "").replace("__", "").replace("`", "");
        text = text.replaceAll("(?m)^\\s*[-=]{3,}\\s*$", "");
        text = text.replaceAll("<[^>]+>", "");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private void scheduleDetailWidth() {
        if (detailResizeScheduled) {
            return;
        }
        detailResizeScheduled = true;
        SwingUtilities.invokeLater(() -> {
            detailResizeScheduled = false;
            applyDetailWidth();
        });
    }

    /** Makes every detail block use the same card width instead of its own preferred width. */
    private void applyDetailWidth() {
        int width = detail.getWidth();
        if (width <= 0) {
            return;
        }
        for (Component child : detail.getComponents()) {
            Dimension pref = child.getPreferredSize();
            int maxHeight = child == readmeCard ? Integer.MAX_VALUE : Math.max(1, pref.height);
            child.setMaximumSize(new Dimension(width, maxHeight));
        }
        detail.revalidate();
    }

    private void selectGithub(GitHubRepoItem item) {
        if (item == null) {
            return;
        }
        boolean same = selectedGithub != null && selectedGithub.fullName().equalsIgnoreCase(item.fullName());
        selectedGithub = item;
        selectedSteam = null;
        if (!same) {
            showGithubDetail(item, true);
        }
        for (java.util.Map.Entry<GitHubRepoItem, MarketRowPanel> entry : githubRows.entrySet()) {
            entry.getValue().setSelectedRow(entry.getKey() == item);
        }
        for (MarketRowPanel row : steamRows.values()) {
            row.setSelectedRow(false);
        }
    }

    private void selectSteam(SteamItem item) {
        if (item == null) {
            return;
        }
        boolean same = selectedSteam != null && selectedSteam.id().equals(item.id());
        selectedSteam = item;
        selectedGithub = null;
        if (!same) {
            showSteamDetail(item);
            resetDetailScroll();
        }
        for (java.util.Map.Entry<SteamItem, MarketRowPanel> entry : steamRows.entrySet()) {
            entry.getValue().setSelectedRow(entry.getKey() == item);
        }
        for (MarketRowPanel row : githubRows.values()) {
            row.setSelectedRow(false);
        }
    }

    private void resetDetailScroll() {
        if (detailScroll != null) {
            SwingUtilities.invokeLater(() -> SmoothScrollController.jumpTo(detailScroll, 0));
        }
    }

    private void showGithubDetail(GitHubRepoItem item) {
        showGithubDetail(item, true);
    }

    private void showGithubDetail(GitHubRepoItem item, boolean resetScroll) {
        if (closed.get()) {
            return;
        }
        detail.removeAll();
        JPanel head = new JPanel(new BorderLayout(12, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));
        head.setPreferredSize(new Dimension(0, 112));
        JLabel avatar = new JLabel(images.placeholder(initial(item.name()), theme.accent, 88, 88));
        images.loadOriginal(item.avatarUrl(), 88, 88,
                loaded -> avatar.setIcon(UiUtil.scaledRoundedIcon(loaded, 88, UiSpec.avatarRadius(88))));
        avatar.setPreferredSize(new Dimension(88, 88));
        avatar.setVerticalAlignment(JLabel.TOP);
        head.add(avatar, BorderLayout.WEST);

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        MarqueeLabel title = new MarqueeLabel();
        title.setText(item.name());
        title.setFont(theme.sized(theme.bodyBold, 22f));
        title.setForeground(theme.text);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        WrapTextView repo = new WrapTextView();
        repo.setTextContent(item.fullName());
        repo.setFont(theme.small);
        repo.setTextColor(theme.muted);
        repo.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel repoLine = new JPanel(new BorderLayout(8, 0));
        repoLine.setOpaque(false);
        repoLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        repoLine.add(repo, BorderLayout.CENTER);
        JPanel titleLine = new JPanel(new BorderLayout(10, 0));
        titleLine.setOpaque(false);
        titleLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleLine.add(title, BorderLayout.CENTER);
        JPanel githubBadgeWrap = new JPanel(new java.awt.GridBagLayout());
        githubBadgeWrap.setOpaque(false);
        githubBadgeWrap.add(new SourceBadge(SourceBadge.Kind.GITHUB, "GitHub", theme));
        titleLine.add(githubBadgeWrap, BorderLayout.EAST);
        titles.add(titleLine);
        titles.add(Box.createVerticalStrut(4));
        titles.add(repoLine);
        titles.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.add(titles, BorderLayout.CENTER);
        detail.add(head);
        detail.add(Box.createVerticalStrut(14));

        JPanel actions = new JPanel(new java.awt.GridLayout(1, 2, 8, 0));
        actions.setOpaque(false);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        actions.setPreferredSize(new Dimension(0, 48));
        FlatButton open = new FlatButton("打开仓库", theme, FlatButton.Variant.SECONDARY);
        open.addActionListener(event -> UiUtil.open(item.htmlUrl() + "/releases"));
        ModRow installed = installedRow(item);
        boolean canUpdate = canUpdate(installed);
        SplitInstallButton install = new SplitInstallButton(theme,
                installed == null ? "安装" : canUpdate ? "更新" : "已安装",
                () -> installHandler.install(item, null),
                () -> loadReleaseMenu(item));
        install.setPrimaryEnabled(installed == null || canUpdate);
        install.setPreferredSize(new Dimension(0, 48));
        githubInstallButton = install;
        actions.add(open);
        actions.add(install);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        detail.add(actions);
        detail.add(Box.createVerticalStrut(12));
        RoundedPanel intro = new RoundedPanel(10, theme.surfaceAlt, theme.border);
        intro.setLayout(new BoxLayout(intro, BoxLayout.Y_AXIS));
        intro.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        SectionTitle introTitle = new SectionTitle("插件介绍", UiUtil.sectionIcon(theme, false));
        introTitle.setIconTextGap(6);
        introTitle.setFont(theme.smallBold);
        introTitle.setTextColor(theme.muted);
        WrapTextView description = new WrapTextView();
        description.setTextContent(displayText(fullGithubDescription(item)));
        description.setFont(theme.sized(theme.body14, 15f));
        description.setTextColor(theme.text);
        description.setAlignmentX(Component.LEFT_ALIGNMENT);
        WrapTextView hint = new WrapTextView();
        hint.setTextContent("来源：GitHub Release 中的 .spmod。安装前会校验插件 ID、版本和包结构。");
        hint.setFont(theme.small);
        hint.setTextColor(theme.muted);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.add(introTitle);
        intro.add(Box.createVerticalStrut(6));
        intro.add(description);
        intro.add(Box.createVerticalStrut(8));
        intro.add(hint);
        detail.add(intro);
        detail.add(Box.createVerticalStrut(12));

        final int token = ++detailRequest;
        currentFullReadmeDoc = null;
        readmePreviewView = new MarkdownView(theme, images, true);
        readmePreviewView.setStatusMessage("正在读取仓库 README...");
        readmePreviewView.setRepoDocClickHandler(target -> openFullReadmeReader(item, target));

        SectionTitle readmeTitle = new SectionTitle("README", UiUtil.sectionIcon(theme, true));
        readmeTitle.setIconTextGap(6);
        readmeTitle.setFont(theme.smallBold);
        readmeTitle.setTextColor(theme.textFaint);

        openFullReadmeButton = new FlatButton("查看完整 README", theme, FlatButton.Variant.SECONDARY);
        openFullReadmeButton.setFont(theme.small);
        openFullReadmeButton.setPreferredSize(new Dimension(126, 28));
        openFullReadmeButton.setEnabled(false);
        openFullReadmeButton.addActionListener(event -> openFullReadmeReader(item));

        JPanel readmeHeader = new JPanel(new java.awt.BorderLayout(8, 0));
        readmeHeader.setOpaque(false);
        readmeHeader.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        readmeHeader.add(readmeTitle, java.awt.BorderLayout.WEST);
        readmeHeader.add(openFullReadmeButton, java.awt.BorderLayout.EAST);

        JPanel readmeFooter = new JPanel(new java.awt.BorderLayout(8, 0));
        readmeFooter.setOpaque(false);
        readmeFooter.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
        readmeFooter.setVisible(false);
        JLabel moreHint = new JLabel("当前为预览模式，完整内容（含目录、表格与图片）请在独立阅读器中查看");
        moreHint.setFont(theme.small);
        moreHint.setForeground(theme.textFaint);
        FlatButton expandBtn = new FlatButton("展开完整阅读 →", theme, FlatButton.Variant.PRIMARY);
        expandBtn.setFont(theme.small);
        expandBtn.setPreferredSize(new Dimension(122, 28));
        expandBtn.addActionListener(event -> openFullReadmeReader(item));
        readmeFooter.add(moreHint, java.awt.BorderLayout.CENTER);
        readmeFooter.add(expandBtn, java.awt.BorderLayout.EAST);

        readmeCard = new RoundedPanel(12, theme.surface, theme.border);
        readmeCard.setLayout(new java.awt.BorderLayout(0, 6));
        readmeCard.setBorder(BorderFactory.createEmptyBorder(10, 12, 12, 12));
        readmeCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        readmeCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        readmeCard.add(readmeHeader, java.awt.BorderLayout.NORTH);
        readmeCard.add(readmePreviewView, java.awt.BorderLayout.CENTER);
        readmeCard.add(readmeFooter, java.awt.BorderLayout.SOUTH);
        detail.add(readmeCard);

        String cacheKey = item.fullName().toLowerCase(Locale.ROOT);
        String cachedText = readmeCache.get(cacheKey);
        if (cachedText != null) {
            applyReadmeToPreview(item, cachedText, readmePreviewView, openFullReadmeButton, readmeFooter);
        } else if (!closed.get()) {
            try {
                CompletableFuture.supplyAsync(() -> {
                    try {
                        // Fetch complete README (no 16k truncation) for full reader + preview.
                        return github.readme(item.owner(), item.name(), 0);
                    } catch (Throwable failure) {
                        return "";
                    }
                }, pool).whenComplete((text, failure) -> SwingUtilities.invokeLater(() -> {
                    if (closed.get() || token != detailRequest) {
                        return;
                    }
                    String normalized = text == null ? "" : text;
                    if (!normalized.isBlank()) {
                        readmeCache.put(cacheKey, normalized);
                    }
                    applyReadmeToPreview(item, normalized, readmePreviewView, openFullReadmeButton, readmeFooter);
                }));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // Panel closed while the detail was being built.
            }
        }

        if (resetScroll) {
            resetDetailScroll();
        }
        detail.revalidate();
        detail.repaint();
    }

    private void applyReadmeToPreview(GitHubRepoItem item, String text, MarkdownView preview,
                                      FlatButton fullBtn, JPanel footer) {
        if (text == null || text.isBlank()) {
            currentFullReadmeDoc = null;
            preview.setStatusMessage("这个仓库没有可读取的 README，或读取被 GitHub 限流。\n可以点上方「打开仓库」在浏览器查看。");
            fullBtn.setEnabled(false);
            footer.setVisible(false);
        } else {
            MarkdownDocument fullDoc = MarkdownDocument.parse(text);
            currentFullReadmeDoc = fullDoc;
            MarkdownDocument.Preview slice = fullDoc.preview(10, 2000);
            preview.setDocument(slice.document(), item.htmlUrl());
            fullBtn.setEnabled(true);
            footer.setVisible(slice.truncated());
        }
        scheduleDetailWidth();
    }

    private void openFullReadmeReader(GitHubRepoItem item) {
        openFullReadmeReader(item, null);
    }

    private void openFullReadmeReader(GitHubRepoItem item, MarkdownDocument.RepoDocTarget initialDoc) {
        if (item == null || currentFullReadmeDoc == null) {
            return;
        }
        String key = item.fullName().toLowerCase(Locale.ROOT);
        ReadmeReaderWindow existing = openReaders.get(key);
        if (existing != null && existing.isDisplayable()) {
            existing.setVisible(true);
            existing.toFront();
            if (initialDoc != null) {
                existing.openRepoDoc(initialDoc);
            }
            return;
        }
        java.awt.Window owner = SwingUtilities.getWindowAncestor(this);
        ReadmeReaderWindow reader = new ReadmeReaderWindow(
                owner, theme, images, service.settings(), item.name(), item.fullName(), item.htmlUrl(), currentFullReadmeDoc);
        reader.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                openReaders.remove(key, reader);
            }
        });
        openReaders.put(key, reader);
        reader.setVisible(true);
        if (initialDoc != null) {
            reader.openRepoDoc(initialDoc);
        }
    }

    private void loadReleaseMenu(GitHubRepoItem item) {
        SplitInstallButton button = githubInstallButton;
        if (button == null) {
            return;
        }
        JPopupMenu loading = newReleaseMenu();
        loading.add(releaseMenuItem("正在读取版本...", false, null));
        showMenu(button, loading);
        button.setMenuEnabled(false);
        CompletableFuture.supplyAsync(() -> {
            try {
                return github.releases(item.repo(), 100);
            } catch (Throwable failure) {
                return null;
            }
        }, pool).whenComplete((releases, failure) -> SwingUtilities.invokeLater(() -> {
            loading.setVisible(false);
            if (closed.get() || selectedGithub != item) {
                button.setMenuEnabled(true);
                return;
            }
            JPopupMenu menu = newReleaseMenu();
            JLabel header = new JLabel("选择版本");
            header.setFont(theme.smallBold);
            header.setForeground(theme.textFaint);
            header.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
            menu.add(header);
            if (releases == null || releases.isEmpty()) {
                menu.add(releaseMenuItem("没有可用 Release", false, null));
            } else {
                for (ReleaseInfo release : releases) {
                    boolean available = release.assets().stream()
                            .anyMatch(asset -> GitHubClient.isPackageAsset(asset.name()));
                    String date = release.publishedAt() == null ? ""
                            : release.publishedAt().replace('T', ' ').replace("Z", "");
                    String label = (available ? "" : "无安装包 · ")
                            + release.displayVersion() + (date.isBlank() ? "" : "  ·  " + date);
                    menu.add(releaseMenuItem(label, available,
                            available ? () -> installHandler.install(item, release) : null));
                }
            }
            showMenu(button, menu);
            button.setMenuEnabled(true);
        }));
    }

    private JPopupMenu newReleaseMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.setOpaque(true);
        menu.setBackground(theme.surfaceStrong);
        menu.setBorder(BorderFactory.createLineBorder(theme.border, 1));
        return menu;
    }

    private void showMenu(SplitInstallButton button, JPopupMenu menu) {
        Dimension preferred = menu.getPreferredSize();
        int x = Math.max(0, button.getWidth() - preferred.width);
        menu.show(button, x, button.getHeight() + 4);
    }

    private JMenuItem releaseMenuItem(String text, boolean enabled, Runnable action) {
        JMenuItem entry = new JMenuItem(text) {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setColor(isArmed() && isEnabled() ? theme.selection : theme.surfaceStrong);
                    g.fillRect(0, 0, getWidth(), getHeight());
                    g.setFont(getFont());
                    g.setColor(isEnabled() ? theme.text : theme.textFaint);
                    FontMetrics metrics = g.getFontMetrics();
                    g.drawString(getText(), 10,
                            (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                } finally {
                    g.dispose();
                }
            }
        };
        entry.setOpaque(false);
        entry.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 12));
        entry.setFont(theme.body14);
        entry.setEnabled(enabled);
        if (action != null) {
            entry.addActionListener(event -> action.run());
        }
        return entry;
    }

    private void showSteamDetail(SteamItem item) {
        if (closed.get()) {
            return;
        }
        if (readmePreviewView != null) {
            readmePreviewView.clear();
        }
        readmeCard = null;
        readmePreviewView = null;
        openFullReadmeButton = null;
        currentFullReadmeDoc = null;
        githubInstallButton = null;
        detail.removeAll();
        JPanel head = new JPanel(new BorderLayout(12, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));
        head.setPreferredSize(new Dimension(0, 112));
        JLabel preview = new JLabel(images.placeholder(initial(item.title()), steamColor(), 88, 88));
        images.loadOriginal(steamPreview(item.previewUrl()), 88, 88,
                loaded -> preview.setIcon(UiUtil.scaledRoundedIcon(loaded, 88, UiSpec.avatarRadius(88))));
        preview.setPreferredSize(new Dimension(88, 88));
        preview.setVerticalAlignment(JLabel.TOP);
        
        head.add(preview, BorderLayout.WEST);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        MarqueeLabel title = new MarqueeLabel();
        title.setText(item.title());
        title.setFont(theme.sized(theme.bodyBold, 21f));
        title.setForeground(theme.text);
        WrapTextView meta = new WrapTextView();
        meta.setTextContent(item.subscriptionsText() + " | 更新于 " + item.updatedText());
        meta.setFont(theme.small);
        meta.setTextColor(theme.muted);
        JPanel titleLine = new JPanel(new BorderLayout(10, 0));
        titleLine.setOpaque(false);
        titleLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleLine.add(title, BorderLayout.CENTER);
        JPanel steamBadgeWrap = new JPanel(new java.awt.GridBagLayout());
        steamBadgeWrap.setOpaque(false);
        steamBadgeWrap.add(new SourceBadge(SourceBadge.Kind.STEAM, "Steam", theme));
        titleLine.add(steamBadgeWrap, BorderLayout.EAST);
        titles.add(titleLine);
        titles.add(Box.createVerticalStrut(4));
        titles.add(meta);
        head.add(titles, BorderLayout.CENTER);
        detail.add(head);
        detail.add(Box.createVerticalStrut(14));
        RepoStore.GitHubRepo repo = item.githubRepo();
        JPanel actions = new JPanel(new java.awt.GridLayout(1, 2, 8, 0));
        actions.setOpaque(false);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        actions.setPreferredSize(new Dimension(0, 48));
        FlatButton open = new FlatButton("在 Steam 打开", theme, FlatButton.Variant.SECONDARY);
        open.setPreferredSize(new Dimension(0, 48));
        open.addActionListener(event -> UiUtil.open(item.url()));
        actions.add(open);
        if (repo != null) {
            FlatButton install = new FlatButton("从 GitHub 安装", theme, FlatButton.Variant.PRIMARY);
            install.setPreferredSize(new Dimension(0, 48));
            install.addActionListener(event -> installHandler.install(
                    new GitHubRepoItem(repo.owner(), repo.name(), repo.slug(), item.snippet(160),
                            0, "", repo.htmlUrl(), "", repo), null));
            actions.add(install);
        } else {
            FlatButton thirdParty = new FlatButton("第三方下载工具", theme, FlatButton.Variant.GHOST);
            thirdParty.setPreferredSize(new Dimension(0, 48));
            thirdParty.setToolTipText("打开开源的 WorkshopDL；请自行确认内容授权与安全性");
            thirdParty.addActionListener(event -> UiUtil.open(
                    "https://github.com/imwaitingnow/WorkshopDL/releases/latest"));
            actions.add(thirdParty);
        }
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        detail.add(actions);
        detail.add(Box.createVerticalStrut(12));
        RoundedPanel intro = new RoundedPanel(10, theme.surfaceAlt, theme.border);
        intro.setLayout(new BoxLayout(intro, BoxLayout.Y_AXIS));
        intro.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        SectionTitle introTitle = new SectionTitle("插件介绍", UiUtil.sectionIcon(theme, false));
        introTitle.setIconTextGap(6);
        introTitle.setFont(theme.smallBold);
        introTitle.setTextColor(theme.muted);
        WrapTextView description = new WrapTextView();
        description.setTextContent(displayText(fullSteamDescription(item)));
        description.setFont(theme.sized(theme.body14, 15f));
        description.setTextColor(theme.text);
        description.setAlignmentX(Component.LEFT_ALIGNMENT);
        WrapTextView hint = new WrapTextView();
        hint.setTextContent(repo == null
                ? "Steam 文件由 Steam 客户端下载；没有 Steam 版本时，可查看工坊页面寻找作者提供的其他下载方式。"
                : "这是 Steam 条目，作者在说明中提供了 GitHub 源；安装按钮走 GitHub Release，不会伪装成 Steam 下载。");
        hint.setFont(theme.small);
        hint.setTextColor(theme.muted);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.add(introTitle);
        intro.add(Box.createVerticalStrut(6));
        intro.add(description);
        intro.add(Box.createVerticalStrut(8));
        intro.add(hint);
        detail.add(intro);
        detail.revalidate();
        detail.repaint();
    }

    /** Refresh button: reset the filter, clear cached market data and reload both sources. */
    public void refreshThemeLayout() {
        int savedScrollY = detailScroll != null ? detailScroll.getVerticalScrollBar().getValue() : 0;
        if (detailScroll != null) {
            detailScroll.getVerticalScrollBar().setUnitIncrement(
                    Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3)));
        }
        if (selectedGithub != null) {
            showGithubDetail(selectedGithub, false);
            if (detailScroll != null && savedScrollY > 0) {
                SwingUtilities.invokeLater(() -> {
                    var bar = detailScroll.getVerticalScrollBar();
                    int max = Math.max(0, bar.getMaximum() - bar.getVisibleAmount());
                    bar.setValue(Math.min(max, savedScrollY));
                });
            }
        } else if (selectedSteam != null) {
            showSteamDetail(selectedSteam);
            if (detailScroll != null && savedScrollY > 0) {
                SwingUtilities.invokeLater(() -> {
                    var bar = detailScroll.getVerticalScrollBar();
                    int max = Math.max(0, bar.getMaximum() - bar.getVisibleAmount());
                    bar.setValue(Math.min(max, savedScrollY));
                });
            }
        } else {
            detail.revalidate();
            detail.repaint();
        }
    }

    public void refreshAll() {
        images.clearFailed();
        if (closed.get()) {
            return;
        }
        filter = "ALL";
        category = "ALL";
        all.setVariant(FlatButton.Variant.PRIMARY);
        githubFilter.setVariant(FlatButton.Variant.GHOST);
        steamFilter.setVariant(FlatButton.Variant.GHOST);
        for (int index = 0; index < categoryChips.size(); index++) {
            categoryChips.get(index).setSelectedChip(index == 0);
        }
        selectedGithub = null;
        selectedSteam = null;
        githubItems = List.of();
        steamItems = List.of();
        githubError = null;
        steamError = null;
        if (resultsScroll != null && resultsScroll.getVerticalScrollBar().getValue() > 0) {
            pendingScrollValue = resultsScroll.getVerticalScrollBar().getValue();
            restoreScrollOnRender = true;
        } else {
            restoreScrollOnRender = false;
        }
        search(true);
    }

    private void scrollTop() {
        if (resultsScroll != null) {
            resultsScroll.getVerticalScrollBar().setValue(0);
        }
    }

    private void setFilter(String value) {
        filter = value;
        refreshSortOptions();
        all.setVariant("ALL".equals(value) ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
        githubFilter.setVariant("GITHUB".equals(value) ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
        steamFilter.setVariant("STEAM".equals(value) ? FlatButton.Variant.PRIMARY : FlatButton.Variant.GHOST);
        if (!hasDataFor(value)) {
            search(false);
        } else {
            render();
        }
    }
    private boolean hasDataFor(String value) {
        return switch (value) {
            case "GITHUB" -> !githubItems.isEmpty() || githubError != null;
            case "STEAM" -> !steamItems.isEmpty() || steamError != null;
            default -> (!githubItems.isEmpty() || githubError != null)
                    && (!steamItems.isEmpty() || steamError != null);
        };
    }

    /** Marks the next market tab activation as a fresh load (new window / host reopen). */
    public void requestReloadOnOpen() {
        reloadOnOpen = true;
    }

    public void ensureLoaded() {
        if (closed.get()) {
            return;
        }
        if (reloadOnOpen) {
            reloadOnOpen = false;
            refreshAll();
            return;
        }
        if (!searching && githubItems.isEmpty() && steamItems.isEmpty()
                && githubError == null && steamError == null) {
            search(false);
        }
    }

    public void searchNow(String query) {
        if (query != null) {
            search.setText(query);
        }
        search(false);
    }

    public void showSteam(String query) {
        if (query != null) {
            search.setText(query);
        }
        setFilter("STEAM");
    }

    private void search(boolean force) {
        if (closed.get()) {
            return;
        }
        if (searching && !force) {
            return;
        }
        searching = true;
        searchButton.setEnabled(false);
        status.setText(restoreScrollOnRender ? "正在刷新..." : "正在搜索...");
        if (!restoreScrollOnRender) {
            scrollTop();
            results.removeAll();
            results.add(infoLabel("正在读取 GitHub 与 Steam 的插件数据..."));
            results.revalidate();
            results.repaint();
        }
        String query = search.getText().trim();
        int sequence = ++searchSequence;
        Log.info("市场搜索开始: filter=" + filter + " force=" + force);
        githubPending = !"STEAM".equals(filter);
        steamPending = !"GITHUB".equals(filter);
        if (githubPending) {
            try {
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return github.searchTopic(query, 1);
                    } catch (Throwable failure) {
                        throw new java.util.concurrent.CompletionException(failure);
                    }
                }, pool).whenComplete((items, failure) -> SwingUtilities.invokeLater(() -> {
                    if (closed.get() || sequence != searchSequence) {
                        return;
                    }
                    githubPending = false;
                    if (failure != null) {
                        githubError = failure;
                    } else {
                        githubItems = items == null ? List.of() : items;
                        githubError = null;
                        Log.info("市场 GitHub 搜索: " + query + " -> " + githubItems.size());
                    }
                    completeSource();
                }));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                githubPending = false;
            }
        }
        if (steamPending) {
            try {
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return steam.search(query, 1);
                    } catch (Throwable failure) {
                        throw new java.util.concurrent.CompletionException(failure);
                    }
                }, pool).whenComplete((items, failure) -> SwingUtilities.invokeLater(() -> {
                    if (closed.get() || sequence != searchSequence) {
                        return;
                    }
                    steamPending = false;
                    if (failure != null) {
                        steamError = failure;
                    } else {
                        steamItems = items == null ? List.of() : items;
                        steamError = null;
                        Log.info("市场 Steam 搜索: " + query + " -> " + steamItems.size());
                    }
                    completeSource();
                }));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                steamPending = false;
            }
        }
        if (!githubPending && !steamPending) {
            searching = false;
            searchButton.setEnabled(true);
            render();
        }
    }

    private void completeSource() {
        if (resultsScroll != null) {
            int current = resultsScroll.getVerticalScrollBar().getValue();
            if (current > 0) {
                pendingScrollValue = current;
                restoreScrollOnRender = true;
            }
        }
        if (!githubPending && !steamPending) {
            searching = false;
            searchButton.setEnabled(true);
        }
        render();
        status.revalidate();
    }

    private void render() {
        if (closed.get()) {
            return;
        }
        results.removeAll();
        githubRows.clear();
        steamRows.clear();
        if (!restoreScrollOnRender) {
            scrollTop();
        }
        List<GitHubRepoItem> github = new java.util.ArrayList<>(githubItems.stream()
                .filter(item -> matchesCategory(item.fullName(), item.description()))
                .toList());
        List<SteamItem> steam = new java.util.ArrayList<>(steamItems.stream()
                .filter(item -> matchesCategory(item.title(), item.description()))
                .toList());
        sortGithub(github);
        sortSteam(steam);
        boolean showGithub = !"STEAM".equals(filter);
        boolean showSteam = !"GITHUB".equals(filter);
        if (showGithub && showSteam) {
            status.setText("GitHub " + github.size() + "  |  Steam " + steam.size());
        } else if (showGithub) {
            status.setText("GitHub " + github.size());
        } else {
            status.setText("Steam " + steam.size());
        }
        status.revalidate();

        if (selectedGithub != null && (!showGithub || !github.contains(selectedGithub))) {
            selectedGithub = null;
        }
        if (selectedSteam != null && (!showSteam || !steam.contains(selectedSteam))) {
            selectedSteam = null;
        }
        if (selectedGithub == null && selectedSteam == null) {
            if (showGithub && !github.isEmpty()) {
                selectedGithub = github.get(0);
                showGithubDetail(selectedGithub);
            } else if (showSteam && !steam.isEmpty()) {
                selectedSteam = steam.get(0);
                showSteamDetail(selectedSteam);
            }
        }

        if (restoreScrollOnRender) {
            int value = pendingScrollValue;
            restoreScrollOnRender = false;
            SwingUtilities.invokeLater(() -> {
                if (resultsScroll != null) {
                    resultsScroll.getVerticalScrollBar().setValue(value);
                }
            });
        }
        if (showGithub) {
            results.add(sectionHeader("GitHub 插件", github.size(), SourceBadge.Kind.GITHUB));
            if (githubError != null) {
                results.add(errorCard(toError(githubError)));
            } else if (githubPending && github.isEmpty()) {
                results.add(infoLabel("GitHub 正在加载..."));
            } else if (github.isEmpty()) {
                results.add(infoLabel("GitHub 没有匹配结果。"));
            } else {
                for (GitHubRepoItem item : github) {
                    boolean active = item == selectedGithub;
                    MarketRowPanel row = new MarketRowPanel(theme,
                            images.placeholder(initial(item.name()), theme.accent, 64, 64),
                            item.fullName(),
                            displayText(fullGithubDescription(item)),
                            "评分 " + item.stars() + "  |  更新于 "
                                    + item.updatedAt().replace('T', ' '),
                            "GitHub", theme.accentBlue,
                            () -> selectGithub(item));
                    row.setMoreAction(() -> UiUtil.open(UiUtil.githubReadmeUrl(item.htmlUrl())));
                    row.setMoreTooltip("在 GitHub 网页中查看 README");
                    row.setSelectedRow(active);
                    githubRows.put(item, row);
                    images.loadOriginal(item.avatarUrl(), 64, 64,
                            loaded -> row.setAvatar(loaded));
                    row.setAlignmentX(Component.LEFT_ALIGNMENT);
                    results.add(row);
                }
            }
        }
        if (showSteam) {
            results.add(sectionHeader("Steam 创意工坊", steam.size(), SourceBadge.Kind.STEAM));
            results.add(infoLabel("Steam 内容由 Steam 客户端订阅和下载；作者提供 GitHub 源时可直接安装。"));
            if (steamError != null) {
                results.add(errorCard(toError(steamError)));
            } else if (steamPending && steam.isEmpty()) {
                results.add(infoLabel("Steam 正在加载..."));
            } else if (steam.isEmpty()) {
                results.add(infoLabel("Steam 没有匹配结果。"));
            } else {
                for (SteamItem item : steam) {
                    boolean active = item == selectedSteam;
                    MarketRowPanel row = new MarketRowPanel(theme,
                            images.placeholder(initial(item.title()), steamColor(), 64, 64),
                            item.title(),
                            displayText(fullSteamDescription(item)),
                            item.subscriptionsText() + "  |  更新于 " + item.updatedText(),
                            "Steam", steamColor(),
                            () -> selectSteam(item));
                    RepoStore.GitHubRepo steamRepo = item.githubRepo();
                    if (steamRepo != null) {
                        row.setMoreAction(() -> UiUtil.open(UiUtil.githubReadmeUrl(steamRepo.htmlUrl())));
                        row.setMoreTooltip("在 GitHub 网页中查看 README");
                    } else {
                        row.setMoreAction(() -> UiUtil.open(item.url()));
                        row.setMoreTooltip("在 Steam 打开页面");
                    }
                    row.setSelectedRow(active);
                    steamRows.put(item, row);
                    images.loadOriginal(steamPreview(item.previewUrl()), 64, 64,
                            loaded -> row.setAvatar(loaded));
                    row.setAlignmentX(Component.LEFT_ALIGNMENT);
                    results.add(row);
                }
            }
        }
        if (github.isEmpty() && steam.isEmpty() && githubError == null && steamError == null
                && !githubPending && !steamPending) {
            results.add(emptyState("没有找到匹配的插件", "试试更短的关键词，或切换来源/分类筛选。"));
        }
        results.add(Box.createVerticalGlue());
        results.revalidate();
        results.repaint();
    }

    private JPanel sectionHeader(String title, int count, SourceBadge.Kind kind) {
        JPanel row = new JPanel();
        row.setOpaque(false);
        row.setLayout(new javax.swing.BoxLayout(row, javax.swing.BoxLayout.X_AXIS));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
        SourceBadge badge = new SourceBadge(kind, title, theme);
        JLabel countLabel = new JLabel(count + " 个");
        countLabel.setFont(theme.smallBold);
        countLabel.setForeground(theme.muted);
        countLabel.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        badge.setAlignmentY(Component.CENTER_ALIGNMENT);
        countLabel.setAlignmentY(Component.CENTER_ALIGNMENT);
        row.add(badge);
        row.add(Box.createHorizontalStrut(8));
        row.add(countLabel);
        return row;
    }

    private JPanel githubCard(GitHubRepoItem item) {
        RoundedPanel card = new RoundedPanel(12, theme.surface, theme.border);
        card.setLayout(new BorderLayout(12, 0));
        card.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));
        card.setPreferredSize(new Dimension(430, 112));
        card.setMinimumSize(new Dimension(0, 0));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        card.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                selectGithub(item);
            }
        });

        JLabel image = new JLabel(images.placeholder(initial(item.name()), theme.accent, 64, 64));
        images.loadOriginal(item.avatarUrl(), 64, 64,
                loaded -> image.setIcon(UiUtil.scaledRoundedIcon(loaded, 64, UiSpec.avatarRadius(64))));
        image.setPreferredSize(new Dimension(64, 64));
        image.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        image.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                selectGithub(item);
            }
        });
        card.add(image, BorderLayout.WEST);

        JPanel center = new JPanel();
        center.setOpaque(false);
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("<html><b>" + UiUtil.escapeHtml(item.fullName()) + "</b></html>");
        title.setFont(theme.sized(theme.bodyBold, 15f));
        title.setForeground(theme.text);
        JLabel description = new JLabel("<html><div style='width:280px'>"
                + UiUtil.html(displayText(fullGithubDescription(item))) + "</div></html>");
        description.setFont(theme.small);
        description.setForeground(theme.muted);
        JLabel meta = new JLabel("评分 " + item.stars() + " | 更新于 "
                + item.updatedAt().replace('T', ' '));
        meta.setFont(theme.small);
        meta.setForeground(theme.muted);
        center.add(title);
        center.add(Box.createVerticalStrut(3));
        center.add(description);
        center.add(Box.createVerticalStrut(3));
        center.add(meta);
        card.add(center, BorderLayout.CENTER);

        JPanel right = new JPanel();
        right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        SourceBadge badge = new SourceBadge(SourceBadge.Kind.GITHUB, "GitHub", theme);
        badge.setAlignmentX(Component.RIGHT_ALIGNMENT);
        JLabel more = new JLabel("更多  >");
        more.setFont(theme.smallBold);
        more.setForeground(theme.muted);
        more.setAlignmentX(Component.RIGHT_ALIGNMENT);
        right.add(badge);
        right.add(Box.createVerticalStrut(10));
        right.add(more);
        card.add(right, BorderLayout.EAST);
        if (item.equals(selectedGithub)) {
            card.setFill(theme.selection);
            card.setStroke(theme.alpha(theme.accent, 150));
        }
        hoverCard(card, () -> item.equals(selectedGithub));
        return card;
    }

    private JPanel steamCard(SteamItem item) {
        RoundedPanel card = new RoundedPanel(12, theme.surface, theme.border);
        card.setLayout(new BorderLayout(12, 0));
        card.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));
        card.setPreferredSize(new Dimension(430, 112));
        card.setMinimumSize(new Dimension(0, 0));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        card.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                selectSteam(item);
            }
        });

        JLabel image = new JLabel(images.placeholder(initial(item.title()), steamColor(), 64, 64));
        images.loadOriginal(steamPreview(item.previewUrl()), 64, 64,
                loaded -> image.setIcon(UiUtil.scaledRoundedIcon(loaded, 64, UiSpec.avatarRadius(64))));
        image.setPreferredSize(new Dimension(64, 64));
        image.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        image.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                selectSteam(item);
            }
        });
        card.add(image, BorderLayout.WEST);

        JPanel center = new JPanel();
        center.setOpaque(false);
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("<html><b>" + UiUtil.escapeHtml(item.title()) + "</b></html>");
        title.setFont(theme.sized(theme.bodyBold, 15f));
        title.setForeground(theme.text);
        JLabel description = new JLabel("<html><div style='width:280px'>"
                + UiUtil.html(displayText(fullSteamDescription(item))) + "</div></html>");
        description.setFont(theme.small);
        description.setForeground(theme.muted);
        JLabel meta = new JLabel(item.subscriptionsText() + " | 更新于 " + item.updatedText());
        meta.setFont(theme.small);
        meta.setForeground(theme.muted);
        center.add(title);
        center.add(Box.createVerticalStrut(4));
        center.add(description);
        center.add(Box.createVerticalStrut(4));
        center.add(meta);
        card.add(center, BorderLayout.CENTER);

        JPanel right = new JPanel();
        right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        SourceBadge badge = new SourceBadge(SourceBadge.Kind.STEAM, "Steam", theme);
        badge.setAlignmentX(Component.RIGHT_ALIGNMENT);
        JLabel more = new JLabel("更多  >");
        more.setFont(theme.smallBold);
        more.setForeground(theme.muted);
        more.setAlignmentX(Component.RIGHT_ALIGNMENT);
        right.add(badge);
        right.add(Box.createVerticalStrut(10));
        right.add(more);
        card.add(right, BorderLayout.EAST);
        if (item.equals(selectedSteam)) {
            card.setFill(theme.selection);
            card.setStroke(theme.alpha(theme.accent, 150));
        }
        hoverCard(card, () -> item.equals(selectedSteam));
        return card;
    }

    private void hoverCard(RoundedPanel card, java.util.function.BooleanSupplier selected) {
        card.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                if (!selected.getAsBoolean()) {
                    card.setFill(theme.mix(theme.surface, theme.accent, 0.035));
                }
            }

            @Override
            public void mouseExited(MouseEvent event) {
                if (!selected.getAsBoolean()) {
                    card.setFill(theme.surface);
                }
            }
        });
    }

    private String fullGithubDescription(GitHubRepoItem item) {
        return item.description() == null || item.description().isBlank()
                ? "作者没有填写仓库简介。" : item.description();
    }

    private String fullSteamDescription(SteamItem item) {
        return item.description() == null || item.description().isBlank()
                ? "作者没有填写工坊简介。" : item.description();
    }

    private ModRow installedRow(GitHubRepoItem item) {
        String fullName = item.fullName().toLowerCase(Locale.ROOT);
        for (ModRow row : service.rows()) {
            String raw = row.repoUrl == null || row.repoUrl.isBlank()
                    ? row.mod.repoCandidate() : row.repoUrl;
            RepoStore.GitHubRepo repo = RepoStore.normalize(raw);
            if (repo != null && repo.slug().equalsIgnoreCase(fullName)) {
                return row;
            }
        }
        return null;
    }

    private boolean isInstalled(GitHubRepoItem item) {
        return installedRow(item) != null;
    }

    private boolean canUpdate(ModRow installed) {
        if (installed == null || installed.status != ModRow.Status.UPDATE_AVAILABLE
                || installed.release == null || installed.release.version() == null) {
            return false;
        }
        Version current = installed.mod.parsedVersion();
        return current != null && installed.release.version().compareTo(current) > 0;
    }

    /** Updates install/update button state in-place without rebuilding or resetting README scroll. */
    public void installedStateChanged() {
        if (selectedGithub != null && githubInstallButton != null) {
            ModRow installed = installedRow(selectedGithub);
            boolean canUpdate = canUpdate(installed);
            githubInstallButton.setText(installed == null ? "安装" : canUpdate ? "更新" : "已安装");
            githubInstallButton.setPrimaryEnabled(installed == null || canUpdate);
            return;
        }
        if (selectedSteam != null) {
            showSteamDetail(selectedSteam);
        }
    }

    private String initial(String value) {
        return value == null || value.isBlank() ? "P" : value.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private String displayText(String text) {
        return text == null ? "" : text.replaceAll("<[^>]+>", " ").replaceAll("https?://\\S+", "链接");
    }

    private String steamPreview(String url) {
        if (url == null || url.isBlank() || !url.contains("images.steamusercontent.com")) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?")
                + "imw=184&imh=184&ima=fit&impolicy=Letterbox";
    }

    private Color steamColor() {
        return theme.dark ? new Color(0x66, 0x9C, 0xFF) : new Color(0x1B, 0x28, 0x38);
    }

    private JPanel infoLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(theme.small);
        label.setForeground(theme.muted);
        label.setBorder(BorderFactory.createEmptyBorder(4, 4, 8, 4));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.setAlignmentX(Component.LEFT_ALIGNMENT);
        wrapper.add(label, BorderLayout.WEST);
        return wrapper;
    }

    private JPanel emptyState(String title, String subtitle) {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(40, 20, 20, 20));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel head = new JLabel(title);
        head.setFont(theme.sized(theme.title, 17f));
        head.setForeground(theme.text);
        JLabel sub = new JLabel(subtitle);
        sub.setFont(theme.small);
        sub.setForeground(theme.muted);
        panel.add(head);
        panel.add(Box.createVerticalStrut(5));
        panel.add(sub);
        return panel;
    }

    private JPanel errorCard(UpdateError error) {
        RoundedPanel panel = new RoundedPanel(10, theme.alpha(theme.danger, 20), theme.alpha(theme.danger, 80));
        panel.setLayout(new BorderLayout(8, 4));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel code = new JLabel(error.code());
        code.setFont(theme.smallBold);
        code.setForeground(theme.danger);
        JLabel message = new JLabel("<html><div style='width:640px'><b>"
                + UiUtil.escapeHtml(error.userMessage()) + "</b><br>"
                + UiUtil.escapeHtml(error.suggestion()) + "</div></html>");
        message.setFont(theme.small);
        message.setForeground(theme.text);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(code);
        text.add(message);
        panel.add(text, BorderLayout.CENTER);
        return panel;
    }

    private UpdateError toError(Throwable failure) {
        Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                ? failure.getCause() : failure;
        return cause instanceof UpdateError error ? error
                : UpdateError.of("MARKET-SEARCH", "搜索失败: " + cause.getMessage(),
                "检查网络/代理，或稍后重试。", cause);
    }

    public void close() {
        if (closed.compareAndSet(false, true)) {
            for (ReadmeReaderWindow reader : openReaders.values()) {
                if (reader != null && reader.isDisplayable()) {
                    SwingUtilities.invokeLater(reader::dispose);
                }
            }
            openReaders.clear();
            if (readmePreviewView != null) {
                readmePreviewView.clear();
            }
            pool.shutdownNow();
            if (ownsImages && images != null) {
                images.close();
            }
        }
    }

    private record MarketResult(List<GitHubRepoItem> github, List<SteamItem> steam,
                                Throwable githubError, Throwable steamError) {
    }

    /** Small helper so cards can use the active theme before the parent is built. */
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
}

