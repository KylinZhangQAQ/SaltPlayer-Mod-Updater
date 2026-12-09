package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Reads and writes the retained installation-backup catalog. */
public final class BackupStore {
    public static final String METADATA = "backup.json";
    private static final String OLD_PACKAGE = "old.spmod";

    private final AppPaths paths;

    public BackupStore(AppPaths paths) {
        this.paths = paths;
    }

    public List<BackupEntry> list() {
        List<BackupEntry> result = new ArrayList<>();
        if (!Files.isDirectory(paths.backupsDir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(paths.backupsDir)) {
            for (Path directory : stream.filter(Files::isDirectory).toList()) {
                BackupEntry entry = read(directory);
                if (entry != null) {
                    result.add(entry);
                }
            }
        } catch (IOException failure) {
            Log.warn("读取备份列表失败: " + failure.getMessage());
        }
        result.sort(Comparator.comparingLong(BackupEntry::createdAt).reversed());
        return result;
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

    /** Writes metadata after the backup directory and old package are in place. */
    public void write(Path directory, String jobId, ModInfo mod, String oldVersion,
                      String newVersion, String source, String status) {
        if (directory == null || mod == null) {
            return;
        }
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
                    "status", status == null ? "complete" : status,
                    "package", OLD_PACKAGE,
                    "packagePresent", Files.isRegularFile(packageFile)
            );
            Files.writeString(directory.resolve(METADATA), Json.write(root), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            Log.warn("写入备份元数据失败: " + directory + " " + failure.getMessage());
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
