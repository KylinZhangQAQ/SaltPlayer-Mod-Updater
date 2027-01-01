package dev.saltupdater.host;

import dev.saltupdater.core.Log;
import dev.saltupdater.core.ModInfo;

import javax.swing.Timer;
import java.awt.EventQueue;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Runtime-probed reflective bridge to Salt Player's native navigation ({@code Navigator} and
 * {@code ScreenRoute}). Never hardcodes host version checks, never mutates {@code NavBackStack},
 * and always executes a safe fallback when any prerequisite or runtime probe fails.
 */
public final class HostNavigationBridge {

    public static final String NAVIGATOR_CLASS = "com.xuncorp.voxzen.ui.navigation.Navigator";
    public static final String SCREEN_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute";
    public static final String ROUTE_MOD_MANAGEMENT = "com.xuncorp.voxzen.ui.navigation.ScreenRoute$ModManagement";
    public static final String ROUTE_MOD_CONFIG_CONTENT = "com.xuncorp.voxzen.ui.navigation.ScreenRoute$ModConfigContent";
    public static final String ROUTE_ENABLE_MOD = "com.xuncorp.voxzen.ui.navigation.ScreenRoute$EnableMod";

    private static final int RECAPTURE_WAIT_MS = 120;

    public enum OpenTarget {
        MOD_CONFIG,
        MOD_MANAGEMENT
    }

    /**
     * Determines the native host navigation target for an installed plugin.
     * Unified on {@code hasConfig}: whether the plugin is currently enabled or disabled
     * does not restrict opening its native configuration page.
     */
    public static OpenTarget selectOpenTarget(ModInfo mod) {
        if (mod != null && mod.hasConfig) {
            return OpenTarget.MOD_CONFIG;
        }
        return OpenTarget.MOD_MANAGEMENT;
    }

    public static final String SELF_PLUGIN_ID = "dev.saltupdater";

    /**
     * Formats clear user guidance for the uninstall entry point.
     * Distinguishes native navigation success vs fallback and highlights self-uninstall caution.
     */
    public static String formatUninstallGuidance(ModInfo mod, boolean navigatedNative) {
        if (mod == null || mod.id == null || mod.id.isBlank()) {
            return navigatedNative
                    ? "已打开模组管理，请在列表中找到目标插件并点击卸载"
                    : "请在 Salt Player 的「设置 -> 模组管理」中卸载该插件";
        }
        boolean isSelf = SELF_PLUGIN_ID.equalsIgnoreCase(mod.id.trim());
        if (isSelf) {
            return navigatedNative
                    ? "已打开模组管理。当前目标为插件中心自身（" + mod.id + "），请确认后再进行卸载操作"
                    : "请在 Salt Player 的「设置 -> 模组管理」中操作。当前目标为插件中心自身（" + mod.id + "），请确认后再卸载";
        }
        String label = mod.displayName() + "（" + mod.id + "）";
        return navigatedNative
                ? "已打开模组管理，请找到「" + label + "」并点击卸载"
                : "请在 Salt Player 的「设置 -> 模组管理」中找到「" + label + "」并卸载";
    }

    public record NavigationResult(
            boolean success,
            boolean fallbackTriggered,
            String targetRoute,
            String invokeThread,
            List<String> backStackBefore,
            List<String> backStackAfter,
            String detail
    ) {
    }

    private final HostNavigatorCapture capture;
    private final HostWindowFinder windowFinder;
    private final ClassLoader hostClassLoader;
    private final String hostVersion;
    private final String navigatorClassName;
    private final String screenRouteClassName;
    private final String modManagementClassName;
    private final String modConfigClassName;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);

    public HostNavigationBridge(
            HostNavigatorCapture capture,
            HostWindowFinder windowFinder,
            ClassLoader hostClassLoader,
            String hostVersion
    ) {
        this(capture, windowFinder, hostClassLoader, hostVersion,
                NAVIGATOR_CLASS, SCREEN_ROUTE_CLASS, ROUTE_MOD_MANAGEMENT, ROUTE_MOD_CONFIG_CONTENT);
    }

    public HostNavigationBridge(
            HostNavigatorCapture capture,
            HostWindowFinder windowFinder,
            ClassLoader hostClassLoader,
            String hostVersion,
            String navigatorClassName,
            String screenRouteClassName,
            String modManagementClassName,
            String modConfigClassName
    ) {
        this.capture = capture;
        this.windowFinder = windowFinder;
        this.hostClassLoader = hostClassLoader;
        this.hostVersion = hostVersion == null ? "unknown" : hostVersion;
        this.navigatorClassName = navigatorClassName;
        this.screenRouteClassName = screenRouteClassName;
        this.modManagementClassName = modManagementClassName;
        this.modConfigClassName = modConfigClassName;
    }

    /**
     * Synchronous navigation to {@code ScreenRoute.ModManagement.INSTANCE}.
     * On any failure, invokes {@code onFallback} with the failure reason.
     */
    public NavigationResult navigateToModManagement(Consumer<String> onFallback) {
        return navigateInternal("ScreenRoute.ModManagement", "ModManagement", this::resolveModManagementRoute, onFallback);
    }

    /**
     * Synchronous navigation to {@code ScreenRoute.ModConfigContent(pluginId)}.
     * On any failure, invokes {@code onFallback} with the failure reason.
     */
    public NavigationResult navigateToModConfig(String pluginId, Consumer<String> onFallback) {
        if (pluginId == null || pluginId.isBlank()) {
            return triggerFallback("ScreenRoute.ModConfigContent(<blank>)", "pluginId 为空", onFallback);
        }
        return navigateInternal(
                "ScreenRoute.ModConfigContent(" + pluginId + ")",
                "ModConfigContent(pluginId=" + pluginId + ")",
                () -> resolveModConfigRoute(pluginId),
                onFallback
        );
    }

    /**
     * UI-friendly entrypoint: if Navigator weak ref was cleared while the capture hook is active,
     * requests a one-shot recapture via {@code recaptureEpoch} and retries after one Compose frame
     * before falling back.
     */
    public void openPluginConfigOrFallback(
            String pluginId,
            Runnable onSuccess,
            Consumer<String> onFallback
    ) {
        executeWithAutoRecapture(
                () -> navigateToModConfig(pluginId, null),
                onSuccess,
                onFallback,
                "ScreenRoute.ModConfigContent(" + pluginId + ")"
        );
    }

    /**
     * UI-friendly entrypoint for {@code ScreenRoute.ModManagement.INSTANCE} with automatic
     * recapture retry when the weak reference has been invalidated.
     */
    public void openModManagementOrFallback(
            Runnable onSuccess,
            Consumer<String> onFallback
    ) {
        executeWithAutoRecapture(
                () -> navigateToModManagement(null),
                onSuccess,
                onFallback,
                "ScreenRoute.ModManagement"
        );
    }

    /**
     * Navigates directly to Salt Player's native permission confirmation / enable screen
     * ({@code ScreenRoute.EnableMod(pluginId, null)}), falling back to {@code ScreenRoute.ModManagement}
     * if {@code EnableMod} is unavailable.
     */
    public void openEnableModOrFallback(
            String pluginId,
            Runnable onSuccess,
            Consumer<String> onFallback
    ) {
        if (pluginId == null || pluginId.isBlank()) {
            openModManagementOrFallback(onSuccess, onFallback);
            return;
        }
        executeWithAutoRecapture(
                () -> {
                    NavigationResult r = navigateInternal(
                            "ScreenRoute.EnableMod(" + pluginId + ")",
                            "EnableMod(pluginId=" + pluginId,
                            () -> resolveEnableModRoute(pluginId),
                            null
                    );
                    if (r.success()) {
                        return r;
                    }
                    return navigateToModManagement(null);
                },
                onSuccess,
                onFallback,
                "ScreenRoute.EnableMod(" + pluginId + ")"
        );
    }

    private Object resolveEnableModRoute(String pluginId) throws Exception {
        Class<?> routeCls = Class.forName(ROUTE_ENABLE_MOD, false, hostClassLoader);
        Constructor<?> ctor = routeCls.getConstructor(String.class, Long.class);
        return ctor.newInstance(pluginId, null);
    }

    private void executeWithAutoRecapture(
            java.util.function.Supplier<NavigationResult> attempt,
            Runnable onSuccess,
            Consumer<String> onFallback,
            String targetDesc
    ) {
        if (!inFlight.compareAndSet(false, true)) {
            Log.info("[HostNav] 忽略并发重复导航请求: target=" + targetDesc);
            return;
        }
        try {
            Object nav = capture != null ? capture.getNavigatorOrNull() : null;
            if (nav == null && capture != null && capture.requestRecapture("auto_recapture_before_" + targetDesc)) {
                // Allow Compose one frame on EDT to re-run HostNavigatorCaptureHook.Content().
                Timer retry = new Timer(RECAPTURE_WAIT_MS, e -> {
                    try {
                        finishAttempt(attempt.get(), onSuccess, onFallback);
                    } finally {
                        inFlight.set(false);
                    }
                });
                retry.setRepeats(false);
                retry.start();
                return;
            }
            finishAttempt(attempt.get(), onSuccess, onFallback);
            inFlight.set(false);
        } catch (Throwable t) {
            inFlight.set(false);
            Log.warn("[HostNav] 导航调度异常: target=" + targetDesc + " err=" + t);
            if (onFallback != null) {
                onFallback.accept("导航调度异常: " + t.getMessage());
            }
        }
    }

    private void finishAttempt(NavigationResult res, Runnable onSuccess, Consumer<String> onFallback) {
        if (res.success()) {
            if (onSuccess != null) {
                try {
                    onSuccess.run();
                } catch (Throwable t) {
                    Log.warn("[HostNav] 导航成功回调异常: " + t);
                }
            }
        } else if (onFallback != null) {
            try {
                onFallback.accept(res.detail());
            } catch (Throwable t) {
                Log.warn("[HostNav] 导航回退回调异常: " + t);
            }
        }
    }

    private NavigationResult navigateInternal(
            String routeDesc,
            String expectedTopToken,
            RouteSupplier routeSupplier,
            Consumer<String> onFallback
    ) {
        if (capture == null) {
            return triggerFallback(routeDesc, "Navigator 捕获器未初始化", onFallback);
        }
        Object nav = capture.getNavigatorOrNull();
        if (nav == null) {
            String reason = !capture.isPermissionGranted() && !capture.isHookRegistered()
                    ? "未授予 class-transform 权限或捕获 Hook 未注册"
                    : "Navigator 尚未捕获或弱引用已失效";
            return triggerFallback(routeDesc, reason, onFallback);
        }

        // Step 1: Verify & activate host main window before navigating.
        if (windowFinder != null) {
            HostWindowFinder.ActivationResult act = windowFinder.activateMainWindow();
            if (!act.activated()) {
                return triggerFallback(routeDesc, "宿主主窗口激活失败: " + act.detail(), onFallback);
            }
        }

        // Step 2: Runtime probe of Navigator, ScreenRoute, and navigate(ScreenRoute) signature.
        Object route;
        Method navigateMethod;
        try {
            Class<?> navClass = loadHostClass(navigatorClassName);
            Class<?> routeBase = loadHostClass(screenRouteClassName);
            if (!navClass.isInstance(nav)) {
                return triggerFallback(routeDesc, "Navigator 实例类型不匹配: " + nav.getClass().getName(), onFallback);
            }
            navigateMethod = navClass.getMethod("navigate", routeBase);
            route = routeSupplier.get();
            if (route == null || !routeBase.isInstance(route)) {
                return triggerFallback(routeDesc, "目标路由实例化失败或类型不匹配: " + routeDesc, onFallback);
            }
        } catch (Throwable t) {
            return triggerFallback(routeDesc, "宿主导航类或签名不兼容 (" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")", onFallback);
        }

        // Step 3: Execute navigate(route) strictly on EDT.
        if (EventQueue.isDispatchThread()) {
            return invokeOnCurrentThread(nav, navigateMethod, route, routeDesc, expectedTopToken, onFallback);
        }

        CompletableFuture<NavigationResult> future = new CompletableFuture<>();
        EventQueue.invokeLater(() -> {
            try {
                future.complete(invokeOnCurrentThread(nav, navigateMethod, route, routeDesc, expectedTopToken, onFallback));
            } catch (Throwable t) {
                future.complete(triggerFallback(routeDesc, "EDT 导航执行异常: " + t.getMessage(), onFallback));
            }
        });
        try {
            return future.get(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            return triggerFallback(routeDesc, "等待 EDT 导航超时: " + t.getMessage(), onFallback);
        }
    }

    private NavigationResult invokeOnCurrentThread(
            Object nav,
            Method navigateMethod,
            Object route,
            String routeDesc,
            String expectedTopToken,
            Consumer<String> onFallback
    ) {
        String threadName = Thread.currentThread().getName();
        List<String> before = readBackStackOf(nav);
        boolean stackReadable = before != null;
        List<String> safeBefore = before != null ? before : List.of();
        try {
            navigateMethod.invoke(nav, route);
            List<String> after = readBackStackOf(nav);
            List<String> safeAfter = after != null ? after : List.of();

            // Verify actual navigation outcome when NavBackStack is readable.
            if (stackReadable && after != null) {
                if (after.isEmpty()) {
                    return triggerFallback(routeDesc, "导航后返回栈为空，判定导航未生效", onFallback);
                }
                String top = after.get(after.size() - 1);
                if (!matchesExpectedRoute(top, expectedTopToken, route)) {
                    return triggerFallback(routeDesc,
                            "导航后栈顶不匹配目标路由 (expected=" + expectedTopToken + ", actual=" + top + ")",
                            onFallback);
                }
            }

            Log.info("[HostNav] 导航成功: host=" + hostVersion
                    + " route=" + routeDesc
                    + " nav=@" + Integer.toHexString(System.identityHashCode(nav))
                    + " thread=" + threadName
                    + " stack=" + safeBefore.size() + "->" + safeAfter.size());
            return new NavigationResult(true, false, routeDesc, threadName, safeBefore, safeAfter,
                    "导航成功 (" + safeBefore.size() + " -> " + safeAfter.size() + ")");
        } catch (Throwable t) {
            Throwable root = t.getCause() != null ? t.getCause() : t;
            return triggerFallback(routeDesc,
                    "navigate() 抛出异常 (" + root.getClass().getSimpleName() + ": " + root.getMessage() + ")",
                    onFallback);
        }
    }

    private static boolean matchesExpectedRoute(String topStr, String expectedTopToken, Object route) {
        if (topStr == null) return false;
        if (route != null && topStr.equals(route.toString())) return true;
        return topStr.equals(expectedTopToken) || topStr.contains(expectedTopToken);
    }

    private NavigationResult triggerFallback(String routeDesc, String reason, Consumer<String> onFallback) {
        HostNavigatorCapture.Snapshot snap = capture != null ? capture.snapshot() : null;
        Log.warn("[HostNav] 触发安全回退: host=" + hostVersion
                + " classTransform=" + (snap != null && snap.permissionGranted())
                + " hookRegistered=" + (snap != null && snap.hookRegistered())
                + " navAvailable=" + (snap != null && snap.available())
                + " nav=@" + (snap != null ? Integer.toHexString(snap.identityHash()) : "0")
                + " target=" + routeDesc
                + " thread=" + Thread.currentThread().getName()
                + " reason=" + reason);
        if (onFallback != null) {
            try {
                onFallback.accept(reason);
            } catch (Throwable ignored) {
                // Fallback must never propagate exceptions.
            }
        }
        return new NavigationResult(false, true, routeDesc, Thread.currentThread().getName(),
                List.of(), List.of(), reason);
    }

    private Object resolveModManagementRoute() throws Exception {
        Class<?> cls = loadHostClass(modManagementClassName);
        Field instanceField = cls.getField("INSTANCE");
        return instanceField.get(null);
    }

    private Object resolveModConfigRoute(String pluginId) throws Exception {
        Class<?> cls = loadHostClass(modConfigClassName);
        Constructor<?> ctor = cls.getConstructor(String.class);
        return ctor.newInstance(pluginId);
    }

    private Class<?> loadHostClass(String name) throws ClassNotFoundException {
        ClassLoader cl = hostClassLoader != null ? hostClassLoader : getClass().getClassLoader();
        return Class.forName(name, false, cl);
    }

    /**
     * Read-only inspection of {@code Navigator.getNavBackStack()}.
     * Returns {@code null} if the getter is not present on this host version.
     */
    private List<String> readBackStackOf(Object nav) {
        try {
            Method getter = nav.getClass().getMethod("getNavBackStack");
            Object stack = getter.invoke(nav);
            if (stack instanceof Iterable<?> iterable) {
                List<String> out = new ArrayList<>();
                for (Object item : iterable) {
                    out.add(item == null ? "null" : item.toString());
                }
                return out;
            }
        } catch (Throwable ignored) {
            // Read-only; return null so caller knows stack wasn't readable.
        }
        return null;
    }

    @FunctionalInterface
    private interface RouteSupplier {
        Object get() throws Exception;
    }
}
