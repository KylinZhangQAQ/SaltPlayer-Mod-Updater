package dev.saltupdater.ui;

import java.util.Objects;

/**
 * Immutable overall state for the Compose Main Window.
 */
public final class MainWindowState {
    public final long navigationGeneration;
    public final MainWindowSnapshot snapshot;
    public final String globalNotice;
    public final String globalError;
    public final boolean windowVisible;
    public final long updatedAtMs;

    public MainWindowState(
            long navigationGeneration,
            MainWindowSnapshot snapshot,
            String globalNotice,
            String globalError,
            boolean windowVisible,
            long updatedAtMs) {
        this.navigationGeneration = navigationGeneration;
        this.snapshot = snapshot != null ? snapshot : MainWindowSnapshot.initial(false, 100);
        this.globalNotice = globalNotice == null ? "" : globalNotice;
        this.globalError = globalError == null ? "" : globalError;
        this.windowVisible = windowVisible;
        this.updatedAtMs = updatedAtMs;
    }

    public static MainWindowState initial(boolean darkMode, int fontScale) {
        return new MainWindowState(
                0L, MainWindowSnapshot.initial(darkMode, fontScale),
                "", "", false, System.currentTimeMillis()
        );
    }

    public boolean sameVisualState(MainWindowState other) {
        if (this == other) return true;
        if (other == null) return false;
        return navigationGeneration == other.navigationGeneration
                && windowVisible == other.windowVisible
                && snapshot.sameContent(other.snapshot)
                && Objects.equals(globalNotice, other.globalNotice)
                && Objects.equals(globalError, other.globalError);
    }
}
