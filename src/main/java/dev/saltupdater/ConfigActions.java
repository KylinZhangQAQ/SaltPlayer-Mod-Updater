package dev.saltupdater;

import dev.saltupdater.core.DesktopUtil;
import dev.saltupdater.core.FileExplorerService;
import dev.saltupdater.core.Host;

/** Static entry points referenced from preference_config.json. */
public final class ConfigActions {
    private ConfigActions() {
    }

    public static void openUpdateCenter() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        plugin.openWindow(false);
    }

    public static void checkAll() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        plugin.openWindow(true);
    }

    public static void openSettings() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        plugin.openSettings();
    }

    public static void openMarket() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        plugin.openMarket();
    }

    public static void clearBackups() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null || plugin.service() == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        int count = plugin.service().clearBackups();
        Host.toast("已清理 " + count + " 个备份", Host.ToastType.SUCCESS);
    }

    public static void showTokenGuide() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null) {
            Host.toast("模组更新中心尚未启动", Host.ToastType.WARNING);
            return;
        }
        plugin.openTokenGuide();
    }

    public static void openProject() {
        DesktopUtil.open("https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater");
    }

    public static void openLogs() {
        MainPlugin plugin = MainPlugin.get();
        if (plugin == null || plugin.paths() == null) {
            Host.toast("日志目录尚未就绪", Host.ToastType.WARNING);
            return;
        }
        FileExplorerService.openPluginManaged(plugin.paths().openableLogsDir(), plugin.paths(), "日志目录");
    }
}
