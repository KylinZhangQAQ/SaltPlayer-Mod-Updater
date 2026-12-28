package dev.saltupdater.ui;

import dev.saltupdater.core.Settings;

import java.util.Objects;

/**
 * Immutable snapshot of all 12 user-editable {@link Settings} fields.
 * Clamps numeric fields identically to {@link Settings} to guarantee valid bounds.
 */
public final class SettingsSnapshot {
    public static final String DEFAULT_FONT_LABEL = "默认（跟随系统）";
    private static final String LEGACY_DEFAULT_FONT_LABEL = "思源黑体 VF";

    /** Normalizes default font labels (current and legacy 1.8.1/2.0.0) to empty string "". */
    public static String normalizeFontFamily(String raw) {
        String ff = raw == null ? "" : raw.trim();
        if (DEFAULT_FONT_LABEL.equals(ff) || LEGACY_DEFAULT_FONT_LABEL.equals(ff)) {
            return "";
        }
        return ff;
    }

    public final Settings.AutoCheckMode autoCheckMode;
    public final boolean includePrerelease;
    public final boolean autoRestart;
    public final boolean openOnStart;
    public final boolean titlebarButton;
    public final boolean backupEnabled;
    public final int maxBackups;
    public final String githubToken;
    public final String proxy;
    public final String fontFamily;
    public final int fontScale;
    public final int scrollSpeed;
    public final Settings.ThemeMode themeMode;
    public final int maxConcurrentDownloads;
    public final boolean festivalEasterEggsEnabled;
    public final boolean solarTermsEnabled;
    public final boolean easterEggsMasterEnabled;
    public final Settings.SmallYearRegion smallYearRegion;

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, Settings.ThemeMode.SYSTEM);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, Settings.DEFAULT_MAX_CONCURRENT_DOWNLOADS);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode,
            int maxConcurrentDownloads) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, true);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode,
            int maxConcurrentDownloads,
            boolean festivalEasterEggsEnabled) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled, true);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode,
            int maxConcurrentDownloads,
            boolean festivalEasterEggsEnabled,
            boolean solarTermsEnabled) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                solarTermsEnabled, true);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode,
            int maxConcurrentDownloads,
            boolean festivalEasterEggsEnabled,
            boolean solarTermsEnabled,
            boolean easterEggsMasterEnabled) {
        this(autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                solarTermsEnabled, easterEggsMasterEnabled, Settings.SmallYearRegion.SOUTHERN);
    }

    public SettingsSnapshot(
            Settings.AutoCheckMode autoCheckMode,
            boolean includePrerelease,
            boolean autoRestart,
            boolean openOnStart,
            boolean titlebarButton,
            boolean backupEnabled,
            int maxBackups,
            String githubToken,
            String proxy,
            String fontFamily,
            int fontScale,
            int scrollSpeed,
            Settings.ThemeMode themeMode,
            int maxConcurrentDownloads,
            boolean festivalEasterEggsEnabled,
            boolean solarTermsEnabled,
            boolean easterEggsMasterEnabled,
            Settings.SmallYearRegion smallYearRegion) {
        this.autoCheckMode = autoCheckMode != null ? autoCheckMode : Settings.AutoCheckMode.STARTUP;
        this.includePrerelease = includePrerelease;
        this.autoRestart = autoRestart;
        this.openOnStart = openOnStart;
        this.titlebarButton = titlebarButton;
        this.backupEnabled = backupEnabled;
        this.maxBackups = Math.max(1, Math.min(5, maxBackups));
        this.githubToken = githubToken == null ? "" : githubToken.trim();
        this.proxy = proxy == null ? "" : proxy.trim();
        this.fontFamily = normalizeFontFamily(fontFamily);
        this.fontScale = Settings.fontClamp(fontScale);
        this.scrollSpeed = Settings.scrollClamp(scrollSpeed);
        this.themeMode = themeMode != null ? themeMode : Settings.ThemeMode.SYSTEM;
        this.maxConcurrentDownloads = Settings.downloadConcurrencyClamp(maxConcurrentDownloads);
        this.festivalEasterEggsEnabled = festivalEasterEggsEnabled;
        this.solarTermsEnabled = solarTermsEnabled;
        this.easterEggsMasterEnabled = easterEggsMasterEnabled;
        this.smallYearRegion = smallYearRegion != null ? smallYearRegion : Settings.SmallYearRegion.SOUTHERN;
    }

    public SettingsSnapshot withThemeMode(Settings.ThemeMode mode) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, mode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                solarTermsEnabled, easterEggsMasterEnabled, smallYearRegion
        );
    }

    public SettingsSnapshot withMaxConcurrentDownloads(int count) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, count, festivalEasterEggsEnabled,
                solarTermsEnabled, easterEggsMasterEnabled, smallYearRegion
        );
    }

    public SettingsSnapshot withEasterEggsMasterEnabled(boolean enabled) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                solarTermsEnabled, enabled, smallYearRegion
        );
    }

    public SettingsSnapshot withFestivalEasterEggsEnabled(boolean enabled) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, enabled,
                solarTermsEnabled, easterEggsMasterEnabled, smallYearRegion
        );
    }

    public SettingsSnapshot withSolarTermsEnabled(boolean enabled) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                enabled, easterEggsMasterEnabled, smallYearRegion
        );
    }

    public SettingsSnapshot withSmallYearRegion(Settings.SmallYearRegion region) {
        return new SettingsSnapshot(
                autoCheckMode, includePrerelease, autoRestart, openOnStart, titlebarButton,
                backupEnabled, maxBackups, githubToken, proxy, fontFamily, fontScale,
                scrollSpeed, themeMode, maxConcurrentDownloads, festivalEasterEggsEnabled,
                solarTermsEnabled, easterEggsMasterEnabled, region
        );
    }

    public static SettingsSnapshot fromSettings(Settings s) {
        if (s == null) return defaults();
        return new SettingsSnapshot(
                s.autoCheckMode,
                s.includePrerelease,
                s.autoRestart,
                s.openOnStart,
                s.titlebarButton,
                s.backupEnabled,
                s.maxBackups,
                s.githubToken,
                s.proxy,
                s.fontFamily,
                s.fontScale,
                s.scrollSpeed,
                s.themeMode,
                s.maxConcurrentDownloads,
                s.festivalEasterEggsEnabled,
                s.solarTermsEnabled,
                s.easterEggsMasterEnabled,
                s.smallYearRegion
        );
    }

    public static SettingsSnapshot defaults() {
        return fromSettings(new Settings());
    }

    public void applyTo(Settings target) {
        if (target == null) return;
        target.autoCheckMode = autoCheckMode;
        target.includePrerelease = includePrerelease;
        target.autoRestart = autoRestart;
        target.openOnStart = openOnStart;
        target.titlebarButton = titlebarButton;
        target.backupEnabled = backupEnabled;
        target.maxBackups = maxBackups;
        target.githubToken = githubToken;
        target.proxy = proxy;
        target.fontFamily = fontFamily;
        target.fontScale = fontScale;
        target.scrollSpeed = scrollSpeed;
        target.themeMode = themeMode;
        target.maxConcurrentDownloads = maxConcurrentDownloads;
        target.festivalEasterEggsEnabled = festivalEasterEggsEnabled;
        target.solarTermsEnabled = solarTermsEnabled;
        target.easterEggsMasterEnabled = easterEggsMasterEnabled;
        target.smallYearRegion = smallYearRegion;
    }

    public boolean sameValues(SettingsSnapshot other) {
        if (this == other) return true;
        if (other == null) return false;
        return autoCheckMode == other.autoCheckMode
                && includePrerelease == other.includePrerelease
                && autoRestart == other.autoRestart
                && openOnStart == other.openOnStart
                && titlebarButton == other.titlebarButton
                && backupEnabled == other.backupEnabled
                && maxBackups == other.maxBackups
                && fontScale == other.fontScale
                && scrollSpeed == other.scrollSpeed
                && themeMode == other.themeMode
                && maxConcurrentDownloads == other.maxConcurrentDownloads
                && festivalEasterEggsEnabled == other.festivalEasterEggsEnabled
                && solarTermsEnabled == other.solarTermsEnabled
                && easterEggsMasterEnabled == other.easterEggsMasterEnabled
                && smallYearRegion == other.smallYearRegion
                && Objects.equals(githubToken, other.githubToken)
                && Objects.equals(proxy, other.proxy)
                && Objects.equals(fontFamily, other.fontFamily);
    }
}
