package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent tracker for {@code .spmod} packages staged in {@code updates/imports/}
 * awaiting user completion via Salt Player's native local import dialog.
 *
 * <p>Strictly isolated from {@link PendingRestartStore}: staged imports have NOT been
 * written to {@code pluginsRoot} and must never appear in the pending-restart banner.</p>
 */
public final class PendingImportStore {
    /** Conservative default retention window before stale staged files are eligible for cleanup (72h). */
    public static final long DEFAULT_MAX_AGE_MS = 72L * 60L * 60L * 1000L;

    public record Entry(
            String pluginId,
            String pluginName,
            String version,
            String sha256,
            String logicalFilePath,
            String physicalFilePath,
            long createdAtMs) {

        public Entry {
            pluginId = pluginId == null ? "" : pluginId.trim();
            pluginName = (pluginName == null || pluginName.isBlank()) ? pluginId : pluginName.trim();
            version = version == null ? "" : version.trim();
            sha256 = sha256 == null ? "" : sha256.trim();
            logicalFilePath = logicalFilePath == null ? "" : logicalFilePath.trim();
            physicalFilePath = physicalFilePath == null ? "" : physicalFilePath.trim();
        }
    }

    private final Path file;
    private final Path importsDir;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    private PendingImportStore(Path file, Path importsDir) {
        this.file = file;
        this.importsDir = importsDir == null ? null : importsDir.toAbsolutePath().normalize();
    }

    public static PendingImportStore load(Path file, Path importsDir) {
        PendingImportStore store = new PendingImportStore(file, importsDir);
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
                    store.entries.put(id, new Entry(
                            id,
                            Json.string(item.get("pluginName"), id),
                            Json.string(item.get("version"), ""),
                            Json.string(item.get("sha256"), ""),
                            Json.string(item.get("logicalFilePath"), ""),
                            Json.string(item.get("physicalFilePath"), ""),
                            Json.number(item.get("createdAtMs"), 0L)
                    ));
                }
            }
        } catch (Exception failure) {
            Log.warn("读取待导入插件列表失败，已忽略: " + failure.getMessage());
        }
        return store;
    }

    public synchronized Entry record(Entry entry) {
        if (entry == null || entry.pluginId().isBlank()) {
            return null;
        }
        entries.put(entry.pluginId(), entry);
        saveLocked();
        return entry;
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    public synchronized Entry get(String pluginId) {
        return pluginId == null ? null : entries.get(pluginId.trim());
    }

    public synchronized int count() {
        return entries.size();
    }

    public synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * Marks a staged import as completed by the user and safely deletes its staged
     * {@code .spmod} file ONLY if it resides inside {@code importsDir}.
     *
     * @return {@code true} if the pending import record existed and was removed
     */
    public synchronized boolean confirmImportedAndCleanup(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return false;
        }
        Entry removed = entries.remove(pluginId.trim());
        if (removed == null) {
            return false;
        }
        deleteIfInsideImportsDir(removed.logicalFilePath());
        saveLocked();
        return true;
    }

    /**
     * Conservatively cleans up staged import entries older than {@code maxAgeMs}.
     * Locked or in-use files are skipped without throwing.
     */
    public synchronized int cleanupExpired(long maxAgeMs, long nowMs) {
        if (entries.isEmpty()) {
            return 0;
        }
        long threshold = Math.max(60_000L, maxAgeMs);
        List<String> expiredIds = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.createdAtMs() > 0L && (nowMs - entry.createdAtMs()) >= threshold) {
                boolean deletedOrMissing = deleteIfInsideImportsDir(entry.logicalFilePath());
                if (deletedOrMissing) {
                    expiredIds.add(entry.pluginId());
                }
            }
        }
        if (!expiredIds.isEmpty()) {
            for (String id : expiredIds) {
                entries.remove(id);
            }
            saveLocked();
        }
        return expiredIds.size();
    }

    private boolean deleteIfInsideImportsDir(String rawPath) {
        if (rawPath == null || rawPath.isBlank() || importsDir == null) {
            return true;
        }
        try {
            Path target = Path.of(rawPath).toAbsolutePath().normalize();
            if (!target.startsWith(importsDir)) {
                Log.warn("拒绝删除 importsDir 之外的文件: " + target);
                return false;
            }
            if (!Files.exists(target)) {
                return true;
            }
            Files.deleteIfExists(target);
            Log.info("已清理原生导入临时文件: " + target);
            return true;
        } catch (IOException lockedOrDenied) {
            Log.warn("暂未删除原生导入临时文件（可能仍被占用）: " + rawPath + " -> " + lockedOrDenied.getMessage());
            return false;
        }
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
                        "version", e.version(),
                        "sha256", e.sha256(),
                        "logicalFilePath", e.logicalFilePath(),
                        "physicalFilePath", e.physicalFilePath(),
                        "createdAtMs", e.createdAtMs()
                ));
            }
            Map<String, Object> root = Json.object(
                    "schema", 1,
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
            Log.warn("保存待导入插件列表失败: " + failure.getMessage());
        }
    }
}
