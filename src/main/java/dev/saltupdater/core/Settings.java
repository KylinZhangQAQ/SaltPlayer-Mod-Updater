package dev.saltupdater.core;

import com.xuncorp.spw.workshop.api.config.ConfigHelper;

/** User-editable settings stored in the plugin's config.json. */
public final class Settings {
    public enum AutoCheckMode {
        STARTUP("STARTUP", "启动时检查"),
        DAILY("DAILY", "每日检查"),
        MANUAL("MANUAL", "仅手动");

        public final String value;
        public final String label;

        AutoCheckMode(String value, String label) {
            this.value = value;
            this.label = label;
        }

        public static AutoCheckMode from(String raw) {
            for (AutoCheckMode mode : values()) {
                if (mode.value.equalsIgnoreCase(raw)) {
                    return mode;
                }
            }
            return STARTUP;
        }
    }

    public enum ThemeMode {
        SYSTEM("SYSTEM", "跟随系统"),
        LIGHT("LIGHT", "浅色"),
        DARK("DARK", "深色");

        public final String value;
        public final String label;

        ThemeMode(String value, String label) {
            this.value = value;
            this.label = label;
        }

        public static ThemeMode from(String raw) {
            if (raw != null) {
                for (ThemeMode mode : values()) {
                    if (mode.value.equalsIgnoreCase(raw.trim())) {
                        return mode;
                    }
                }
            }
            return SYSTEM;
        }
    }

    public enum SmallYearRegion {
        SOUTHERN("SOUTHERN", "南方小年（腊月二十四）", 24),
        NORTHERN("NORTHERN", "北方小年（腊月二十三）", 23);

        public final String value;
        public final String label;
        public final int lunarDay;

        SmallYearRegion(String value, String label, int lunarDay) {
            this.value = value;
            this.label = label;
            this.lunarDay = lunarDay;
        }

        public static SmallYearRegion from(String raw) {
            if (raw != null) {
                for (SmallYearRegion region : values()) {
                    if (region.value.equalsIgnoreCase(raw.trim())) {
                        return region;
                    }
                }
            }
            return SOUTHERN;
        }
    }

    public static final int MIN_CONCURRENT_DOWNLOADS = 1;
    public static final int DEFAULT_MAX_CONCURRENT_DOWNLOADS = 3;
    public static final int MAX_CONCURRENT_DOWNLOADS_LIMIT = 10;

    public AutoCheckMode autoCheckMode = AutoCheckMode.STARTUP;
    public ThemeMode themeMode = ThemeMode.SYSTEM;
    public boolean includePrerelease = false;
    public boolean autoRestart = true;
    public boolean openOnStart = false;
    public boolean backupEnabled = true;
    public boolean titlebarButton = true;
    public boolean easterEggsMasterEnabled = true;
    public boolean festivalEasterEggsEnabled = true;
    public boolean solarTermsEnabled = true;
    public SmallYearRegion smallYearRegion = SmallYearRegion.SOUTHERN;
    public int maxBackups = 2;
    public int maxConcurrentDownloads = DEFAULT_MAX_CONCURRENT_DOWNLOADS;
    public String githubToken = "";
    public String proxy = "";
    public String fontFamily = "";
    public int scrollSpeed = 72;
    public int fontScale = 100;
    /**
     * @deprecated Legacy v1.x download cache cleanup marker; kept read-only for
     *             backwards compatibility with historical {@code config.json} files
     *             and no longer written on {@link #save(ConfigHelper)}.
     */
    @Deprecated
    public String downloadCleanupVersion = "";

    public static Settings load(ConfigHelper config) {
        Settings settings = new Settings();
        if (config == null) {
            return settings;
        }
        try {
            settings.autoCheckMode = AutoCheckMode.from(config.get("autoCheckMode", "STARTUP"));
            settings.themeMode = ThemeMode.from(config.get("themeMode", "SYSTEM"));
            settings.includePrerelease = Boolean.TRUE.equals(config.get("includePrerelease", false));
            settings.autoRestart = Boolean.TRUE.equals(config.get("autoRestart", true));
            settings.openOnStart = Boolean.TRUE.equals(config.get("openOnStart", false));
            settings.backupEnabled = !Boolean.FALSE.equals(config.get("backupEnabled", true));
            settings.titlebarButton = !Boolean.FALSE.equals(config.get("titlebarButton", true));
            settings.easterEggsMasterEnabled = !Boolean.FALSE.equals(config.get("easterEggsMasterEnabled", true));
            settings.festivalEasterEggsEnabled = !Boolean.FALSE.equals(config.get("festivalEasterEggsEnabled", true));
            settings.solarTermsEnabled = !Boolean.FALSE.equals(config.get("solarTermsEnabled", true));
            settings.smallYearRegion = SmallYearRegion.from(config.get("smallYearRegion", "SOUTHERN"));
            settings.maxBackups = clamp(config.get("maxBackups", "2"));
            settings.maxConcurrentDownloads = downloadConcurrencyClamp(
                    config.get("maxConcurrentDownloads", String.valueOf(DEFAULT_MAX_CONCURRENT_DOWNLOADS)));
            settings.githubToken = safe(config.get("githubToken", ""));
            settings.proxy = safe(config.get("proxy", ""));
            String rawFont = safe(config.get("fontFamily", ""));
            settings.fontFamily = ("思源黑体 VF".equals(rawFont) || "默认（跟随系统）".equals(rawFont)) ? "" : rawFont;
            settings.scrollSpeed = scrollClamp(config.get("scrollSpeed", "72"));
            settings.fontScale = fontClamp(config.get("fontScale", "100"));
            settings.downloadCleanupVersion = safe(config.get("downloadCleanupVersion", ""));
        } catch (Throwable failure) {
            Log.warn("读取配置失败，使用默认值: " + failure);
        }
        return settings;
    }

    public void copyFrom(Settings other) {
        if (other == null) {
            return;
        }
        autoCheckMode = other.autoCheckMode;
        themeMode = other.themeMode != null ? other.themeMode : ThemeMode.SYSTEM;
        includePrerelease = other.includePrerelease;
        autoRestart = other.autoRestart;
        openOnStart = other.openOnStart;
        backupEnabled = other.backupEnabled;
        titlebarButton = other.titlebarButton;
        easterEggsMasterEnabled = other.easterEggsMasterEnabled;
        festivalEasterEggsEnabled = other.festivalEasterEggsEnabled;
        solarTermsEnabled = other.solarTermsEnabled;
        smallYearRegion = other.smallYearRegion != null ? other.smallYearRegion : SmallYearRegion.SOUTHERN;
        maxBackups = other.maxBackups;
        maxConcurrentDownloads = downloadConcurrencyClamp(other.maxConcurrentDownloads);
        githubToken = other.githubToken;
        proxy = other.proxy;
        fontFamily = other.fontFamily;
        scrollSpeed = other.scrollSpeed;
        fontScale = other.fontScale;
        downloadCleanupVersion = other.downloadCleanupVersion;
    }

    public boolean save(ConfigHelper config) {
        if (config == null) {
            return false;
        }
        try {
            config.set("autoCheckMode", autoCheckMode.value);
            config.set("themeMode", (themeMode != null ? themeMode : ThemeMode.SYSTEM).value);
            config.set("includePrerelease", includePrerelease);
            config.set("autoRestart", autoRestart);
            config.set("openOnStart", openOnStart);
            config.set("backupEnabled", backupEnabled);
            config.set("titlebarButton", titlebarButton);
            config.set("easterEggsMasterEnabled", easterEggsMasterEnabled);
            config.set("festivalEasterEggsEnabled", festivalEasterEggsEnabled);
            config.set("solarTermsEnabled", solarTermsEnabled);
            config.set("smallYearRegion", (smallYearRegion != null ? smallYearRegion : SmallYearRegion.SOUTHERN).value);
            config.set("maxBackups", String.valueOf(maxBackups));
            config.set("maxConcurrentDownloads", String.valueOf(downloadConcurrencyClamp(maxConcurrentDownloads)));
            config.set("githubToken", githubToken == null ? "" : githubToken);
            config.set("proxy", proxy == null ? "" : proxy);
        config.set("fontFamily", fontFamily == null ? "" : fontFamily);
            config.set("scrollSpeed", String.valueOf(scrollSpeed));
            config.set("fontScale", String.valueOf(fontScale));
            return config.save();
        } catch (Throwable failure) {
            Log.error("保存配置失败", failure);
            return false;
        }
    }

    public static int fontClamp(Object value) {
        try {
            int parsed = Integer.parseInt(String.valueOf(value));
            return Math.max(85, Math.min(125, parsed));
        } catch (NumberFormatException ignored) {
            return 100;
        }
    }

    public static int scrollClamp(Object value) {
        try {
            int parsed = Integer.parseInt(String.valueOf(value));
            return Math.max(40, Math.min(160, parsed));
        } catch (NumberFormatException ignored) {
            return 72;
        }
    }

    public static int downloadConcurrencyClamp(Object value) {
        try {
            int parsed = Integer.parseInt(String.valueOf(value));
            return Math.max(MIN_CONCURRENT_DOWNLOADS, Math.min(MAX_CONCURRENT_DOWNLOADS_LIMIT, parsed));
        } catch (NumberFormatException ignored) {
            return DEFAULT_MAX_CONCURRENT_DOWNLOADS;
        }
    }

    private static int clamp(Object value) {
        int parsed;
        try {
            parsed = Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            parsed = 2;
        }
        return Math.max(1, Math.min(5, parsed));
    }

    private static String safe(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
