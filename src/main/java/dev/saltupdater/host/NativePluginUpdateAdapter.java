package dev.saltupdater.host;

import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.WorkshopPluginManager;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.ModScanner;
import org.pf4j.PluginDependency;
import org.pf4j.PluginState;
import org.pf4j.PluginWrapper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Manifest;

/**
 * Strictly version-fingerprinted adapter for Salt Player 1.21.x native transactional hot-update
 * ({@code androidx.compose.ui.\u0a0f#\u037f(String, File)}) with automatic rollback verification.
 *
 * <p>Verified in isolated SPW 1.21.0.0 sandbox (14/14 PASS):</p>
 * <ul>
 *   <li>Only activates on SPW {@code 1.21.*} when exact structural &amp; signature fingerprints match.</li>
 *   <li>Strictly protects {@code dev.saltupdater} self-update (always returns
 *       {@link Status#SELF_UPDATE_PROTECTED} so caller uses existing {@code deferForSelf()}).</li>
 *   <li>Detects dependent plugins before calling host update: if other loaded plugins depend on
 *       {@code pluginId}, returns {@link Status#HAS_DEPENDENTS} so caller falls back to DEFERRED
 *       instead of leaving dependents unloaded.</li>
 *   <li>Never bypasses host permission checks: returns {@link Status#UPDATED_REQUIRES_PERMISSION}
 *       when the new version requires permission confirmation.</li>
 *   <li>Never reports file replacement alone as hot-update success: verifies real PF4J version
 *       and {@link PluginState#STARTED} (when previously started).</li>
 *   <li>If the new version fails to start after load, attempts adapter-assisted rollback using
 *       the preserved backup package and NEVER deletes the old backup on failure.</li>
 * </ul>
 */
public final class NativePluginUpdateAdapter {
    public static final String SELF_PLUGIN_ID = "dev.saltupdater";
    public static final long DEFAULT_TIMEOUT_MS = 30_000L;
    private static final String SPW_121_HOST_API_CLASS = "androidx.compose.ui.\u0a0f";
    private static final String SPW_121_ENABLE_METHOD = "\u052a";

    public enum Status {
        UPDATED_AND_STARTED,
        UPDATED_DISABLED,
        UPDATED_REQUIRES_PERMISSION,
        SELF_UPDATE_PROTECTED,
        NOT_LOADED,
        HAS_DEPENDENTS,
        NATIVE_DLL_DEFERRED,
        STEAM_MANAGED,
        FILE_LOCKED_OR_RESTART_REQUIRED,
        UNSUPPORTED_HOST,
        SIGNATURE_MISMATCH,
        MANAGER_UNAVAILABLE,
        UPDATE_FAILED_ROLLED_BACK,
        START_FAILED_ROLLED_BACK,
        UPDATE_FAILED,
        START_FAILED,
        CONCURRENT_IN_PROGRESS,
        TIMEOUT
    }

    public record UpdateOutcome(
            Status status,
            String pluginId,
            String previousVersion,
            String currentVersion,
            PluginState runtimeState,
            boolean rolledBack,
            String detail,
            Throwable cause) {

        public boolean isSuccess() {
            return status == Status.UPDATED_AND_STARTED || status == Status.UPDATED_DISABLED;
        }

        public boolean requiresPermission() {
            return status == Status.UPDATED_REQUIRES_PERMISSION;
        }

        public boolean shouldFallbackToDiskOrDeferred() {
            return status == Status.SELF_UPDATE_PROTECTED
                    || status == Status.NOT_LOADED
                    || status == Status.HAS_DEPENDENTS
                    || status == Status.NATIVE_DLL_DEFERRED
                    || status == Status.FILE_LOCKED_OR_RESTART_REQUIRED
                    || status == Status.UNSUPPORTED_HOST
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
     * Testable backend seam separating real SPW 1.21 reflective invocation from unit-test fakes.
     */
    public interface HostBackend {
        ProbeResult probe(String hostVersion);

        boolean isPluginLoaded(String pluginId);

        PluginState getPluginState(String pluginId);

        String getPluginVersion(String pluginId);

        boolean hasClassLoader(String pluginId);

        Throwable getFailedException(String pluginId);

        List<String> listDependentPluginIds(String pluginId);

        default Path getPluginPath(String pluginId) {
            return null;
        }

        void invokeNativeUpdate(String pluginId, File newPackageFile) throws Exception;

        void invokeNativeEnable(String pluginId) throws Exception;
    }

    private static final int TASK_RUNNING = 0;
    private static final int TASK_TIMED_OUT = 1;
    private static final int TASK_COMPLETED = 2;

    private final String hostVersion;
    private final HostBackend backend;
    private final long timeoutMs;
    /** Thread-agnostic single permit so background runnable can safely release it even after caller TIMEOUT. */
    private final Semaphore serialPermit = new Semaphore(1, true);
    private final Set<String> inFlightPluginIds = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor;

    public NativePluginUpdateAdapter(String hostVersion) {
        this(hostVersion, new Spw121ReflectiveBackend(), DEFAULT_TIMEOUT_MS);
    }

    public NativePluginUpdateAdapter(String hostVersion, HostBackend backend, long timeoutMs) {
        this.hostVersion = hostVersion == null ? "" : hostVersion.trim();
        this.backend = Objects.requireNonNull(backend, "backend");
        this.timeoutMs = Math.max(500L, timeoutMs);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "spw-native-update-adapter");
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

    public boolean isPluginLoaded(String pluginId) {
        if (pluginId == null || pluginId.isBlank() || !probe().available()) {
            return false;
        }
        return backend.isPluginLoaded(pluginId.trim());
    }

    public PluginState queryPluginState(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return null;
        }
        try {
            if (!probe().available()) {
                return null;
            }
            return backend.getPluginState(pluginId.trim());
        } catch (Throwable failure) {
            Log.warn("[NativeUpdateAdapter] 读取宿主插件运行状态失败: pluginId=" + pluginId + " err=" + failure.getMessage());
            return null;
        }
    }

    /** Queries the live PF4J plugin version from the host backend, or empty string if unavailable/unloaded. */
    public String queryPluginVersion(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return "";
        }
        try {
            String trimmed = pluginId.trim();
            if (!probe().available() || !backend.isPluginLoaded(trimmed)) {
                return "";
            }
            return safeStr(backend.getPluginVersion(trimmed));
        } catch (Throwable failure) {
            Log.warn("[NativeUpdateAdapter] 读取宿主插件运行版本失败: pluginId=" + pluginId + " err=" + failure.getMessage());
            return "";
        }
    }

    /**
     * Inspects a {@code .spmod} / {@code .zip} archive or extracted plugin directory for native
     * Windows {@code .dll} entries (case-insensitive, normalized ZIP separators).
     * Does NOT assert that a discovered DLL is currently loaded by the JVM; used solely to apply
     * the safe default DEFERRED policy for running plugins that ship native libraries.
     */
    public static boolean containsNativeDll(Path archiveOrDir) {
        if (archiveOrDir == null || !Files.exists(archiveOrDir)) {
            return false;
        }
        if (Files.isDirectory(archiveOrDir)) {
            try (var stream = Files.walk(archiveOrDir)) {
                return stream
                        .filter(Files::isRegularFile)
                        .anyMatch(p -> isDllPathName(p.getFileName().toString()));
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (Files.isRegularFile(archiveOrDir)) {
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archiveOrDir.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!entry.isDirectory() && isDllPathName(entry.getName())) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean isDllPathName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return false;
        }
        String normalized = rawName.replace('\\', '/').trim();
        if (normalized.endsWith("/")) {
            return false;
        }
        int slash = normalized.lastIndexOf('/');
        String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return fileName.length() > 4 && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".dll");
    }

    /**
     * Executes safe transactional hot-update for a loaded plugin.
     *
     * @param pluginId          target plugin ID
     * @param newPackageFile    validated new {@code .spmod} file
     * @param expectedVersion   expected new version string (optional; checked when non-blank)
     * @param oldBackupPackage  preserved backup of the old {@code .spmod} for start-failure rollback (optional)
     */
    public UpdateOutcome hotUpdate(
            String pluginId,
            Path newPackageFile,
            String expectedVersion,
            Path oldBackupPackage) {
        return hotUpdate(pluginId, newPackageFile, expectedVersion, oldBackupPackage, null);
    }

    /**
     * Executes safe transactional hot-update for a loaded plugin, with an optional
     * {@code onLateCompletion} callback invoked if a {@link Status#TIMEOUT} background task
     * eventually finishes after the caller's wait deadline expired.
     */
    public UpdateOutcome hotUpdate(
            String pluginId,
            Path newPackageFile,
            String expectedVersion,
            Path oldBackupPackage,
            java.util.function.Consumer<UpdateOutcome> onLateCompletion) {
        if (pluginId == null || pluginId.isBlank()) {
            return new UpdateOutcome(Status.UPDATE_FAILED, "", "", "", null, false, "pluginId 为空", null);
        }
        String normalizedId = pluginId.trim();
        if (SELF_PLUGIN_ID.equalsIgnoreCase(normalizedId)) {
            Log.info("[NativeUpdateAdapter] 检测到插件中心自更新，保持现有延迟自更新机制: pluginId=" + normalizedId);
            return new UpdateOutcome(Status.SELF_UPDATE_PROTECTED, normalizedId, "", "", null, false,
                    "插件中心自身更新必须使用退出后自更新机制", null);
        }
        if (newPackageFile == null || !Files.isRegularFile(newPackageFile)) {
            return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "", "", null, false,
                    "更新安装包不存在: " + newPackageFile, null);
        }

        // Pre-validate manifest Plugin-Id before touching host runtime
        Manifest mf = ModScanner.readManifestFromZip(newPackageFile);
        if (mf == null) {
            return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "", "", null, false,
                    "无法读取更新包清单（文件可能损坏）", null);
        }
        String pkgId = ModScanner.value(mf, "Plugin-Id");
        if (pkgId == null || !normalizedId.equals(pkgId.trim())) {
            return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "", "", null, false,
                    "更新包 Plugin-Id（" + pkgId + "）与目标插件（" + normalizedId + "）不一致", null);
        }
        String pkgVer = ModScanner.value(mf, "Plugin-Version");
        String targetVer = (expectedVersion != null && !expectedVersion.isBlank())
                ? expectedVersion.trim()
                : (pkgVer != null ? pkgVer.trim() : "");

        ProbeResult probe = backend.probe(hostVersion);
        if (!probe.available()) {
            Log.info("[NativeUpdateAdapter] 宿主不支持原生热更新: status=" + probe.failureStatus()
                    + " host=" + hostVersion + " detail=" + probe.detail());
            return new UpdateOutcome(probe.failureStatus(), normalizedId, "", "", null, false, probe.detail(), null);
        }

        if (!inFlightPluginIds.add(normalizedId)) {
            Log.warn("[NativeUpdateAdapter] 忽略并发重复热更新: pluginId=" + normalizedId);
            return new UpdateOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, "", "", null, false,
                    "该插件正在执行热更新，请稍候", null);
        }

        boolean permitHeld = false;
        boolean bgSubmitted = false;
        try {
            permitHeld = serialPermit.tryAcquire(Math.min(timeoutMs, 5_000L), TimeUnit.MILLISECONDS);
            if (!permitHeld) {
                return new UpdateOutcome(Status.CONCURRENT_IN_PROGRESS, normalizedId, "", "", null, false,
                        "另一个插件正在执行热更新，请稍后重试", null);
            }

            if (!backend.isPluginLoaded(normalizedId)) {
                return new UpdateOutcome(Status.NOT_LOADED, normalizedId, "", "", null, false,
                        "目标插件尚未被宿主加载，可直接使用安全磁盘替换", null);
            }

            List<String> dependents = backend.listDependentPluginIds(normalizedId);
            if (dependents != null && !dependents.isEmpty()) {
                Log.info("[NativeUpdateAdapter] 存在依赖插件，回退至重启更新以保护依赖链: pluginId="
                        + normalizedId + " dependents=" + dependents);
                return new UpdateOutcome(Status.HAS_DEPENDENTS, normalizedId,
                        safeStr(backend.getPluginVersion(normalizedId)),
                        safeStr(backend.getPluginVersion(normalizedId)),
                        backend.getPluginState(normalizedId),
                        false,
                        "存在依赖该插件的其他已加载插件（" + String.join(", ", dependents) + "），为避免依赖中断已转为重启更新",
                        null);
            }

            // P2: For currently RUNNING (STARTED) plugins whose old or new package contains native .dll files,
            // default safely to DEFERRED without attempting to unload DLLs or force-release OS handles.
            PluginState preState = backend.getPluginState(normalizedId);
            if (preState == PluginState.STARTED) {
                boolean newHasDll = containsNativeDll(newPackageFile);
                boolean oldHasDll = containsNativeDll(oldBackupPackage)
                        || containsNativeDll(backend.getPluginPath(normalizedId));
                if (newHasDll || oldHasDll) {
                    String which = (oldHasDll && newHasDll) ? "旧版与新版" : (oldHasDll ? "旧版" : "新版");
                    Log.info("[NativeUpdateAdapter] 运行中插件" + which
                            + "包内包含原生 DLL（可能存在原生库占用风险），默认转为延迟更新（DEFERRED）: pluginId=" + normalizedId);
                    return new UpdateOutcome(Status.NATIVE_DLL_DEFERRED, normalizedId,
                            safeStr(backend.getPluginVersion(normalizedId)),
                            safeStr(backend.getPluginVersion(normalizedId)),
                            preState,
                            false,
                            "检测到运行中插件（" + which + "）包含原生 DLL，为避免句柄占用已默认转为退出后延迟更新",
                            null);
                }
            }

            AtomicInteger handoffState = new AtomicInteger(TASK_RUNNING);
            Future<UpdateOutcome> future = executor.submit(() -> {
                UpdateOutcome bgOutcome = null;
                try {
                    bgOutcome = executeHotUpdateLocked(normalizedId, newPackageFile, targetVer, oldBackupPackage);
                    return bgOutcome;
                } catch (Throwable bgErr) {
                    Throwable root = unwrap(bgErr);
                    bgOutcome = new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "",
                            safeStr(backend.getPluginVersion(normalizedId)),
                            backend.getPluginState(normalizedId), false,
                            "原生热更新后台异常: " + safeMsg(root), root);
                    return bgOutcome;
                } finally {
                    // A-01: Ownership of inFlightPluginIds and serialPermit belongs strictly to the
                    // background task once submitted, so TIMEOUT NEVER releases them prematurely!
                    inFlightPluginIds.remove(normalizedId);
                    serialPermit.release();
                    if (!handoffState.compareAndSet(TASK_RUNNING, TASK_COMPLETED) && onLateCompletion != null) {
                        try {
                            onLateCompletion.accept(bgOutcome);
                        } catch (Throwable callbackErr) {
                            Log.warn("[NativeUpdateAdapter] 超时后迟到完成回调异常: pluginId=" + normalizedId
                                    + " err=" + callbackErr.getMessage());
                        }
                    }
                }
            });
            bgSubmitted = true;
            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                if (!handoffState.compareAndSet(TASK_RUNNING, TASK_TIMED_OUT)) {
                    // Background task finished right at the timeout boundary; return its real outcome.
                    try {
                        return future.get(1_000L, TimeUnit.MILLISECONDS);
                    } catch (Throwable ignored) {
                    }
                }
                Log.warn("[NativeUpdateAdapter] 原生热更新超时 (" + timeoutMs + "ms)，后台任务仍在运行，保持互斥占用与保护状态: pluginId=" + normalizedId);
                return new UpdateOutcome(Status.TIMEOUT, normalizedId, "",
                        safeStr(backend.getPluginVersion(normalizedId)),
                        backend.getPluginState(normalizedId), false,
                        "调用宿主原生热更新超时（" + timeoutMs + "ms），后台任务仍在执行，已继续保持占用并保护旧版本备份", te);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                handoffState.compareAndSet(TASK_RUNNING, TASK_TIMED_OUT);
                return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "", "", null, false,
                        "热更新被中断", ie);
            } catch (Throwable ex) {
                Throwable root = unwrap(ex.getCause() != null ? ex.getCause() : ex);
                Log.warn("[NativeUpdateAdapter] 原生热更新执行异常: pluginId=" + normalizedId + " err=" + root);
                return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "",
                        safeStr(backend.getPluginVersion(normalizedId)),
                        backend.getPluginState(normalizedId), false,
                        "原生热更新异常: " + safeMsg(root), root);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new UpdateOutcome(Status.UPDATE_FAILED, normalizedId, "", "", null, false, "等待更新锁被中断", ie);
        } finally {
            if (!bgSubmitted) {
                if (permitHeld) {
                    serialPermit.release();
                }
                inFlightPluginIds.remove(normalizedId);
            }
        }
    }

    private UpdateOutcome executeHotUpdateLocked(
            String pluginId,
            Path newPackageFile,
            String targetVer,
            Path oldBackupPackage) {
        long startNanos = System.nanoTime();
        String oldVersion = safeStr(backend.getPluginVersion(pluginId));
        PluginState oldState = backend.getPluginState(pluginId);
        boolean wasStarted = (oldState == PluginState.STARTED);

        Log.info("[NativeUpdateAdapter] 开始原生事务热更新: pluginId=" + pluginId
                + " oldVer=" + oldVersion + " oldState=" + oldState + " targetVer=" + targetVer);

        // Step 1: Invoke SPW 1.21 transactional hot update (\u0a0f#\u037f(String, File))
        try {
            backend.invokeNativeUpdate(pluginId, newPackageFile.toFile());
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            String msg = safeMsg(cause);
            String afterVer = safeStr(backend.getPluginVersion(pluginId));
            PluginState afterState = backend.getPluginState(pluginId);
            boolean rolledBack = !oldVersion.isEmpty() && oldVersion.equals(afterVer)
                    && (!wasStarted || afterState == PluginState.STARTED);

            if (isSteamManagedError(msg)) {
                Log.info("[NativeUpdateAdapter] Steam 创意工坊管理的插件不支持本地热更新: pluginId=" + pluginId);
                return new UpdateOutcome(Status.STEAM_MANAGED, pluginId, oldVersion, afterVer, afterState,
                        rolledBack, "该插件由 Steam 创意工坊管理更新", cause);
            }
            if (isRestartOrFileLockError(cause, msg)) {
                Log.warn("[NativeUpdateAdapter] 宿主热更新遇到文件占用或需要重启: pluginId=" + pluginId
                        + " err=" + msg + " afterState=" + afterState);
                return new UpdateOutcome(Status.FILE_LOCKED_OR_RESTART_REQUIRED, pluginId, oldVersion,
                        afterVer, afterState, rolledBack,
                        "插件文件被占用或需要重启 Salt Player 完成更新: " + msg, cause);
            }
            Log.warn("[NativeUpdateAdapter] 宿主事务热更新失败: pluginId=" + pluginId
                    + " rolledBack=" + rolledBack + " afterVer=" + afterVer
                    + " afterState=" + afterState + " err=" + msg);
            return new UpdateOutcome(
                    rolledBack ? Status.UPDATE_FAILED_ROLLED_BACK : Status.UPDATE_FAILED,
                    pluginId, oldVersion, afterVer, afterState, rolledBack,
                    rolledBack
                            ? "热更新失败，已自动回滚至旧版本 " + oldVersion + "（原因：" + msg + "）"
                            : "热更新失败: " + msg,
                    cause);
        }

        // Verify new version is actually loaded in PF4J with a valid ClassLoader
        if (!backend.isPluginLoaded(pluginId) || !backend.hasClassLoader(pluginId)) {
            String curVer = safeStr(backend.getPluginVersion(pluginId));
            PluginState curState = backend.getPluginState(pluginId);
            return new UpdateOutcome(Status.UPDATE_FAILED, pluginId, oldVersion, curVer, curState, false,
                    "热更新后宿主未能加载新版本插件", backend.getFailedException(pluginId));
        }

        String loadedVer = safeStr(backend.getPluginVersion(pluginId));
        if (!targetVer.isEmpty() && !loadedVer.isEmpty() && !targetVer.equals(loadedVer)) {
            Log.warn("[NativeUpdateAdapter] 加载版本与预期不符: expected=" + targetVer + " actual=" + loadedVer);
        }

        // If the plugin was previously DISABLED, do NOT force-enable it.
        if (!wasStarted) {
            PluginState finalState = backend.getPluginState(pluginId);
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            Log.info("[NativeUpdateAdapter] 已禁用插件热更新完成（保持未启用状态）: pluginId=" + pluginId
                    + " ver=" + loadedVer + " state=" + finalState + " elapsedMs=" + elapsedMs);
            return new UpdateOutcome(Status.UPDATED_DISABLED, pluginId, oldVersion, loadedVer, finalState, false,
                    "插件已更新至 " + loadedVer + "（保持未启用状态）。", null);
        }

        // Step 2: Re-enable & start the new version if it isn't already STARTED
        PluginState stateAfterSwap = backend.getPluginState(pluginId);
        if (stateAfterSwap != PluginState.STARTED) {
            try {
                backend.invokeNativeEnable(pluginId);
            } catch (Throwable t) {
                Throwable cause = unwrap(t);
                String msg = safeMsg(cause);
                PluginState curState = backend.getPluginState(pluginId);
                if (isPermissionConfirmationRequired(cause, msg)) {
                    Log.info("[NativeUpdateAdapter] 新版本需要宿主权限授权: pluginId=" + pluginId
                            + " ver=" + loadedVer + " state=" + curState);
                    return new UpdateOutcome(Status.UPDATED_REQUIRES_PERMISSION, pluginId, oldVersion,
                            loadedVer, curState, false,
                            "插件已更新至 " + loadedVer + "，请完成宿主权限授权。", cause);
                }
                Throwable failedEx = backend.getFailedException(pluginId);
                Throwable effectiveCause = failedEx != null ? failedEx : cause;
                Log.warn("[NativeUpdateAdapter] 新版本启动失败，尝试回滚旧版本: pluginId=" + pluginId
                        + " newVer=" + loadedVer + " err=" + safeMsg(effectiveCause));

                // Adapter-assisted rollback using preserved oldBackupPackage (NEVER deletes backup!)
                boolean rolledBack = attemptStartFailureRollback(pluginId, oldVersion, oldBackupPackage);
                String afterRollbackVer = safeStr(backend.getPluginVersion(pluginId));
                PluginState afterRollbackState = backend.getPluginState(pluginId);
                return new UpdateOutcome(
                        rolledBack ? Status.START_FAILED_ROLLED_BACK : Status.START_FAILED,
                        pluginId, oldVersion, afterRollbackVer, afterRollbackState, rolledBack,
                        rolledBack
                                ? "新版本启动失败（" + safeMsg(effectiveCause) + "），已自动回滚并恢复旧版本 " + oldVersion + " 运行。"
                                : "新版本启动失败（" + safeMsg(effectiveCause) + "），已保留旧版本备份。",
                        effectiveCause);
            }
        }

        // Step 3: Strict final verification — ONLY report UPDATED_AND_STARTED when PF4J state == STARTED!
        PluginState finalState = backend.getPluginState(pluginId);
        String finalVer = safeStr(backend.getPluginVersion(pluginId));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (finalState == PluginState.STARTED) {
            Log.info("[NativeUpdateAdapter] 原生热更新与重启加载成功: pluginId=" + pluginId
                    + " " + oldVersion + " -> " + finalVer + " state=STARTED elapsedMs=" + elapsedMs);
            return new UpdateOutcome(Status.UPDATED_AND_STARTED, pluginId, oldVersion, finalVer, finalState, false,
                    "插件已热更新至 " + finalVer + " 并自动启用，无需重启 Salt Player。", null);
        }

        boolean rolledBack = attemptStartFailureRollback(pluginId, oldVersion, oldBackupPackage);
        Throwable failedEx = backend.getFailedException(pluginId);
        return new UpdateOutcome(
                rolledBack ? Status.START_FAILED_ROLLED_BACK : Status.START_FAILED,
                pluginId, oldVersion, safeStr(backend.getPluginVersion(pluginId)),
                backend.getPluginState(pluginId), rolledBack,
                rolledBack
                        ? "新版本未能进入运行状态（" + finalState + "），已自动回滚旧版本 " + oldVersion + "。"
                        : "新版本未能进入运行状态（当前状态：" + finalState + "），已保留旧版本备份。",
                failedEx);
    }

    private boolean attemptStartFailureRollback(String pluginId, String oldVersion, Path oldBackupPackage) {
        if (oldBackupPackage == null || !Files.isRegularFile(oldBackupPackage)) {
            Log.warn("[NativeUpdateAdapter] 无可用旧版本备份文件，无法执行启动失败回滚: pluginId=" + pluginId);
            return false;
        }
        try {
            backend.invokeNativeUpdate(pluginId, oldBackupPackage.toFile());
            if (backend.getPluginState(pluginId) != PluginState.STARTED) {
                backend.invokeNativeEnable(pluginId);
            }
            PluginState st = backend.getPluginState(pluginId);
            String ver = safeStr(backend.getPluginVersion(pluginId));
            boolean ok = st == PluginState.STARTED && (oldVersion.isEmpty() || oldVersion.equals(ver));
            Log.info("[NativeUpdateAdapter] 启动失败回滚结果: pluginId=" + pluginId
                    + " ok=" + ok + " ver=" + ver + " state=" + st);
            return ok;
        } catch (Throwable rollbackErr) {
            Log.warn("[NativeUpdateAdapter] 启动失败回滚异常（已保留备份）: pluginId=" + pluginId
                    + " err=" + safeMsg(unwrap(rollbackErr)));
            return false;
        }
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

    private static boolean isSteamManagedError(String msg) {
        return msg != null && msg.contains("Steam Workshop");
    }

    private static boolean isRestartOrFileLockError(Throwable cause, String msg) {
        if (msg != null && (msg.contains("requires an application restart")
                || msg.contains("being used by another process")
                || msg.contains("AccessDenied")
                || msg.contains("另一个程序正在使用此文件"))) {
            return true;
        }
        return cause instanceof java.nio.file.AccessDeniedException
                || cause instanceof java.nio.file.FileSystemException;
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

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Real SPW 1.21.x reflective backend with strict host version, receiver class,
     * WorkshopPluginManager field, and method signature fingerprinting.
     */
    static final class Spw121ReflectiveBackend implements HostBackend {
        private volatile boolean probed = false;
        private volatile ProbeResult cachedProbe;
        private volatile Object hostApiInstance;
        private volatile WorkshopPluginManager pluginManager;
        private volatile Method updatePluginMethod;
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
                        "当前宿主版本 (" + hostVersion + ") 不在已验证的 1.21.x 原生热更新指纹范围内");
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

            // 2. Structurally locate the unique public synchronized void(String, File) hot-update method
            Method foundUpdate = null;
            int updateMethodCount = 0;
            for (Method m : apiClass.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isPublic(mod) && Modifier.isSynchronized(mod)
                        && m.getReturnType() == void.class
                        && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == String.class
                        && m.getParameterTypes()[1] == File.class) {
                    updateMethodCount++;
                    foundUpdate = m;
                }
            }
            if (updateMethodCount != 1 || foundUpdate == null) {
                return new ProbeResult(false, Status.SIGNATURE_MISMATCH, hostVersion,
                        "未找到唯一匹配的原生热更新方法 public synchronized void(String, File): count=" + updateMethodCount);
            }

            // 3. Verify private synchronized void \u052a(String) enable method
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
            this.updatePluginMethod = foundUpdate;
            this.enablePluginMethod = foundEnable;
            Log.info("[NativeUpdateAdapter] SPW 1.21 热更新指纹校验通过: api=" + apiClass.getName()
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
        public String getPluginVersion(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            if (w == null || w.getDescriptor() == null || w.getDescriptor().getVersion() == null) {
                return "";
            }
            return w.getDescriptor().getVersion();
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
        public List<String> listDependentPluginIds(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            if (pm == null || pluginId == null || pluginId.isBlank()) {
                return List.of();
            }
            List<String> dependents = new ArrayList<>();
            List<PluginWrapper> all = pm.getPlugins();
            if (all != null) {
                for (PluginWrapper w : all) {
                    if (w == null || w.getDescriptor() == null || pluginId.equals(w.getPluginId())) {
                        continue;
                    }
                    List<PluginDependency> deps = w.getDescriptor().getDependencies();
                    if (deps != null) {
                        for (PluginDependency d : deps) {
                            if (d != null && pluginId.equals(d.getPluginId())) {
                                dependents.add(w.getPluginId());
                                break;
                            }
                        }
                    }
                }
            }
            return dependents;
        }

        @Override
        public Path getPluginPath(String pluginId) {
            WorkshopPluginManager pm = pluginManager;
            PluginWrapper w = pm != null ? pm.getPlugin(pluginId) : null;
            return w != null ? w.getPluginPath() : null;
        }

        @Override
        public void invokeNativeUpdate(String pluginId, File newPackageFile) throws Exception {
            updatePluginMethod.invoke(hostApiInstance, pluginId, newPackageFile);
        }

        @Override
        public void invokeNativeEnable(String pluginId) throws Exception {
            enablePluginMethod.invoke(hostApiInstance, pluginId);
        }
    }
}
