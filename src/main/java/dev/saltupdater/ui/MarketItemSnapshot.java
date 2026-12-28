package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.SteamItem;

import java.util.Objects;

/**
 * Immutable, UI-agnostic snapshot of one plugin entry in the Market window
 * (either GitHub or Steam Workshop), enriched with live installed and download state.
 */
public final class MarketItemSnapshot {
    public enum Source {
        GITHUB("GitHub"),
        STEAM("Steam");

        public final String label;

        Source(String label) {
            this.label = label;
        }
    }

    public final String itemKey;
    public final Source source;
    public final String title;
    public final String author;
    public final String description;
    public final String avatarUrl;
    public final String avatarInitial;
    public final String url;
    public final String repoSlug;
    public final String metricText;
    public final String updatedText;
    public final long sortMetric;
    public final String sortUpdatedKey;

    public final boolean installed;
    public final String installedVersion;
    public final boolean updateAvailable;
    public final boolean downloading;
    public final int downloadPercent;
    public final boolean hasReadme;

    public MarketItemSnapshot(
            String itemKey,
            Source source,
            String title,
            String author,
            String description,
            String avatarUrl,
            String avatarInitial,
            String url,
            String repoSlug,
            String metricText,
            String updatedText,
            long sortMetric,
            String sortUpdatedKey,
            boolean installed,
            String installedVersion,
            boolean downloading,
            int downloadPercent,
            boolean hasReadme) {
        this(itemKey, source, title, author, description, avatarUrl, avatarInitial, url, repoSlug,
                metricText, updatedText, sortMetric, sortUpdatedKey, installed, installedVersion,
                false, downloading, downloadPercent, hasReadme);
    }

    public MarketItemSnapshot(
            String itemKey,
            Source source,
            String title,
            String author,
            String description,
            String avatarUrl,
            String avatarInitial,
            String url,
            String repoSlug,
            String metricText,
            String updatedText,
            long sortMetric,
            String sortUpdatedKey,
            boolean installed,
            String installedVersion,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent,
            boolean hasReadme) {
        this.itemKey = safe(itemKey);
        this.source = source != null ? source : Source.GITHUB;
        this.title = safe(title);
        this.author = safe(author);
        this.description = safe(description);
        this.avatarUrl = safe(avatarUrl);
        this.avatarInitial = safe(avatarInitial);
        this.url = safe(url);
        this.repoSlug = safe(repoSlug);
        this.metricText = safe(metricText);
        this.updatedText = safe(updatedText);
        this.sortMetric = sortMetric;
        this.sortUpdatedKey = safe(sortUpdatedKey);
        this.installed = installed;
        this.installedVersion = safe(installedVersion);
        this.updateAvailable = updateAvailable;
        this.downloading = downloading;
        this.downloadPercent = downloadPercent;
        this.hasReadme = hasReadme;
    }

    public static MarketItemSnapshot fromGitHub(
            GitHubRepoItem item,
            boolean installed,
            String installedVersion,
            boolean downloading,
            int downloadPercent) {
        return fromGitHub(item, installed, installedVersion, false, downloading, downloadPercent);
    }

    public static MarketItemSnapshot fromGitHub(
            GitHubRepoItem item,
            boolean installed,
            String installedVersion,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent) {
        String title = safe(item.fullName()).isBlank() ? safe(item.name()) : safe(item.fullName());
        String initial = title.isEmpty() ? "G" : title.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        String slug = item.repo() != null ? safe(item.repo().slug()) : safe(item.fullName());
        String updated = safe(item.updatedAt());
        String updatedShort = updated.length() >= 10 ? updated.substring(0, 10) : (updated.isEmpty() ? "-" : updated);
        return new MarketItemSnapshot(
                "gh:" + slug.toLowerCase(java.util.Locale.ROOT),
                Source.GITHUB,
                title,
                safe(item.owner()).isEmpty() ? "GitHub" : safe(item.owner()),
                item.shortDescription(220),
                safe(item.avatarUrl()),
                initial,
                safe(item.htmlUrl()),
                slug,
                "★ " + Math.max(0, item.stars()),
                updatedShort,
                Math.max(0L, item.stars()),
                updated,
                installed,
                installedVersion,
                updateAvailable,
                downloading,
                downloadPercent,
                !slug.isEmpty()
        );
    }

    public static MarketItemSnapshot fromSteam(
            SteamItem item,
            boolean installed,
            String installedVersion) {
        String title = safe(item.title());
        String initial = title.isEmpty() ? "S" : title.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        String ghUrl = safe(item.githubUrl());
        return new MarketItemSnapshot(
                "steam:" + safe(item.id()),
                Source.STEAM,
                title,
                "Steam 创意工坊",
                item.snippet(220),
                safe(item.previewUrl()),
                initial,
                safe(item.url()),
                ghUrl,
                item.subscriptionsText(),
                item.updatedText(),
                Math.max(0L, item.subscriptions()),
                String.format("%012d", Math.max(0L, item.updatedAt())),
                installed,
                installedVersion,
                false,
                -1,
                !ghUrl.isEmpty()
        );
    }

    public boolean sameContent(MarketItemSnapshot other) {
        if (this == other) return true;
        if (other == null) return false;
        return source == other.source
                && installed == other.installed
                && updateAvailable == other.updateAvailable
                && downloading == other.downloading
                && downloadPercent == other.downloadPercent
                && hasReadme == other.hasReadme
                && sortMetric == other.sortMetric
                && Objects.equals(itemKey, other.itemKey)
                && Objects.equals(title, other.title)
                && Objects.equals(author, other.author)
                && Objects.equals(description, other.description)
                && Objects.equals(avatarUrl, other.avatarUrl)
                && Objects.equals(metricText, other.metricText)
                && Objects.equals(updatedText, other.updatedText)
                && Objects.equals(installedVersion, other.installedVersion);
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }
}
