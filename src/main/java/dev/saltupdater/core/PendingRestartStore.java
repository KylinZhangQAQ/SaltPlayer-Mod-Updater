package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Persistent store for plugins that succeeded via {@link InstallService.Status#DIRECT}
 * disk installation and are waiting for a Salt Player host restart.
 *
 * <p>Stored atomically in {@code updates/pending-restart.json} using the same JSON
 * persistence convention as {@link IgnoreStore} and {@link RepoStore}.</p>
 *
 * <p>Note: Startup reconciliation verifies only the host process session
 * ({@code hostPid} + {@code hostStartTimeMs}) and on-disk plugin files / {@code enabled.txt}.
 * Because the public Workshop API does not expose host runtime plugin loading status,
 * reconciled states represent disk and enablement verification only — never a claim that
 * the host has successfully loaded or started the plugin.</p>
 */
public final class PendingRestartStore {
    public enum OperationType {
        INSTALL("首次安装"),
        UPDATE("更新");

        public final String label;

        OperationType(String label) {
            this.label = label;
        }

        public static OperationType parse(String raw) {
            if (raw != null && raw.equalsIgnoreCase("INSTALL")) {
                return INSTALL;
            }
            return UPDATE;
        }
    }

    /**
     * Objective post-restart reconciliation outcome derived strictly from on-disk
     * plugin files and {@code enabled.txt} (never claiming host runtime load success).
     */
    public enum ReconcileStatus {
        DISK_VERIFIED_ENABLED,
        DISK_VERIFIED_DISABLED,
        MISSING_ON_DISK,
        VERSION_MISMATCH
    }

    public record Entry(
            String pluginId,
            String pluginName,
            String oldVersion,
            String newVersion,
            OperationType operation,
            long installedAtMs,
            long hostPid,
            long hostStartTimeMs) {

        public Entry {
            pluginId = pluginId == null ? "" : pluginId.trim();
            pluginName = (pluginName == null || pluginName.isBlank()) ? pluginId : pluginName.trim();
            oldVersion = oldVersion == null ? "" : oldVersion.trim();
            newVersion = newVersion == null ? "" : newVersion.trim();
            operation = operation == null ? OperationType.UPDATE : operation;
            if (hostStartTimeMs < 0L) {
                hostStartTimeMs = 0L;
            }
        }

        public String versionSummary() {
            if (operation == OperationType.INSTALL || oldVersion.isBlank()) {
                return newVersion.isBlank() ? "已安装" : newVersion;
            }
            return oldVersion + " → " + newVersion;
        }
    }

    public record ReconciledEntry(Entry entry, ReconcileStatus status) {
    }

    private final Path file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    private PendingRestartStore(Path file) {
        this.file = file;
    }

    /** Returns the current host JVM start time in epoch millis, or {@code 0L} if unavailable. */
    public static long currentHostStartTimeMs() {
        try {
            return ProcessHandle.current().info().startInstant()
                    .map(Instant::toEpochMilli)
                    .orElse(0L);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static PendingRestartStore load(Path file) {
        PendingRestartStore store = new PendingRestartStore(file);
        if (file == null || !Files.isRegularFile(file)) {
            return store;
        }
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.startsWith("\uFEFF")) {
                raw = raw.substring(1);
            }
            Map<String, Object> root = Json.parseObject(raw);
            Object itemsObj = root.get("items");
            if (itemsObj instanceof List<?> list) {
                for (Object obj : list) {
                    Map<String, Object> item = Json.map(obj);
                    String id = Json.string(item.get("pluginId"), "").trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    // Backward compatibility: skip legacy entries explicitly marked effectiveAfterRestart=true.
                    if (Json.bool(item.get("effectiveAfterRestart"), false)) {
                        continue;
                    }
                    Entry entry = new Entry(
                            id,
                            Json.string(item.get("pluginName"), id),
                            Json.string(item.get("oldVersion"), ""),
                            Json.string(item.get("newVersion"), ""),
                            OperationType.parse(Json.string(item.get("operation"), "UPDATE")),
                            Json.number(item.get("installedAtMs"), 0L),
                            Json.number(item.get("hostPid"), 0L),
                            Json.number(item.get("hostStartTimeMs"), 0L)
                    );
                    store.entries.put(id, entry);
                }
            }
        } catch (Exception failure) {
            Log.warn("读取待重启插件列表失败，已忽略: " + failure.getMessage());
        }
        return store;
    }

    /**
     * Records a successful DIRECT installation or update for the current host session.
     *
     * <p>If the same plugin is updated multiple times before restart, it is merged into
     * a single entry keeping the original pre-restart version/operation and updating to
     * the latest installed version and timestamp.</p>
     */
    public synchronized Entry recordDirect(
            String pluginId,
            String pluginName,
            String oldVersion,
            String newVersion,
            OperationType operation) {
        return recordDirect(pluginId, pluginName, oldVersion, newVersion, operation,
                System.currentTimeMillis(), ProcessHandle.current().pid(), currentHostStartTimeMs());
    }

    public synchronized Entry recordDirect(
            String pluginId,
            String pluginName,
            String oldVersion,
            String newVersion,
            OperationType operation,
            long installedAtMs,
            long hostPid) {
        return recordDirect(pluginId, pluginName, oldVersion, newVersion, operation,
                installedAtMs, hostPid, currentHostStartTimeMs());
    }

    public synchronized Entry recordDirect(
            String pluginId,
            String pluginName,
            String oldVersion,
            String newVersion,
            OperationType operation,
            long installedAtMs,
            long hostPid,
            long hostStartTimeMs) {
        if (pluginId == null || pluginId.isBlank()) {
            return null;
        }
        String id = pluginId.trim();
        Entry existing = entries.get(id);
        OperationType effectiveOp = existing != null ? existing.operation() : operation;
        String effectiveOldVer = (existing != null && !existing.oldVersion().isBlank())
                ? existing.oldVersion()
                : (operation == OperationType.INSTALL ? "" : (oldVersion == null ? "" : oldVersion));
        Entry next = new Entry(
                id,
                (pluginName == null || pluginName.isBlank())
                        ? (existing != null ? existing.pluginName() : id)
                        : pluginName,
                effectiveOldVer,
                newVersion == null ? "" : newVersion,
                effectiveOp,
                installedAtMs,
                hostPid,
                hostStartTimeMs
        );
        entries.put(id, next);
        saveLocked();
        return next;
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    public synchronized int count() {
        return entries.size();
    }

    public synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    public synchronized boolean contains(String pluginId) {
        return pluginId != null && entries.containsKey(pluginId.trim());
    }

    public synchronized Entry get(String pluginId) {
        return pluginId == null ? null : entries.get(pluginId.trim());
    }

    public synchronized boolean remove(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return false;
        }
        boolean removed = entries.remove(pluginId.trim()) != null;
        if (removed) {
            saveLocked();
        }
        return removed;
    }

    public synchronized void clear() {
        if (entries.isEmpty() && (file == null || !Files.exists(file))) {
            return;
        }
        entries.clear();
        saveLocked();
    }

    /** Convenience overload using the current JVM's {@link #currentHostStartTimeMs()}. */
    public synchronized List<ReconciledEntry> reconcileOnStartup(long currentHostPid, List<ModInfo> scannedMods) {
        return reconcileOnStartup(currentHostPid, currentHostStartTimeMs(), scannedMods);
    }

    /**
     * Reconciles persisted pending-restart entries on plugin startup.
     *
     * <p>Host session identity is checked via {@code (hostPid, hostStartTimeMs)}:
     * <ul>
     *   <li>If PID differs (or recorded PID is invalid): host restarted -> reconcile and clear.</li>
     *   <li>If PID matches and both start times are valid ({@code > 0}): same session iff start times match;
     *       differing start times indicate Windows PID reuse -> reconcile and clear.</li>
     *   <li>If PID matches but either start time is unavailable ({@code <= 0}): degrade to PID-only
     *       comparison (preserve pending entry) and emit a diagnostic log noting the fallback.</li>
     * </ul>
     * Reconciled status strictly reflects on-disk files and {@code enabled.txt} from {@code scannedMods}.</p>
     */
    public synchronized List<ReconciledEntry> reconcileOnStartup(
            long currentHostPid,
            long currentHostStartTimeMs,
            List<ModInfo> scannedMods) {
        if (entries.isEmpty()) {
            return List.of();
        }
        Map<String, ModInfo> byId = new LinkedHashMap<>();
        if (scannedMods != null) {
            for (ModInfo mod : scannedMods) {
                if (mod != null && mod.id != null && !mod.id.isBlank()) {
                    byId.put(mod.id, mod);
                }
            }
        }
        List<ReconciledEntry> reconciled = new ArrayList<>();
        List<String> toRemove = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (isSameHostSession(entry, currentHostPid, currentHostStartTimeMs)) {
                continue;
            }
            ModInfo installed = byId.get(entry.pluginId());
            ReconcileStatus status;
            if (installed == null) {
                status = ReconcileStatus.MISSING_ON_DISK;
            } else if (!entry.newVersion().isBlank()
                    && !Objects.equals(normalizeVersion(installed.version), normalizeVersion(entry.newVersion()))) {
                status = ReconcileStatus.VERSION_MISMATCH;
            } else if (installed.enabled) {
                status = ReconcileStatus.DISK_VERIFIED_ENABLED;
            } else {
                status = ReconcileStatus.DISK_VERIFIED_DISABLED;
            }
            reconciled.add(new ReconciledEntry(entry, status));
            toRemove.add(entry.pluginId());
            Log.info("待重启记录磁盘核对完成并清理: pluginId=" + entry.pluginId()
                    + " op=" + entry.operation()
                    + " target=" + entry.newVersion()
                    + " diskVer=" + (installed == null ? "<missing>" : installed.version)
                    + " diskEnabled=" + (installed != null && installed.enabled)
                    + " status=" + status
                    + " prevSession=(" + entry.hostPid() + "," + entry.hostStartTimeMs() + ")"
                    + " curSession=(" + currentHostPid + "," + currentHostStartTimeMs + ")");
        }
        if (!toRemove.isEmpty()) {
            for (String id : toRemove) {
                entries.remove(id);
            }
            saveLocked();
        }
        return List.copyOf(reconciled);
    }

    private static boolean isSameHostSession(Entry entry, long currentHostPid, long currentHostStartTimeMs) {
        if (entry.hostPid() <= 0L || entry.hostPid() != currentHostPid) {
            return false;
        }
        long recordedStart = entry.hostStartTimeMs();
        if (recordedStart > 0L && currentHostStartTimeMs > 0L) {
            return recordedStart == currentHostStartTimeMs;
        }
        Log.warn("待重启会话核对降级为仅 PID 比较（进程启动时间不可用，无法完全排除 Windows PID 复用）: pluginId="
                + entry.pluginId() + " pid=" + currentHostPid
                + " recordedStartMs=" + recordedStart + " currentStartMs=" + currentHostStartTimeMs);
        return true;
    }

    /**
     * Builds an objective startup notice from reconciled disk/enablement states.
     * Returns an empty string when there are no disk-verified entries (e.g. only
     * {@code MISSING_ON_DISK} or {@code VERSION_MISMATCH}).
     */
    public static String formatReconcileNotice(List<ReconciledEntry> reconciled) {
        if (reconciled == null || reconciled.isEmpty()) {
            return "";
        }
        long enabledCount = reconciled.stream()
                .filter(r -> r.status() == ReconcileStatus.DISK_VERIFIED_ENABLED)
                .count();
        long disabledCount = reconciled.stream()
                .filter(r -> r.status() == ReconcileStatus.DISK_VERIFIED_DISABLED)
                .count();
        if (enabledCount > 0 && disabledCount > 0) {
            return "Salt Player 已重启，" + enabledCount + " 个插件的安装/更新文件已就绪；另有 "
                    + disabledCount + " 个插件当前未启用，可在模组管理中启用";
        }
        if (enabledCount > 0) {
            return "Salt Player 已重启，" + enabledCount + " 个插件的安装/更新文件已就绪";
        }
        if (disabledCount > 0) {
            return "Salt Player 已重启，" + disabledCount + " 个插件当前未启用，可在模组管理中启用";
        }
        return "";
    }

    private static String normalizeVersion(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    private void saveLocked() {
        if (file == null) {
            return;
        }
        try {
            if (entries.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            List<Object> items = new ArrayList<>();
            for (Entry e : entries.values()) {
                items.add(Json.object(
                        "pluginId", e.pluginId(),
                        "pluginName", e.pluginName(),
                        "oldVersion", e.oldVersion(),
                        "newVersion", e.newVersion(),
                        "operation", e.operation().name(),
                        "installedAtMs", e.installedAtMs(),
                        "hostPid", e.hostPid(),
                        "hostStartTimeMs", e.hostStartTimeMs()
                ));
            }
            Map<String, Object> root = Json.object(
                    "schema", 2,
                    "updatedAtMs", System.currentTimeMillis(),
                    "items", items
            );
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, Json.write(root), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailure) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            Log.warn("保存待重启插件列表失败: " + failure.getMessage());
        }
    }
}
