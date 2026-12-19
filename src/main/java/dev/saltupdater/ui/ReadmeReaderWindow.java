package dev.saltupdater.ui;

import dev.saltupdater.core.ProxySupport;
import dev.saltupdater.core.Settings;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dedicated large-format README reader window with auto-generated left TOC,
 * bidirectional scroll-spy synchronization, centered max-width Markdown view,
 * and quick return/top/GitHub actions.
 */
public final class ReadmeReaderWindow extends JFrame {
    private static final int MAX_CONTENT_WIDTH = 820;

    private final Window owner;
    private final Theme theme;
    private final Settings settings;
    private final String pluginName;
    private final String repoHtmlUrl;
    private final MarkdownView markdownView;
    private final JScrollPane contentScroll;
    private final SmoothScrollController smoothScroll;
    private final JPanel tocListPanel;
    private final JScrollPane tocScroll;
    private final RoundedPanel tocCard;
    private final FlatButton backToTopBtn;
    private final JLabel footerInfo;
    private FlatButton backButton;
    private JLabel headerTitleLabel;
    private final Map<String, TocItemButton> tocButtons = new LinkedHashMap<>();
    private final List<MarkdownView.HeadingAnchor> anchors = new ArrayList<>();
    private final Deque<DocEntry> docHistory = new ArrayDeque<>();
    private final AtomicInteger docLoadSeq = new AtomicInteger();
    private MarkdownDocument currentDoc;
    private String currentDocPath = "README.md";
    private String currentWebUrl;
    private String activeAnchorId = "";
    private boolean programmaticScroll;
    private Timer copyResetTimer;

    private record DocEntry(String docPath, String webUrl, MarkdownDocument document, int scrollY) {
    }

    public ReadmeReaderWindow(Window owner, Theme theme, ImageCache images,
                              String pluginName, String repoFullName, String repoHtmlUrl,
                              MarkdownDocument document) {
        this(owner, theme, images, null, pluginName, repoFullName, repoHtmlUrl, document);
    }

    public ReadmeReaderWindow(Window owner, Theme theme, ImageCache images, Settings settings,
                              String pluginName, String repoFullName, String repoHtmlUrl,
                              MarkdownDocument document) {
        super(pluginName + " — README");
        this.owner = owner;
        this.theme = theme;
        this.settings = settings;
        this.pluginName = (pluginName == null || pluginName.isBlank()) ? "插件" : pluginName;
        this.repoHtmlUrl = repoHtmlUrl == null ? "" : repoHtmlUrl;
        this.currentWebUrl = UiUtil.githubReadmeUrl(this.repoHtmlUrl);

        setUndecorated(true);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        AppWindowIcon.apply(this, theme);

        BackdropPanel root = new BackdropPanel(theme);
        root.setLayout(new BorderLayout());
        root.setBorder(BorderFactory.createLineBorder(theme.border, 1));
        setContentPane(root);

        JPanel chrome = new JPanel(new BorderLayout());
        chrome.setOpaque(false);
        chrome.add(new WindowTitleBar(this, theme), BorderLayout.NORTH);
        chrome.add(buildTopToolbar(pluginName, repoFullName, repoHtmlUrl), BorderLayout.SOUTH);
        root.add(chrome, BorderLayout.NORTH);

        // Shared MarkdownView in full-document mode.
        this.markdownView = new MarkdownView(theme, images, false);
        this.markdownView.setAnchorClickHandler(this::scrollToAnchor);
        this.markdownView.setRepoDocClickHandler(this::openRepoDoc);
        this.markdownView.setOnContentRebuilt(this::refreshTocAfterThemeRebuild);

        // Centered max-width reading canvas inside a single vertical JScrollPane.
        ScrollablePanel readingCanvas = new ScrollablePanel(new BorderLayout(), true) {
            @Override
            public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
                return Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3));
            }
        };
        readingCanvas.setOpaque(true);
        readingCanvas.setBackground(theme.surfaceStrong);
        readingCanvas.setBorder(BorderFactory.createEmptyBorder(20, 28, 28, 28));

        JPanel centerHolder = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getPreferredSize() {
                Dimension pref = markdownView.getPreferredSize();
                int parentW = readingCanvas.getWidth() - 56;
                int targetW = parentW > 0 ? Math.min(MAX_CONTENT_WIDTH, parentW) : MAX_CONTENT_WIDTH;
                return new Dimension(Math.max(320, targetW), pref.height);
            }
        };
        centerHolder.setOpaque(false);
        centerHolder.add(markdownView, BorderLayout.CENTER);

        JPanel horizontalCenter = new JPanel(new java.awt.GridBagLayout());
        horizontalCenter.setOpaque(false);
        java.awt.GridBagConstraints gbc = new java.awt.GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.weightx = 1.0;
        gbc.weighty = 1.0;
        gbc.anchor = java.awt.GridBagConstraints.NORTH;
        gbc.fill = java.awt.GridBagConstraints.HORIZONTAL;
        // Wrap centerHolder so it stays centered when viewport > MAX_CONTENT_WIDTH.
        JPanel widthLimiter = new JPanel(new BorderLayout()) {
            @Override
            public void doLayout() {
                int avail = getWidth();
                int w = Math.min(MAX_CONTENT_WIDTH, avail);
                int x = Math.max(0, (avail - w) / 2);
                markdownView.setBounds(x, 0, w, Math.max(getHeight(), markdownView.getPreferredSize().height));
            }

            @Override
            public Dimension getPreferredSize() {
                int avail = readingCanvas.getWidth() > 0 ? readingCanvas.getWidth() - 56 : MAX_CONTENT_WIDTH;
                int w = Math.max(320, Math.min(MAX_CONTENT_WIDTH, avail));
                markdownView.setSize(w, Math.max(1, markdownView.getHeight()));
                Dimension pref = markdownView.getPreferredSize();
                return new Dimension(w, pref.height);
            }
        };
        widthLimiter.setOpaque(false);
        widthLimiter.add(markdownView);
        readingCanvas.add(widthLimiter, BorderLayout.CENTER);

        contentScroll = new JScrollPane(readingCanvas,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        ModernScrollBarUI.apply(contentScroll, theme);
        contentScroll.getViewport().setOpaque(true);
        contentScroll.getViewport().setBackground(theme.surfaceStrong);
        contentScroll.getViewport().setScrollMode(JViewport.BLIT_SCROLL_MODE);
        contentScroll.getVerticalScrollBar().setUnitIncrement(32);
        this.smoothScroll = SmoothScrollController.install(contentScroll, SmoothScrollController.Profile.READER);

        RoundedPanel contentCard = new RoundedPanel(20, theme.surfaceStrong, theme.border);
        contentCard.setLayout(new BorderLayout());
        contentCard.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        contentCard.add(contentScroll, BorderLayout.CENTER);

        // Left TOC sidebar.
        tocListPanel = new ScrollablePanel();
        tocListPanel.setOpaque(true);
        tocListPanel.setBackground(theme.surface);
        tocListPanel.setLayout(new BoxLayout(tocListPanel, BoxLayout.Y_AXIS));
        tocListPanel.setBorder(BorderFactory.createEmptyBorder(4, 4, 8, 4));

        tocScroll = new JScrollPane(tocListPanel,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        ModernScrollBarUI.apply(tocScroll, theme);
        tocScroll.getViewport().setOpaque(true);
        tocScroll.getViewport().setBackground(theme.surface);
        tocScroll.getViewport().setScrollMode(JViewport.BLIT_SCROLL_MODE);
        tocScroll.getVerticalScrollBar().setUnitIncrement(24);
        SmoothScrollController.install(tocScroll, SmoothScrollController.Profile.LIST);

        JLabel tocTitle = new JLabel("章节目录");
        tocTitle.setFont(theme.smallBold);
        tocTitle.setForeground(theme.textFaint);
        tocTitle.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        tocCard = new RoundedPanel(20, theme.surface, theme.border);
        tocCard.setLayout(new BorderLayout(0, 4));
        tocCard.setBorder(BorderFactory.createEmptyBorder(14, 10, 12, 10));
        tocCard.setPreferredSize(new Dimension(248, 0));
        tocCard.add(tocTitle, BorderLayout.NORTH);
        tocCard.add(tocScroll, BorderLayout.CENTER);

        JPanel body = new JPanel(new BorderLayout(14, 0));
        body.setOpaque(false);
        body.setBorder(BorderFactory.createEmptyBorder(10, 18, 10, 18));
        body.add(tocCard, BorderLayout.WEST);
        body.add(contentCard, BorderLayout.CENTER);
        root.add(body, BorderLayout.CENTER);

        // Bottom bar: status + Back to Top button.
        JPanel footer = new JPanel(new BorderLayout(12, 0));
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createEmptyBorder(2, 22, 12, 22));
        footerInfo = new JLabel("");
        footerInfo.setFont(theme.small);
        footerInfo.setForeground(theme.textFaint);
        footer.add(footerInfo, BorderLayout.WEST);

        backToTopBtn = new FlatButton("回到顶部", theme, FlatButton.Variant.SECONDARY);
        backToTopBtn.setFont(theme.small);
        backToTopBtn.setPreferredSize(new Dimension(88, 30));
        backToTopBtn.setEnabled(false);
        backToTopBtn.addActionListener(e -> scrollToTop());
        footer.add(backToTopBtn, BorderLayout.EAST);
        root.add(footer, BorderLayout.SOUTH);

        // Resize edge support matching UpdateCenterWindow.
        WindowEdgeResizer.install(this);

        // ESC closes the reader window.
        getRootPane().registerKeyboardAction(
                e -> closeAndReturn(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        // Scroll-spy listener.
        contentScroll.getVerticalScrollBar().addAdjustmentListener(e -> {
            int y = contentScroll.getVerticalScrollBar().getValue();
            backToTopBtn.setEnabled(y > 60);
            if (!programmaticScroll) {
                syncTocWithScroll(y);
            }
        });

        // Re-layout centered column on viewport resize without losing scroll position.
        contentScroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                widthLimiter.revalidate();
                readingCanvas.revalidate();
            }
        });

        setDocument(document, repoHtmlUrl);

        Rectangle bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int w = Math.min(1140, Math.max(820, (int) (bounds.width * 0.84)));
        int h = Math.min(780, Math.max(580, (int) (bounds.height * 0.84)));
        setMinimumSize(new Dimension(760, 520));
        setSize(w, h);
        setLocationRelativeTo(owner);
    }

    private JPanel buildTopToolbar(String pluginName, String repoFullName, String repoHtmlUrl) {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setOpaque(false);
        bar.setBorder(BorderFactory.createEmptyBorder(4, 18, 8, 18));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        backButton = new FlatButton("← 返回", theme, FlatButton.Variant.SECONDARY);
        backButton.setPreferredSize(new Dimension(96, 34));
        backButton.addActionListener(e -> handleBackAction());
        left.add(backButton);

        JPanel titleStack = new JPanel();
        titleStack.setOpaque(false);
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        headerTitleLabel = new JLabel(this.pluginName + "  ·  README");
        headerTitleLabel.setFont(theme.sized(theme.bodyBold, 16f));
        headerTitleLabel.setForeground(theme.text);
        titleStack.add(headerTitleLabel);
        if (repoFullName != null && !repoFullName.isBlank()) {
            JLabel sub = new JLabel(repoFullName);
            sub.setFont(theme.small);
            sub.setForeground(theme.muted);
            titleStack.add(sub);
        }
        left.add(titleStack);
        bar.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        String readmeUrl = UiUtil.githubReadmeUrl(repoHtmlUrl);
        if (MarkdownDocument.isSafeExternalUri(readmeUrl)) {
            FlatButton copyUrl = new FlatButton("复制链接", theme, FlatButton.Variant.GHOST);
            copyUrl.setPreferredSize(new Dimension(84, 34));
            copyUrl.addActionListener(e -> {
                try {
                    String target = (currentWebUrl != null && !currentWebUrl.isBlank()) ? currentWebUrl : readmeUrl;
                    Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(target), null);
                    copyUrl.setText("已复制");
                    if (copyResetTimer != null) {
                        copyResetTimer.stop();
                    }
                    copyResetTimer = new Timer(1400, ev -> copyUrl.setText("复制链接"));
                    copyResetTimer.setRepeats(false);
                    copyResetTimer.start();
                } catch (Exception ignored) {
                    // Ignore clipboard errors.
                }
            });
            right.add(copyUrl);

            FlatButton openGh = new FlatButton("在 GitHub 打开", theme, FlatButton.Variant.PRIMARY);
            openGh.setPreferredSize(new Dimension(122, 34));
            openGh.addActionListener(e -> {
                String target = (currentWebUrl != null && !currentWebUrl.isBlank()) ? currentWebUrl : readmeUrl;
                if (MarkdownDocument.isSafeExternalUri(target)) {
                    UiUtil.open(target);
                }
            });
            right.add(openGh);
        }
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    public void setDocument(MarkdownDocument document, String repoHtmlUrl) {
        this.currentDoc = document;
        this.currentDocPath = "README.md";
        this.currentWebUrl = UiUtil.githubReadmeUrl(repoHtmlUrl);
        markdownView.setCurrentDocPath(this.currentDocPath);
        markdownView.setDocument(document, repoHtmlUrl);
        anchors.clear();
        anchors.addAll(markdownView.headingAnchors());
        rebuildToc();
        updateHeaderForCurrentDoc();
        footerInfo.setText(anchors.isEmpty()
                ? "完整 README 阅读模式"
                : "共 " + anchors.size() + " 个章节 · 点击左侧目录可快速跳转");
        smoothScroll.jumpTo(0);
        if (!anchors.isEmpty()) {
            setActiveAnchor(anchors.get(0).heading().anchorId());
        }
    }

    /** Loads and displays a relative Markdown document from the same GitHub repository in-app. */
    public void openRepoDoc(MarkdownDocument.RepoDocTarget target) {
        if (target == null) {
            return;
        }
        int seq = docLoadSeq.incrementAndGet();
        if (currentDoc != null) {
            int savedY = contentScroll.getVerticalScrollBar().getValue();
            docHistory.push(new DocEntry(currentDocPath, currentWebUrl, currentDoc, savedY));
        }
        currentDocPath = target.path();
        currentWebUrl = target.webUrl();
        markdownView.setCurrentDocPath(currentDocPath);
        markdownView.setStatusMessage("正在加载仓库文档：" + target.path() + " ...");
        anchors.clear();
        rebuildToc();
        updateHeaderForCurrentDoc();
        footerInfo.setText("正在加载 " + target.path() + "...");

        CompletableFuture.supplyAsync(() -> fetchRawMarkdown(target.rawUrl())).whenComplete((text, err) ->
                SwingUtilities.invokeLater(() -> {
                    if (!isDisplayable() || seq != docLoadSeq.get()) {
                        return;
                    }
                    if (text == null || text.isBlank()) {
                        currentDoc = MarkdownDocument.parse(
                                "## 无法加载文档：" + target.path() + "\n\n"
                                        + "未能读取该仓库内的 Markdown 文档（可能文件不存在、分支名不同或网络受限）。\n\n"
                                        + "可点击右上角「在 GitHub 打开」在浏览器查看，或点击左上角返回原 README。");
                    } else {
                        currentDoc = MarkdownDocument.parse(text);
                    }
                    markdownView.setDocument(currentDoc, repoHtmlUrl);
                    anchors.clear();
                    anchors.addAll(markdownView.headingAnchors());
                    rebuildToc();
                    footerInfo.setText(anchors.isEmpty()
                            ? target.path()
                            : target.path() + " · 共 " + anchors.size() + " 个章节");
                    SwingUtilities.invokeLater(() -> {
                        if (target.anchor() != null && !target.anchor().isBlank()) {
                            scrollToAnchor(target.anchor());
                        } else {
                            scrollToTop();
                        }
                    });
                }));
    }

    private String fetchRawMarkdown(String rawUrl) {
        if (!MarkdownDocument.isSafeExternalUri(rawUrl)) {
            return "";
        }
        try {
            String current = URI.create(rawUrl.trim().replace(" ", "%20")).toASCIIString();
            Proxy proxy = settings != null ? ProxySupport.resolve(settings.proxy) : null;
            for (int redirect = 0; redirect < 5; redirect++) {
                URLConnection opened = proxy == null
                        ? URI.create(current).toURL().openConnection()
                        : URI.create(current).toURL().openConnection(proxy);
                if (!(opened instanceof HttpURLConnection http)) {
                    return "";
                }
                http.setConnectTimeout(10_000);
                http.setReadTimeout(15_000);
                http.setInstanceFollowRedirects(false);
                http.setRequestProperty("User-Agent", "salt-updater");
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String loc = http.getHeaderField("Location");
                        if (loc == null || loc.isBlank()) {
                            return "";
                        }
                        current = URI.create(current).resolve(loc).toASCIIString();
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        return "";
                    }
                    try (InputStream in = http.getInputStream()) {
                        return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                } finally {
                    http.disconnect();
                }
            }
        } catch (Exception ignored) {
            return "";
        }
        return "";
    }

    private void updateHeaderForCurrentDoc() {
        if (headerTitleLabel != null) {
            String label = "README.md".equalsIgnoreCase(currentDocPath) ? "README" : currentDocPath;
            headerTitleLabel.setText(pluginName + "  ·  " + label);
        }
        if (backButton != null) {
            backButton.setText(docHistory.isEmpty() ? "← 返回" : "← 上一页");
        }
    }

    private void handleBackAction() {
        if (!docHistory.isEmpty()) {
            docLoadSeq.incrementAndGet();
            DocEntry prev = docHistory.pop();
            currentDoc = prev.document();
            currentDocPath = prev.docPath();
            currentWebUrl = prev.webUrl();
            markdownView.setCurrentDocPath(currentDocPath);
            markdownView.setDocument(currentDoc, repoHtmlUrl);
            anchors.clear();
            anchors.addAll(markdownView.headingAnchors());
            rebuildToc();
            updateHeaderForCurrentDoc();
            footerInfo.setText(anchors.isEmpty()
                    ? "完整 README 阅读模式"
                    : "共 " + anchors.size() + " 个章节 · 点击左侧目录可快速跳转");
            int savedY = prev.scrollY();
            SwingUtilities.invokeLater(() -> {
                smoothScroll.jumpTo(savedY);
                syncTocWithScroll(contentScroll.getVerticalScrollBar().getValue());
            });
            return;
        }
        closeAndReturn();
    }

    private void rebuildToc() {
        tocButtons.clear();
        tocListPanel.removeAll();
        if (anchors.isEmpty()) {
            tocCard.setVisible(false);
            return;
        }
        tocCard.setVisible(true);
        int minLevel = 6;
        for (MarkdownView.HeadingAnchor anchor : anchors) {
            minLevel = Math.min(minLevel, anchor.heading().level());
        }
        for (int i = 0; i < anchors.size(); i++) {
            MarkdownView.HeadingAnchor anchor = anchors.get(i);
            int indent = Math.max(0, anchor.heading().level() - minLevel);
            Font rowFont = indent == 0 ? theme.smallBold : theme.small;
            String tocTitle = sanitizeTocTitle(anchor.heading().plainText(), rowFont);
            TocItemButton btn = new TocItemButton(tocTitle, indent);
            btn.addActionListener(e -> scrollToAnchor(anchor.heading().anchorId()));
            tocButtons.put(anchor.heading().anchorId(), btn);
            tocListPanel.add(btn);
            if (i < anchors.size() - 1) {
                tocListPanel.add(Box.createVerticalStrut(3));
            }
        }
        if (!anchors.isEmpty()) {
            setActiveAnchor(anchors.get(0).heading().anchorId());
        }
        tocListPanel.revalidate();
        tocListPanel.repaint();
    }

    public void scrollToAnchor(String anchorId) {
        if (anchorId == null || anchorId.isBlank()) {
            return;
        }
        JComponent target = markdownView.headingComponent(anchorId);
        if (target == null) {
            // Try slugified match for GitHub-style #heading-links.
            String slug = MarkdownDocument.slugify(anchorId);
            target = markdownView.headingComponent(slug);
            if (target != null) {
                anchorId = slug;
            }
        }
        if (target == null) {
            return;
        }
        Point pt = SwingUtilities.convertPoint(target, 0, 0, (Component) contentScroll.getViewport().getView());
        int targetY = Math.max(0, pt.y - 12);
        programmaticScroll = true;
        setActiveAnchor(anchorId);
        JScrollBar vBar = contentScroll.getVerticalScrollBar();
        int clamped = Math.min(Math.max(0, vBar.getMaximum() - vBar.getVisibleAmount()), targetY);
        smoothScroll.animateTo(clamped, () -> programmaticScroll = false);
    }

    private void syncTocWithScroll(int scrollY) {
        if (anchors.isEmpty()) {
            return;
        }
        Component view = contentScroll.getViewport().getView();
        String current = anchors.get(0).heading().anchorId();
        int threshold = scrollY + 42;
        for (MarkdownView.HeadingAnchor anchor : anchors) {
            Point pt = SwingUtilities.convertPoint(anchor.component(), 0, 0, view);
            if (pt.y <= threshold) {
                current = anchor.heading().anchorId();
            } else {
                break;
            }
        }
        setActiveAnchor(current);
    }

    private void setActiveAnchor(String anchorId) {
        if (anchorId == null || anchorId.equals(activeAnchorId)) {
            return;
        }
        activeAnchorId = anchorId;
        for (Map.Entry<String, TocItemButton> entry : tocButtons.entrySet()) {
            boolean active = entry.getKey().equals(anchorId);
            entry.getValue().setActive(active);
            if (active) {
                tocListPanel.scrollRectToVisible(entry.getValue().getBounds());
            }
        }
    }

    private void scrollToTop() {
        programmaticScroll = true;
        if (!anchors.isEmpty()) {
            setActiveAnchor(anchors.get(0).heading().anchorId());
        }
        smoothScroll.animateTo(0, () -> programmaticScroll = false);
    }

    private void refreshTocAfterThemeRebuild() {
        int savedY = contentScroll.getVerticalScrollBar().getValue();
        anchors.clear();
        anchors.addAll(markdownView.headingAnchors());
        rebuildToc();
        SwingUtilities.invokeLater(() -> {
            smoothScroll.jumpTo(savedY);
            syncTocWithScroll(contentScroll.getVerticalScrollBar().getValue());
        });
    }

    @Override
    public void dispose() {
        smoothScroll.dispose();
        SmoothScrollController tocCtrl = SmoothScrollController.get(tocScroll);
        if (tocCtrl != null) {
            tocCtrl.dispose();
        }
        if (copyResetTimer != null) {
            copyResetTimer.stop();
            copyResetTimer = null;
        }
        anchors.clear();
        tocButtons.clear();
        markdownView.clear();
        super.dispose();
    }

    private void closeAndReturn() {
        dispose();
        if (owner != null && owner.isDisplayable()) {
            owner.toFront();
        }
    }

    /**
     * Strips decorative Emoji / pictographs and any code points not displayable
     * by the TOC UI font so Swing never renders missing-glyph tofu boxes (▢)
     * in the sidebar table of contents.
     */
    static String sanitizeTocTitle(String rawTitle, Font font) {
        if (rawTitle == null || rawTitle.isBlank()) {
            return "章节";
        }
        StringBuilder sb = new StringBuilder(rawTitle.length());
        for (int i = 0; i < rawTitle.length(); ) {
            int cp = rawTitle.codePointAt(i);
            i += Character.charCount(cp);
            if (isDecorativeTocSymbol(cp)) {
                continue;
            }
            if (!Character.isWhitespace(cp) && font != null && !font.canDisplay(cp)) {
                continue;
            }
            sb.appendCodePoint(cp);
        }
        String cleaned = sb.toString().replaceAll("\\s+", " ").trim();
        return cleaned.isEmpty() ? "章节" : cleaned;
    }

    private static boolean isDecorativeTocSymbol(int cp) {
        if (cp == 0xFE0E || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3) {
            return true;
        }
        // Supplementary pictographs, emoticons, symbols, flags (e.g. 📦 U+1F4E6, 📖 U+1F4D6, 📄 U+1F4C4).
        if (cp >= 0x1F000 && cp <= 0x1FAFF) {
            return true;
        }
        // Dingbats & misc symbols commonly used as heading emojis (e.g. ✨ U+2728, ⚙ U+2699).
        if (cp >= 0x2600 && cp <= 0x27BF) {
            return true;
        }
        // Replacement character / Private Use Area / Object Replacement Character.
        return cp == 0xFFFD || cp == 0xFFFC || (cp >= 0xE000 && cp <= 0xF8FF);
    }

    /**
     * Full-width leaf JButton for a TOC entry. Because there is no child JLabel
     * intercepting mouse events, 100% of the row (left indent, text, right
     * whitespace, and vertical padding) responds uniformly to hover and click.
     */
    private final class TocItemButton extends JButton {
        private final int indentLevel;
        private boolean active;
        private boolean hover;

        TocItemButton(String text, int indentLevel) {
            super(text == null ? "" : text);
            this.indentLevel = indentLevel;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setHorizontalAlignment(SwingConstants.LEFT);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(indentLevel == 0 ? theme.smallBold : theme.small);
            setForeground(theme.textBody);
            int leftPad = 12 + Math.min(4, indentLevel) * 14;
            setBorder(BorderFactory.createEmptyBorder(7, leftPad, 7, 10));
            setToolTipText(text);

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        void setActive(boolean value) {
            if (this.active == value) {
                return;
            }
            this.active = value;
            setForeground(value ? theme.accent : theme.textBody);
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension pref = super.getPreferredSize();
            return new Dimension(Math.max(120, pref.width), Math.max(30, pref.height));
        }

        @Override
        public Dimension getMaximumSize() {
            Dimension pref = getPreferredSize();
            return new Dimension(Integer.MAX_VALUE, Math.max(30, pref.height));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (active || hover || getModel().isArmed()) {
                    Color fill = active ? theme.selection : theme.surfaceAlt;
                    g.setColor(fill);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                    if (active) {
                        g.setColor(theme.accent);
                        g.fillRoundRect(0, 5, 3, Math.max(8, getHeight() - 10), 3, 3);
                    }
                }
            } finally {
                g.dispose();
            }
            super.paintComponent(graphics);
        }
    }
}
