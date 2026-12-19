package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** Search, category chips and the 101px installed-plugin row list. */
public final class InstalledListPanel extends JPanel {
    private static final String[] CATEGORIES = {
            "全部", "功能增强", "界面美化", "下载工具", "歌词增强", "其他"
    };

    private final Theme theme;
    private final ImageCache images;
    private final boolean ownsImages;
    private final SearchBar searchBar;
    private final JPanel rowsPanel = new JPanel() {
        @Override
        public void paint(java.awt.Graphics graphics) {
            java.awt.Graphics2D clipped = (java.awt.Graphics2D) graphics.create();
            try {
                if (scroll != null) {
                    java.awt.Rectangle view = scroll.getViewport().getViewRect();
                    clipped.clipRect(view.x, view.y, view.width, view.height);
                }
                super.paint(clipped);
            } finally {
                clipped.dispose();
            }
        }
    };
    private final JScrollPane scroll;
    private final javax.swing.Timer retryTimer;
    private final List<FilterChip> chips = new ArrayList<>();
    private final List<ModRow> allRows = new ArrayList<>();
    private final Map<ModRow, PluginRowPanel> panels = new LinkedHashMap<>();
    private Consumer<ModRow> onSelect = row -> { };
    private Consumer<ModRow> ignoreThis = row -> { };
    private Consumer<ModRow> ignorePermanent = row -> { };
    private Consumer<ModRow> restoreIgnore = row -> { };
    private ModRow selected;
    private String query = "";
    private String category = "全部";

    public InstalledListPanel(Theme theme, dev.saltupdater.core.Settings settings) {
        this(theme, new ImageCache(settings, theme), true);
    }

    public InstalledListPanel(Theme theme, ImageCache sharedImages) {
        this(theme, sharedImages, false);
    }

    private InstalledListPanel(Theme theme, ImageCache images, boolean ownsImages) {
        super(new BorderLayout(0, 16));
        this.theme = theme;
        this.images = images;
        this.ownsImages = ownsImages;
        this.retryTimer = new javax.swing.Timer(1400, event -> refreshPanels());
        this.retryTimer.setRepeats(false);
        setOpaque(false);
        setFocusable(true);
        setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyPressed(java.awt.event.KeyEvent event) {
                java.util.List<ModRow> visible = new ArrayList<>(panels.keySet());
                if (visible.isEmpty()) {
                    return;
                }
                int index = selected == null ? -1 : visible.indexOf(selected);
                if (event.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN) {
                    selectRow(visible.get(Math.min(visible.size() - 1, index + 1)));
                    event.consume();
                } else if (event.getKeyCode() == java.awt.event.KeyEvent.VK_UP) {
                    selectRow(visible.get(Math.max(0, index - 1)));
                    event.consume();
                }
            }
        });

        JPanel top = new JPanel();
        top.setOpaque(true);
        top.setBackground(theme.surfaceStrong);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        searchBar = new SearchBar(theme);
        searchBar.setAlignmentX(LEFT_ALIGNMENT);
        top.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        top.add(searchBar);
        top.add(Box.createVerticalStrut(19));
        JPanel chipRow = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 0));
        chipRow.setOpaque(true);
        chipRow.setBackground(theme.surfaceStrong);
        chipRow.setAlignmentX(LEFT_ALIGNMENT);
        for (String name : CATEGORIES) {
            FilterChip chip = new FilterChip(name, theme);
            chip.setSelectedChip(name.equals(category));
            chip.addActionListener(event -> {
                category = name;
                for (FilterChip item : chips) {
                    item.setSelectedChip(item == chip);
                }
                rebuild();
            });
            chips.add(chip);
            chipRow.add(chip);
        }
        top.add(chipRow);
        add(top, BorderLayout.NORTH);

        rowsPanel.setOpaque(true);
        rowsPanel.setBackground(theme.surfaceStrong);
        rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
        scroll = new JScrollPane(rowsPanel);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        ModernScrollBarUI.apply(scroll, theme);
        // Solid opaque viewport enables hardware-accelerated BLIT_SCROLL_MODE without tearing.
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(theme.surfaceStrong);
        scroll.getViewport().setScrollMode(javax.swing.JViewport.BLIT_SCROLL_MODE);
        JScrollBar bar = scroll.getVerticalScrollBar();
        ScrollSpec.configure(bar);
        bar.setPreferredSize(new Dimension(8, 8));
        SmoothScrollController.install(scroll, SmoothScrollController.Profile.LIST);
        add(scroll, BorderLayout.CENTER);

        searchBar.addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                query = searchBar.getText();
                rebuild();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                query = searchBar.getText();
                rebuild();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                query = searchBar.getText();
                rebuild();
            }
        });
    }

    public void setSelectionListener(Consumer<ModRow> listener) {
        onSelect = listener == null ? row -> { } : listener;
    }

    public void setIgnoreHandlers(Consumer<ModRow> ignoreThis,
                                  Consumer<ModRow> ignorePermanent,
                                  Consumer<ModRow> restoreIgnore) {
        this.ignoreThis = ignoreThis == null ? row -> { } : ignoreThis;
        this.ignorePermanent = ignorePermanent == null ? row -> { } : ignorePermanent;
        this.restoreIgnore = restoreIgnore == null ? row -> { } : restoreIgnore;
    }

    public void setRows(List<ModRow> rows) {
        allRows.clear();
        if (rows != null) {
            allRows.addAll(rows);
        }
        selected = null;
        rebuild();
    }

    public List<ModRow> rows() {
        return List.copyOf(allRows);
    }

    public ModRow selectedRow() {
        return selected;
    }

    public void selectFirst() {
        if (!panels.isEmpty()) {
            selectRow(panels.keySet().iterator().next());
        } else {
            selected = null;
            onSelect.accept(null);
        }
    }

    public void selectRow(ModRow row) {
        if (row == null || !panels.containsKey(row)) {
            return;
        }
        selected = row;
        for (Map.Entry<ModRow, PluginRowPanel> entry : panels.entrySet()) {
            entry.getValue().setSelectedRow(entry.getKey() == selected);
        }
        onSelect.accept(selected);
        // Selection only changes the highlighted row; never move the viewport.
    }

    public void refreshRow(ModRow row) {
        PluginRowPanel panel = panels.get(row);
        if (panel != null) {
            panel.update(row);
        }
    }

    public void requestSearchFocus() {
        searchBar.requestFieldFocus();
    }

    private void rebuild() {
        ModRow keep = selected;
        rowsPanel.removeAll();
        panels.clear();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        retryTimer.restart();
        for (ModRow row : allRows) {
            if (!matchesCategory(row) || !matchesQuery(row, needle)) {
                continue;
            }
            PluginRowPanel panel = new PluginRowPanel(row, theme, images, () -> selectRow(row),
                    ignoreThis, ignorePermanent, restoreIgnore);
            panel.setAlignmentX(LEFT_ALIGNMENT);
            panel.setSelectedRow(row == keep);
            panels.put(row, panel);
            rowsPanel.add(panel);
        }
        if (panels.isEmpty()) {
            JLabel empty = new JLabel("没有找到匹配的插件");
            empty.setFont(theme.body14);
            empty.setForeground(theme.muted);
            empty.setBorder(BorderFactory.createEmptyBorder(38, 26, 20, 20));
            empty.setAlignmentX(LEFT_ALIGNMENT);
            rowsPanel.add(empty);
        }
        searchBar.setCount(panels.size());
        rowsPanel.revalidate();
        rowsPanel.repaint();
        if (keep != null && panels.containsKey(keep)) {
            selected = keep;
        } else if (!panels.isEmpty()) {
            selected = panels.keySet().iterator().next();
            panels.get(selected).setSelectedRow(true);
            onSelect.accept(selected);
        } else {
            selected = null;
            onSelect.accept(null);
        }
        SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
    }

    private void refreshPanels() {
        for (Map.Entry<ModRow, PluginRowPanel> entry : panels.entrySet()) {
            entry.getValue().update(entry.getKey());
        }
    }

    public void close() {
        retryTimer.stop();
        if (ownsImages && images != null) {
            images.close();
        }
    }

    private boolean matchesQuery(ModRow row, String needle) {
        if (needle.isEmpty()) {
            return true;
        }
        String haystack = (row.mod.displayName() + " " + row.mod.id + " " + row.mod.provider
                + " " + row.mod.version + " " + row.repoUrl + " " + row.message + " "
                + (row.mod.description == null ? "" : row.mod.description))
                .toLowerCase(Locale.ROOT);
        return haystack.contains(needle);
    }

    private boolean matchesCategory(ModRow row) {
        if ("全部".equals(category)) {
            return true;
        }
        String text = (row.mod.displayName() + " " + row.mod.description + " "
                + row.mod.id + " " + row.message).toLowerCase(Locale.ROOT);
        return switch (category) {
            case "功能增强" -> containsAny(text, "增强", "功能", "控制", "自动", "检测", "统计");
            case "界面美化" -> containsAny(text, "美化", "界面", "主题", "样式", "外观", "皮肤");
            case "下载工具" -> containsAny(text, "下载", "工具", "导入", "导出", "转换");
            case "歌词增强" -> containsAny(text, "歌词", "lyrics", "翻译", "音译");
            default -> !containsAny(text, "增强", "功能", "控制", "自动", "检测", "统计",
                    "美化", "界面", "主题", "样式", "外观", "皮肤",
                    "下载", "工具", "导入", "导出", "转换",
                    "歌词", "lyrics", "翻译", "音译");
        };
    }

    private boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
