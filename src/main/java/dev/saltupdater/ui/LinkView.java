package dev.saltupdater.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Clickable wrapped link; the full URL is shown instead of being truncated. */
public final class LinkView extends WrapTextView {
    private final Theme theme;
    private String url = "";

    public LinkView(Theme theme) {
        this.theme = theme;
        setTextColor(theme.accent);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                UiUtil.open(url);
            }

            @Override
            public void mouseEntered(MouseEvent event) {
                setTextColor(theme.accentBlue);
            }

            @Override
            public void mouseExited(MouseEvent event) {
                setTextColor(theme.accent);
            }
        });
    }

    public void setUrl(String url, String label) {
        this.url = url == null ? "" : url;
        setTextContent(label == null ? "" : label);
        setToolTipText(this.url);
    }
}
