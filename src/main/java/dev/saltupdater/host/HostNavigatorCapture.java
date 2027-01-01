package dev.saltupdater.host;

import com.xuncorp.spw.workshop.api.PluginPermission;
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.hook.ComposableHook;
import com.xuncorp.spw.workshop.api.hook.HookHandle;
import dev.saltupdater.NativeTitlebar;
import dev.saltupdater.core.Log;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Captures the host {@code com.xuncorp.voxzen.ui.navigation.Navigator} via a zero-UI
 * {@code afterComposable} hook inside {@code MainWindowStateProvider}'s {@code LocalNavigator}
 * subtree.
 *
 * <p>Uses {@link WeakReference} so the host window and navigator can be garbage-collected on
 * rebuild, and preserves the {@code recaptureEpoch} mechanism validated in SPW 1.21.0.0 to
 * overcome TitleBar Row Compose skippability when a weak reference is invalidated.
 */
public final class HostNavigatorCapture {
    private static final int CAPTURE_HOOK_PRIORITY = 60;

    public record Snapshot(
            boolean hookRegistered,
            boolean permissionGranted,
            boolean available,
            String navigatorClass,
            String navigatorClassLoader,
            int identityHash,
            String captureThread,
            Instant capturedAt,
            long observationCount,
            long changeCount,
            long failureCount,
            String lastFailure
    ) {
    }

    private final Object lock = new Object();
    private volatile WeakReference<Object> navigatorRef = new WeakReference<>(null);
    private volatile int lastIdentityHash = 0;
    private volatile String navigatorClass = "";
    private volatile String navigatorClassLoader = "";
    private volatile String captureThread = "";
    private volatile Instant capturedAt = null;
    private final AtomicLong observationCount = new AtomicLong(0);
    private final AtomicLong changeCount = new AtomicLong(0);
    private final AtomicLong failureCount = new AtomicLong(0);
    private volatile String lastFailure = "";
    private volatile Runnable recaptureTrigger;
    private volatile HookHandle hookHandle;
    private volatile boolean permissionGranted = false;

    /**
     * Independently registers the zero-UI LocalNavigator capture hook (priority=60,
     * never interfering with NativeTitlebar's priority=50 button hook).
     */
    public boolean register(Path dataDir) {
        synchronized (lock) {
            if (hookHandle != null) {
                return true;
            }
            try {
                boolean granted = WorkshopApi.manager().isPermissionGranted(PluginPermission.CLASS_TRANSFORM);
                permissionGranted = granted;
                if (!granted) {
                    Log.info("[HostNav] 未授予 class-transform 权限，跳过 Navigator 捕获 Hook（将使用安全回退）");
                    return false;
                }
                NativeTitlebar.HookTarget target = NativeTitlebar.resolveTarget(dataDir);
                if (target == null) {
                    Log.warn("[HostNav] 未定位到标题栏注入锚点，跳过 Navigator 捕获 Hook（将使用安全回退）");
                    return false;
                }
                Object created = Class.forName("dev.saltupdater.ui.HostNavigatorCaptureHook")
                        .getDeclaredConstructor(HostNavigatorCapture.class)
                        .newInstance(this);
                if (!(created instanceof ComposableHook hook)) {
                    Log.warn("[HostNav] HostNavigatorCaptureHook 类型不匹配，跳过注册");
                    return false;
                }
                hookHandle = WorkshopApi.hookRegistrar().afterComposable(
                        target.entryClass(),
                        target.entryMethod(),
                        target.entryCaller(),
                        List.of(),
                        CAPTURE_HOOK_PRIORITY,
                        hook
                );
                Log.info("[HostNav] Navigator 捕获 Hook 已注册 (priority=" + CAPTURE_HOOK_PRIORITY + "): " + target.describe());
                return true;
            } catch (PluginPermissionDeniedException denied) {
                permissionGranted = false;
                Log.info("[HostNav] Navigator 捕获 Hook 权限被拒绝 (" + denied.getPermission() + ")，将使用安全回退");
                return false;
            } catch (Throwable failure) {
                Log.warn("[HostNav] Navigator 捕获 Hook 注册失败（不影响标题栏按钮）: " + failure);
                onCaptureFailure("hook_register_failed", failure);
                return false;
            }
        }
    }

    /** Cleanly unregisters the hook and releases all references on plugin stop. */
    public void unregister() {
        HookHandle handle;
        synchronized (lock) {
            handle = hookHandle;
            hookHandle = null;
            recaptureTrigger = null;
        }
        if (handle != null) {
            try {
                handle.close();
                Log.info("[HostNav] Navigator 捕获 Hook 已注销");
            } catch (Throwable failure) {
                Log.warn("[HostNav] 注销 Navigator 捕获 Hook 异常: " + failure);
            }
        }
        invalidate("plugin_stop");
    }

    public boolean isHookRegistered() {
        return hookHandle != null;
    }

    public boolean isPermissionGranted() {
        return permissionGranted;
    }

    public void setRecaptureTrigger(Runnable trigger) {
        this.recaptureTrigger = trigger;
    }

    /**
     * Requests the active Compose hook scope to recompose once via recaptureEpoch
     * and re-read LocalNavigator.current.
     */
    public boolean requestRecapture(String reason) {
        Runnable trigger = this.recaptureTrigger;
        if (trigger == null) {
            return false;
        }
        try {
            Log.info("[HostNav] 请求重新捕获 Navigator: reason=" + reason);
            trigger.run();
            return true;
        } catch (Throwable failure) {
            Log.warn("[HostNav] 触发 Navigator 重捕失败 (" + reason + "): " + failure);
            return false;
        }
    }

    /**
     * Idempotently observes a Navigator instance from the Compose hook.
     * Fast-path returns immediately on unchanged recompositions without logging.
     */
    public void onObserved(Object navigator, Thread thread) {
        if (navigator == null) {
            onCaptureFailure("observed_null_navigator", null);
            return;
        }
        long obs = observationCount.incrementAndGet();
        int id = System.identityHashCode(navigator);
        Object current = navigatorRef.get();
        if (current == navigator && id == lastIdentityHash) {
            return;
        }

        String clsName = navigator.getClass().getName();
        ClassLoader cl = navigator.getClass().getClassLoader();
        String clDesc = cl == null ? "bootstrap" : cl.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(cl));
        String tName = thread == null ? Thread.currentThread().getName() : thread.getName();

        boolean isChange;
        int prevId;
        synchronized (lock) {
            Object lockedCurrent = navigatorRef.get();
            if (lockedCurrent == navigator && id == lastIdentityHash) {
                return;
            }
            prevId = lastIdentityHash;
            isChange = (prevId != 0 && prevId != id);
            navigatorRef = new WeakReference<>(navigator);
            lastIdentityHash = id;
            navigatorClass = clsName;
            navigatorClassLoader = clDesc;
            captureThread = tName;
            capturedAt = Instant.now();
            if (isChange) {
                changeCount.incrementAndGet();
            }
        }

        if (isChange) {
            Log.info("[HostNav] Navigator 实例已更新: prev=@" + Integer.toHexString(prevId)
                    + " new=@" + Integer.toHexString(id) + " class=" + clsName
                    + " thread=" + tName + " obs=" + obs);
        } else {
            Log.info("[HostNav] Navigator 捕获成功: id=@" + Integer.toHexString(id)
                    + " class=" + clsName + " cl=" + clDesc
                    + " thread=" + tName + " obs=" + obs);
        }
    }

    public void onCaptureFailure(String reason, Throwable error) {
        long count = failureCount.incrementAndGet();
        String msg = reason + (error == null ? "" : " (" + error.getClass().getSimpleName() + ": " + error.getMessage() + ")");
        lastFailure = msg;
        if (count <= 3 || count % 100 == 0) {
            Log.warn("[HostNav] Navigator 捕获失败: " + msg + " count=" + count);
        }
    }

    public Object getNavigatorOrNull() {
        Object nav = navigatorRef.get();
        if (nav == null && lastIdentityHash != 0) {
            synchronized (lock) {
                if (navigatorRef.get() == null && lastIdentityHash != 0) {
                    int staleId = lastIdentityHash;
                    lastIdentityHash = 0;
                    Log.info("[HostNav] Navigator 弱引用已释放: prev=@" + Integer.toHexString(staleId));
                }
            }
        }
        return nav;
    }

    public void invalidate(String reason) {
        int prevId;
        synchronized (lock) {
            prevId = lastIdentityHash;
            navigatorRef = new WeakReference<>(null);
            lastIdentityHash = 0;
        }
        if (prevId != 0) {
            Log.info("[HostNav] Navigator 弱引用已清除: reason=" + reason + " prev=@" + Integer.toHexString(prevId));
        }
    }

    public Snapshot snapshot() {
        Object nav = getNavigatorOrNull();
        return new Snapshot(
                hookHandle != null,
                permissionGranted,
                nav != null,
                navigatorClass,
                navigatorClassLoader,
                nav != null ? System.identityHashCode(nav) : 0,
                captureThread,
                capturedAt,
                observationCount.get(),
                changeCount.get(),
                failureCount.get(),
                lastFailure
        );
    }
}
