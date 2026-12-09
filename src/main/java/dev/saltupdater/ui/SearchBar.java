package dev.saltupdater.ui;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Dimension;

/** 52px search field with a right-hand divider and result count. */
public final class SearchBar extends JPanel {
    private final SearchField field;
    private final JLabel count = new JLabel("0 个结果");

    public SearchBar(Theme theme) {
        super(new BorderLayout(0, 0));
        setOpaque(false);
        setPreferredSize(new Dimension(0, UiSpec.SEARCH_HEIGHT));
        field = new SearchField(theme, "搜索插件名称、作者、功能介绍...");
        field.setPreferredSize(new Dimension(0, UiSpec.SEARCH_HEIGHT));
        add(field, BorderLayout.CENTER);

        JPanel result = new JPanel(new BorderLayout());
        result.setOpaque(false);
        result.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 22, 0, 0));
        result.setPreferredSize(new Dimension(112, UiSpec.SEARCH_HEIGHT));
        count.setFont(theme.body14);
        count.setForeground(theme.muted);
        count.setHorizontalAlignment(JLabel.LEFT);
        result.add(count, BorderLayout.CENTER);
        add(result, BorderLayout.EAST);
    }

    public String getText() {
        return field.getText();
    }

    public void addDocumentListener(DocumentListener listener) {
        field.getDocument().addDocumentListener(listener);
    }

    public void setCount(int visible) {
        count.setText(visible + " 个结果");
    }

    public void requestFieldFocus() {
        field.requestFocusInWindow();
    }
}
