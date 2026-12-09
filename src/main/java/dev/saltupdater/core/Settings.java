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

    public AutoCheckMode autoCheckMode = AutoCheckMode.STARTUP;
    public boolean includePrerelease = false;
    public boolean autoRestart = true;
    public boolean openOnStart = false;
    public boolean backupEnabled = true;
    public boolean titlebarButton = true;
    public int maxBackups = 2;
    public String githubToken = "";
    public String proxy = "";
    public String fontFamily = "";
    public int scrollSpeed = 72;
    public int fontScale = 100;
    public String downloadCleanupVersion = "";

    public static Settings load(ConfigHelper config) {
        Settings settings = new Settings();
        if (config == null) {
            return settings;
        }
        try {
            settings.autoCheckMode = AutoCheckMode.from(config.get("autoCheckMode", "STARTUP"));
            settings.includePrerelease = Boolean.TRUE.equals(config.get("includePrerelease", false));
            settings.autoRestart = Boolean.TRUE.equals(config.get("autoRestart", true));
            settings.openOnStart = Boolean.TRUE.equals(config.get("openOnStart", false));
            settings.backupEnabled = !Boolean.FALSE.equals(config.get("backupEnabled", true));
            settings.titlebarButton = !Boolean.FALSE.equals(config.get("titlebarButton", true));
            settings.maxBackups = clamp(config.get("maxBackups", "2"));
            settings.githubToken = safe(config.get("githubToken", ""));
            settings.proxy = safe(config.get("proxy", ""));
            settings.fontFamily = safe(config.get("fontFamily", ""));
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
        includePrerelease = other.includePrerelease;
        autoRestart = other.autoRestart;
        openOnStart = other.openOnStart;
        backupEnabled = other.backupEnabled;
        titlebarButton = other.titlebarButton;
        maxBackups = other.maxBackups;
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
            config.set("includePrerelease", includePrerelease);
            config.set("autoRestart", autoRestart);
            config.set("openOnStart", openOnStart);
            config.set("backupEnabled", backupEnabled);
            config.set("titlebarButton", titlebarButton);
            config.set("maxBackups", String.valueOf(maxBackups));
            config.set("githubToken", githubToken == null ? "" : githubToken);
            config.set("proxy", proxy == null ? "" : proxy);
        config.set("fontFamily", fontFamily == null ? "" : fontFamily);
            config.set("scrollSpeed", String.valueOf(scrollSpeed));
            config.set("fontScale", String.valueOf(fontScale));
            config.set("downloadCleanupVersion", downloadCleanupVersion == null ? "" : downloadCleanupVersion);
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
