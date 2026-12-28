package dev.saltupdater.ui;

import java.util.List;
import java.util.Objects;

/**
 * Immutable overall state for the Compose Market window.
 */
public final class MarketState {
    public final long searchGeneration;
    public final long searchRevision;
    public final String query;
    public final String sourceFilter; // ALL, GITHUB, STEAM
    public final String category;     // ALL, 功能, 界面, 下载, 歌词, 其他
    public final String sortMode;     // RECOMMENDED, STARS, SUBSCRIPTIONS, UPDATED, NAME
    public final boolean loading;
    public final int githubTotalCount;
    public final int steamTotalCount;
    public final List<MarketItemSnapshot> items;
    public final String selectedKey;
    public final String errorText;
    public final String statusText;
    public final long updatedAtMs;

    public MarketState(
            long searchGeneration,
            String query,
            String sourceFilter,
            String category,
            String sortMode,
            boolean loading,
            int githubTotalCount,
            int steamTotalCount,
            List<MarketItemSnapshot> items,
            String selectedKey,
            String errorText,
            String statusText,
            long updatedAtMs) {
        this(searchGeneration, 0L, query, sourceFilter, category, sortMode,
                loading, githubTotalCount, steamTotalCount, items, selectedKey,
                errorText, statusText, updatedAtMs);
    }

    public MarketState(
            long searchGeneration,
            long searchRevision,
            String query,
            String sourceFilter,
            String category,
            String sortMode,
            boolean loading,
            int githubTotalCount,
            int steamTotalCount,
            List<MarketItemSnapshot> items,
            String selectedKey,
            String errorText,
            String statusText,
            long updatedAtMs) {
        this.searchGeneration = searchGeneration;
        this.searchRevision = searchRevision;
        this.query = query == null ? "" : query;
        this.sourceFilter = sourceFilter == null ? "ALL" : sourceFilter;
        this.category = category == null ? "ALL" : category;
        this.sortMode = sortMode == null ? "RECOMMENDED" : sortMode;
        this.loading = loading;
        this.githubTotalCount = githubTotalCount;
        this.steamTotalCount = steamTotalCount;
        this.items = items == null ? List.of() : List.copyOf(items);
        this.selectedKey = selectedKey == null ? "" : selectedKey;
        this.errorText = errorText == null ? "" : errorText;
        this.statusText = statusText == null ? "" : statusText;
        this.updatedAtMs = updatedAtMs;
    }

    public static MarketState empty() {
        return new MarketState(0L, "", "ALL", "ALL", "RECOMMENDED", false, 0, 0,
                List.of(), "", "", "输入关键词搜索 GitHub 与 Steam 插件", System.currentTimeMillis());
    }

    public MarketItemSnapshot selectedItem() {
        if (selectedKey.isEmpty()) return null;
        for (MarketItemSnapshot item : items) {
            if (selectedKey.equals(item.itemKey)) {
                return item;
            }
        }
        return null;
    }

    public boolean sameVisualState(MarketState other) {
        if (this == other) return true;
        if (other == null) return false;
        if (searchGeneration != other.searchGeneration
                || searchRevision != other.searchRevision
                || loading != other.loading
                || githubTotalCount != other.githubTotalCount
                || steamTotalCount != other.steamTotalCount
                || items.size() != other.items.size()
                || !Objects.equals(query, other.query)
                || !Objects.equals(sourceFilter, other.sourceFilter)
                || !Objects.equals(category, other.category)
                || !Objects.equals(sortMode, other.sortMode)
                || !Objects.equals(selectedKey, other.selectedKey)
                || !Objects.equals(errorText, other.errorText)
                || !Objects.equals(statusText, other.statusText)) {
            return false;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).sameContent(other.items.get(i))) {
                return false;
            }
        }
        return true;
    }
}
