package dev.saltupdater.ui;

import java.util.List;
import java.util.Objects;

/**
 * Immutable overall state for the Compose Installed Plugins List window.
 */
public final class InstalledListState {
    public final String query;
    public final String category; // 全部, 功能增强, 界面美化, 下载工具, 歌词增强, 其他
    public final String sortMode; // STATUS, NAME, CHECKED
    public final boolean loading;
    public final int totalInstalledCount;
    public final int updatableCount;
    public final List<InstalledItemSnapshot> items;
    public final String selectedPluginId;
    public final String errorText;
    public final long updatedAtMs;

    public InstalledListState(
            String query,
            String category,
            String sortMode,
            boolean loading,
            int totalInstalledCount,
            int updatableCount,
            List<InstalledItemSnapshot> items,
            String selectedPluginId,
            String errorText,
            long updatedAtMs) {
        this.query = query == null ? "" : query;
        this.category = category == null ? "全部" : category;
        this.sortMode = sortMode == null ? "STATUS" : sortMode;
        this.loading = loading;
        this.totalInstalledCount = totalInstalledCount;
        this.updatableCount = updatableCount;
        this.items = items == null ? List.of() : List.copyOf(items);
        this.selectedPluginId = selectedPluginId == null ? "" : selectedPluginId;
        this.errorText = errorText == null ? "" : errorText;
        this.updatedAtMs = updatedAtMs;
    }

    public static InstalledListState empty() {
        return new InstalledListState("", "全部", "STATUS", false, 0, 0, List.of(), "", "", System.currentTimeMillis());
    }

    public boolean sameVisualState(InstalledListState other) {
        if (this == other) return true;
        if (other == null) return false;
        if (loading != other.loading
                || totalInstalledCount != other.totalInstalledCount
                || updatableCount != other.updatableCount
                || items.size() != other.items.size()
                || !Objects.equals(query, other.query)
                || !Objects.equals(category, other.category)
                || !Objects.equals(sortMode, other.sortMode)
                || !Objects.equals(selectedPluginId, other.selectedPluginId)
                || !Objects.equals(errorText, other.errorText)) {
            return false;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).sameContent(other.items.get(i))) return false;
        }
        return true;
    }
}
