package dev.saltupdater.core;

import com.xuncorp.spw.workshop.api.config.ConfigHelper;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistent, multi-monitor & HiDPI-aware window bounds store.
 *
 * <p>Stores independent last-known normal bounds per window type in the plugin's existing
 * {@link ConfigHelper} ({@code config.json}) under {@code windowBoundsV1} using debounced writes
 * so dragging/resizing never spams disk I/O.</p>
 */
public final class WindowBoundsStore {
    public static final String CONFIG_KEY = "windowBoundsV1";
    public static final long DEFAULT_DEBOUNCE_MS = 500L;

    public static final class MonitorInfo {
        public final String id;
        public final Rectangle bounds;
        public final Rectangle workArea;
        public final double dpiScale;

        public MonitorInfo(String id, Rectangle bounds, Rectangle workArea, double dpiScale) {
            this.id = id == null ? "" : id;
            this.bounds = new Rectangle(bounds);
            this.workArea = new Rectangle(workArea);
            this.dpiScale = dpiScale > 0.0 ? dpiScale : 1.0;
        }

        public static MonitorInfo from(GraphicsConfiguration gc) {
            if (gc == null) {
                Rectangle def = new Rectangle(0, 0, 1920, 1080);
                return new MonitorInfo("default", def, def, 1.0);
            }
            Rectangle b = gc.getBounds();
            Insets ins;
            try {
                ins = Toolkit.getDefaultToolkit().getScreenInsets(gc);
            } catch (RuntimeException ex) {
                ins = new Insets(0, 0, 0, 0);
            }
            Rectangle work = new Rectangle(
                    b.x + ins.left,
                    b.y + ins.top,
                    Math.max(1, b.width - ins.left - ins.right),
                    Math.max(1, b.height - ins.top - ins.bottom)
            );
            double scale = 1.0;
            try {
                if (gc.getDefaultTransform() != null) {
                    scale = gc.getDefaultTransform().getScaleX();
                }
            } catch (RuntimeException ignored) {
            }
            String id = gc.getDevice() != null ? gc.getDevice().getIDstring() : "default";
            return new MonitorInfo(id, b, work, scale);
        }
    }

    public static final class Record {
        public final String windowType;
        public final int x;
        public final int y;
        public final int width;
        public final int height;
        public final String monitorId;
        public final Rectangle monitorBounds;
        public final double dpiScale;
        public final boolean valid;

        public Record(
                String windowType,
                int x,
                int y,
                int width,
                int height,
                String monitorId,
                Rectangle monitorBounds,
                double dpiScale
        ) {
            this.windowType = normalizeType(windowType);
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.monitorId = monitorId == null ? "" : monitorId;
            this.monitorBounds = monitorBounds == null ? new Rectangle(0, 0, 0, 0) : new Rectangle(monitorBounds);
            this.dpiScale = dpiScale > 0.0 ? dpiScale : 1.0;
            this.valid = !this.windowType.isEmpty() && width >= 200 && height >= 150 && !this.monitorId.isEmpty();
        }
    }

    public static final class ResolvedBounds {
        public final Rectangle bounds;
        public final MonitorInfo targetMonitor;
        public final boolean restoredFromSaved;
        public final boolean recoveredFromFallback;
        public final String reason;

        public ResolvedBounds(
                Rectangle bounds,
                MonitorInfo targetMonitor,
                boolean restoredFromSaved,
                boolean recoveredFromFallback,
                String reason
        ) {
            this.bounds = new Rectangle(bounds);
            this.targetMonitor = targetMonitor;
            this.restoredFromSaved = restoredFromSaved;
            this.recoveredFromFallback = recoveredFromFallback;
            this.reason = reason;
        }
    }

    private static final WindowBoundsStore GLOBAL = new WindowBoundsStore();

    private final ConcurrentHashMap<String, Record> records = new ConcurrentHashMap<>();
    private final AtomicBoolean loaded = new AtomicBoolean(false);
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final Object timerLock = new Object();
    private volatile ConfigHelper configOverride;
    private volatile ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pendingSave;

    public static WindowBoundsStore get() {
        return GLOBAL;
    }

    public WindowBoundsStore() {
    }

    public static String normalizeType(String rawKey) {
        if (rawKey == null) return "";
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return "";
        if (k.startsWith("confirm-dialog:") || k.startsWith("info-dialog:") || k.startsWith("error-dialog:")) return "";
        if (k.equals("update-center-main") || k.equals("main")) return "main";
        if (k.equals("updater-settings") || k.equals("settings")) return "settings";
        if (k.equals("download-manager") || k.equals("download")) return "download";
        if (k.equals("market-window") || k.equals("market")) return "market";
        if (k.equals("installed-plugins") || k.equals("installed")) return "installed";
        if (k.startsWith("readme:") || k.equals("readme")) return "readme";
        if (k.startsWith("plugin-detail:") || k.startsWith("detail:") || k.equals("detail")) return "detail";
        int colon = k.indexOf(':');
        return colon > 0 ? k.substring(0, colon) : k;
    }

    public static List<MonitorInfo> currentMonitors() {
        List<MonitorInfo> out = new ArrayList<>();
        try {
            GraphicsDevice[] devs = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            if (devs != null) {
                for (GraphicsDevice d : devs) {
                    if (d != null && d.getDefaultConfiguration() != null) {
                        out.add(MonitorInfo.from(d.getDefaultConfiguration()));
                    }
                }
            }
        } catch (RuntimeException ex) {
            Log.warn("WindowBoundsStore.currentMonitors failed: " + ex.getMessage());
        }
        return out;
    }

    public void setConfigForTest(ConfigHelper config) {
        this.configOverride = config;
        this.loaded.set(false);
        this.records.clear();
    }

    private ConfigHelper activeConfig() {
        ConfigHelper cfg = configOverride;
        return cfg != null ? cfg : Host.config();
    }

    public void ensureLoaded() {
        if (!loaded.compareAndSet(false, true)) {
            return;
        }
        ConfigHelper cfg = activeConfig();
        if (cfg == null) {
            return;
        }
        try {
            Object raw = cfg.get(CONFIG_KEY, "");
            if (raw != null) {
                parseInto(String.valueOf(raw), records);
            }
        } catch (Throwable ex) {
            Log.warn("读取窗口位置持久化配置失败: " + ex.getMessage());
        }
    }

    public Record getRecord(String windowKey) {
        ensureLoaded();
        String type = normalizeType(windowKey);
        return type.isEmpty() ? null : records.get(type);
    }

    public Map<String, Record> snapshot() {
        ensureLoaded();
        return Collections.unmodifiableMap(new ConcurrentHashMap<>(records));
    }

    public void clearAll() {
        records.clear();
        dirty.set(true);
        flushNow();
    }

    /** Removes persisted bounds for a single window key and flushes immediately. */
    public boolean clearRecord(String rawKey) {
        ensureLoaded();
        String type = normalizeType(rawKey);
        if (type.isEmpty()) return false;
        records.remove(type);
        dirty.set(true);
        return flushNow();
    }

    /** Immediately saves and flushes an exact window bounds record. */
    public boolean saveImmediate(Record record) {
        if (record == null || !record.valid) return false;
        ensureLoaded();
        records.put(record.windowType, record);
        dirty.set(true);
        return flushNow();
    }

    /**
     * Finds the monitor whose visible area has the largest intersection with {@code windowBounds}.
     * Prefers intersection with usable {@code workArea}; falls back to full monitor {@code bounds}
     * if the window only overlaps a taskbar strip. Returns {@code null} when the window is completely
     * off-screen (zero intersection with every connected monitor).
     */
    public static MonitorInfo findBestIntersectingMonitor(Rectangle windowBounds, List<MonitorInfo> monitors) {
        if (windowBounds == null || windowBounds.width <= 0 || windowBounds.height <= 0
                || monitors == null || monitors.isEmpty()) {
            return null;
        }
        MonitorInfo bestWork = null;
        long bestWorkArea = 0L;
        MonitorInfo bestFull = null;
        long bestFullArea = 0L;
        for (MonitorInfo m : monitors) {
            if (m == null) continue;
            if (m.workArea != null && m.workArea.width > 0 && m.workArea.height > 0) {
                Rectangle iw = windowBounds.intersection(m.workArea);
                if (iw.width > 0 && iw.height > 0) {
                    long area = (long) iw.width * iw.height;
                    if (area > bestWorkArea) {
                        bestWorkArea = area;
                        bestWork = m;
                    }
                }
            }
            if (m.bounds != null && m.bounds.width > 0 && m.bounds.height > 0) {
                Rectangle ib = windowBounds.intersection(m.bounds);
                if (ib.width > 0 && ib.height > 0) {
                    long area = (long) ib.width * ib.height;
                    if (area > bestFullArea) {
                        bestFullArea = area;
                        bestFull = m;
                    }
                }
            }
        }
        return bestWork != null ? bestWork : bestFull;
    }

    /**
     * Resolves which monitor owns a window for global reset / recovery:
     * <ol>
     *   <li>If the window currently intersects one or more connected monitors, pick the one
     *       with the largest visible intersection area.</li>
     *   <li>If the window is completely off-screen (zero intersection), keep its
     *       {@code lastValidMonitorId} as long as that monitor is still connected — NEVER
     *       pulling a Monitor-2 window back to Monitor 1.</li>
     *   <li>If {@code lastValidMonitorId} was unplugged/removed, safely fall back to
     *       {@code fallbackMonitor} or the first connected monitor.</li>
     * </ol>
     */
    public static MonitorInfo resolveOwningMonitor(
            Rectangle windowBounds,
            List<MonitorInfo> monitors,
            String lastValidMonitorId,
            MonitorInfo fallbackMonitor
    ) {
        MonitorInfo intersecting = findBestIntersectingMonitor(windowBounds, monitors);
        if (intersecting != null) {
            return intersecting;
        }
        MonitorInfo lastValid = findMonitorById(monitors, lastValidMonitorId);
        if (lastValid != null) {
            return lastValid;
        }
        if (fallbackMonitor != null) {
            MonitorInfo connectedFallback = findMonitorById(monitors, fallbackMonitor.id);
            if (connectedFallback != null) {
                return connectedFallback;
            }
            if (monitors == null || monitors.isEmpty()) {
                return fallbackMonitor;
            }
        }
        if (monitors != null && !monitors.isEmpty()) {
            return monitors.get(0);
        }
        Rectangle def = new Rectangle(0, 0, 1920, 1080);
        return new MonitorInfo("default", def, def, 1.0);
    }

    /**
     * Computes default-sized window bounds centered within the target monitor's usable work area,
     * clamping width/height cleanly for smaller screens or high DPI scaling.
     */
    public static Rectangle computeResetBounds(
            MonitorInfo monitor,
            int defaultWidth,
            int defaultHeight,
            int minWidth,
            int minHeight
    ) {
        Rectangle work = (monitor != null && monitor.workArea != null && monitor.workArea.width > 0 && monitor.workArea.height > 0)
                ? monitor.workArea
                : new Rectangle(0, 0, 1920, 1080);
        int w = Math.min(Math.max(defaultWidth, minWidth), work.width);
        int h = Math.min(Math.max(defaultHeight, minHeight), work.height);
        int x = work.x + Math.max(0, (work.width - w) / 2);
        int y = work.y + Math.max(0, (work.height - h) / 2);
        return new Rectangle(x, y, Math.max(1, w), Math.max(1, h));
    }

    /**
     * Records a window's latest valid bounds in memory and schedules a debounced disk write.
     */
    public void recordDebounced(Record record) {
        recordDebounced(record, DEFAULT_DEBOUNCE_MS);
    }

    public void recordDebounced(Record record, long debounceMs) {
        if (record == null || !record.valid) {
            return;
        }
        ensureLoaded();
        Record prev = records.put(record.windowType, record);
        if (prev != null
                && prev.x == record.x && prev.y == record.y
                && prev.width == record.width && prev.height == record.height
                && prev.monitorId.equals(record.monitorId)
                && Math.abs(prev.dpiScale - record.dpiScale) < 0.001) {
            return;
        }
        dirty.set(true);
        synchronized (timerLock) {
            if (pendingSave != null) {
                pendingSave.cancel(false);
            }
            if (scheduler == null || scheduler.isShutdown()) {
                scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "saltupdater-window-bounds-save");
                    t.setDaemon(true);
                    return t;
                });
            }
            long delay = Math.max(0L, debounceMs);
            pendingSave = scheduler.schedule(this::flushNow, delay, TimeUnit.MILLISECONDS);
        }
    }

    /** Immediately persists any dirty window bounds to {@code config.json}. */
    public boolean flushNow() {
        synchronized (timerLock) {
            if (pendingSave != null) {
                pendingSave.cancel(false);
                pendingSave = null;
            }
        }
        if (!dirty.compareAndSet(true, false)) {
            return true;
        }
        ConfigHelper cfg = activeConfig();
        if (cfg == null) {
            return false;
        }
        try {
            String serialized = serialize(records);
            cfg.set(CONFIG_KEY, serialized);
            boolean ok = cfg.save();
            if (!ok) {
                Log.warn("WindowBoundsStore flush returned false");
            }
            return ok;
        } catch (Throwable ex) {
            Log.warn("保存窗口位置失败: " + ex.getMessage());
            return false;
        }
    }

    public static String serialize(Map<String, Record> map) {
        if (map == null || map.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        List<String> keys = new ArrayList<>(map.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            Record r = map.get(k);
            if (r == null || !r.valid) continue;
            if (sb.length() > 0) sb.append(';');
            String encMon = URLEncoder.encode(r.monitorId, StandardCharsets.UTF_8);
            sb.append(r.windowType).append('|')
                    .append(r.x).append(',').append(r.y).append(',').append(r.width).append(',').append(r.height).append('|')
                    .append(r.monitorBounds.x).append(',').append(r.monitorBounds.y).append(',')
                    .append(r.monitorBounds.width).append(',').append(r.monitorBounds.height).append('|')
                    .append(String.format(Locale.ROOT, "%.3f", r.dpiScale)).append('|')
                    .append(encMon);
        }
        return sb.toString();
    }

    public static void parseInto(String raw, Map<String, Record> target) {
        if (raw == null || raw.isBlank() || target == null) return;
        String[] entries = raw.split(";");
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) continue;
            try {
                String[] parts = entry.split("\\|", -1);
                if (parts.length < 5) continue;
                String type = normalizeType(parts[0]);
                String[] rect = parts[1].split(",");
                String[] monRect = parts[2].split(",");
                if (rect.length != 4 || monRect.length != 4) continue;
                int x = Integer.parseInt(rect[0].trim());
                int y = Integer.parseInt(rect[1].trim());
                int w = Integer.parseInt(rect[2].trim());
                int h = Integer.parseInt(rect[3].trim());
                int mx = Integer.parseInt(monRect[0].trim());
                int my = Integer.parseInt(monRect[1].trim());
                int mw = Integer.parseInt(monRect[2].trim());
                int mh = Integer.parseInt(monRect[3].trim());
                double dpi = Double.parseDouble(parts[3].trim());
                String monId = URLDecoder.decode(parts[4], StandardCharsets.UTF_8);
                Record rec = new Record(type, x, y, w, h, monId, new Rectangle(mx, my, mw, mh), dpi);
                if (rec.valid) {
                    target.put(rec.windowType, rec);
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    /**
     * Pure multi-monitor window bounds resolver.
     *
     * <ol>
     *   <li>If {@code saved} is valid and its monitor is still connected: restore saved size/position
     *       on that monitor (clamped safely inside its usable work area if resolution changed).</li>
     *   <li>If {@code saved} is valid but its monitor is disconnected: recover onto
     *       {@code fallbackMonitor} (preferring Salt Player's current monitor), centered & clamped.</li>
     *   <li>If {@code saved} is absent/invalid (first open): center relative to
     *       {@code fallbackParentBounds} on {@code fallbackMonitor}, clamped inside usable work area.</li>
     * </ol>
     */
    public static ResolvedBounds resolveInitialBounds(
            Record saved,
            List<MonitorInfo> monitors,
            Rectangle fallbackParentBounds,
            MonitorInfo fallbackMonitor,
            int defaultWidth,
            int defaultHeight,
            int minWidth,
            int minHeight
    ) {
        MonitorInfo safeFallback = fallbackMonitor;
        if (safeFallback == null && monitors != null && !monitors.isEmpty()) {
            safeFallback = monitors.get(0);
        }
        if (safeFallback == null) {
            Rectangle def = new Rectangle(0, 0, 1920, 1080);
            safeFallback = new MonitorInfo("default", def, def, 1.0);
        }

        int effMinW = Math.max(200, minWidth);
        int effMinH = Math.max(150, minHeight);

        if (saved != null && saved.valid) {
            MonitorInfo matched = findMonitorById(monitors, saved.monitorId);
            if (matched != null) {
                Rectangle work = matched.workArea;
                int w = clampSize(saved.width, effMinW, work.width);
                int h = clampSize(saved.height, effMinH, work.height);
                int maxX = work.x + Math.max(0, work.width - w);
                int maxY = work.y + Math.max(0, work.height - h);
                int clampedX = Math.max(work.x, Math.min(saved.x, maxX));
                int clampedY = Math.max(work.y, Math.min(saved.y, maxY));
                boolean adjusted = (clampedX != saved.x || clampedY != saved.y || w != saved.width || h != saved.height);
                return new ResolvedBounds(
                        new Rectangle(clampedX, clampedY, w, h),
                        matched,
                        true,
                        adjusted,
                        adjusted ? "restored-clamped-on-saved-monitor" : "restored-exact-on-saved-monitor"
                );
            }

            // Saved monitor is disconnected -> recover safely onto fallbackMonitor (Salt Player's monitor)
            Rectangle work = safeFallback.workArea;
            int w = clampSize(saved.width, effMinW, work.width);
            int h = clampSize(saved.height, effMinH, work.height);
            Rectangle centered = centerInWorkArea(fallbackParentBounds, work, w, h);
            return new ResolvedBounds(
                    centered,
                    safeFallback,
                    false,
                    true,
                    "recovered-monitor-disconnected"
            );
        }

        // First open (no saved record): center relative to Salt Player / parent window on fallbackMonitor
        Rectangle work = safeFallback.workArea;
        int w = clampSize(defaultWidth, effMinW, work.width);
        int h = clampSize(defaultHeight, effMinH, work.height);
        Rectangle centered = centerInWorkArea(fallbackParentBounds, work, w, h);
        return new ResolvedBounds(
                centered,
                safeFallback,
                false,
                false,
                "first-open-centered"
        );
    }

    private static MonitorInfo findMonitorById(List<MonitorInfo> monitors, String id) {
        if (monitors == null || id == null || id.isEmpty()) return null;
        for (MonitorInfo m : monitors) {
            if (m != null && id.equals(m.id)) {
                return m;
            }
        }
        return null;
    }

    private static int clampSize(int desired, int minSize, int maxAvailable) {
        int clampedMin = Math.min(minSize, Math.max(200, maxAvailable));
        int clamped = Math.max(clampedMin, desired);
        return Math.min(clamped, Math.max(200, maxAvailable));
    }

    private static Rectangle centerInWorkArea(Rectangle parentBounds, Rectangle work, int w, int h) {
        int rawX;
        int rawY;
        if (parentBounds != null && parentBounds.width > 0 && parentBounds.height > 0) {
            rawX = parentBounds.x + (parentBounds.width - w) / 2;
            rawY = parentBounds.y + (parentBounds.height - h) / 2;
        } else {
            rawX = work.x + (work.width - w) / 2;
            rawY = work.y + (work.height - h) / 2;
        }
        int maxX = work.x + Math.max(0, work.width - w);
        int maxY = work.y + Math.max(0, work.height - h);
        int cx = Math.max(work.x, Math.min(rawX, maxX));
        int cy = Math.max(work.y, Math.min(rawY, maxY));
        return new Rectangle(cx, cy, w, h);
    }
}
