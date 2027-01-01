package dev.saltupdater.host;

import dev.saltupdater.core.Json;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.PendingRestartStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * State-aware backup store for {@code backups/hot-update-guard/}.
 *
 * <p>Safety invariants:</p>
 * <ul>
 *   <li>Clearly distinguishes {@link BackupStatus#CREATED}, {@link BackupStatus#NO_OLD_PACKAGE},
 *       {@link BackupStatus#INVALID_PATH}, and {@link BackupStatus#BACKUP_FAILED}.</li>
 *   <li>Persists explicit per-backup task state metadata ({@code .meta.json}) alongside every
 *       {@code .spmod} backup so cleanup NEVER relies solely on raw file age.</li>
 *   <li>NEVER deletes backups in {@link GuardState#IN_PROGRESS} or {@link GuardState#ROLLBACK_FAILED}
 *       (or backups with missing/unreadable metadata) — those are preserved until manual recovery.</li>
 *   <li>Cleanup errors are logged as warnings and NEVER disrupt normal plugin operation.</li>
 * </ul>
 */
public final class HotUpdateGuardStore {
    public static final String GUARD_DIR_NAME = "hot-update-guard";
    public static final int DEFAULT_MAX_SUCCEEDED_BACKUPS = 5;
    public static final long DEFAULT_SUCCEEDED_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L;

    public enum BackupStatus {
        CREATED,
        NO_OLD_PACKAGE_RECORD,
        OLD_PACKAGE_MISSING,
        INVALID_PATH,
        BACKUP_FAILED
    }

    public enum GuardState {
        IN_PROGRESS,
        SUCCEEDED,
        ROLLED_BACK,
        ROLLBACK_FAILED
    }

    public enum DiagnosisKind {
        ACTIVE_IN_PROGRESS,
        ORPHAN_IN_PROGRESS_PREVIOUS_SESSION,
        ORPHAN_IN_PROGRESS_COMPLETED_UNPERSISTED,
        ROLLBACK_FAILED_NEEDS_RECOVERY,
        ORPHAN_MISSING_METADATA,
        CORRUPT_METADATA,
        INTEGRITY_MISMATCH,
        COMPLETED_NORMAL
    }

    /** Verified live PF4J runtime version and {@code STARTED} state for A-03 orphan diagnosis. */
    public record RuntimePluginStatus(String version, boolean started) {
        public RuntimePluginStatus {
            version = version == null ? "" : version.trim();
        }
    }

    public record BackupDiagnosis(
            String taskId,
            String pluginId,
            String oldVersion,
            String targetVersion,
            long hostPid,
            long hostStartTimeMs,
            String hostVersion,
            GuardState state,
            DiagnosisKind kind,
            boolean integrityValid,
            boolean recoveryRecommended,
            Path backupFile,
            Path metadataFile,
            String detail) {
    }

    public record BackupResult(
            BackupStatus status,
            Path backupFile,
            Path metadataFile,
            String detail,
            Throwable cause) {

        public boolean allowsHotUpdate() {
            return status == BackupStatus.CREATED;
        }
    }

    public record GuardEntry(
            String pluginId,
            String oldVersion,
            String targetVersion,
            String backupFileName,
            GuardState state,
            long createdAtMs,
            long updatedAtMs,
            Path backupFile,
            Path metadataFile) {
    }

    private record FullMetadata(
            String taskId,
            String pluginId,
            String oldVersion,
            String targetVersion,
            String backupFileName,
            GuardState state,
            long sizeBytes,
            String sha256,
            long hostPid,
            long hostStartTimeMs,
            String hostVersion,
            long createdAtMs,
            long updatedAtMs) {
    }

    private final Path guardDir;
    private final int maxSucceededBackups;
    private final long succeededRetentionMs;
    private final String defaultHostVersion;
    private final ConcurrentHashMap<String, Object> entryLocks = new ConcurrentHashMap<>();

    public HotUpdateGuardStore(Path backupsRootDir) {
        this(backupsRootDir, DEFAULT_MAX_SUCCEEDED_BACKUPS, DEFAULT_SUCCEEDED_RETENTION_MS, "");
    }

    public HotUpdateGuardStore(Path backupsRootDir, int maxSucceededBackups, long succeededRetentionMs) {
        this(backupsRootDir, maxSucceededBackups, succeededRetentionMs, "");
    }

    public HotUpdateGuardStore(Path backupsRootDir, int maxSucceededBackups, long succeededRetentionMs, String hostVersion) {
        Objects.requireNonNull(backupsRootDir, "backupsRootDir");
        this.guardDir = backupsRootDir.resolve(GUARD_DIR_NAME);
        this.maxSucceededBackups = Math.max(1, maxSucceededBackups);
        this.succeededRetentionMs = Math.max(0L, succeededRetentionMs);
        this.defaultHostVersion = hostVersion == null ? "" : hostVersion.trim();
    }

    private Object lockFor(String entryKey) {
        return entryLocks.computeIfAbsent(entryKey == null ? "" : entryKey, k -> new Object());
    }

    public Path guardDir() {
        return guardDir;
    }

    /**
     * Preserves a rollback backup of {@code oldPackageFile} before calling host hot-update.
     * Returns {@link BackupStatus#BACKUP_FAILED} or {@link BackupStatus#INVALID_PATH} if an
     * existing old package cannot be safely backed up — callers MUST refuse hot-update in that case.
     */
    public BackupResult prepareBackup(String pluginId, String oldVersion, String targetVersion, Path oldPackageFile) {
        return prepareBackup(pluginId, oldVersion, targetVersion, oldPackageFile, null, defaultHostVersion);
    }

    /**
     * Preserves a rollback backup of {@code oldPackageFile} before calling host hot-update,
     * recording task ID and host session metadata for crash/orphan diagnosis.
     */
    public BackupResult prepareBackup(String pluginId, String oldVersion, String targetVersion,
                                      Path oldPackageFile, String taskId, String hostVersion) {
        if (oldPackageFile == null) {
            return new BackupResult(BackupStatus.NO_OLD_PACKAGE_RECORD, null, null,
                    "当前插件未关联旧版 .spmod 文件记录", null);
        }
        Path normalized;
        try {
            normalized = oldPackageFile.toAbsolutePath().normalize();
        } catch (Throwable t) {
            Log.warn("[HotUpdateGuard] 旧包路径无效: pluginId=" + pluginId + " path=" + oldPackageFile + " err=" + t.getMessage());
            return new BackupResult(BackupStatus.INVALID_PATH, null, null,
                    "旧版本包路径无效: " + t.getMessage(), t);
        }
        if (!Files.exists(normalized)) {
            return new BackupResult(BackupStatus.OLD_PACKAGE_MISSING, null, null,
                    "磁盘上不存在旧版本 .spmod 文件: " + normalized, null);
        }
        if (!Files.isRegularFile(normalized)) {
            Log.warn("[HotUpdateGuard] 旧包路径不是常规文件: pluginId=" + pluginId + " path=" + normalized);
            return new BackupResult(BackupStatus.INVALID_PATH, null, null,
                    "旧版本包路径不是常规文件: " + normalized, null);
        }

        long now = System.currentTimeMillis();
        String safeId = (pluginId == null ? "unknown" : pluginId).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        String safeOld = (oldVersion == null ? "unknown" : oldVersion).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        String rand = java.util.UUID.randomUUID().toString().substring(0, 6);
        String effectiveTaskId = (taskId != null && !taskId.isBlank()) ? taskId.trim() : ("hu-" + now + "-" + rand);
        String effectiveHostVer = (hostVersion != null && !hostVersion.isBlank()) ? hostVersion.trim() : defaultHostVersion;
        long hostPid = ProcessHandle.current().pid();
        long hostStartTimeMs = PendingRestartStore.currentHostStartTimeMs();

        String baseName = safeId + "-" + safeOld + "-" + now + "-" + rand;
        Path targetBackup = guardDir.resolve(baseName + ".spmod");
        Path targetMeta = guardDir.resolve(baseName + ".meta.json");
        Path tempBackup = guardDir.resolve("." + baseName + ".tmp");

        synchronized (lockFor(targetBackup.getFileName().toString())) {
            try {
                long expectedSize = Files.size(normalized);
                if (expectedSize <= 0L) {
                    throw new IOException("旧版本 .spmod 文件为空（0 字节）");
                }
                String expectedSha256 = computeSha256Hex(normalized);
                Files.createDirectories(guardDir);
                Files.copy(normalized, tempBackup, StandardCopyOption.REPLACE_EXISTING);
                long copiedSize = Files.size(tempBackup);
                String copiedSha256 = computeSha256Hex(tempBackup);
                if (copiedSize != expectedSize || !expectedSha256.equalsIgnoreCase(copiedSha256)) {
                    throw new IOException("备份完整性校验失败: expected=" + expectedSize + "/" + expectedSha256
                            + " actual=" + copiedSize + "/" + copiedSha256);
                }
                try {
                    Files.move(tempBackup, targetBackup, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFallback) {
                    Files.move(tempBackup, targetBackup, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!Files.isRegularFile(targetBackup) || Files.size(targetBackup) != expectedSize) {
                    throw new IOException("备份文件落盘核验失败: " + targetBackup);
                }
                writeMetadataAtomic(targetMeta, effectiveTaskId, pluginId, oldVersion, targetVersion,
                        targetBackup.getFileName().toString(), GuardState.IN_PROGRESS,
                        expectedSize, expectedSha256, hostPid, hostStartTimeMs, effectiveHostVer, now, now);
                Log.info("[HotUpdateGuard] 已预留旧版本回滚备份并完成 SHA-256 核验: taskId=" + effectiveTaskId
                        + " pluginId=" + pluginId + " file=" + targetBackup.getFileName()
                        + " size=" + expectedSize
                        + " sha256=" + expectedSha256.substring(0, Math.min(12, expectedSha256.length())));
                return new BackupResult(BackupStatus.CREATED, targetBackup, targetMeta, "ok", null);
            } catch (Throwable failure) {
                try {
                    Files.deleteIfExists(tempBackup);
                    Files.deleteIfExists(targetBackup);
                    Files.deleteIfExists(targetMeta);
                } catch (Throwable ignored) {
                }
                Log.warn("[HotUpdateGuard] 预留旧版本回滚备份失败，禁止热更新: taskId=" + effectiveTaskId
                        + " pluginId=" + pluginId + " src=" + normalized + " err=" + failure.getMessage());
                return new BackupResult(BackupStatus.BACKUP_FAILED, null, null,
                        "预留旧版本回滚备份失败: " + failure.getMessage(), failure);
            }
        }
    }

    /**
     * Updates the explicit lifecycle state of a guard backup entry.
     * NEVER overwrites existing valid {@code sizeBytes} or {@code sha256} with empty/zero values
     * if the backup file is temporarily unreadable, missing, or corrupted.
     */
    public void updateState(BackupResult backup, String pluginId, String oldVersion, String targetVersion, GuardState newState) {
        if (backup == null || backup.metadataFile() == null || backup.backupFile() == null || newState == null) {
            return;
        }
        String fileName = backup.backupFile().getFileName().toString();
        synchronized (lockFor(fileName)) {
            long now = System.currentTimeMillis();
            FullMetadata existing = readFullMetadata(backup.metadataFile());
            long createdAt = (existing != null && existing.createdAtMs() > 0L) ? existing.createdAtMs() : now;
            String taskId = (existing != null && !existing.taskId().isBlank()) ? existing.taskId() : "";
            long hostPid = existing != null ? existing.hostPid() : ProcessHandle.current().pid();
            long hostStartTimeMs = existing != null ? existing.hostStartTimeMs() : PendingRestartStore.currentHostStartTimeMs();
            String hostVersion = (existing != null && !existing.hostVersion().isBlank()) ? existing.hostVersion() : defaultHostVersion;
            long preservedSize = existing != null ? existing.sizeBytes() : 0L;
            String preservedSha = existing != null ? existing.sha256() : "";

            if (Files.isRegularFile(backup.backupFile())) {
                try {
                    long diskSize = Files.size(backup.backupFile());
                    String diskSha = computeSha256Hex(backup.backupFile());
                    if (preservedSize <= 0L && diskSize > 0L) {
                        preservedSize = diskSize;
                    }
                    if (preservedSha.isBlank() && !diskSha.isBlank()) {
                        preservedSha = diskSha;
                    } else if (!preservedSha.isBlank() && (!preservedSha.equalsIgnoreCase(diskSha)
                            || (preservedSize > 0L && preservedSize != diskSize))) {
                        Log.warn("[HotUpdateGuard] 更新状态时检测到备份文件完整性异常，保留原始校验值: taskId=" + taskId
                                + " pluginId=" + pluginId + " file=" + backup.backupFile().toAbsolutePath().normalize()
                                + " expected=" + preservedSize + "/" + preservedSha
                                + " actual=" + diskSize + "/" + diskSha);
                    }
                } catch (Throwable readErr) {
                    Log.error("[HotUpdateGuard] 更新状态时无法读取备份文件，保留原始校验信息: taskId=" + taskId
                            + " pluginId=" + pluginId + " file=" + backup.backupFile().toAbsolutePath().normalize()
                            + " err=" + readErr.getMessage(), readErr);
                }
            } else {
                Log.warn("[HotUpdateGuard] 更新状态时备份文件不存在或不可读，保留原始校验信息: taskId=" + taskId
                        + " pluginId=" + pluginId + " file=" + backup.backupFile().toAbsolutePath().normalize());
            }

            try {
                writeMetadataAtomic(backup.metadataFile(), taskId, pluginId, oldVersion, targetVersion,
                        fileName, newState, preservedSize, preservedSha,
                        hostPid, hostStartTimeMs, hostVersion, createdAt, now);
            } catch (Throwable failure) {
                Log.warn("[HotUpdateGuard] 更新备份状态元数据失败（不影响插件运行）: taskId=" + taskId
                        + " pluginId=" + pluginId + " file=" + backup.metadataFile() + " err=" + failure.getMessage());
            }
        }
    }

    /**
     * Safely cleans up completed {@link GuardState#SUCCEEDED} (and expired {@link GuardState#ROLLED_BACK})
     * backups based on explicit metadata state, count cap, and retention window.
     *
     * <p>NEVER deletes {@link GuardState#IN_PROGRESS}, {@link GuardState#ROLLBACK_FAILED},
     * or any backup file without valid metadata.</p>
     *
     * @return number of cleaned backup entries
     */
    public int cleanupSafe(long nowMs) {
        if (!Files.isDirectory(guardDir)) {
            return 0;
        }
        int cleaned = 0;
        try {
            List<GuardEntry> succeeded = new ArrayList<>();
            List<GuardEntry> rolledBack = new ArrayList<>();
            try (Stream<Path> stream = Files.list(guardDir)) {
                for (Path p : stream.toList()) {
                    if (!Files.isRegularFile(p) || !p.getFileName().toString().endsWith(".meta.json")) {
                        continue;
                    }
                    GuardEntry entry = readEntry(p);
                    if (entry == null) {
                        continue;
                    }
                    if (entry.state() == GuardState.SUCCEEDED) {
                        succeeded.add(entry);
                    } else if (entry.state() == GuardState.ROLLED_BACK) {
                        rolledBack.add(entry);
                    }
                    // IN_PROGRESS and ROLLBACK_FAILED are NEVER added to cleanup candidates!
                }
            }

            succeeded.sort(Comparator.comparingLong(GuardEntry::updatedAtMs).reversed());
            for (int i = 0; i < succeeded.size(); i++) {
                GuardEntry e = succeeded.get(i);
                boolean overCap = i >= maxSucceededBackups;
                boolean expired = succeededRetentionMs > 0L
                        && e.updatedAtMs() > 0L
                        && (nowMs - e.updatedAtMs()) >= succeededRetentionMs;
                if (overCap || expired) {
                    if (deleteEntryQuietly(e)) {
                        cleaned++;
                    }
                }
            }

            rolledBack.sort(Comparator.comparingLong(GuardEntry::updatedAtMs).reversed());
            for (int i = 0; i < rolledBack.size(); i++) {
                GuardEntry e = rolledBack.get(i);
                boolean overCap = i >= maxSucceededBackups;
                boolean expired = succeededRetentionMs > 0L
                        && e.updatedAtMs() > 0L
                        && (nowMs - e.updatedAtMs()) >= succeededRetentionMs;
                if (overCap && expired) {
                    if (deleteEntryQuietly(e)) {
                        cleaned++;
                    }
                }
            }
        } catch (Throwable failure) {
            Log.warn("[HotUpdateGuard] 清理历史热更新备份失败（已忽略，不影响插件运行）: " + failure.getMessage());
        }
        return cleaned;
    }

    public List<GuardEntry> listEntries() {
        if (!Files.isDirectory(guardDir)) {
            return List.of();
        }
        List<GuardEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(guardDir)) {
            for (Path p : stream.toList()) {
                if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".meta.json")) {
                    GuardEntry e = readEntry(p);
                    if (e != null) {
                        entries.add(e);
                    }
                }
            }
        } catch (Throwable failure) {
            Log.warn("[HotUpdateGuard] 读取热更新备份列表失败: " + failure.getMessage());
        }
        return entries;
    }

    /**
     * Read-only diagnostic scan of {@code backups/hot-update-guard/} (legacy 4-arg overload).
     * Callers with access to PF4J runtime state should prefer the 5-arg overload.
     */
    public List<BackupDiagnosis> diagnoseBackups(
            long currentHostPid,
            long currentHostStartTimeMs,
            Set<String> activeTaskIds,
            Map<String, String> livePluginVersions) {
        java.util.Map<String, RuntimePluginStatus> assumedRuntime = new java.util.HashMap<>();
        if (livePluginVersions != null) {
            for (Map.Entry<String, String> e : livePluginVersions.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isBlank()) {
                    assumedRuntime.put(e.getKey(), new RuntimePluginStatus(e.getValue(), true));
                }
            }
        }
        return diagnoseBackups(currentHostPid, currentHostStartTimeMs, activeTaskIds,
                livePluginVersions, assumedRuntime);
    }

    /**
     * Read-only diagnostic scan of {@code backups/hot-update-guard/} fusing on-disk versions with
     * verified PF4J runtime status ({@code RuntimePluginStatus}).
     *
     * <p>A-03 rule: NEVER classifies an orphan {@code IN_PROGRESS} backup as
     * {@link DiagnosisKind#ORPHAN_IN_PROGRESS_COMPLETED_UNPERSISTED} based on disk version alone.
     * Requires live PF4J {@code started == true} AND {@code runtime.version == targetVersion}
     * (and when disk version is known, {@code diskVersion == targetVersion} as well).</p>
     *
     * <p>NEVER deletes or modifies any files.</p>
     */
    public List<BackupDiagnosis> diagnoseBackups(
            long currentHostPid,
            long currentHostStartTimeMs,
            Set<String> activeTaskIds,
            Map<String, String> diskPluginVersions,
            Map<String, RuntimePluginStatus> runtimePluginStatuses) {
        if (!Files.isDirectory(guardDir)) {
            return List.of();
        }
        Set<String> activeIds = activeTaskIds != null ? activeTaskIds : Set.of();
        Map<String, String> diskVers = diskPluginVersions != null ? diskPluginVersions : Map.of();
        Map<String, RuntimePluginStatus> rtMap = runtimePluginStatuses != null ? runtimePluginStatuses : Map.of();
        List<BackupDiagnosis> diagnoses = new ArrayList<>();
        Set<String> referencedSpmodNames = new HashSet<>();

        try (Stream<Path> stream = Files.list(guardDir)) {
            List<Path> files = stream.filter(Files::isRegularFile).toList();
            for (Path p : files) {
                String name = p.getFileName().toString();
                if (!name.endsWith(".meta.json")) {
                    continue;
                }
                FullMetadata meta = readFullMetadata(p);
                if (meta == null) {
                    String guessedSpmod = name.substring(0, name.length() - ".meta.json".length()) + ".spmod";
                    referencedSpmodNames.add(guessedSpmod.toLowerCase(java.util.Locale.ROOT));
                    Path spmodPath = guardDir.resolve(guessedSpmod);
                    diagnoses.add(new BackupDiagnosis(
                            "", "", "", "", 0L, 0L, "", null,
                            DiagnosisKind.CORRUPT_METADATA, false, false,
                            Files.isRegularFile(spmodPath) ? spmodPath : null, p,
                            "元数据损坏或无法解析，已保留原文件等待人工确认"));
                    continue;
                }
                referencedSpmodNames.add(meta.backupFileName().toLowerCase(java.util.Locale.ROOT));
                Path spmodPath = guardDir.resolve(meta.backupFileName());
                boolean integrityOk = verifyBackupIntegrity(spmodPath, meta.sizeBytes(), meta.sha256());

                if (!integrityOk) {
                    diagnoses.add(new BackupDiagnosis(
                            meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                            meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                            DiagnosisKind.INTEGRITY_MISMATCH, false, false,
                            Files.isRegularFile(spmodPath) ? spmodPath : null, p,
                            "备份文件缺失、大小不匹配或 SHA-256 校验失败，已保留原记录待人工核查"));
                    continue;
                }

                if (meta.state() == GuardState.ROLLBACK_FAILED) {
                    diagnoses.add(new BackupDiagnosis(
                            meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                            meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                            DiagnosisKind.ROLLBACK_FAILED_NEEDS_RECOVERY, true, true,
                            spmodPath, p,
                            "上次热更新回滚失败，旧版本备份完整，建议人工确认后恢复旧版本 " + meta.oldVersion()));
                    continue;
                }

                if (meta.state() == GuardState.IN_PROGRESS) {
                    boolean sameSession = meta.hostPid() > 0L
                            && meta.hostPid() == currentHostPid
                            && (meta.hostStartTimeMs() == 0L || currentHostStartTimeMs == 0L
                            || meta.hostStartTimeMs() == currentHostStartTimeMs);
                    if (sameSession && !meta.taskId().isBlank() && activeIds.contains(meta.taskId())) {
                        diagnoses.add(new BackupDiagnosis(
                                meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                                meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                                DiagnosisKind.ACTIVE_IN_PROGRESS, true, false,
                                spmodPath, p,
                                "当前宿主会话正在执行中的热更新任务"));
                    } else {
                        String diskVer = diskVers.getOrDefault(meta.pluginId(), "");
                        RuntimePluginStatus rt = rtMap.get(meta.pluginId());
                        boolean runtimeConfirmedStarted = rt != null
                                && rt.started()
                                && !meta.targetVersion().isBlank()
                                && meta.targetVersion().equals(rt.version())
                                && (diskVer.isBlank() || meta.targetVersion().equals(diskVer));
                        if (runtimeConfirmedStarted) {
                            diagnoses.add(new BackupDiagnosis(
                                    meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                                    meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                                    DiagnosisKind.ORPHAN_IN_PROGRESS_COMPLETED_UNPERSISTED, true, false,
                                    spmodPath, p,
                                    "宿主已确认运行目标版本 " + meta.targetVersion() + "（STARTED），但备份状态未落盘（保留待人工确认）"));
                        } else {
                            String reasonDetail = rt == null
                                    ? "无法确认宿主 PF4J 运行状态（磁盘版本=" + diskVer + "）"
                                    : (!rt.started()
                                            ? "宿主插件未处于 STARTED 运行态（运行版本=" + rt.version() + "）"
                                            : "运行版本（" + rt.version() + "）与目标/磁盘版本（" + meta.targetVersion() + "/" + diskVer + "）不一致");
                            diagnoses.add(new BackupDiagnosis(
                                    meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                                    meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                                    DiagnosisKind.ORPHAN_IN_PROGRESS_PREVIOUS_SESSION, true, true,
                                    spmodPath, p,
                                    "检测到遗留的 IN_PROGRESS 备份（" + reasonDetail + "），旧版本备份完整，待人工确认"));
                        }
                    }
                    continue;
                }

                diagnoses.add(new BackupDiagnosis(
                        meta.taskId(), meta.pluginId(), meta.oldVersion(), meta.targetVersion(),
                        meta.hostPid(), meta.hostStartTimeMs(), meta.hostVersion(), meta.state(),
                        DiagnosisKind.COMPLETED_NORMAL, true, false,
                        spmodPath, p,
                        "已完成的历史热更新备份（" + meta.state() + "）"));
            }

            // Detect orphan .spmod files without any metadata
            for (Path p : files) {
                String name = p.getFileName().toString();
                if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".spmod")) {
                    continue;
                }
                if (!referencedSpmodNames.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                    diagnoses.add(new BackupDiagnosis(
                            "", "", "", "", 0L, 0L, "", null,
                            DiagnosisKind.ORPHAN_MISSING_METADATA, true, false,
                            p, null,
                            "存在无元数据的孤立备份文件，已保护性保留等待人工确认"));
                }
            }
        } catch (Throwable failure) {
            Log.warn("[HotUpdateGuard] 诊断热更新备份目录失败: " + failure.getMessage());
        }
        return diagnoses;
    }

    private static boolean verifyBackupIntegrity(Path spmodPath, long expectedSize, String expectedSha) {
        if (spmodPath == null || !Files.isRegularFile(spmodPath)) {
            return false;
        }
        try {
            long actualSize = Files.size(spmodPath);
            if (actualSize <= 0L) {
                return false;
            }
            if (expectedSize > 0L && actualSize != expectedSize) {
                return false;
            }
            if (expectedSha != null && !expectedSha.isBlank()) {
                String actualSha = computeSha256Hex(spmodPath);
                if (!expectedSha.equalsIgnoreCase(actualSha)) {
                    return false;
                }
            }
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    private FullMetadata readFullMetadata(Path metaFile) {
        if (metaFile == null || !Files.isRegularFile(metaFile)) {
            return null;
        }
        try {
            String text = Files.readString(metaFile, StandardCharsets.UTF_8);
            Object root = Json.parse(text);
            String taskId = Json.string(Json.get(root, "taskId"), "");
            String pluginId = Json.string(Json.get(root, "pluginId"), "");
            String oldVer = Json.string(Json.get(root, "oldVersion"), "");
            String targetVer = Json.string(Json.get(root, "targetVersion"), "");
            String fileName = Json.string(Json.get(root, "backupFileName"), "");
            String stateStr = Json.string(Json.get(root, "state"), "");
            long sizeBytes = Json.number(Json.get(root, "sizeBytes"), 0L);
            String sha256 = Json.string(Json.get(root, "sha256"), "");
            long hostPid = Json.number(Json.get(root, "hostPid"), 0L);
            long hostStartTimeMs = Json.number(Json.get(root, "hostStartTimeMs"), 0L);
            String hostVersion = Json.string(Json.get(root, "hostVersion"), "");
            long createdAt = Json.number(Json.get(root, "createdAtMs"), 0L);
            long updatedAt = Json.number(Json.get(root, "updatedAtMs"), 0L);
            if (fileName.isBlank() || stateStr.isBlank()) {
                return null;
            }
            GuardState state;
            try {
                state = GuardState.valueOf(stateStr);
            } catch (IllegalArgumentException badState) {
                return null;
            }
            return new FullMetadata(taskId, pluginId, oldVer, targetVer, fileName, state,
                    sizeBytes, sha256, hostPid, hostStartTimeMs, hostVersion, createdAt, updatedAt);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private GuardEntry readEntry(Path metaFile) {
        FullMetadata m = readFullMetadata(metaFile);
        if (m == null) {
            return null;
        }
        return new GuardEntry(m.pluginId(), m.oldVersion(), m.targetVersion(), m.backupFileName(),
                m.state(), m.createdAtMs(), m.updatedAtMs(), guardDir.resolve(m.backupFileName()), metaFile);
    }

    private static void writeMetadataAtomic(
            Path metaFile,
            String taskId,
            String pluginId,
            String oldVersion,
            String targetVersion,
            String backupFileName,
            GuardState state,
            long sizeBytes,
            String sha256,
            long hostPid,
            long hostStartTimeMs,
            String hostVersion,
            long createdAtMs,
            long updatedAtMs) throws IOException {
        Map<String, Object> obj = Json.object(
                "taskId", taskId == null ? "" : taskId,
                "pluginId", pluginId == null ? "" : pluginId,
                "oldVersion", oldVersion == null ? "" : oldVersion,
                "targetVersion", targetVersion == null ? "" : targetVersion,
                "backupFileName", backupFileName == null ? "" : backupFileName,
                "state", state.name(),
                "sizeBytes", sizeBytes,
                "sha256", sha256 == null ? "" : sha256,
                "hostPid", hostPid,
                "hostStartTimeMs", hostStartTimeMs,
                "hostVersion", hostVersion == null ? "" : hostVersion,
                "createdAtMs", createdAtMs,
                "updatedAtMs", updatedAtMs
        );
        Path tmpMeta = metaFile.resolveSibling("." + metaFile.getFileName() + ".tmp");
        try {
            Files.writeString(tmpMeta, Json.write(obj), StandardCharsets.UTF_8);
            try {
                Files.move(tmpMeta, metaFile, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(tmpMeta, metaFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpMeta);
            } catch (IOException ignored) {
            }
        }
    }

    public static String computeSha256Hex(Path file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16 * 1024];
            try (java.io.InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buf)) > 0) {
                    digest.update(buf, 0, read);
                }
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(java.util.Locale.ROOT, "%02X", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }

    private boolean deleteEntryQuietly(GuardEntry entry) {
        String key = entry.backupFileName() != null ? entry.backupFileName() : "";
        synchronized (lockFor(key)) {
            try {
                // Re-verify metadata state under per-entry lock before deleting (prevents race with state change)
                FullMetadata latest = readFullMetadata(entry.metadataFile());
                if (latest == null
                        || latest.state() == GuardState.IN_PROGRESS
                        || latest.state() == GuardState.ROLLBACK_FAILED) {
                    return false;
                }
                if (entry.backupFile() != null) {
                    Files.deleteIfExists(entry.backupFile());
                }
                if (entry.metadataFile() != null) {
                    Files.deleteIfExists(entry.metadataFile());
                }
                return true;
            } catch (Throwable failure) {
                Log.warn("[HotUpdateGuard] 删除过期备份失败（已保留）: pluginId=" + entry.pluginId()
                        + " file=" + entry.backupFile() + " err=" + failure.getMessage());
                return false;
            }
        }
    }
}
