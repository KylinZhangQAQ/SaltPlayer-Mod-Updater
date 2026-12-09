package dev.saltupdater.core;

import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.config.ConfigHelper;
import com.xuncorp.spw.workshop.api.config.ConfigManager;

import java.util.function.Consumer;

/** Thin, failure-tolerant facade over the host Workshop API. */
public final class Host {
    public enum ToastType {
        SUCCESS,
        WARNING,
        ERROR
    }

    private Host() {
    }

    private static volatile ConfigManager cachedManager;

    public static ConfigHelper config() {
        ConfigManager manager = configManager();
        if (manager == null) {
            return null;
        }
        try {
            return manager.getConfig();
        } catch (Throwable failure) {
            Log.warn("无法访问插件配置: " + failure);
            return null;
        }
    }

    public static ConfigManager configManager() {
        ConfigManager manager = cachedManager;
        if (manager != null) {
            return manager;
        }
        synchronized (Host.class) {
            if (cachedManager == null) {
                try {
                    cachedManager = WorkshopApi.manager().createConfigManager();
                } catch (Throwable failure) {
                    Log.warn("无法访问配置管理器: " + failure);
                    return null;
                }
            }
            return cachedManager;
        }
    }

    public static void reset() {
        cachedManager = null;
    }

    public static void addConfigListener(Consumer<ConfigHelper> listener) {
        try {
            ConfigManager manager = configManager();
            if (manager != null) {
                manager.addConfigChangeListener(listener);
            }
        } catch (Throwable failure) {
            Log.warn("注册配置监听失败: " + failure);
        }
    }

    public static void removeConfigListener(Consumer<ConfigHelper> listener) {
        try {
            ConfigManager manager = configManager();
            if (manager != null) {
                manager.removeConfigChangeListener(listener);
            }
        } catch (Throwable failure) {
            Log.warn("移除配置监听失败: " + failure);
        }
    }

    public static void toast(String message, ToastType type) {
        try {
            WorkshopApi.Ui.ToastType hostType = switch (type) {
                case SUCCESS -> WorkshopApi.Ui.ToastType.Success;
                case WARNING -> WorkshopApi.Ui.ToastType.Warning;
                case ERROR -> WorkshopApi.Ui.ToastType.Error;
            };
            WorkshopApi.ui().toast(message, hostType);
        } catch (Throwable failure) {
            Log.warn("无法显示宿主提示: " + message + " (" + failure + ")");
        }
    }

    public static boolean available() {
        try {
            WorkshopApi.manager();
            return true;
        } catch (Throwable failure) {
            return false;
        }
    }
}
