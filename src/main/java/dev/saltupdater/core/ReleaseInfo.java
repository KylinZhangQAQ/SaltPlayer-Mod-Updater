package dev.saltupdater.core;

import java.util.List;

/** Parsed GitHub release metadata. */
public record ReleaseInfo(
        String tag,
        String name,
        String body,
        String htmlUrl,
        boolean prerelease,
        String publishedAt,
        Version version,
        List<AssetInfo> assets
) {
    public String displayVersion() {
        return version == null ? tag : version.display();
    }

    public String title() {
        return name == null || name.isBlank() ? tag : name;
    }
}
