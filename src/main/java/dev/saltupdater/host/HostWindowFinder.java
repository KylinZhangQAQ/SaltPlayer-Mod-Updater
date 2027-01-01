package dev.saltupdater.host;

import dev.saltupdater.core.Log;

import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.Window;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Structurally identifies and activates the Salt Player main window via {@link Window#getWindows()}.
 *
 * <p>Never relies on the window title containing "Salt Player" (the host title dynamically changes
 * to the currently playing track) and never relies on MSIX PackageFamilyName or obfuscated host
 * reflection. Stops safely without activating if multiple ambiguous host candidates exist.
 */
public final class HostWindowFinder {

    public enum Status {
        FOUND,
        NOT_FOUND,
        AMBIGUOUS
    }

    public record WindowInfo(
            int identityHash,
            String className,
            String classLoaderName,
            String name,
            String title,
            boolean isFrame,
            boolean displayable,
            boolean visible,
            boolean showing,
            boolean focused,
            boolean active,
            boolean hasOwner,
            int extendedState,
            int width,
            int height,
            String classification,
            String reason
    ) {
        public String summary() {
            return String.format(Locale.ROOT,
                    "id=@%x class=%s cl=%s name=%s title=\"%s\" disp=%s vis=%s owner=%s state=%d size=%dx%d => %s(%s)",
                    identityHash, className, classLoaderName, name, title,
                    displayable, visible, hasOwner, extendedState, width, height, classification, reason);
        }
    }

    public record DiscoveryResult(
            Status status,
            Window targetWindow,
            WindowInfo targetInfo,
            List<WindowInfo> allWindows,
            String reason
    ) {
    }

    public record ActivationResult(
            boolean activated,
            boolean wasMinimized,
            boolean dispatchedToEdt,
            int windowIdentityHash,
            String detail
    ) {
    }

    private final Supplier<Window[]> windowSupplier;
    private final ClassLoader hostClassLoader;
    private volatile WeakReference<Window> lastKnownMainWindow = new WeakReference<>(null);
    private volatile int lastKnownMainWindowId = 0;

    public HostWindowFinder(ClassLoader hostClassLoader) {
        this(Window::getWindows, hostClassLoader);
    }

    public HostWindowFinder(Supplier<Window[]> windowSupplier, ClassLoader hostClassLoader) {
        this.windowSupplier = windowSupplier;
        this.hostClassLoader = hostClassLoader;
    }

    public DiscoveryResult discover() {
        Window[] windows = windowSupplier.get();
        if (windows == null) {
            windows = new Window[0];
        }
        List<WindowInfo> all = new ArrayList<>();
        List<Window> candidates = new ArrayList<>();
        List<WindowInfo> candidateInfos = new ArrayList<>();

        for (Window w : windows) {
            if (w == null) {
                continue;
            }
            WindowInfo info = classify(w);
            all.add(info);
            if ("HOST_MAIN_CANDIDATE".equals(info.classification())) {
                candidates.add(w);
                candidateInfos.add(info);
            }
        }

        if (candidates.isEmpty()) {
            return new DiscoveryResult(Status.NOT_FOUND, null, null, all, "未找到符合条件的 Salt Player 主窗口");
        }
        if (candidates.size() > 1) {
            StringBuilder sb = new StringBuilder("[HostNav] 主窗口识别存在歧义 (candidates=").append(candidates.size()).append("):");
            for (WindowInfo ci : candidateInfos) {
                sb.append(" | ").append(ci.summary());
            }
            Log.warn(sb.toString());
            return new DiscoveryResult(Status.AMBIGUOUS, null, null, all,
                    "存在多个宿主候选窗口(" + candidates.size() + ")，停止自动激活");
        }

        Window target = candidates.get(0);
        WindowInfo targetInfo = candidateInfos.get(0);
        int id = System.identityHashCode(target);
        int prevId = lastKnownMainWindowId;
        if (prevId != 0 && prevId != id) {
            Log.info("[HostNav] 检测到宿主主窗口重建: prev=@" + Integer.toHexString(prevId)
                    + " new=@" + Integer.toHexString(id));
        }
        lastKnownMainWindow = new WeakReference<>(target);
        lastKnownMainWindowId = id;
        return new DiscoveryResult(Status.FOUND, target, targetInfo, all, "唯一命中宿主主窗口");
    }

    public boolean isLastKnownMainWindowAlive() {
        Window w = lastKnownMainWindow.get();
        return w != null && w.isDisplayable();
    }

    public int lastKnownMainWindowId() {
        return lastKnownMainWindowId;
    }

    public void reset() {
        lastKnownMainWindow = new WeakReference<>(null);
        lastKnownMainWindowId = 0;
    }

    public ActivationResult activateMainWindow() {
        DiscoveryResult discovery = discover();
        if (discovery.status() != Status.FOUND || discovery.targetWindow() == null) {
            return new ActivationResult(false, false, false, 0, discovery.reason());
        }
        Window target = discovery.targetWindow();
        if (!target.isDisplayable()) {
            return new ActivationResult(false, false, false, 0, "宿主主窗口已销毁 (isDisplayable=false)");
        }

        if (EventQueue.isDispatchThread()) {
            return performActivationOnEdt(target, false);
        }

        CompletableFuture<ActivationResult> future = new CompletableFuture<>();
        EventQueue.invokeLater(() -> {
            try {
                future.complete(performActivationOnEdt(target, true));
            } catch (Throwable t) {
                Log.warn("[HostNav] EDT 激活宿主主窗口异常: " + t);
                future.complete(new ActivationResult(false, false, true, 0, "EDT 激活异常: " + t.getMessage()));
            }
        });
        try {
            return future.get(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.warn("[HostNav] 等待 EDT 激活宿主主窗口超时: " + t);
            return new ActivationResult(false, false, true, 0, "等待 EDT 激活超时: " + t.getMessage());
        }
    }

    private ActivationResult performActivationOnEdt(Window target, boolean dispatched) {
        if (!target.isDisplayable()) {
            return new ActivationResult(false, false, dispatched, 0, "宿主主窗口在调度到 EDT 后已销毁");
        }
        boolean wasMinimized = false;
        int beforeState = 0;
        if (target instanceof Frame frame) {
            beforeState = frame.getExtendedState();
            if ((beforeState & Frame.ICONIFIED) != 0) {
                wasMinimized = true;
                int restored = beforeState & ~Frame.ICONIFIED;
                frame.setExtendedState(restored == 0 ? Frame.NORMAL : restored);
            }
        }
        if (!target.isVisible()) {
            target.setVisible(true);
        }
        target.toFront();
        target.requestFocus();
        int afterState = (target instanceof Frame f) ? f.getExtendedState() : 0;
        int id = System.identityHashCode(target);
        String detail = String.format(Locale.ROOT,
                "windowId=@%x dispatchedToEdt=%s wasMinimized=%s state=%d->%d visible=%s showing=%s",
                id, dispatched, wasMinimized, beforeState, afterState, target.isVisible(), target.isShowing());
        return new ActivationResult(true, wasMinimized, dispatched, id, detail);
    }

    private WindowInfo classify(Window w) {
        int id = System.identityHashCode(w);
        String cls = w.getClass().getName();
        ClassLoader cl = w.getClass().getClassLoader();
        String clName = cl == null ? "bootstrap" : cl.getClass().getName();
        String name = safe(w.getName());
        boolean isFrame = w instanceof Frame;
        String title = isFrame ? safe(((Frame) w).getTitle()) : "";
        boolean displayable = w.isDisplayable();
        boolean visible = w.isVisible();
        boolean showing = w.isShowing();
        boolean focused = w.isFocused();
        boolean active = w.isActive();
        boolean hasOwner = w.getOwner() != null;
        int extState = isFrame ? ((Frame) w).getExtendedState() : 0;
        int width = w.getWidth();
        int height = w.getHeight();

        if (!displayable) {
            return new WindowInfo(id, cls, clName, name, title, isFrame, false, visible, showing, focused, active, hasOwner, extState, width, height,
                    "EXCLUDED", "not_displayable");
        }
        if (!isFrame) {
            return new WindowInfo(id, cls, clName, name, title, false, true, visible, showing, focused, active, hasOwner, extState, width, height,
                    "EXCLUDED", "not_a_frame");
        }
        if (hasOwner) {
            return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, true, extState, width, height,
                    "EXCLUDED", "has_owner");
        }
        if (name.startsWith("saltupdater-") || name.startsWith("navexp-") || cls.startsWith("dev.saltupdater.")) {
            return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                    "EXCLUDED_SELF", "plugin_window_name_or_class");
        }
        if (clName.contains("PluginClassLoader")) {
            return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                    "EXCLUDED_PLUGIN", "plugin_classloader");
        }
        // Exclude plugin-center / experiment ComposeWindows that share host ComposeWindow class.
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (title.contains("插件中心")
                || title.contains("更新中心")
                || title.contains("宿主导航实验")
                || title.contains("节日彩蛋")
                || title.contains("节气彩蛋")
                || title.contains("贺卡")
                || title.equals("下载管理")
                || title.equals("插件市场")
                || title.equals("已安装插件")
                || title.equals("备份管理")
                || title.equals("设置")
                || title.startsWith("插件详情")
                || title.startsWith("README")) {
            return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                    "EXCLUDED_PLUGIN_UI", "plugin_center_title_marker");
        }

        boolean isComposeWindow = cls.equals("androidx.compose.ui.awt.ComposeWindow")
                || cls.endsWith(".ComposeWindow");
        boolean matchesHostCl = (hostClassLoader == null) || (cl == hostClassLoader);
        if (isComposeWindow && matchesHostCl) {
            if (lowerTitle.contains("lyrics") || title.contains("桌面歌词")) {
                return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                        "EXCLUDED_SECONDARY", "secondary_lyrics_window");
            }
            return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                    "HOST_MAIN_CANDIDATE", "host_compose_window_primary");
        }

        return new WindowInfo(id, cls, clName, name, title, true, true, visible, showing, focused, active, false, extState, width, height,
                "EXCLUDED_OTHER", "non_host_compose_window");
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
