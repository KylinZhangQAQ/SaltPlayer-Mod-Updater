package dev.saltupdater.ui;

/** Single source of geometry for the installed list and the market list. */
public final class UiSpec {
    public static final int PAGE_MARGIN = 18;
    public static final double SPLIT_RATIO = 0.584;
    public static final int SPLIT_DIVIDER = 17;
    public static final int CARD_RADIUS = 24;
    public static final int CARD_PADDING = 20;
    public static final int CARD_BOTTOM = 12;

    public static final int SEARCH_HEIGHT = 52;
    public static final int SEARCH_RADIUS = 24;

    public static final int ROW_HEIGHT = 101;
    public static final int ROW_PADDING_X = 16;
    public static final int ROW_PADDING_TOP = 14;
    public static final int ROW_PADDING_BOTTOM = 10;
    public static final int ROW_RADIUS = 14;

    public static final int AVATAR_SIZE = 64;
    public static final int AVATAR_RADIUS = 16;

    /** Keeps the corner curvature identical when avatars are shown at different sizes. */
    public static int avatarRadius(int size) {
        return Math.max(6, Math.round(size * 0.18f));
    }
    public static final int RIGHT_WIDTH = 132;
    public static final int RIGHT_INSET = 6;

    private UiSpec() {
    }
}
