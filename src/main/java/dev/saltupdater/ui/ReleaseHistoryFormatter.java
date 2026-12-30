package dev.saltupdater.ui;

import dev.saltupdater.core.AssetInfo;
import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.Version;

import java.util.List;

/**
 * Shared formatting and classification helpers for Release history menus
 * across Market and Installed plugin views.
 */
public final class ReleaseHistoryFormatter {
    public static final String EMPTY_RELEASE_NOTES_PLACEHOLDER = "该版本暂无更新日志";

    private ReleaseHistoryFormatter() {
    }

    /** Returns trimmed Markdown release notes from {@code release.body()}, or empty string if absent. */
    public static String normalizeReleaseNotes(ReleaseInfo release) {
        if (release == null || release.body() == null) {
            return "";
        }
        return release.body().trim();
    }

    /** Returns true if the release contains at least one installable .spmod or .zip asset. */
    public static boolean hasInstallableAsset(ReleaseInfo release) {
        if (release == null || release.assets() == null) {
            return false;
        }
        for (AssetInfo asset : release.assets()) {
            if (asset != null && GitHubClient.isPackageAsset(asset.name())) {
                return true;
            }
        }
        return false;
    }

    /** Returns true if the given release matches the currently installed version. */
    public static boolean isInstalledVersion(String installedVersion, ReleaseInfo release) {
        if (installedVersion == null || installedVersion.isBlank() || release == null) {
            return false;
        }
        Version installed = Version.parse(installedVersion.trim());
        Version target = release.version();
        if (installed != null && target != null) {
            return installed.compareTo(target) == 0;
        }
        String normInstalled = normalizeVersionText(installedVersion);
        String normRelease = normalizeVersionText(release.displayVersion());
        return !normInstalled.isEmpty() && normInstalled.equalsIgnoreCase(normRelease);
    }

    /** Returns true if the given release is the newest release in the list. */
    public static boolean isLatestRelease(ReleaseInfo release, List<ReleaseInfo> allReleases) {
        if (release == null || allReleases == null || allReleases.isEmpty()) {
            return false;
        }
        ReleaseInfo newest = GitHubClient.newestByPublished(allReleases);
        if (newest == null) {
            return false;
        }
        if (newest == release) {
            return true;
        }
        return newest.tag() != null && newest.tag().equals(release.tag());
    }

    /**
     * Classifies the relation between installedVersion and target release:
     * negative = downgrade, 0 = same version (reinstall), positive = upgrade.
     */
    public static int compareToInstalled(String installedVersion, ReleaseInfo release) {
        if (installedVersion == null || installedVersion.isBlank() || release == null) {
            return 1;
        }
        Version installed = Version.parse(installedVersion.trim());
        Version target = release.version();
        if (installed != null && target != null) {
            return target.compareTo(installed);
        }
        if (isInstalledVersion(installedVersion, release)) {
            return 0;
        }
        return 1;
    }

    /** Formats ISO-8601 publishedAt timestamp (e.g. 2026-12-25T10:20:30Z) into compact date text. */
    public static String formatPublishedDate(String publishedAt) {
        if (publishedAt == null || publishedAt.isBlank()) {
            return "";
        }
        String cleaned = publishedAt.trim().replace('T', ' ');
        if (cleaned.endsWith("Z")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.length() >= 10) {
            return cleaned.substring(0, 10);
        }
        return cleaned;
    }

    private static String normalizeVersionText(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("v") || trimmed.startsWith("V")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed;
    }
}
