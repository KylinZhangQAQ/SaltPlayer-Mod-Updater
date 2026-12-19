package dev.saltupdater.ui;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.JViewport;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.BoxView;
import javax.swing.text.ComponentView;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Element;
import javax.swing.text.IconView;
import javax.swing.text.LabelView;
import javax.swing.text.ParagraphView;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.StyledEditorKit;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Shared Swing Markdown renderer used by both the Market detail preview and the
 * standalone full README reader.
 *
 * <p>Uses native Swing components instead of JEditorPane HTML 3.2, avoiding
 * caret-induced scroll jumps and enabling copyable horizontally-scrollable code
 * blocks, scrollable tables, animated GIFs, click-to-zoom images, TOC anchor
 * tracking, and scroll-position compensation when async images finish loading.
 */
public final class MarkdownView extends ScrollablePanel {
    private static final String LINK_ATTR = "spw.md.href";

    private final Theme theme;
    private final ImageCache images;
    private final boolean compactPreview;
    private final AtomicInteger renderEpoch = new AtomicInteger();
    private final Map<String, JComponent> headingTargets = new LinkedHashMap<>();
    private final List<HeadingAnchor> orderedAnchors = new ArrayList<>();
    private Consumer<String> anchorClickHandler;
    private Consumer<MarkdownDocument.RepoDocTarget> repoDocClickHandler;
    private Runnable onContentRebuilt;

    private MarkdownDocument currentDoc;
    private String currentRepoUrl = "";
    private String currentDocPath = "README.md";

    public record HeadingAnchor(MarkdownDocument.Heading heading, JComponent component) {
    }

    public MarkdownView(Theme theme, ImageCache images, boolean compactPreview) {
        super(null, false);
        this.theme = theme;
        this.images = images;
        this.compactPreview = compactPreview;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    }

    public void setAnchorClickHandler(Consumer<String> handler) {
        this.anchorClickHandler = handler;
    }

    public void setRepoDocClickHandler(Consumer<MarkdownDocument.RepoDocTarget> handler) {
        this.repoDocClickHandler = handler;
    }

    public void setCurrentDocPath(String docPath) {
        this.currentDocPath = (docPath == null || docPath.isBlank()) ? "README.md" : docPath;
    }

    public void setOnContentRebuilt(Runnable handler) {
        this.onContentRebuilt = handler;
    }

    /** Cancels pending async image callbacks and releases rendered components. */
    public void clear() {
        renderEpoch.incrementAndGet();
        currentDoc = null;
        headingTargets.clear();
        orderedAnchors.clear();
        removeAll();
    }

    public List<HeadingAnchor> headingAnchors() {
        return List.copyOf(orderedAnchors);
    }

    public JComponent headingComponent(String anchorId) {
        return headingTargets.get(anchorId);
    }

    @Override
    public int getScrollableUnitIncrement(java.awt.Rectangle visibleRect, int orientation, int direction) {
        // Keep wheel scrolling smooth (~24-40px per line, never a whole page per notch).
        return Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3));
    }

    public void setStatusMessage(String message) {
        renderEpoch.incrementAndGet();
        currentDoc = null;
        headingTargets.clear();
        orderedAnchors.clear();
        removeAll();
        JTextPane pane = createInlinePane(List.of(new MarkdownDocument.Text(message == null ? "" : message)),
                theme.muted, theme.body14.getSize2D(), false);
        add(pane);
        revalidate();
        repaint();
    }

    public void setDocument(MarkdownDocument document, String repoHtmlUrl) {
        int epoch = renderEpoch.incrementAndGet();
        this.currentDoc = document;
        this.currentRepoUrl = repoHtmlUrl == null ? "" : repoHtmlUrl;
        headingTargets.clear();
        orderedAnchors.clear();
        removeAll();
        if (document == null || document.isEmpty()) {
            setStatusMessage("暂无可显示的 README 内容。");
            return;
        }
        renderBlocks(this, document.blocks(), epoch, false);
        add(Box.createVerticalStrut(compactPreview ? 4 : 24));
        revalidate();
        repaint();
    }

    public void rebuildForTheme() {
        if (currentDoc != null) {
            setDocument(currentDoc, currentRepoUrl);
            if (onContentRebuilt != null) {
                onContentRebuilt.run();
            }
        }
    }

    private void renderBlocks(JPanel parent, List<MarkdownDocument.Block> blocks, int epoch, boolean inQuote) {
        for (int i = 0; i < blocks.size(); i++) {
            MarkdownDocument.Block block = blocks.get(i);
            if (i > 0) {
                int gap = (block instanceof MarkdownDocument.Heading)
                        ? (compactPreview ? 12 : 18)
                        : (compactPreview ? 8 : 11);
                parent.add(Box.createVerticalStrut(gap));
            }
            if (block instanceof MarkdownDocument.Heading h) {
                JComponent comp = buildHeading(h);
                parent.add(comp);
                if (!inQuote) {
                    headingTargets.put(h.anchorId(), comp);
                    orderedAnchors.add(new HeadingAnchor(h, comp));
                }
            } else if (block instanceof MarkdownDocument.Paragraph p) {
                parent.add(buildParagraph(p, inQuote));
            } else if (block instanceof MarkdownDocument.CodeBlock c) {
                parent.add(buildCodeBlock(c));
            } else if (block instanceof MarkdownDocument.BlockQuote q) {
                parent.add(buildBlockQuote(q, epoch));
            } else if (block instanceof MarkdownDocument.ListBlock l) {
                parent.add(buildList(l));
            } else if (block instanceof MarkdownDocument.TableBlock t) {
                parent.add(buildTable(t));
            } else if (block instanceof MarkdownDocument.ImageBlock img) {
                // Group consecutive badges horizontally like GitHub READMEs.
                if (looksLikeBadge(MarkdownDocument.resolveImage(img.src(), currentRepoUrl))) {
                    List<MarkdownDocument.ImageBlock> badgeRun = new ArrayList<>();
                    badgeRun.add(img);
                    while (i + 1 < blocks.size()
                            && blocks.get(i + 1) instanceof MarkdownDocument.ImageBlock nextImg
                            && looksLikeBadge(MarkdownDocument.resolveImage(nextImg.src(), currentRepoUrl))) {
                        badgeRun.add(nextImg);
                        i++;
                    }
                    if (badgeRun.size() > 1) {
                        parent.add(buildBadgeRow(badgeRun, epoch));
                    } else {
                        parent.add(buildImageCard(img, epoch));
                    }
                } else {
                    parent.add(buildImageCard(img, epoch));
                }
            } else if (block instanceof MarkdownDocument.ThematicBreak) {
                parent.add(buildDivider());
            }
        }
    }

    private JComponent buildHeading(MarkdownDocument.Heading heading) {
        float base = theme.body14.getSize2D();
        float scale = switch (heading.level()) {
            case 1 -> compactPreview ? 1.32f : 1.52f;
            case 2 -> compactPreview ? 1.18f : 1.32f;
            case 3 -> compactPreview ? 1.08f : 1.16f;
            case 4 -> 1.04f;
            default -> 0.98f;
        };
        JTextPane text = createInlinePane(heading.inlines(),
                heading.level() >= 5 ? theme.muted : theme.text,
                base * scale, true);
        JPanel wrap = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        wrap.setOpaque(false);
        wrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        wrap.add(text, BorderLayout.CENTER);
        if (heading.level() <= 2) {
            wrap.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, theme.divider),
                    BorderFactory.createEmptyBorder(0, 0, compactPreview ? 4 : 6, 0)));
        }
        return wrap;
    }

    private JComponent buildParagraph(MarkdownDocument.Paragraph para, boolean inQuote) {
        JTextPane pane = createInlinePane(para.inlines(),
                inQuote ? theme.muted : theme.textBody,
                theme.body14.getSize2D(), false);
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        return pane;
    }

    private JComponent buildBlockQuote(MarkdownDocument.BlockQuote quote, int epoch) {
        JPanel inner = new JPanel();
        inner.setOpaque(false);
        inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
        renderBlocks(inner, quote.children(), epoch, true);

        JPanel card = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(theme.surfaceAlt);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                    g.setColor(theme.accent);
                    g.fillRoundRect(0, 4, 4, Math.max(8, getHeight() - 8), 4, 4);
                } finally {
                    g.dispose();
                }
            }

            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        card.setOpaque(false);
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 12));
        card.add(inner, BorderLayout.CENTER);
        return card;
    }

    private JComponent buildList(MarkdownDocument.ListBlock list) {
        JPanel container = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        container.setOpaque(false);
        container.setLayout(new BoxLayout(container, BoxLayout.Y_AXIS));
        container.setAlignmentX(Component.LEFT_ALIGNMENT);

        int num = list.startNumber();
        for (int i = 0; i < list.items().size(); i++) {
            MarkdownDocument.ListItem item = list.items().get(i);
            if (i > 0) {
                container.add(Box.createVerticalStrut(4));
            }
            JPanel row = new JPanel(new BorderLayout(8, 0)) {
                @Override
                public Dimension getMaximumSize() {
                    Dimension pref = getPreferredSize();
                    return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
                }
            };
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            int leftPad = 6 + Math.min(4, Math.max(0, item.indentLevel())) * 16;
            row.setBorder(BorderFactory.createEmptyBorder(0, leftPad, 0, 0));

            JComponent marker;
            if (item.checked() != null) {
                marker = createCheckboxMarker(item.checked());
            } else {
                String text = list.ordered() ? (num++ + ".") : "•";
                JLabel bullet = new JLabel(text);
                bullet.setFont(theme.body14.deriveFont(Font.BOLD));
                bullet.setForeground(list.ordered() ? theme.muted : theme.accent);
                bullet.setVerticalAlignment(JLabel.TOP);
                bullet.setBorder(BorderFactory.createEmptyBorder(1, 0, 0, 0));
                marker = bullet;
            }
            JTextPane content = createInlinePane(item.inlines(), theme.textBody, theme.body14.getSize2D(), false);
            row.add(marker, BorderLayout.WEST);
            row.add(content, BorderLayout.CENTER);
            container.add(row);
        }
        return container;
    }

    private JComponent createCheckboxMarker(boolean checked) {
        JComponent box = new JComponent() {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int s = 15;
                    int y = 3;
                    if (checked) {
                        g.setColor(theme.accent);
                        g.fillRoundRect(0, y, s, s, 4, 4);
                        g.setColor(Color.WHITE);
                        g.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND,
                                java.awt.BasicStroke.JOIN_ROUND));
                        g.drawLine(3, y + 8, 6, y + 11);
                        g.drawLine(6, y + 11, 12, y + 4);
                    } else {
                        g.setColor(theme.surfaceStrong);
                        g.fillRoundRect(0, y, s, s, 4, 4);
                        g.setColor(theme.border);
                        g.drawRoundRect(0, y, s - 1, s - 1, 4, 4);
                    }
                } finally {
                    g.dispose();
                }
            }
        };
        box.setPreferredSize(new Dimension(18, 20));
        box.setMinimumSize(new Dimension(18, 20));
        return box;
    }

    private JComponent buildCodeBlock(MarkdownDocument.CodeBlock block) {
        RoundedPanel card = new RoundedPanel(10, theme.logInner, theme.divider) {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        card.setLayout(new BorderLayout(0, 6));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBorder(BorderFactory.createEmptyBorder(8, 12, 10, 12));

        // Top bar: language tag + copy button.
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        String lang = block.language() == null || block.language().isBlank() ? "CODE" : block.language();
        JLabel langLabel = new JLabel(lang);
        langLabel.setFont(theme.smallBold);
        langLabel.setForeground(theme.textFaint);
        top.add(langLabel, BorderLayout.WEST);

        FlatButton copyBtn = new FlatButton("复制", theme, FlatButton.Variant.GHOST);
        copyBtn.setFont(theme.small);
        copyBtn.setPreferredSize(new Dimension(56, 24));
        copyBtn.addActionListener(event -> {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new StringSelection(block.code()), null);
                copyBtn.setText("已复制");
                Timer reset = new Timer(1400, e -> copyBtn.setText("复制"));
                reset.setRepeats(false);
                reset.start();
            } catch (Exception ignored) {
                // Ignore clipboard lock errors.
            }
        });
        top.add(copyBtn, BorderLayout.EAST);
        card.add(top, BorderLayout.NORTH);

        JTextArea area = new JTextArea(block.code());
        area.setEditable(false);
        area.setOpaque(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN,
                Math.max(11, Math.round(theme.body14.getSize2D() - 1f))));
        area.setForeground(theme.text);
        area.setLineWrap(false);
        area.setBorder(BorderFactory.createEmptyBorder(2, 0, 4, 4));
        if (area.getCaret() instanceof DefaultCaret caret) {
            caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        }

        JScrollPane hScroll = new JScrollPane(area,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        ModernScrollBarUI.apply(hScroll, theme);
        hScroll.setBorder(BorderFactory.createEmptyBorder());
        hScroll.setOpaque(false);
        hScroll.getViewport().setOpaque(false);
        forwardVerticalWheel(hScroll);
        card.add(hScroll, BorderLayout.CENTER);
        return card;
    }

    private JComponent buildTable(MarkdownDocument.TableBlock table) {
        int colCount = table.headers().size();
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;

        for (int c = 0; c < colCount; c++) {
            gbc.gridx = c;
            gbc.gridy = 0;
            grid.add(tableCell(table.headers().get(c), true, c < colCount - 1, true), gbc);
        }
        for (int r = 0; r < table.rows().size(); r++) {
            List<List<MarkdownDocument.Inline>> row = table.rows().get(r);
            boolean hasBottom = r < table.rows().size() - 1;
            for (int c = 0; c < colCount; c++) {
                gbc.gridx = c;
                gbc.gridy = r + 1;
                List<MarkdownDocument.Inline> cellInlines = c < row.size() ? row.get(c) : List.of();
                grid.add(tableCell(cellInlines, false, c < colCount - 1, hasBottom), gbc);
            }
        }

        JScrollPane hScroll = new JScrollPane(grid,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
            @Override
            public Dimension getPreferredSize() {
                Dimension pref = super.getPreferredSize();
                Dimension gridPref = grid.getPreferredSize();
                int hBarH = getHorizontalScrollBar() != null && getHorizontalScrollBar().isVisible()
                        ? getHorizontalScrollBar().getPreferredSize().height : 0;
                int borderH = getInsets().top + getInsets().bottom;
                int height = Math.max(pref.height, gridPref.height + hBarH + borderH + 6);
                return new Dimension(pref.width, height);
            }

            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        ModernScrollBarUI.apply(hScroll, theme);
        hScroll.setOpaque(false);
        hScroll.getViewport().setOpaque(false);
        hScroll.setBorder(BorderFactory.createLineBorder(theme.divider, 1));
        hScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        forwardVerticalWheel(hScroll);
        return hScroll;
    }

    private JComponent tableCell(List<MarkdownDocument.Inline> inlines, boolean header,
                                 boolean rightBorder, boolean bottomBorder) {
        JPanel cell = new JPanel(new BorderLayout());
        cell.setOpaque(true);
        cell.setBackground(header ? theme.surfaceAlt : theme.surface);
        cell.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, bottomBorder ? 1 : 0, rightBorder ? 1 : 0, theme.divider),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
        JTextPane text = createInlinePane(inlines, header ? theme.text : theme.textBody,
                Math.max(11f, theme.body14.getSize2D() - 0.5f), header);
        cell.add(text, BorderLayout.CENTER);
        return cell;
    }

    private JComponent buildBadgeRow(List<MarkdownDocument.ImageBlock> badges, int epoch) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4)) {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(24, pref.height));
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (MarkdownDocument.ImageBlock badge : badges) {
            row.add(buildBadgeItem(badge, epoch));
        }
        return row;
    }

    private JComponent buildBadgeItem(MarkdownDocument.ImageBlock img, int epoch) {
        String resolvedSrc = MarkdownDocument.resolveImage(img.src(), currentRepoUrl);
        String resolvedHref = MarkdownDocument.resolveLink(img.linkHref(), currentRepoUrl);
        JPanel slot = new JPanel(new BorderLayout());
        slot.setOpaque(false);

        RoundedPanel loadingPill = new RoundedPanel(4, theme.surfaceAlt, theme.divider);
        loadingPill.setLayout(new BorderLayout());
        loadingPill.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        JLabel loading = new JLabel(img.alt().isBlank() ? "加载中..." : img.alt());
        loading.setFont(theme.small);
        loading.setForeground(theme.textFaint);
        loadingPill.add(loading, BorderLayout.CENTER);
        slot.add(loadingPill, BorderLayout.CENTER);

        if (images == null || !MarkdownDocument.isSafeExternalUri(resolvedSrc)) {
            showBadgeFallback(slot, img.alt(), resolvedHref);
            return slot;
        }
        images.loadMedia(resolvedSrc, result -> {
            if (epoch != renderEpoch.get()) {
                return;
            }
            int beforeHeight = slot.getParent() != null ? slot.getParent().getHeight() : slot.getHeight();
            if (result == null || result.failed() || result.icon() == null) {
                showBadgeFallback(slot, img.alt(), resolvedHref);
            } else {
                slot.removeAll();
                JComponent comp = result.animatedGif()
                        ? new JLabel(result.icon())
                        : new HiDpiImageView(images, resolvedSrc, result,
                                Math.max(1, result.naturalWidth()), Math.max(1, result.naturalHeight()));
                bindImageClickAction(comp, result, img.alt(), resolvedSrc, resolvedHref);
                slot.add(comp, BorderLayout.CENTER);
            }
            slot.revalidate();
            if (slot.getParent() instanceof JComponent parentRow) {
                parentRow.revalidate();
                compensateScrollAfterHeightChange(parentRow, beforeHeight, epoch);
            } else {
                revalidate();
                repaint();
            }
        });
        return slot;
    }

    private void showBadgeFallback(JPanel slot, String alt, String resolvedHref) {
        slot.removeAll();
        RoundedPanel pill = new RoundedPanel(6, theme.surfaceAlt, theme.divider);
        pill.setLayout(new BorderLayout());
        pill.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        JLabel text = new JLabel((alt == null || alt.isBlank()) ? "徽章" : alt);
        text.setFont(theme.small);
        text.setForeground(theme.textFaint);
        pill.add(text, BorderLayout.CENTER);
        if (resolvedHref != null && !resolvedHref.isBlank()) {
            pill.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            pill.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    e.consume();
                    handleLinkClick(resolvedHref);
                }
            });
        }
        slot.add(pill, BorderLayout.CENTER);
    }

    /**
     * Strict 4-level click priority for Markdown images:
     * 1) Image wrapped in an outer hyperlink -> execute outer link (never open image preview).
     * 2) Standalone image without outer hyperlink -> open in-app image preview.
     */
    private void bindImageClickAction(JComponent target, ImageCache.MediaResult media,
                                      String alt, String resolvedSrc, String resolvedHref) {
        target.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        boolean hasOuterLink = resolvedHref != null && !resolvedHref.isBlank();
        if (hasOuterLink) {
            target.setToolTipText("点击打开链接：" + resolvedHref);
            target.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    e.consume();
                    handleLinkClick(resolvedHref);
                }
            });
        } else {
            target.setToolTipText("点击在应用内预览图片" + (media.animatedGif() ? " (GIF)" : ""));
            target.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    e.consume();
                    showImageLightbox(media, alt, resolvedSrc, "");
                }
            });
        }
    }

    private JComponent buildImageCard(MarkdownDocument.ImageBlock img, int epoch) {
        String resolvedSrc = MarkdownDocument.resolveImage(img.src(), currentRepoUrl);
        String resolvedHref = MarkdownDocument.resolveLink(img.linkHref(), currentRepoUrl);
        boolean isBadge = looksLikeBadge(resolvedSrc);

        JPanel container = new JPanel(new BorderLayout(0, 4)) {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        container.setOpaque(false);
        container.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel statusLabel = new JLabel(img.alt().isBlank() ? "正在加载图片..." : "正在加载图片：" + img.alt());
        statusLabel.setFont(theme.small);
        statusLabel.setForeground(theme.textFaint);
        RoundedPanel placeholder = new RoundedPanel(isBadge ? 6 : 10, theme.surfaceAlt, theme.divider);
        placeholder.setLayout(new BorderLayout());
        placeholder.setBorder(BorderFactory.createEmptyBorder(isBadge ? 4 : 12, 12, isBadge ? 4 : 12, 12));
        placeholder.setPreferredSize(new Dimension(isBadge ? 140 : 240, isBadge ? 28 : (compactPreview ? 44 : 56)));
        placeholder.add(statusLabel, BorderLayout.CENTER);
        container.add(placeholder, BorderLayout.CENTER);

        if (images == null || !MarkdownDocument.isSafeExternalUri(resolvedSrc)) {
            showImageFallback(container, img.alt(), resolvedSrc, resolvedHref);
            return container;
        }

        images.loadMedia(resolvedSrc, result -> {
            if (epoch != renderEpoch.get()) {
                return;
            }
            int beforeHeight = container.getHeight();
            if (result == null || result.failed() || result.icon() == null) {
                showImageFallback(container, img.alt(), resolvedSrc, resolvedHref);
            } else {
                renderLoadedImage(container, result, img.alt(), resolvedSrc, resolvedHref);
            }
            compensateScrollAfterHeightChange(container, beforeHeight, epoch);
        });
        return container;
    }

    private static boolean looksLikeBadge(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("img.shields.io") || lower.contains("badgen.net")
                || lower.contains("badge.svg") || lower.contains("shields.io");
    }

    private void renderLoadedImage(JPanel container, ImageCache.MediaResult media,
                                   String alt, String resolvedSrc, String resolvedHref) {
        container.removeAll();
        int maxW = compactPreview ? 360 : 760;
        int maxH = compactPreview ? 220 : 520;
        int availW = getWidth() > 120 ? Math.min(maxW, getWidth() - 24) : maxW;
        int natW = Math.max(1, media.naturalWidth());
        int natH = Math.max(1, media.naturalHeight());

        int dispW = natW;
        int dispH = natH;
        if (!media.animatedGif() && (natW > availW || natH > maxH)) {
            double scale = Math.min(availW / (double) natW, maxH / (double) natH);
            dispW = Math.max(1, (int) Math.round(natW * scale));
            dispH = Math.max(1, (int) Math.round(natH * scale));
        }

        JComponent imageComp;
        if (media.animatedGif()) {
            JLabel gifLabel = new JLabel(media.icon());
            gifLabel.setHorizontalAlignment(JLabel.LEFT);
            imageComp = gifLabel;
        } else {
            imageComp = new HiDpiImageView(images, resolvedSrc, media, dispW, dispH);
        }
        bindImageClickAction(imageComp, media, alt, resolvedSrc, resolvedHref);

        // If an animated GIF is wider than the reading column, wrap in horizontal scroll so it never overflows.
        if (media.animatedGif() && natW > availW) {
            JScrollPane gifScroll = new JScrollPane(imageComp,
                    ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
            ModernScrollBarUI.apply(gifScroll, theme);
            gifScroll.setBorder(BorderFactory.createEmptyBorder());
            forwardVerticalWheel(gifScroll);
            container.add(gifScroll, BorderLayout.CENTER);
        } else {
            JPanel align = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            align.setOpaque(false);
            align.add(imageComp);
            container.add(align, BorderLayout.CENTER);
        }

        if (alt != null && !alt.isBlank() && natH >= 60) {
            JLabel caption = new JLabel(alt);
            caption.setFont(theme.small);
            caption.setForeground(theme.textFaint);
            caption.setBorder(BorderFactory.createEmptyBorder(2, 2, 0, 0));
            container.add(caption, BorderLayout.SOUTH);
        }
    }

    private void showImageFallback(JPanel container, String alt, String resolvedSrc, String resolvedHref) {
        container.removeAll();
        RoundedPanel fallback = new RoundedPanel(8, theme.surfaceAlt, theme.divider);
        fallback.setLayout(new BorderLayout(8, 0));
        fallback.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        String labelText = (alt == null || alt.isBlank()) ? "图片暂无法加载" : "图片暂无法加载：" + alt;
        JLabel text = new JLabel(labelText);
        text.setFont(theme.small);
        text.setForeground(theme.textFaint);
        fallback.add(text, BorderLayout.CENTER);
        if (resolvedHref != null && !resolvedHref.isBlank()) {
            FlatButton open = new FlatButton("打开链接", theme, FlatButton.Variant.GHOST);
            open.setFont(theme.small);
            open.setPreferredSize(new Dimension(76, 24));
            open.addActionListener(e -> handleLinkClick(resolvedHref));
            fallback.add(open, BorderLayout.EAST);
        }
        container.add(fallback, BorderLayout.CENTER);
    }

    /**
     * When an async image finishes loading above the user's current scroll offset,
     * shift the viewport Y by the height delta so the visible text stays steady.
     * Guards against stale epochs, active user scrollbar dragging, and concurrent loads.
     */
    private void compensateScrollAfterHeightChange(JComponent child, int beforeHeight, int epoch) {
        if (epoch != renderEpoch.get()) {
            return;
        }
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
        Component view = viewport != null ? viewport.getView() : null;
        Point viewPos = viewport != null ? viewport.getViewPosition() : null;
        int childY = (viewport != null && view != null)
                ? SwingUtilities.convertPoint(child, 0, 0, view).y : 0;

        child.revalidate();
        revalidate();
        repaint();

        if (viewport != null && view != null && viewPos != null && beforeHeight > 0 && childY < viewPos.y) {
            int afterHeight = child.getPreferredSize().height;
            int delta = afterHeight - beforeHeight;
            if (delta != 0) {
                SwingUtilities.invokeLater(() -> {
                    if (epoch != renderEpoch.get() || !viewport.isDisplayable()) {
                        return;
                    }
                    JScrollPane pane = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, viewport);
                    if (pane != null && pane.getVerticalScrollBar() != null
                            && pane.getVerticalScrollBar().getValueIsAdjusting()) {
                        // Never fight the user while actively dragging the scrollbar thumb.
                        return;
                    }
                    Point current = viewport.getViewPosition();
                    int maxY = Math.max(0, view.getHeight() - viewport.getHeight());
                    int nextY = Math.min(maxY, Math.max(0, current.y + delta));
                    int appliedDelta = nextY - current.y;
                    viewport.setViewPosition(new Point(current.x, nextY));
                    SmoothScrollController.notifyExternalShift(pane, appliedDelta);
                });
            }
        }
    }

    private void showImageLightbox(ImageCache.MediaResult media, String alt, String resolvedSrc, String resolvedHref) {
        Window owner = SwingUtilities.getWindowAncestor(this);
        String titleText = (alt == null || alt.isBlank()) ? "图片预览" : alt;
        JDialog dialog = new JDialog(owner, titleText, JDialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        AppWindowIcon.apply(dialog, theme);

        BackdropPanel root = new BackdropPanel(theme);
        root.setLayout(new BorderLayout(0, 10));
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        dialog.setContentPane(root);

        // Top header matching app style.
        JPanel header = new JPanel(new BorderLayout(10, 0));
        header.setOpaque(false);
        JLabel titleLabel = new JLabel(titleText + "  (" + media.naturalWidth() + " × " + media.naturalHeight()
                + (media.animatedGif() ? " · GIF" : "") + ")");
        titleLabel.setFont(theme.bodyBold);
        titleLabel.setForeground(theme.text);
        header.add(titleLabel, BorderLayout.WEST);

        FlatButton closeTop = new FlatButton("返回 README", theme, FlatButton.Variant.SECONDARY);
        closeTop.setFont(theme.small);
        closeTop.setPreferredSize(new Dimension(108, 30));
        closeTop.addActionListener(e -> dialog.dispose());
        header.add(closeTop, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);

        // Centered image preserving original aspect ratio inside a themed card.
        RoundedPanel canvas = new RoundedPanel(16, theme.surfaceStrong, theme.border);
        canvas.setLayout(new BorderLayout());
        canvas.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JComponent previewComp;
        if (media.animatedGif()) {
            JLabel img = new JLabel(media.icon(), JLabel.CENTER);
            img.setOpaque(false);
            previewComp = img;
        } else {
            JPanel center = new JPanel(new GridBagLayout());
            center.setOpaque(false);
            center.add(new HiDpiImageView(images, resolvedSrc, media,
                    Math.max(1, media.naturalWidth()), Math.max(1, media.naturalHeight())));
            previewComp = center;
        }
        JScrollPane scroll = new JScrollPane(previewComp);
        ModernScrollBarUI.apply(scroll, theme);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        canvas.add(scroll, BorderLayout.CENTER);
        root.add(canvas, BorderLayout.CENTER);

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setOpaque(false);
        if (resolvedHref != null && !resolvedHref.isBlank()) {
            FlatButton follow = new FlatButton("打开关联页面", theme, FlatButton.Variant.GHOST);
            follow.setFont(theme.small);
            follow.setPreferredSize(new Dimension(106, 30));
            follow.addActionListener(e -> {
                dialog.dispose();
                handleLinkClick(resolvedHref);
            });
            bar.add(follow);
        }
        FlatButton close = new FlatButton("关闭", theme, FlatButton.Variant.PRIMARY);
        close.setFont(theme.small);
        close.setPreferredSize(new Dimension(76, 30));
        close.addActionListener(e -> dialog.dispose());
        bar.add(close);
        root.add(bar, BorderLayout.SOUTH);

        dialog.getRootPane().registerKeyboardAction(
                e -> dialog.dispose(),
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        java.awt.Rectangle screen = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int w = Math.min((int) (screen.width * 0.85), Math.max(520, media.naturalWidth() + 72));
        int h = Math.min((int) (screen.height * 0.85), Math.max(380, media.naturalHeight() + 130));
        dialog.setSize(w, h);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private JComponent buildDivider() {
        JPanel line = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(theme.divider);
                g.fillRect(0, getHeight() / 2, getWidth(), 1);
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(10, 10);
            }

            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, 10);
            }
        };
        line.setOpaque(false);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        return line;
    }

    private JTextPane createInlinePane(List<MarkdownDocument.Inline> inlines, Color defaultColor,
                                       float fontSize, boolean allBold) {
        JTextPane pane = new JTextPane() {
            @Override
            public boolean getScrollableTracksViewportWidth() {
                return true;
            }

            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, Math.max(1, pref.height));
            }
        };
        pane.setEditorKit(new WrapEditorKit());
        pane.setEditable(false);
        pane.setOpaque(false);
        pane.setBorder(null);
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (pane.getCaret() instanceof DefaultCaret caret) {
            caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        }

        StyledDocument doc = pane.getStyledDocument();
        SimpleAttributeSet base = new SimpleAttributeSet();
        StyleConstants.setFontFamily(base, theme.body14.getFamily());
        StyleConstants.setFontSize(base, Math.max(11, Math.round(fontSize)));
        StyleConstants.setForeground(base, defaultColor);
        StyleConstants.setBold(base, allBold);
        StyleConstants.setLineSpacing(base, compactPreview ? 0.16f : 0.22f);

        try {
            for (MarkdownDocument.Inline inline : inlines) {
                if (inline instanceof MarkdownDocument.Text t) {
                    doc.insertString(doc.getLength(), t.value(), base);
                } else if (inline instanceof MarkdownDocument.Bold b) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setBold(s, true);
                    StyleConstants.setForeground(s, theme.text);
                    doc.insertString(doc.getLength(), b.value(), s);
                } else if (inline instanceof MarkdownDocument.Italic it) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setItalic(s, true);
                    doc.insertString(doc.getLength(), it.value(), s);
                } else if (inline instanceof MarkdownDocument.Strike st) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setStrikeThrough(s, true);
                    StyleConstants.setForeground(s, theme.textFaint);
                    doc.insertString(doc.getLength(), st.value(), s);
                } else if (inline instanceof MarkdownDocument.InlineCode c) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setFontFamily(s, Font.MONOSPACED);
                    StyleConstants.setFontSize(s, Math.max(10, Math.round(fontSize - 1f)));
                    StyleConstants.setBackground(s, theme.logInner);
                    StyleConstants.setForeground(s, theme.text);
                    doc.insertString(doc.getLength(), " " + c.value() + " ", s);
                } else if (inline instanceof MarkdownDocument.Link link) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setForeground(s, theme.accentBlue);
                    StyleConstants.setUnderline(s, true);
                    s.addAttribute(LINK_ATTR, link.href());
                    String label = link.label().isBlank() ? link.href() : link.label();
                    doc.insertString(doc.getLength(), label, s);
                } else if (inline instanceof MarkdownDocument.InlineImage img) {
                    SimpleAttributeSet s = copy(base);
                    StyleConstants.setForeground(s, theme.accentBlue);
                    s.addAttribute(LINK_ATTR, "spw-inline-img:" + MarkdownDocument.resolveImage(img.src(), currentRepoUrl));
                    String label = img.alt().isBlank() ? "[图片]" : "[" + img.alt() + "]";
                    doc.insertString(doc.getLength(), label, s);
                }
            }
            doc.setParagraphAttributes(0, doc.getLength(), base, false);
        } catch (BadLocationException ignored) {
            // Built synchronously on EDT.
        }

        pane.addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                String href = hrefAt(pane, e.getPoint());
                pane.setCursor(href != null
                        ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        : Cursor.getDefaultCursor());
            }
        });
        pane.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                String href = hrefAt(pane, e.getPoint());
                if (href != null) {
                    handleLinkClick(href);
                }
            }
        });
        return pane;
    }

    private void handleLinkClick(String rawHref) {
        if (rawHref == null || rawHref.isBlank()) {
            return;
        }
        String trimmed = rawHref.trim();
        // 1. Internal #section anchor link -> scroll within current README reader.
        if (trimmed.startsWith("#")) {
            String target = trimmed.substring(1);
            if (anchorClickHandler != null) {
                anchorClickHandler.accept(target);
            }
            return;
        }
        // 2. Relative/same-repo Markdown document link -> navigate inside reader.
        MarkdownDocument.RepoDocTarget repoDoc =
                MarkdownDocument.resolveRepoMarkdown(trimmed, currentRepoUrl, currentDocPath);
        if (repoDoc != null) {
            if (repoDocClickHandler != null) {
                repoDocClickHandler.accept(repoDoc);
                return;
            }
            // Preview fallback: open web URL if no reader handler is attached.
            if (MarkdownDocument.isSafeExternalUri(repoDoc.webUrl())) {
                UiUtil.open(repoDoc.webUrl());
            }
            return;
        }
        // 3. Inline image click -> load and open in-app image preview.
        if (trimmed.startsWith("spw-inline-img:")) {
            String imgUrl = trimmed.substring("spw-inline-img:".length());
            if (images != null && MarkdownDocument.isSafeExternalUri(imgUrl)) {
                images.loadMedia(imgUrl, media -> {
                    if (media != null && !media.failed() && media.icon() != null) {
                        showImageLightbox(media, "图片预览", imgUrl, "");
                    }
                });
            }
            return;
        }
        // 4. Normal external link -> open in system browser after safe URI check.
        String resolved = MarkdownDocument.resolveLink(trimmed, currentRepoUrl);
        if (MarkdownDocument.isSafeExternalUri(resolved)) {
            UiUtil.open(resolved);
        }
    }

    private static String hrefAt(JTextPane pane, Point point) {
        int offset = pane.viewToModel2D(point);
        if (offset < 0 || offset >= pane.getStyledDocument().getLength()) {
            return null;
        }
        Element element = pane.getStyledDocument().getCharacterElement(offset);
        Object value = element.getAttributes().getAttribute(LINK_ATTR);
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private static void forwardVerticalWheel(JScrollPane innerScroll) {
        innerScroll.setWheelScrollingEnabled(false);
        innerScroll.addMouseWheelListener((MouseWheelEvent e) -> {
            if (e.isShiftDown()) {
                var hBar = innerScroll.getHorizontalScrollBar();
                if (hBar != null && hBar.isVisible()) {
                    int delta = (int) Math.round(e.getPreciseWheelRotation() * 48);
                    hBar.setValue(hBar.getValue() + delta);
                    e.consume();
                    return;
                }
            }
            JScrollPane parent = (JScrollPane) SwingUtilities.getAncestorOfClass(
                    JScrollPane.class, innerScroll.getParent());
            if (parent != null) {
                parent.dispatchEvent(SwingUtilities.convertMouseEvent(innerScroll, e, parent));
            }
        });
    }

    private static BufferedImage scaleHighQuality(Image source, int width, int height) {
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private static SimpleAttributeSet copy(SimpleAttributeSet source) {
        return new SimpleAttributeSet(source.copyAttributes());
    }

    /**
     * HiDPI-aware image component that renders SVG vectors and raster images
     * directly at the exact live physical device pixel dimensions of the current
     * Graphics2D transform (100%, 125%, 150%, 175%, 200%, etc.), avoiding
     * Swing's nearest-neighbor resampling on fractional Windows DPI scales.
     */
    public static final class HiDpiImageView extends JComponent {
        private final ImageCache cache;
        private final String url;
        private final ImageCache.MediaResult media;
        private final int logicalW;
        private final int logicalH;
        private String inFlightKey;

        public HiDpiImageView(ImageCache cache, String url, ImageCache.MediaResult media,
                              int logicalW, int logicalH) {
            this.cache = cache;
            this.url = url;
            this.media = media;
            this.logicalW = Math.max(1, logicalW);
            this.logicalH = Math.max(1, logicalH);
            setOpaque(false);
            Dimension d = new Dimension(this.logicalW, this.logicalH);
            setPreferredSize(d);
            setMinimumSize(d);
            setMaximumSize(d);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                java.awt.geom.AffineTransform tx = g.getTransform();
                double scaleX = Math.hypot(tx.getScaleX(), tx.getShearY());
                double scaleY = Math.hypot(tx.getShearX(), tx.getScaleY());
                if (scaleX <= 0.01) {
                    scaleX = 1.0;
                }
                if (scaleY <= 0.01) {
                    scaleY = 1.0;
                }
                int physW = Math.max(1, (int) Math.round(logicalW * scaleX));
                int physH = Math.max(1, (int) Math.round(logicalH * scaleY));

                BufferedImage physImg = null;
                if (cache != null) {
                    String reqKey = (media.isSvg() ? "svg:" : "img:") + physW + "x" + physH;
                    if (media.isSvg()) {
                        physImg = cache.peekScaledSvg(url, media.svgBytes(), physW, physH);
                        if (physImg == null && !reqKey.equals(inFlightKey)) {
                            inFlightKey = reqKey;
                            java.lang.ref.WeakReference<HiDpiImageView> ref = new java.lang.ref.WeakReference<>(this);
                            cache.requestSvgAsync(url, media.svgBytes(), physW, physH, () -> {
                                HiDpiImageView view = ref.get();
                                if (view != null) {
                                    if (reqKey.equals(view.inFlightKey)) {
                                        view.inFlightKey = null;
                                    }
                                    if (view.isDisplayable()) {
                                        view.repaint();
                                    }
                                }
                            });
                        }
                    } else if (media.rasterImage() != null) {
                        physImg = cache.peekScaledRaster(url, media.rasterImage(), physW, physH);
                        if (physImg == null && !reqKey.equals(inFlightKey)) {
                            inFlightKey = reqKey;
                            java.lang.ref.WeakReference<HiDpiImageView> ref = new java.lang.ref.WeakReference<>(this);
                            cache.requestRasterAsync(url, media.rasterImage(), physW, physH, () -> {
                                HiDpiImageView view = ref.get();
                                if (view != null) {
                                    if (reqKey.equals(view.inFlightKey)) {
                                        view.inFlightKey = null;
                                    }
                                    if (view.isDisplayable()) {
                                        view.repaint();
                                    }
                                }
                            });
                        }
                    }
                }

                if (physImg != null && Math.abs(tx.getShearX()) < 1e-6 && Math.abs(tx.getShearY()) < 1e-6) {
                    // Paint 1:1 on the exact physical device pixel grid — zero Swing resampling.
                    int devX = (int) Math.round(tx.getTranslateX());
                    int devY = (int) Math.round(tx.getTranslateY());
                    g.setTransform(new java.awt.geom.AffineTransform());
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.drawImage(physImg, devX, devY, physW, physH, null);
                } else if (physImg != null) {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.drawImage(physImg, 0, 0, logicalW, logicalH, null);
                } else if (media.rasterImage() != null) {
                    // Ultra-fast temporary fallback (<1ms on EDT) while progressive bicubic downsampling runs off-EDT.
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g.drawImage(media.rasterImage(), 0, 0, logicalW, logicalH, null);
                } else if (media.icon() != null) {
                    // Instant 1x SVG fallback while exact HiDPI physical-pixel SVG rasterizes off-EDT.
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(media.icon().getImage(), 0, 0, logicalW, logicalH, null);
                }
            } finally {
                g.dispose();
            }
        }
    }

    /** Forces long unspaced tokens (such as URLs) to wrap instead of widening the layout. */
    private static final class WrapEditorKit extends StyledEditorKit {
        private static final ViewFactory FACTORY = new WrapViewFactory();

        @Override
        public ViewFactory getViewFactory() {
            return FACTORY;
        }
    }

    private static final class WrapViewFactory implements ViewFactory {
        @Override
        public View create(Element elem) {
            String kind = elem.getName();
            if (kind != null) {
                switch (kind) {
                    case AbstractDocument.ContentElementName -> {
                        return new WrapLabelView(elem);
                    }
                    case AbstractDocument.ParagraphElementName -> {
                        return new ParagraphView(elem);
                    }
                    case AbstractDocument.SectionElementName -> {
                        return new BoxView(elem, View.Y_AXIS);
                    }
                    case StyleConstants.ComponentElementName -> {
                        return new ComponentView(elem);
                    }
                    case StyleConstants.IconElementName -> {
                        return new IconView(elem);
                    }
                }
            }
            return new LabelView(elem);
        }
    }

    private static final class WrapLabelView extends LabelView {
        WrapLabelView(Element elem) {
            super(elem);
        }

        @Override
        public float getMinimumSpan(int axis) {
            return axis == View.X_AXIS ? 0f : super.getMinimumSpan(axis);
        }
    }
}
