package dev.saltupdater.core;

import java.nio.file.Path;

/** Immutable description of one installed workshop mod. */
public final class ModInfo {
    public final String id;
    public final String name;
    public final String version;
    public final String provider;
    public final String description;
    public final String openSourceUrl;
    public final String dirName;
    public final Path installDir;
    public final Path packageFile;
    public final boolean enabled;
    public final boolean packageOnly;
    public final boolean hasConfig;

    public ModInfo(String id, String name, String version, String provider, String description,
                   String openSourceUrl, String dirName, Path installDir, Path packageFile,
                   boolean enabled, boolean packageOnly) {
        this(id, name, version, provider, description, openSourceUrl, dirName, installDir,
                packageFile, enabled, packageOnly, false);
    }

    public ModInfo(String id, String name, String version, String provider, String description,
                   String openSourceUrl, String dirName, Path installDir, Path packageFile,
                   boolean enabled, boolean packageOnly, boolean hasConfig) {
        this.id = id;
        this.name = name;
        this.version = version;
        this.provider = provider;
        this.description = description;
        this.openSourceUrl = openSourceUrl;
        this.dirName = dirName;
        this.installDir = installDir;
        this.packageFile = packageFile;
        this.enabled = enabled;
        this.packageOnly = packageOnly;
        this.hasConfig = hasConfig;
    }

    public String displayName() {
        return name == null || name.isBlank() ? id : name;
    }

    public String repoCandidate() {
        return openSourceUrl == null ? "" : openSourceUrl.trim();
    }

    public Version parsedVersion() {
        return Version.parse(version);
    }

    @Override
    public String toString() {
        return displayName() + " " + version + " (" + id + ")";
    }
}
