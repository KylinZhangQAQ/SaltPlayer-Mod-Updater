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

    /**
     * Authoritative installation and runtime status for a market entry, fused from
     * local disk scan and live host PF4J PluginState.
     */
    public enum InstallStatus {
        NOT_INSTALLED("待安装"),
        INSTALLED_STARTED("已安装 · 已启用"),
        INSTALLED_DISABLED("已安装 · 未启用"),
        FAILED("安装失败");

        public final String label;

        InstallStatus(String label) {
            this.label = label;
        }

        public boolean isInstalled() {
            return this == INSTALLED_STARTED || this == INSTALLED_DISABLED;
        }
    }

    public final String itemKey;
    public final Source source;
    public final String title;
    public final String author;
    public final String description;
    /**
     * Full, reader-facing description for the market detail pane. List rows keep using the
     * compact, whitespace-collapsed {@link #description} summary.
     */
    public final String detailDescription;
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
    public final InstallStatus installStatus;
    public final String installStatusDetail;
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
                installed ? InstallStatus.INSTALLED_STARTED : InstallStatus.NOT_INSTALLED, "",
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
        this(itemKey, source, title, author, description, avatarUrl, avatarInitial, url, repoSlug,
                metricText, updatedText, sortMetric, sortUpdatedKey, installed, installedVersion,
                installed ? InstallStatus.INSTALLED_STARTED : InstallStatus.NOT_INSTALLED, "",
                updateAvailable, downloading, downloadPercent, hasReadme);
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
            InstallStatus installStatus,
            String installStatusDetail,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent,
            boolean hasReadme) {
        this(itemKey, source, title, author, description, description, avatarUrl, avatarInitial, url, repoSlug,
                metricText, updatedText, sortMetric, sortUpdatedKey, installed, installedVersion,
                installStatus, installStatusDetail, updateAvailable, downloading, downloadPercent, hasReadme);
    }

    public MarketItemSnapshot(
            String itemKey,
            Source source,
            String title,
            String author,
            String description,
            String detailDescription,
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
            InstallStatus installStatus,
            String installStatusDetail,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent,
            boolean hasReadme) {
        this.itemKey = safe(itemKey);
        this.source = source != null ? source : Source.GITHUB;
        this.title = safe(title);
        this.author = safe(author);
        this.description = safe(description);
        this.detailDescription = safe(detailDescription);
        this.avatarUrl = safe(avatarUrl);
        this.avatarInitial = safe(avatarInitial);
        this.url = safe(url);
        this.repoSlug = safe(repoSlug);
        this.metricText = safe(metricText);
        this.updatedText = safe(updatedText);
        this.sortMetric = sortMetric;
        this.sortUpdatedKey = safe(sortUpdatedKey);
        InstallStatus resolvedStatus = installStatus != null
                ? installStatus
                : (installed ? InstallStatus.INSTALLED_STARTED : InstallStatus.NOT_INSTALLED);
        this.installStatus = resolvedStatus;
        this.installStatusDetail = safe(installStatusDetail);
        this.installed = resolvedStatus.isInstalled();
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
        return fromGitHub(
                item,
                installed ? InstallStatus.INSTALLED_STARTED : InstallStatus.NOT_INSTALLED,
                installedVersion,
                "",
                updateAvailable,
                downloading,
                downloadPercent);
    }

    public static MarketItemSnapshot fromGitHub(
            GitHubRepoItem item,
            InstallStatus installStatus,
            String installedVersion,
            String installStatusDetail,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent) {
        String title = safe(item.fullName()).isBlank() ? safe(item.name()) : safe(item.fullName());
        String initial = title.isEmpty() ? "G" : title.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        String slug = item.repo() != null ? safe(item.repo().slug()) : safe(item.fullName());
        String updated = safe(item.updatedAt());
        String updatedShort = updated.length() >= 10 ? updated.substring(0, 10) : (updated.isEmpty() ? "-" : updated);
        InstallStatus st = installStatus != null ? installStatus : InstallStatus.NOT_INSTALLED;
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
                st.isInstalled(),
                installedVersion,
                st,
                installStatusDetail,
                updateAvailable,
                downloading,
                downloadPercent,
                !slug.isEmpty()
        );
    }

    public boolean hasLinkedGitHub() {
        return source == Source.STEAM && !repoSlug.isBlank();
    }

    public boolean canInstallFromGitHub() {
        return source == Source.GITHUB || hasLinkedGitHub();
    }

    /**
     * Repository page used to resolve relative README images and links. Steam
     * entries linked to GitHub must use the GitHub repository, not the Steam
     * Workshop page, so preview and full-reader rendering resolve identically.
     */
    public String readmeRepoHtmlUrl() {
        return hasLinkedGitHub() ? "https://github.com/" + repoSlug : url;
    }

    public static MarketItemSnapshot fromSteam(
            SteamItem item,
            boolean installed,
            String installedVersion) {
        return fromSteam(
                item,
                installed ? InstallStatus.INSTALLED_STARTED : InstallStatus.NOT_INSTALLED,
                installedVersion,
                "",
                false,
                false,
                -1
        );
    }

    public static MarketItemSnapshot fromSteam(
            SteamItem item,
            InstallStatus installStatus,
            String installedVersion,
            String installStatusDetail,
            boolean updateAvailable,
            boolean downloading,
            int downloadPercent) {
        String title = safe(item.title());
        String initial = title.isEmpty() ? "S" : title.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        dev.saltupdater.core.RepoStore.GitHubRepo linkedRepo = item.githubRepo();
        String slug = linkedRepo != null ? safe(linkedRepo.slug()) : "";
        InstallStatus st = installStatus != null ? installStatus : InstallStatus.NOT_INSTALLED;
        return new MarketItemSnapshot(
                "steam:" + safe(item.id()),
                Source.STEAM,
                title,
                "Steam 创意工坊",
                item.snippet(220),
                item.detailDescription(),
                safe(item.previewUrl()),
                initial,
                safe(item.url()),
                slug,
                item.subscriptionsText(),
                item.updatedText(),
                Math.max(0L, item.subscriptions()),
                String.format("%012d", Math.max(0L, item.updatedAt())),
                st.isInstalled(),
                installedVersion,
                st,
                installStatusDetail,
                updateAvailable,
                downloading,
                downloadPercent,
                !slug.isEmpty()
        );
    }

    public boolean sameContent(MarketItemSnapshot other) {
        if (this == other) return true;
        if (other == null) return false;
        return source == other.source
                && installed == other.installed
                && installStatus == other.installStatus
                && updateAvailable == other.updateAvailable
                && downloading == other.downloading
                && downloadPercent == other.downloadPercent
                && hasReadme == other.hasReadme
                && sortMetric == other.sortMetric
                && Objects.equals(itemKey, other.itemKey)
                && Objects.equals(title, other.title)
                && Objects.equals(author, other.author)
                && Objects.equals(description, other.description)
                && Objects.equals(detailDescription, other.detailDescription)
                && Objects.equals(avatarUrl, other.avatarUrl)
                && Objects.equals(metricText, other.metricText)
                && Objects.equals(updatedText, other.updatedText)
                && Objects.equals(installedVersion, other.installedVersion)
                && Objects.equals(installStatusDetail, other.installStatusDetail);
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }
}
