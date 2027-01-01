package dev.saltupdater.ui;

import dev.saltupdater.core.PendingRestartStore;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of global Main Window chrome, navigation, badge counts,
 * theme settings, and currently open sub-window keys.
 *
 * <p>Does NOT duplicate list/detail/download/settings data already owned by
 * Phase 3–5 controllers.</p>
 */
public final class MainWindowSnapshot {
    public enum Page {
        INSTALLED("已安装插件"),
        MARKET("插件市场");

        public final String label;

        Page(String label) {
            this.label = label;
        }
    }

    public final Page activePage;
    public final String statusText;
    public final String progressDetail;
    public final int totalInstalledCount;
    public final int updatableCount;
    public final int activeDownloadCount;
    public final String activeDownloadSummary;
    public final boolean batchRunning;
    public final boolean darkMode;
    public final int fontScale;
    public final Set<String> openSubWindows;
    public final List<PendingRestartStore.Entry> pendingRestarts;

    public MainWindowSnapshot(
            Page activePage,
            String statusText,
            String progressDetail,
            int totalInstalledCount,
            int updatableCount,
            int activeDownloadCount,
            boolean batchRunning,
            boolean darkMode,
            int fontScale,
            Set<String> openSubWindows) {
        this(activePage, statusText, progressDetail, totalInstalledCount, updatableCount,
                activeDownloadCount, "", batchRunning, darkMode, fontScale, openSubWindows, List.of());
    }

    public MainWindowSnapshot(
            Page activePage,
            String statusText,
            String progressDetail,
            int totalInstalledCount,
            int updatableCount,
            int activeDownloadCount,
            String activeDownloadSummary,
            boolean batchRunning,
            boolean darkMode,
            int fontScale,
            Set<String> openSubWindows) {
        this(activePage, statusText, progressDetail, totalInstalledCount, updatableCount,
                activeDownloadCount, activeDownloadSummary, batchRunning, darkMode, fontScale, openSubWindows, List.of());
    }

    public MainWindowSnapshot(
            Page activePage,
            String statusText,
            String progressDetail,
            int totalInstalledCount,
            int updatableCount,
            int activeDownloadCount,
            String activeDownloadSummary,
            boolean batchRunning,
            boolean darkMode,
            int fontScale,
            Set<String> openSubWindows,
            List<PendingRestartStore.Entry> pendingRestarts) {
        this.activePage = activePage != null ? activePage : Page.INSTALLED;
        this.statusText = statusText == null ? "" : statusText;
        this.progressDetail = progressDetail == null ? "" : progressDetail;
        this.totalInstalledCount = Math.max(0, totalInstalledCount);
        this.updatableCount = Math.max(0, updatableCount);
        this.activeDownloadCount = Math.max(0, activeDownloadCount);
        this.activeDownloadSummary = activeDownloadSummary == null ? "" : activeDownloadSummary;
        this.batchRunning = batchRunning;
        this.darkMode = darkMode;
        this.fontScale = Math.max(85, Math.min(125, fontScale));
        this.openSubWindows = openSubWindows == null ? Set.of() : Set.copyOf(openSubWindows);
        this.pendingRestarts = pendingRestarts == null ? List.of() : List.copyOf(pendingRestarts);
    }

    public static MainWindowSnapshot initial(boolean darkMode, int fontScale) {
        return new MainWindowSnapshot(
                Page.INSTALLED,
                "已安装模组",
                "检查本地模组的 GitHub Releases",
                0, 0, 0, false,
                darkMode, fontScale, Set.of()
        );
    }

    public boolean sameContent(MainWindowSnapshot other) {
        if (this == other) return true;
        if (other == null) return false;
        return activePage == other.activePage
                && totalInstalledCount == other.totalInstalledCount
                && updatableCount == other.updatableCount
                && activeDownloadCount == other.activeDownloadCount
                && Objects.equals(activeDownloadSummary, other.activeDownloadSummary)
                && batchRunning == other.batchRunning
                && darkMode == other.darkMode
                && fontScale == other.fontScale
                && Objects.equals(statusText, other.statusText)
                && Objects.equals(progressDetail, other.progressDetail)
                && Objects.equals(openSubWindows, other.openSubWindows)
                && Objects.equals(pendingRestarts, other.pendingRestarts);
    }
}
