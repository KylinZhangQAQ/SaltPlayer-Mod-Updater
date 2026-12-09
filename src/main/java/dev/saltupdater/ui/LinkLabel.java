package dev.saltupdater.ui;

import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Clickable link that keeps the full URL and wraps long text instead of truncating. */
public final class LinkLabel extends AutoWrapLabel {
    private final Theme theme;
    private String url = "";

    public LinkLabel(Theme theme) {
        this.theme = theme;
        setForeground(theme.accent);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(theme.body);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                UiUtil.open(url);
            }

            @Override
            public void mouseEntered(MouseEvent event) {
                setForeground(theme.accentBlue);
            }

            @Override
            public void mouseExited(MouseEvent event) {
                setForeground(theme.accent);
            }
        });
    }

    public void setUrl(String url, String label) {
        this.url = url == null ? "" : url;
        setPlainText(label == null ? "" : label);
        setToolTipText(this.url);
    }
}
