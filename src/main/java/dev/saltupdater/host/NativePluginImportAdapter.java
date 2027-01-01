package dev.saltupdater.host;

import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.WorkshopPluginManager;
import dev.saltupdater.core.Log;
import org.pf4j.PluginState;
import org.pf4j.PluginWrapper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Strictly version-fingerprinted adapter for Salt Player 1.21.x native runtime plugin import,
 * PF4J loading, and enablement.
 *
 * <p>Design invariants:
 * <ul>
 *   <li>Only activates when host version matches {@code 1.21.*} AND exact structural/signature
 *       fingerprints on {@code WorkshopApi.Companion.getInstance()} pass.</li>
 *   <li>Never scans arbitrary classes or guesses unknown obfuscated methods.</li>
 *   <li>Never bypasses host permission checks: when the host throws permission confirmation
 *       required, returns {@link Status#REQUIRES_PERMISSION}.</li>
 *   <li>Reports {@link Status#IMPORTED_AND_STARTED} ONLY after verifying real PF4J
 *       {@code PluginWrapper.getPluginState() == PluginState.STARTED}.</li>
 *   <li>Protects against concurrent imports and hung host calls via lock + timeout.</li>
 * </ul>
 */
public final class NativePluginImportAdapter {
    public static final long DEFAULT_TIMEOUT_MS = 25_000L;
    private static final String SPW_121_HOST_API_CLASS = "androidx.compose.ui.\u0a0f";
    private static final String SPW_121_ENABLE_METHOD = "\u052a";

    public enum Status {
        IMPORTED_AND_STARTED,
        REQUIRES_PERMISSION,
        CONFLICT_ALREADY_LOADED,
        UNSUPPORTED_HOST,
        SIGNATURE_MISMATCH,
        MANAGER_UNAVAILABLE,
        IMPORT_FAILED,
        START_FAILED,
        CONCURRENT_IN_PROGRESS,
        TIMEOUT
    }

    public record ImportOutcome(
            Status status,
            String pluginId,
            PluginState runtimeState,
            String detail,
            Throwable cause) {

        public boolean isSuccess() {
            return status == Status.IMPORTED_AND_STARTED;
        }

        public boolean requiresPermission() {
            return status == Status.REQUIRES_PERMISSION;
        }

        public boolean shouldFallbackToLegacyInstall() {
            return status == Status.UNSUPPORTED_HOST
                    || status == Status.SIGNATURE_MISMATCH
                    || status == Status.MANAGER_UNAVAILABLE;
        }
    }

    public record ProbeResult(
            boolean available,
            Status failureStatus,
            String hostVersion,
            String detail) {
    }

    /**
     * Live PF4J runtime snapshot of a plugin loaded in the host's WorkshopPluginManager.
     */
    public record HostPluginRuntimeInfo(
            String pluginId,
            String version,
            PluginState state,
            Throwable failedException) {

        public String failureMessage() {
            if (failedException == null) {
                return "";
            }
            String m = failedException.getMessage();
            return (m == null || m.isBlank()) ? failedException.getClass().getSimpleName() : m;
        }
    }

    /**
     * Testable backend seam separating real SPW 1.21 reflective invocation from unit-test fakes.
     */
    public interface HostBackend {
        ProbeResult probe(String hostVersion);

        boolean isPluginLoaded(String pluginId);

        PluginState getPluginState(String pluginId);

        boolean hasClassLoader(String pluginId);

        Throwable getFailedException(String pluginId);

        default String getPluginVersion(String pluginId) {
            return "";
        }

        default java.util.Map<String, HostPluginRuntimeInfo> listLoadedPlugins() {
            return java.util.Map.of();
        }

        void invokeNativeImport(File packageFile) throws Exception;

        void invokeNativeEnable(String pluginId) throws Exception;
    }

    private final String hostVersion;
    private final HostBackend backend;
    private final long timeoutMs;
    private final ReentrantLock serialLock = new ReentrantLock(true);
    private final Set<String> inFlightPluginIds = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor;

    public NativePluginImportAdapter(String hostVersion) {
        this(hostVersion, new Spw121ReflectiveBackend(), DEFAULT_TIMEOUT_MS);
    }

    public NativePluginImportAdapter(String hostVersion, HostBackend backend, long timeoutMs) {
        this.hostVersion = hostVersion == null ? "" : hostVersion.trim();
        this.backend = Objects.requireNonNull(backend, "backend");
        this.timeoutMs = Math.max(500L, timeoutMs);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "spw-native-import-adapter");
            t.setDaemon(true);
            return t;
        });
    }

    public ProbeResult probe() {
        return backend.probe(hostVersion);
    }

    public boolean isSupported() {
        return probe().available();
    }

    /**
     * Queries live host PF4J runtime state for a single plugin, or {@code null} if not loaded
     * or if the host backend is unavailable.
     */
    public HostPluginRuntimeInfo queryPluginRuntime(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return null;
        }
        if (!probe().available()) {
            return null;
        }
        String id = pluginId.trim();
        if (!backend.isPluginLoaded(id)) {
            return null;
        }
        return new HostPluginRuntimeInfo(
                id,
                backend.getPluginVersion(id),
                backend.getPluginState(id),
                backend.getFailedException(id)
        );
    }

    /**
     * Returns a snapshot of all plugins currently loaded in the host's PF4J PluginManager.
     * Returns an empty map if the host backend is unavailable.
     */
    public java.util.Map<String, HostPluginRuntimeInfo> queryAllLoadedPlugins() {
        if (!probe().available()) {
            return java.util.Map.of();
        }
        try {
            java.util.Map<String, HostPluginRuntimeInfo> all = backend.listLoadedPlugins();
            return all == null ? java.util.Map.of() : all;
        } catch (Throwable t) {
            Log.warn("[NativeImportAdapter] 读取宿主已加载插件状态失败: " + safeMsg(t));
            return java.util.Map.of();
        }
    }

    /**
     * Attempts to enable and start an already-loaded plugin (e.g. after the user completed
     * host permission authorization while the plugin remained DISABLED/RESOLVED).
     * Never re-imports the package, never bypasses permissions, and never redundantly
     * invokes enable when the plugin is already {@link PluginState#STARTED}.
     */
    public ImportOutcome tryEnableLoadedPlugin(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return new ImportOutcome(Status.START_FAILED, "", null, "pluginId 为空", null);
        }
        String normalizedId = pluginId.trim();
        ProbeResult probe = backend.probe(hostVersion);
        if (!probe.available()) {
            return new ImportOutcome(probe.failureStatus(), normalizedId, null, probe.detail(), null);
        }
        if (!backend.isPluginLoaded(normalizedId)) {
            return new ImportOutcome(Status.IMPORT_FAILED, normalizedId, null, "宿主尚未加载该插件", null);
        }
        PluginState preState = backend.getPluginState(normalizedId);
        if (preState == PluginState.STARTED) {
            return new ImportOutcome(Status.IMPORTED_AND_STARTED, normalizedId, preState,
                    "插件已启用。", null);
        }
        if (!inFlightPluginIds.add(normalizedId)) {
            return new ImportOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, preState,
                    "该插件正在执行启用操作，请稍候", null);
        }
        boolean lockHeld = false;
        try {
            lockHeld = serialLock.tryLock(Math.min(timeoutMs, 5_000L), TimeUnit.MILLISECONDS);
            if (!lockHeld) {
                return new ImportOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, preState,
                        "另一个插件正在执行启用操作，请稍后重试", null);
            }
            PluginState curState = backend.getPluginState(normalizedId);
            if (curState == PluginState.STARTED) {
                return new ImportOutcome(Status.IMPORTED_AND_STARTED, normalizedId, curState,
                        "插件已启用。", null);
            }
            Future<ImportOutcome> future = executor.submit(() -> executeEnableOnlyLocked(normalizedId));
            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                future.cancel(true);
                return new ImportOutcome(Status.TIMEOUT, normalizedId, backend.getPluginState(normalizedId),
                        "调用宿主启用插件超时（" + timeoutMs + "ms）", te);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                return new ImportOutcome(Status.START_FAILED, normalizedId, null, "启用插件被中断", ie);
            } catch (Throwable ex) {
                Throwable root = unwrap(ex.getCause() != null ? ex.getCause() : ex);
                return new ImportOutcome(Status.START_FAILED, normalizedId, backend.getPluginState(normalizedId),
                        "启用插件异常: " + safeMsg(root), root);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new ImportOutcome(Status.START_FAILED, normalizedId, null, "等待启用锁被中断", ie);
        } finally {
            if (lockHeld) {
                serialLock.unlock();
            }
            inFlightPluginIds.remove(normalizedId);
        }
    }

    private ImportOutcome executeEnableOnlyLocked(String pluginId) {
        try {
            backend.invokeNativeEnable(pluginId);
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            String msg = safeMsg(cause);
            PluginState curState = backend.getPluginState(pluginId);
            if (isPermissionConfirmationRequired(cause, msg)) {
                return new ImportOutcome(Status.REQUIRES_PERMISSION, pluginId, curState,
                        "插件尚未完成宿主权限授权。", cause);
            }
            Throwable failedEx = backend.getFailedException(pluginId);
            Throwable effectiveCause = failedEx != null ? failedEx : cause;
            return new ImportOutcome(Status.START_FAILED, pluginId, curState,
                    "插件启动失败: " + safeMsg(effectiveCause), effectiveCause);
        }
        PluginState finalState = backend.getPluginState(pluginId);
        if (finalState == PluginState.STARTED) {
            Log.info("[NativeImportAdapter] 授权后自动启用插件成功: pluginId=" + pluginId + " state=STARTED");
            return new ImportOutcome(Status.IMPORTED_AND_STARTED, pluginId, finalState,
                    "已完成权限授权，插件已启用。", null);
        }
        Throwable failedEx = backend.getFailedException(pluginId);
        return new ImportOutcome(Status.START_FAILED, pluginId, finalState,
                "插件未能进入运行状态（当前状态：" + finalState + "）", failedEx);
    }

    /**
     * Executes full one-click native import + PF4J load + native enable with strict verification.
     */
    public ImportOutcome importAndEnable(String pluginId, Path packageFile) {
        if (pluginId == null || pluginId.isBlank()) {
            return new ImportOutcome(Status.IMPORT_FAILED, "", null, "pluginId 为空", null);
        }
        if (packageFile == null || !Files.isRegularFile(packageFile)) {
            return new ImportOutcome(Status.IMPORT_FAILED, pluginId, null, "安装包文件不存在: " + packageFile, null);
        }
        String normalizedId = pluginId.trim();

        ProbeResult probe = backend.probe(hostVersion);
        if (!probe.available()) {
            Log.info("[NativeImportAdapter] 宿主环境不支持自动热导入: status=" + probe.failureStatus()
                    + " host=" + hostVersion + " detail=" + probe.detail());
            return new ImportOutcome(probe.failureStatus(), normalizedId, null, probe.detail(), null);
        }

        if (!inFlightPluginIds.add(normalizedId)) {
            Log.warn("[NativeImportAdapter] 忽略并发重复导入: pluginId=" + normalizedId);
            return new ImportOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, null,
                    "该插件正在执行自动导入，请稍候", null);
        }

        boolean lockHeld = false;
        try {
            lockHeld = serialLock.tryLock(Math.min(timeoutMs, 5_000L), TimeUnit.MILLISECONDS);
            if (!lockHeld) {
                return new ImportOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, null,
                        "另一个插件正在执行自动导入，请稍后重试", null);
            }

            if (backend.isPluginLoaded(normalizedId)) {
                PluginState curState = backend.getPluginState(normalizedId);
                Log.info("[NativeImportAdapter] 插件已在宿主加载，跳过首次导入: pluginId=" + normalizedId
                        + " state=" + curState);
                return new ImportOutcome(Status.CONFLICT_ALREADY_LOADED, normalizedId, curState,
                        "宿主已加载同 ID 插件（当前状态：" + curState + "）", null);
            }

            Future<ImportOutcome> future = executor.submit(() -> executeImportAndEnableLocked(normalizedId, packageFile));
            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                future.cancel(true);
                Log.warn("[NativeImportAdapter] 自动热导入超时 (" + timeoutMs + "ms): pluginId=" + normalizedId);
                return new ImportOutcome(Status.TIMEOUT, normalizedId, backend.getPluginState(normalizedId),
                        "调用宿主原生导入超时（" + timeoutMs + "ms）", te);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                return new ImportOutcome(Status.IMPORT_FAILED, normalizedId, null, "自动热导入被中断", ie);
            } catch (Throwable ex) {
                Throwable root = ex.getCause() != null ? ex.getCause() : ex;
                Log.warn("[NativeImportAdapter] 自动热导入执行异常: pluginId=" + normalizedId + " err=" + root);
                return new ImportOutcome(Status.IMPORT_FAILED, normalizedId, backend.getPluginState(normalizedId),
                        "自动热导入异常: " + root.getMessage(), root);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new ImportOutcome(Status.IMPORT_FAILED, normalizedId, null, "等待导入锁被中断", ie);
        } finally {
            if (lockHeld) {
                serialLock.unlock();
            }
            inFlightPluginIds.remove(normalizedId);
        }
    }

    private ImportOutcome executeImportAndEnableLocked(String pluginId, Path packageFile) {
        long startNanos = System.nanoTime();
        // Step 1: Native host import (copies into pluginsRoot + PF4J loadPlugin + UI StateFlow refresh)
        try {
            backend.invokeNativeImport(packageFile.toFile());
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            Log.warn("[NativeImportAdapter] 宿主原生导入抛异常: pluginId=" + pluginId + " err=" + cause);
            return new ImportOutcome(Status.IMPORT_FAILED, pluginId, backend.getPluginState(pluginId),
                    "宿主原生导入失败: " + safeMsg(cause), cause);
        }

        // Verify host PF4J actually discovered and loaded the plugin + created PluginClassLoader
        if (!backend.isPluginLoaded(pluginId) || !backend.hasClassLoader(pluginId)) {
            PluginState st = backend.getPluginState(pluginId);
            Throwable failedEx = backend.getFailedException(pluginId);
            String detail = failedEx != null
                    ? "宿主加载插件失败: " + safeMsg(failedEx)
                    : "宿主未能发现或加载该插件（可能依赖缺失、文件损坏或处于安全模式）";
            Log.warn("[NativeImportAdapter] 导入后未在宿主 PF4J 发现有效插件: pluginId=" + pluginId
                    + " state=" + st + " detail=" + detail);
            return new ImportOutcome(Status.IMPORT_FAILED, pluginId, st, detail, failedEx);
        }

        PluginState stateAfterImport = backend.getPluginState(pluginId);
        Log.info("[NativeImportAdapter] 宿主热发现与加载成功: pluginId=" + pluginId + " state=" + stateAfterImport);

        // Step 2: Native host enable & start (honors host permission checks; never bypasses permissions)
        try {
            backend.invokeNativeEnable(pluginId);
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            String msg = safeMsg(cause);
            PluginState curState = backend.getPluginState(pluginId);
            if (isPermissionConfirmationRequired(cause, msg)) {
                Log.info("[NativeImportAdapter] 插件已导入，等待用户完成宿主权限授权: pluginId=" + pluginId
                        + " state=" + curState);
                return new ImportOutcome(Status.REQUIRES_PERMISSION, pluginId, curState,
                        "插件已导入，请完成宿主权限授权。", cause);
            }
            Throwable failedEx = backend.getFailedException(pluginId);
            Throwable effectiveCause = failedEx != null ? failedEx : cause;
            Log.warn("[NativeImportAdapter] 宿主热启用失败: pluginId=" + pluginId
                    + " state=" + curState + " err=" + safeMsg(effectiveCause));
            return new ImportOutcome(Status.START_FAILED, pluginId, curState,
                    "插件已导入但启动失败: " + safeMsg(effectiveCause), effectiveCause);
        }

        // Step 3: Strict final verification — ONLY report success if PF4J PluginState is STARTED!
        PluginState finalState = backend.getPluginState(pluginId);
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (finalState == PluginState.STARTED) {
            Log.info("[NativeImportAdapter] 一键热导入与热启用成功: pluginId=" + pluginId
                    + " state=STARTED elapsedMs=" + elapsedMs);
            return new ImportOutcome(Status.IMPORTED_AND_STARTED, pluginId, finalState,
                    "插件安装成功，已自动启用。", null);
        }
        Throwable failedEx = backend.getFailedException(pluginId);
        Log.warn("[NativeImportAdapter] 启用后插件未进入 STARTED 状态: pluginId=" + pluginId
                + " state=" + finalState + " elapsedMs=" + elapsedMs);
        return new ImportOutcome(Status.START_FAILED, pluginId, finalState,
                "插件已导入，但未进入运行状态（当前状态：" + finalState + "）", failedEx);
    }

    private static boolean isPermissionConfirmationRequired(Throwable cause, String msg) {
        if (cause instanceof java.nio.file.AccessDeniedException
                || cause instanceof java.nio.file.FileSystemException
                || cause instanceof java.io.IOException) {
            return false;
        }
        if (msg != null) {
            String lower = msg.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("require permission confirmation")
                    || lower.contains("permission confirmation")) {
                return true;
            }
        }
        if (cause != null) {
            String simple = cause.getClass().getSimpleName();
            if (simple.contains("PermissionConfirmation") || simple.contains("PermissionRequired")) {
                return true;
            }
        }
        return false;
    }

    private static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur instanceof InvocationTargetException ite && ite.getTargetException() != null) {
            cur = ite.getTargetException();
        }
        return cur;
    }

    private static String safeMsg(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return (m == null || m.isBlank()) ? t.getClass().getSimpleName() : m;
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Real SPW 1.21.x reflective backend with strict host version, receiver class,
     * PluginManager field, and method signature fingerprinting.
     */
    static final class Spw121ReflectiveBackend implements HostBackend {
        private volatile boolean probed = false;
        private volatile ProbeResult cachedProbe;
        private volatile Object hostApiInstance;
        private volatile WorkshopPluginManager pluginManager;
        private volatile Method importFileMethod;
        private volatile Method enablePluginMethod;

        @Override
        public ProbeResult probe(String hostVersion) {
            if (probed && cachedProbe != null) {
                return cachedProbe;
            }
            synchronized (this) {
                if (probed && cachedProbe != null) {
                    return cachedProbe;
                }
                cachedProbe = doProbe(hostVersion);
                probed = true;
                return cachedProbe;
            }
        }

        private ProbeResult doProbe(String hostVersion) {
            if (hostVersion == null || !hostVersion.startsWith("1.21.")) {
                return new ProbeResult(false, Status.UNSUPPORTED_HOST, hostVersion,
                        "当前宿主版本 (" + hostVersion + ") 不在已验证的 1.21.x 自动热导入指纹范围内");
            }
            Object apiInstance;
            try {
                apiInstance = WorkshopApi.Companion.getInstance();
            } catch (Throwable t) {
                return new ProbeResult(false, Status.MANAGER_UNAVAILABLE, hostVersion,
                        "无法获取 WorkshopApi 实例: " + safeMsg(t));
            }
            if (apiInstance == null) {
                return new ProbeResult(false, Status.MANAGER_UNAVAILABLE, hostVersion,
                        "WorkshopApi 实例为空");
            }
            Class<?> apiClass = apiInstance.getClass();
            if (!SPW_121_HOST_API_CLASS.equals(apiClass.getName())) {
                return new ProbeResult(false, Status.SIGNATURE_MISMATCH, hostVersion,
                        "宿主 WorkshopApi 实现类指纹不匹配: " + apiClass.getName());
            }

            // 1. Structurally locate the unique WorkshopPluginManager field
            WorkshopPluginManager foundPm = null;
            int pmFieldCount = 0;
            for (Field f : apiClass.getDeclaredFields()) {
                if (WorkshopPluginManager.class.isAssignableFrom(f.getType())) {
                    pmFieldCount++;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(Modifier.isStatic(f.getModifiers()) ? null : apiInstance);
                        if (val instanceof WorkshopPluginManager wpm) {
                            foundPm = wpm;
                        }
                    } catch (Throwable t) {
                        return new ProbeResult(false, Status.MANAGER_UNAVAILABLE, hostVersion,
                                "无法读取宿主 WorkshopPluginManager 字段: " + safeMsg(t));
                    }
                }
            }
            if (pmFieldCount != 1 || foundPm == null) {
                return new ProbeResult(false, Status.MANAGER_UNAVAILABLE, hostVersion,
                        "宿主 WorkshopPluginManager 字段数量或值异常: count=" + pmFieldCount);
            }

            // 2. Structurally locate the unique public synchronized void(File) native import method
            Method foundImport = null;
            int importMethodCount = 0;
            for (Method m : apiClass.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isPublic(mod) && Modifier.isSynchronized(mod)
                        && m.getReturnType() == void.class
                        && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == File.class) {
                    importMethodCount++;
                    foundImport = m;
                }
            }
            if (importMethodCount != 1 || foundImport == null) {
                return new ProbeResult(false, Status.SIGNATURE_MISMATCH, hostVersion,
                        "未找到唯一匹配的原生导入方法 public synchronized void(File): count=" + importMethodCount);
            }

            // 3. Strictly verify the SPW 1.21.0.0 private synchronized void enable(String) method signature
            Method foundEnable;
            try {
                foundEnable = apiClass.getDeclaredMethod(SPW_121_ENABLE_METHOD, String.class);
                int mod = foundEnable.getModifiers();
                if (!Modifier.isSynchronized(mod) || foundEnable.getReturnType() != void.class) {
                    return new ProbeResult(false, Status.SIGNATURE_MISMATCH, hostVersion,
                            "原生启用方法修饰符或返回类型不匹配");
                }
                foundEnable.setAccessible(true);
            } catch (Throwable t) {
                return new ProbeResult(false, Status.SIGNATURE_MISMATCH, hostVersion,
                        "未找到匹配的原生启用方法签名: " + safeMsg(t));
            }

            this.hostApiInstance = apiInstance;
            this.pluginManager = foundPm;
            this.importFileMethod = foundImport;
            this.enablePluginMethod = foundEnable;
            Log.info("[NativeImportAdapter] SPW 1.21 指纹校验通过: api=" + apiClass.getName()
                    + " pm=" + foundPm.getClass().getName());
            return new ProbeResult(true, null, hostVersion, "ok");
        }

        @Override
        public boolean isPluginLoaded(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            return pm != null && pm.getPlugin(pluginId) != null;
        }

        @Override
        public PluginState getPluginState(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            return w != null ? w.getPluginState() : null;
        }

        @Override
        public boolean hasClassLoader(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            return w != null && w.getPluginClassLoader() != null;
        }

        @Override
        public Throwable getFailedException(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            return w != null ? w.getFailedException() : null;
        }

        @Override
        public String getPluginVersion(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            if (w == null || w.getDescriptor() == null || w.getDescriptor().getVersion() == null) {
                return "";
            }
            return w.getDescriptor().getVersion();
        }

        @Override
        public java.util.Map<String, HostPluginRuntimeInfo> listLoadedPlugins() {
            WorkshopPluginManager pm = pluginManager;
            if (pm == null) {
                return java.util.Map.of();
            }
            java.util.List<PluginWrapper> list = pm.getPlugins();
            if (list == null || list.isEmpty()) {
                return java.util.Map.of();
            }
            java.util.Map<String, HostPluginRuntimeInfo> map = new java.util.LinkedHashMap<>();
            for (PluginWrapper w : list) {
                if (w == null || w.getPluginId() == null || w.getPluginId().isBlank()) {
                    continue;
                }
                String ver = (w.getDescriptor() != null && w.getDescriptor().getVersion() != null)
                        ? w.getDescriptor().getVersion() : "";
                map.put(w.getPluginId(), new HostPluginRuntimeInfo(
                        w.getPluginId(), ver, w.getPluginState(), w.getFailedException()));
            }
            return java.util.Collections.unmodifiableMap(map);
        }

        @Override
        public void invokeNativeImport(File packageFile) throws Exception {
            importFileMethod.invoke(hostApiInstance, packageFile);
        }

        @Override
        public void invokeNativeEnable(String pluginId) throws Exception {
            enablePluginMethod.invoke(hostApiInstance, pluginId);
        }
    }
}
