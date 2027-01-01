package dev.saltupdater;

import com.xuncorp.spw.workshop.api.ActionShortcut;
import com.xuncorp.spw.workshop.api.PluginContext;
import com.xuncorp.spw.workshop.api.PluginPermission;
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException;
import com.xuncorp.spw.workshop.api.SpwPlugin;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.config.ConfigHelper;
import dev.saltupdater.core.AppPaths;
import dev.saltupdater.core.Host;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.RepoStore;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.UpdateService;
import dev.saltupdater.host.HostNavigationBridge;
import dev.saltupdater.host.HostNavigatorCapture;
import dev.saltupdater.host.HostWindowFinder;
import dev.saltupdater.ui.ProductionWindowCoordinator;

import javax.swing.SwingUtilities;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;

/** Plugin entry point. */
public final class MainPlugin extends SpwPlugin {
    private static volatile MainPlugin instance;

    private volatile AppPaths paths;
    private volatile Settings settings;
    private volatile RepoStore repos;
    private volatile UpdateService service;
    private volatile ProductionWindowCoordinator coordinator;
    private volatile Consumer<ConfigHelper> configListener;
    private volatile AutoCloseable hotkeyHandle;
    private volatile AutoCloseable titlebarEntry;
    private volatile HostNavigatorCapture navigatorCapture;
    private volatile HostWindowFinder hostWindowFinder;
    private volatile HostNavigationBridge hostNavigationBridge;
    private volatile javax.swing.Timer openOnStartTimer;

    public MainPlugin(PluginContext pluginContext) {
        super(pluginContext);
        instance = this;
    }

    public static MainPlugin get() {
        return instance;
    }

    @Override
    public void start() {
        instance = this;
        long startedAt = System.nanoTime();
        try {
            if (service != null) {
                service.close();
            }
            paths = AppPaths.create(getPluginContext());
            Log.init(paths.logFile);
            settings = Settings.load(Host.config());
            repos = new RepoStore(paths.repoFile);
            repos.load();
            service = new UpdateService(paths, settings, repos);
            configListener = config -> {
                settings.copyFrom(Settings.load(config));
                service.settingsChanged();
                refreshTitlebarButton();
                Log.info("配置已更新: " + settings.autoCheckMode.label);
            };
            Host.addConfigListener(configListener);
            service.settingsChanged();
            service.notifyPendingResults();
            if (!service.hasWorkInProgress()) {
                service.autoCheckIfDue();
            }
            registerHotkey();
            if (settings.titlebarButton) {
                titlebarEntry = NativeTitlebar.install(paths.dataDir);
            }
            initHostNavigation();
            if (settings.openOnStart) {
                Log.info("openOnStart=true，准备打开更新中心窗口（不触发启动自动贺卡弹窗）");
                javax.swing.Timer timer = new javax.swing.Timer(1200, event -> openWindow(false, false));
                timer.setRepeats(false);
                openOnStartTimer = timer;
                timer.start();
            }
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
            Log.info("模组更新中心已启动 (" + elapsedMs + "ms); plugins=" + paths.pluginsRoot + "; data=" + paths.dataDir
                    + "; physicalPlugins=" + paths.physicalPluginsRoot);
            Log.info("可打开日志目录: " + paths.openableLogsDir());
        } catch (Throwable failure) {
            Log.error("插件启动失败", failure);
            Host.toast("模组更新中心启动失败: " + failure.getMessage(), Host.ToastType.ERROR);
        }
    }

    private void refreshTitlebarButton() {
        try {
            if (settings.titlebarButton && titlebarEntry == null) {
                titlebarEntry = NativeTitlebar.install(paths != null ? paths.dataDir : null);
            } else if (!settings.titlebarButton && titlebarEntry != null) {
                AutoCloseable current = titlebarEntry;
                titlebarEntry = null;
                try {
                    current.close();
                } catch (Exception ignored) {
                    // Ignore.
                }
            }
        } catch (Throwable failure) {
            Log.warn("刷新标题栏按钮失败: " + failure);
        }
    }

    private void registerHotkey() {
        try {
            if (!WorkshopApi.manager().isPermissionGranted(PluginPermission.KEY_BINDINGS)) {
                Log.info("未授予快捷键权限，跳过 Ctrl+Alt+U");
                return;
            }
            hotkeyHandle = WorkshopApi.manager().getKeyBindingManager().register(
                    "spw-updater-open",
                    "打开模组更新中心并检查",
                    new ActionShortcut(KeyEvent.VK_U, ActionShortcut.CONTROL | ActionShortcut.ALT),
                    true,
                    () -> openWindow(true)
            );
            Log.info("已注册快捷键 Ctrl+Alt+U");
        } catch (PluginPermissionDeniedException denied) {
            Log.info("快捷键权限被拒绝 (" + denied.getPermission() + ")，跳过 Ctrl+Alt+U");
        } catch (Throwable failure) {
            Log.warn("注册快捷键失败: " + failure);
        }
    }

    @Override
    public void stop() {
        javax.swing.Timer startTimer = openOnStartTimer;
        openOnStartTimer = null;
        if (startTimer != null) {
            startTimer.stop();
        }
        ProductionWindowCoordinator currentCoordinator = coordinator;
        coordinator = null;
        if (currentCoordinator != null) {
            try {
                currentCoordinator.close();
            } catch (Throwable ignored) {
                // Ignore on shutdown.
            }
        }
        try {
            Class<?> reg = Class.forName("dev.saltupdater.ui.compose.ComposeWindowRegistry");
            reg.getMethod("closeAll").invoke(null);
        } catch (Throwable ignored) {
            // Compose runtime optional on stop.
        }
        try {
            dev.saltupdater.core.WindowBoundsStore.get().flushNow();
        } catch (Throwable ignored) {
            // Ignore on shutdown.
        }
        AutoCloseable hotkey = hotkeyHandle;
        hotkeyHandle = null;
        if (hotkey != null) {
            try {
                hotkey.close();
            } catch (Exception ignored) {
                // Ignore.
            }
        }
        AutoCloseable currentTitlebar = titlebarEntry;
        titlebarEntry = null;
        if (currentTitlebar != null) {
            try {
                currentTitlebar.close();
            } catch (Exception ignored) {
                // Ignore.
            }
        }
        teardownHostNavigation();
        UpdateService currentService = service;
        service = null;
        if (currentService != null) {
            currentService.close();
        }
        Consumer<ConfigHelper> listener = configListener;
        configListener = null;
        if (listener != null) {
            Host.removeConfigListener(listener);
        }
        Host.reset();
        Log.info("模组更新中心已停止");
        if (instance == this) {
            instance = null;
        }
    }

    @Override
    public void delete() {
        stop();
    }

    @Override
    public void update() {
        Host.toast("模组更新中心已更新；重新打开窗口即可使用新版本", Host.ToastType.SUCCESS);
    }

    public synchronized ProductionWindowCoordinator coordinator() {
        UpdateService svc = service;
        if (svc == null) {
            return null;
        }
        if (coordinator == null) {
            coordinator = new ProductionWindowCoordinator(svc);
        }
        return coordinator;
    }

    public void openWindow(boolean checkNow) {
        openWindow(checkNow, true);
    }

    public void openWindow(boolean checkNow, boolean userInitiated) {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        if (service.hasWorkInProgress()) {
            Host.toast("后台安装尚未完成，请稍候再打开更新中心", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openMainWindow(checkNow, userInitiated);
                }
            } catch (Throwable failure) {
                Log.error("打开模组更新中心失败", failure);
                Host.toast("无法打开更新中心: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openMarket() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        if (service.hasWorkInProgress()) {
            Host.toast("后台安装尚未完成，请稍候再打开插件市场", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openMarket();
                }
            } catch (Throwable failure) {
                Log.error("打开插件市场失败", failure);
                Host.toast("无法打开插件市场: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openStandaloneMarket() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openStandaloneMarket();
                }
            } catch (Throwable failure) {
                Log.error("打开独立插件市场窗口失败", failure);
                Host.toast("无法打开插件市场: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openStandaloneInstalledList() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openStandaloneInstalledList();
                }
            } catch (Throwable failure) {
                Log.error("打开独立已安装插件窗口失败", failure);
                Host.toast("无法打开已安装插件窗口: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openDownloadManager() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openDownloadManager();
                }
            } catch (Throwable failure) {
                Log.error("打开下载管理窗口失败", failure);
                Host.toast("无法打开下载管理: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openSettings() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openSettings();
                }
            } catch (Throwable failure) {
                Log.error("打开更新中心设置失败", failure);
                Host.toast("无法打开设置: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public void openTokenGuide() {
        if (service == null) {
            Host.toast("插件尚未启动完成，请稍后重试", Host.ToastType.WARNING);
            return;
        }
        Runnable task = () -> {
            try {
                ProductionWindowCoordinator coord = coordinator();
                if (coord != null) {
                    coord.openTokenGuide();
                }
            } catch (Throwable failure) {
                Log.error("打开 Token 教程失败", failure);
                Host.toast("无法打开 Token 教程: " + failure.getMessage(), Host.ToastType.ERROR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public UpdateService service() {
        return service;
    }

    public AppPaths paths() {
        return paths;
    }

    public Settings settings() {
        return settings;
    }

    public HostNavigatorCapture navigatorCapture() {
        return navigatorCapture;
    }

    public HostWindowFinder hostWindowFinder() {
        return hostWindowFinder;
    }

    public HostNavigationBridge hostNavigationBridge() {
        return hostNavigationBridge;
    }

    private void initHostNavigation() {
        try {
            ClassLoader hostCl = WorkshopApi.class.getClassLoader();
            String spwVer = getPluginContext() != null ? getPluginContext().getSpwVersion() : "unknown";
            HostNavigatorCapture cap = new HostNavigatorCapture();
            HostWindowFinder finder = new HostWindowFinder(hostCl);
            HostNavigationBridge bridge = new HostNavigationBridge(cap, finder, hostCl, spwVer);
            this.navigatorCapture = cap;
            this.hostWindowFinder = finder;
            this.hostNavigationBridge = bridge;
            cap.register(paths != null ? paths.dataDir : null);
        } catch (Throwable failure) {
            Log.warn("[HostNav] 初始化宿主导航能力失败（不影响插件其余功能）: " + failure);
        }
    }

    private void teardownHostNavigation() {
        HostNavigatorCapture cap = navigatorCapture;
        navigatorCapture = null;
        if (cap != null) {
            try {
                cap.unregister();
            } catch (Throwable ignored) {
                // Ignore on shutdown.
            }
        }
        HostWindowFinder finder = hostWindowFinder;
        hostWindowFinder = null;
        if (finder != null) {
            finder.reset();
        }
        hostNavigationBridge = null;
    }
}
