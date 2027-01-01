package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** Reads and writes the retained installation-backup catalog. */
public final class BackupStore {
    public static final String METADATA = "backup.json";
    public static final String STATUS_COMPLETE = "complete";
    public static final String STATUS_ROLLBACK_FAILED = "rollback_failed";
    private static final String OLD_PACKAGE = "old.spmod";
    private static final String GUARD_DIR_NAME = dev.saltupdater.host.HotUpdateGuardStore.GUARD_DIR_NAME;
    private static final String GUARD_META_SUFFIX = ".meta.json";
    private static final String GUARD_PACKAGE_SUFFIX = ".spmod";

    /**
     * Result of one read-only backup catalog scan. {@link #entries()} and {@link #totalBytes()}
     * are produced from the same snapshot so restore-window rows and settings statistics agree.
     * A non-blank {@link #error()} means the catalog could not be read completely; an empty
     * directory yields an empty error.
     */
    public record ScanResult(List<BackupEntry> entries, long totalBytes, String error) {
        public ScanResult {
            entries = entries == null ? List.of() : List.copyOf(entries);
            totalBytes = Math.max(0L, totalBytes);
            error = error == null ? "" : error.trim();
        }

        public boolean hasError() {
            return !error.isBlank();
        }

        public int count() {
            return entries.size();
        }
    }

    private record GuardMeta(
            String baseName,
            String taskId,
            String pluginId,
            String oldVersion,
            String targetVersion,
            String backupFileName,
            String state,
            long sizeBytes,
            String sha256,
            long createdAtMs
    ) {
    }

    private record GuardScan(long totalBytes, String error) {
    }

    private final AppPaths paths;

    public BackupStore(AppPaths paths) {
        this.paths = paths;
    }

    public List<BackupEntry> list() {
        return new ArrayList<>(scan().entries());
    }

    /**
     * Read-only scan of both retained installation backups and completed hot-update guard
     * backups. This method never creates, moves, renames, deletes or repairs any file.
     *
     * <p>Traditional {@code backupsDir/<jobId>/...} entries keep their existing semantics
     * (including legacy/corrupt entries listed as non-restorable). Completed and
     * integrity-verified {@code backupsDir/hot-update-guard/<name>.spmod} entries are
     * mapped to normal {@link BackupEntry} rows. Guard entries in other states, orphan
     * packages, unsafe paths and corrupt metadata are skipped with a reason in the log.</p>
     */
    public ScanResult scan() {
        List<BackupEntry> result = new ArrayList<>();
        if (paths == null || paths.backupsDir == null) {
            return new ScanResult(result, 0L, "备份目录未初始化");
        }
        Path root = paths.backupsDir;
        if (!Files.exists(root)) {
            return new ScanResult(result, 0L, "备份目录不存在：" + root);
        }
        if (!Files.isDirectory(root)) {
            return new ScanResult(result, 0L, "备份路径不是目录：" + root);
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(root)) {
            children = stream.toList();
        } catch (IOException | SecurityException | java.io.UncheckedIOException failure) {
            Log.warn("读取备份目录失败: " + root + " " + describe(failure));
            return new ScanResult(result, 0L, "读取备份目录失败：" + describe(failure));
        }
        long totalBytes = 0L;
        String error = "";
        for (Path child : children) {
            String name = child.getFileName() == null ? "" : child.getFileName().toString();
            if (GUARD_DIR_NAME.equalsIgnoreCase(name)) {
                if (!Files.isDirectory(child)) {
                    Log.warn("热更新守护备份路径不是目录: " + child);
                    if (error.isBlank()) {
                        error = "热更新守护备份路径不是目录：" + child.getFileName();
                    }
                    continue;
                }
                GuardScan guardScan = scanGuardDirectory(child, result);
                totalBytes += guardScan.totalBytes();
                if (error.isBlank() && guardScan.error() != null && !guardScan.error().isBlank()) {
                    error = guardScan.error();
                }
                continue;
            }
            // Stray top-level files are not backup entries; list() and statistics both ignore them.
            if (!Files.isDirectory(child)) {
                continue;
            }
            BackupEntry entry = read(child);
            if (entry != null) {
                result.add(entry);
                totalBytes += directorySize(child);
            }
        }
        result.sort(Comparator.comparingLong(BackupEntry::createdAt).reversed());
        return new ScanResult(result, totalBytes, error);
    }

    /**
     * Maps completed, integrity-verified hot-update guard packages to normal backup entries.
     * The guard directory itself is never exposed as one legacy/corrupt entry: only its
     * individual valid backups are listed. Non-SUCCEEDED, orphan, unsafe and corrupt entries
     * are skipped with a reason and never deleted here.
     */
    private GuardScan scanGuardDirectory(Path guardDir, List<BackupEntry> entries) {
        List<Path> files;
        try (Stream<Path> stream = Files.list(guardDir)) {
            files = stream.toList();
        } catch (IOException | SecurityException | java.io.UncheckedIOException failure) {
            Log.warn("读取热更新守护备份目录失败: " + guardDir + " " + describe(failure));
            return new GuardScan(0L, "读取热更新守护备份目录失败：" + describe(failure));
        }
        List<Path> metaFiles = new ArrayList<>();
        List<Path> packageFiles = new ArrayList<>();
        for (Path file : files) {
            if (!Files.isRegularFile(file) || file.getFileName() == null) {
                continue;
            }
            String name = file.getFileName().toString();
            if (name.endsWith(GUARD_META_SUFFIX)) {
                metaFiles.add(file);
            } else if (name.endsWith(GUARD_PACKAGE_SUFFIX)) {
                packageFiles.add(file);
            }
        }
        metaFiles.sort(Comparator.comparing(Path::toString));
        Set<String> referencedPackages = new HashSet<>();
        long bytes = 0L;
        Path normalizedGuardDir = guardDir.toAbsolutePath().normalize();
        for (Path metaFile : metaFiles) {
            String metaName = metaFile.getFileName().toString();
            String baseName = metaName.substring(0, metaName.length() - GUARD_META_SUFFIX.length());
            GuardMeta meta;
            try {
                meta = readGuardMeta(metaFile, baseName);
            } catch (Exception failure) {
                Log.warn("跳过损坏或不可读的热更新守护备份元数据: " + metaFile + " " + describe(failure));
                continue;
            }
            if (meta == null) {
                Log.warn("跳过缺少必要字段的热更新守护备份元数据: " + metaFile);
                continue;
            }
            if (!isSafeFileName(meta.backupFileName())) {
                Log.warn("跳过文件路径不安全的热更新守护备份元数据: " + metaFile);
                continue;
            }
            Path packageFile;
            try {
                packageFile = normalizedGuardDir.resolve(meta.backupFileName()).normalize();
            } catch (RuntimeException failure) {
                Log.warn("跳过路径无效的热更新守护备份元数据: " + metaFile + " " + describe(failure));
                continue;
            }
            if (!packageFile.startsWith(normalizedGuardDir) || packageFile.equals(normalizedGuardDir)
                    || !normalizedGuardDir.equals(packageFile.getParent())) {
                Log.warn("跳过超出热更新守护备份目录的备份文件: " + meta.backupFileName());
                continue;
            }
            referencedPackages.add(meta.backupFileName().toLowerCase(Locale.ROOT));
            if (!dev.saltupdater.host.HotUpdateGuardStore.GuardState.SUCCEEDED.name()
                    .equalsIgnoreCase(meta.state() == null ? "" : meta.state().trim())) {
                Log.info("跳过非 SUCCEEDED 的热更新守护备份: " + packageFile.getFileName()
                        + " state=" + (meta.state() == null ? "" : meta.state()));
                continue;
            }
            String invalidReason = validateGuardPackage(packageFile, meta);
            if (!invalidReason.isBlank()) {
                Log.warn("跳过无效的热更新守护备份: " + packageFile + " " + invalidReason);
                continue;
            }
            long packageSize;
            long metaSize;
            try {
                packageSize = Files.size(packageFile);
                metaSize = Files.size(metaFile);
            } catch (IOException failure) {
                Log.warn("读取热更新守护备份大小失败: " + packageFile + " " + describe(failure));
                continue;
            }
            String jobId = meta.taskId().isBlank() ? baseName : meta.taskId();
            entries.add(new BackupEntry(
                    jobId,
                    meta.pluginId(),
                    meta.pluginId(),
                    meta.oldVersion(),
                    meta.targetVersion(),
                    meta.createdAtMs(),
                    guardDir,
                    packageFile,
                    true,
                    ""
            ));
            bytes += packageSize + metaSize;
        }
        for (Path packageFile : packageFiles) {
            String name = packageFile.getFileName().toString();
            if (!referencedPackages.contains(name.toLowerCase(Locale.ROOT))) {
                Log.warn("跳过缺少有效元数据的热更新守护备份: " + packageFile);
            }
        }
        return new GuardScan(bytes, "");
    }

    private static GuardMeta readGuardMeta(Path metaFile, String baseName) throws IOException {
        String raw = Files.readString(metaFile, StandardCharsets.UTF_8);
        if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
            raw = raw.substring(1);
        }
        Object parsed = Json.parse(raw);
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IOException("备份元数据不是 JSON 对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;
        String pluginId = Json.string(root.get("pluginId"), "").trim();
        String oldVersion = Json.string(root.get("oldVersion"), "").trim();
        String backupFileName = Json.string(root.get("backupFileName"), "").trim();
        String state = Json.string(root.get("state"), "").trim();
        if (pluginId.isBlank() || oldVersion.isBlank() || backupFileName.isBlank() || state.isBlank()) {
            return null;
        }
        long createdAt = Json.number(root.get("createdAtMs"), 0L);
        if (createdAt <= 0L) {
            createdAt = Json.number(root.get("updatedAtMs"), 0L);
        }
        if (createdAt <= 0L) {
            createdAt = lastModified(metaFile);
        }
        return new GuardMeta(
                baseName,
                Json.string(root.get("taskId"), "").trim(),
                pluginId,
                oldVersion,
                Json.string(root.get("targetVersion"), "").trim(),
                backupFileName,
                state,
                Json.number(root.get("sizeBytes"), 0L),
                Json.string(root.get("sha256"), "").trim(),
                createdAt
        );
    }

    private static String validateGuardPackage(Path packageFile, GuardMeta meta) {
        if (packageFile == null || !Files.isRegularFile(packageFile)) {
            return "备份包不存在或不是普通文件";
        }
        try {
            long actualSize = Files.size(packageFile);
            if (actualSize <= 0L) {
                return "备份包为空文件";
            }
            if (meta.sizeBytes() > 0L && actualSize != meta.sizeBytes()) {
                return "文件大小与元数据不一致: expected=" + meta.sizeBytes() + " actual=" + actualSize;
            }
            if (!meta.sha256().isBlank()) {
                String actualSha = dev.saltupdater.host.HotUpdateGuardStore.computeSha256Hex(packageFile);
                if (!actualSha.equalsIgnoreCase(meta.sha256().trim())) {
                    return "SHA-256 与元数据不一致";
                }
            }
            return "";
        } catch (IOException | SecurityException | java.io.UncheckedIOException failure) {
            return "读取备份包失败: " + describe(failure);
        }
    }

    private static boolean isSafeFileName(String value) {
        if (value == null || value.isBlank() || ".".equals(value) || "..".equals(value)) {
            return false;
        }
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0) {
            return false;
        }
        try {
            Path path = Path.of(value);
            return !path.isAbsolute() && path.getParent() == null
                    && path.getFileName() != null && value.equals(path.getFileName().toString());
        } catch (RuntimeException invalidPath) {
            return false;
        }
    }

    /** True when {@code entry} represents one package inside this store's hot-update guard directory. */
    public boolean isGuardEntry(BackupEntry entry) {
        if (entry == null || entry.directory() == null || paths == null || paths.backupsDir == null) {
            return false;
        }
        try {
            Path expected = paths.backupsDir.resolve(GUARD_DIR_NAME).toAbsolutePath().normalize();
            return expected.equals(entry.directory().toAbsolutePath().normalize());
        } catch (RuntimeException invalidPath) {
            return false;
        }
    }

    /**
     * Re-verifies a hot-update guard backup immediately before restore: metadata path/identity,
     * state, package path containment, regular non-empty file, declared size and SHA-256.
     * Returns an empty string only when the entry is a valid SUCCEEDED guard backup.
     */
    public String verifyGuardBackupForRestore(BackupEntry entry) {
        if (!isGuardEntry(entry)) {
            return "不是热更新守护备份";
        }
        if (entry.packageFile() == null) {
            return "缺少备份文件路径";
        }
        Path guardDir;
        Path packageFile;
        try {
            guardDir = entry.directory().toAbsolutePath().normalize();
            packageFile = entry.packageFile().toAbsolutePath().normalize();
        } catch (RuntimeException invalidPath) {
            return "备份路径无效";
        }
        if (!guardDir.equals(packageFile.getParent())) {
            return "备份文件路径超出热更新守护备份目录";
        }
        String fileName = packageFile.getFileName() == null ? "" : packageFile.getFileName().toString();
        if (!isSafeFileName(fileName) || !fileName.endsWith(GUARD_PACKAGE_SUFFIX)) {
            return "备份文件名不安全";
        }
        String baseName = fileName.substring(0, fileName.length() - GUARD_PACKAGE_SUFFIX.length());
        Path metaFile = guardDir.resolve(baseName + GUARD_META_SUFFIX).normalize();
        if (!metaFile.startsWith(guardDir) || !Files.isRegularFile(metaFile)) {
            return "缺少对应的热更新守护备份元数据";
        }
        GuardMeta meta;
        try {
            meta = readGuardMeta(metaFile, baseName);
        } catch (Exception failure) {
            return "读取热更新守护备份元数据失败: " + describe(failure);
        }
        if (meta == null) {
            return "元数据缺少必要字段";
        }
        if (!dev.saltupdater.host.HotUpdateGuardStore.GuardState.SUCCEEDED.name()
                .equalsIgnoreCase(meta.state().trim())) {
            return "备份状态不是 SUCCEEDED: " + meta.state();
        }
        if (!meta.backupFileName().equals(fileName)) {
            return "元数据记录的备份文件名与文件不一致";
        }
        if (entry.pluginId() == null || !entry.pluginId().equals(meta.pluginId())) {
            return "元数据插件 ID 不一致";
        }
        if (entry.oldVersion() == null || !entry.oldVersion().equals(meta.oldVersion())) {
            return "元数据旧版本不一致";
        }
        if (entry.newVersion() != null && !entry.newVersion().equals(meta.targetVersion())) {
            return "元数据目标版本不一致";
        }
        if (!meta.taskId().isBlank() && entry.jobId() != null && !meta.taskId().equals(entry.jobId())) {
            return "元数据任务 ID 不一致";
        }
        if (!meta.sha256().isBlank() && !isSha256Hex(meta.sha256())) {
            return "元数据 SHA-256 格式无效";
        }
        return validateGuardPackage(packageFile, meta);
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "未知错误";
        }
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static long directorySize(Path directory) {
        if (directory == null) {
            return 0L;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream.filter(Files::isRegularFile).mapToLong(file -> {
                try {
                    return Files.size(file);
                } catch (IOException | SecurityException ignored) {
                    return 0L;
                }
            }).sum();
        } catch (IOException | SecurityException | java.io.UncheckedIOException failure) {
            Log.warn("读取备份大小失败: " + directory + " " + describe(failure));
            return 0L;
        }
    }

    public BackupEntry read(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return null;
        }
        Path meta = directory.resolve(METADATA);
        Path packageFile = directory.resolve(OLD_PACKAGE);
        boolean packagePresent = Files.isRegularFile(packageFile);
        if (!Files.isRegularFile(meta)) {
            return new BackupEntry(directory.getFileName().toString(), "", directory.getFileName().toString(),
                    "", "", lastModified(directory), directory, packagePresent ? packageFile : null,
                    false, "旧格式备份，仅可打开文件夹手动处理");
        }
        try {
            String metadata = Files.readString(meta, StandardCharsets.UTF_8);
            if (!metadata.isEmpty() && metadata.charAt(0) == '\uFEFF') {
                metadata = metadata.substring(1);
            }
            Map<String, Object> root = Json.parseObject(metadata);
            String jobId = Json.string(root.get("jobId"), directory.getFileName().toString());
            String pluginId = Json.string(root.get("pluginId"), "");
            String pluginName = Json.string(root.get("pluginName"), pluginId);
            String oldVersion = Json.string(root.get("oldVersion"), "");
            String newVersion = Json.string(root.get("newVersion"), "");
            long createdAt = Json.number(root.get("createdAt"), lastModified(directory));
            String reason = pluginId.isBlank() ? "备份缺少插件 ID"
                    : !packagePresent ? "缺少旧安装包 old.spmod"
                    : "";
            boolean restorable = reason.isBlank();
            return new BackupEntry(jobId, pluginId, pluginName, oldVersion, newVersion, createdAt,
                    directory, packagePresent ? packageFile : null, restorable, reason);
        } catch (Exception failure) {
            Log.warn("读取备份元数据失败: " + directory + " " + failure.getMessage());
            return new BackupEntry(directory.getFileName().toString(), "", directory.getFileName().toString(),
                    "", "", lastModified(directory), directory, packagePresent ? packageFile : null,
                    false, "备份元数据损坏，仅可打开文件夹手动处理");
        }
    }

    /** Returns true if {@code directory} holds a protected {@code rollback_failed} backup. */
    public static boolean isRollbackFailedBackup(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return false;
        }
        Path meta = directory.resolve(METADATA);
        if (!Files.isRegularFile(meta)) {
            return false;
        }
        try {
            String raw = Files.readString(meta, StandardCharsets.UTF_8);
            if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            Map<String, Object> root = Json.parseObject(raw);
            String status = Json.string(root.get("status"), "");
            return STATUS_ROLLBACK_FAILED.equalsIgnoreCase(status.trim());
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Unified conservative protection predicate for ALL automatic backup cleanup paths (A-02).
     *
     * <p>A backup directory is eligible for automatic cleanup ONLY when its {@code backup.json}
     * exists, parses cleanly as a JSON object, and explicitly declares {@code status == "complete"}.
     * All other directories — including {@code rollback_failed}, missing metadata, corrupt metadata,
     * crashed/uncompleted backups containing {@code old-dir}, or unknown status — are PROTECTED.</p>
     */
    public static boolean isProtectedBackup(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return false;
        }
        if (dev.saltupdater.host.HotUpdateGuardStore.GUARD_DIR_NAME
                .equalsIgnoreCase(directory.getFileName().toString())) {
            return true;
        }
        Path meta = directory.resolve(METADATA);
        if (!Files.isRegularFile(meta)) {
            // Missing backup.json (crash mid-rollback or metadata write failure) -> PROTECT!
            return true;
        }
        try {
            String raw = Files.readString(meta, StandardCharsets.UTF_8);
            if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            Map<String, Object> root = Json.parseObject(raw);
            String status = Json.string(root.get("status"), "").trim();
            return !STATUS_COMPLETE.equalsIgnoreCase(status);
        } catch (Exception corruptOrUnreadable) {
            // Corrupt or unreadable backup.json -> PROTECT!
            return true;
        }
    }

    /**
     * Atomically writes {@code backup.json} after the backup directory and old package are in place.
     *
     * @return {@code true} only if the metadata file was written, verified non-empty, and moved into place
     */
    public boolean write(Path directory, String jobId, ModInfo mod, String oldVersion,
                         String newVersion, String source, String status) {
        if (directory == null || mod == null) {
            return false;
        }
        Path tmp = null;
        try {
            Files.createDirectories(directory);
            Path packageFile = directory.resolve(OLD_PACKAGE);
            Map<String, Object> root = Json.object(
                    "schema", 1,
                    "jobId", jobId == null ? "" : jobId,
                    "pluginId", mod.id,
                    "pluginName", mod.displayName(),
                    "oldVersion", oldVersion == null ? "" : oldVersion,
                    "newVersion", newVersion == null ? "" : newVersion,
                    "createdAt", System.currentTimeMillis(),
                    "source", source == null ? "unknown" : source,
                    "status", status == null ? STATUS_COMPLETE : status,
                    "package", OLD_PACKAGE,
                    "packagePresent", Files.isRegularFile(packageFile)
            );
            String payload = Json.write(root);
            if (payload == null || payload.isBlank()) {
                throw new IOException("序列化备份元数据为空");
            }
            Path target = directory.resolve(METADATA);
            tmp = directory.resolve("." + METADATA + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
            Files.writeString(tmp, payload, StandardCharsets.UTF_8);
            if (!Files.isRegularFile(tmp) || Files.size(tmp) <= 0L) {
                throw new IOException("临时备份元数据写入校验失败: " + tmp);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!Files.isRegularFile(target) || Files.size(target) <= 0L) {
                throw new IOException("备份元数据落盘校验失败: " + target);
            }
            return true;
        } catch (IOException failure) {
            Log.error("原子写入备份元数据失败（目录将保持受保护状态）: " + directory + " " + failure.getMessage(), failure);
            return false;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public boolean delete(BackupEntry entry) {
        if (entry == null || entry.directory() == null) {
            return false;
        }
        Path target = entry.directory().toAbsolutePath().normalize();
        Path root = paths.backupsDir.toAbsolutePath().normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            Log.warn("拒绝删除备份目录外路径: " + target);
            return false;
        }
        if (dev.saltupdater.host.HotUpdateGuardStore.GUARD_DIR_NAME
                .equalsIgnoreCase(target.getFileName().toString())) {
            Log.warn("拒绝通过普通备份管理器删除热更新守护目录: " + target);
            return false;
        }
        try {
            deleteRecursively(target);
            return true;
        } catch (IOException failure) {
            Log.warn("删除备份失败: " + target + " " + failure.getMessage());
            return false;
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException failure) {
            return 0L;
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            for (Path item : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(item);
            }
        }
    }
}
