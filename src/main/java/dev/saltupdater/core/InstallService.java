package dev.saltupdater.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/**
 * Installs a downloaded .spmod.  It first tries an in-place swap (works when
 * the host has released the old plugin jars), and falls back to a detached
 * PowerShell helper that waits for Salt Player to exit and then swaps files.
 */
public final class InstallService {
    public enum Status {
        DIRECT,
        DEFERRED,
        FAILED
    }

    public record InstallOutcome(Status status, String message, UpdateError error, Path installedDir, String jobId) {
        public boolean ok() {
            return status == Status.DIRECT || status == Status.DEFERRED;
        }
    }

    public record InstallResult(String jobId, String status, String message, String pluginName,
                                String newVersion, long timestamp) {
        public boolean ok() {
            return "ok".equalsIgnoreCase(status);
        }
    }

    public boolean hasPendingInstalls() {
        try (java.util.stream.Stream<Path> stream = java.nio.file.Files.list(paths.updatesDir)) {
            return stream.anyMatch(path -> {
                String name = path.getFileName().toString();
                if (!name.startsWith("pending-") || !name.endsWith(".flag")) {
                    return false;
                }
                try {
                    long age = System.currentTimeMillis()
                            - Files.getLastModifiedTime(path).toMillis();
                    if (age > 30L * 60L * 1000L) {
                        Files.deleteIfExists(path);
                        return false;
                    }
                } catch (IOException ignored) {
                    // Treat unreadable flags as pending.
                }
                return true;
            });
        } catch (IOException failure) {
            return false;
        }
    }

    public record BackupStats(int entries, long bytes, String error) {
        public BackupStats(int entries, long bytes) {
            this(entries, bytes, "");
        }

        public BackupStats {
            entries = Math.max(0, entries);
            bytes = Math.max(0L, bytes);
            error = error == null ? "" : error;
        }

        public boolean hasError() {
            return !error.isBlank();
        }
    }

    private final AppPaths paths;
    private final Settings settings;
    private final PackageValidator validator = new PackageValidator();
    private final BackupStore backups;

    public InstallService(AppPaths paths, Settings settings) {
        this.paths = paths;
        this.settings = settings;
        this.backups = new BackupStore(paths);
        cleanupCompletedJobs();
    }

    public InstallOutcome install(ModInfo mod, Path packageFile, ReleaseInfo release, boolean allowDeferred) {
        String newVersion = release == null ? "unknown" : release.displayVersion();
        String newBase = artifactName(mod, newVersion);
        try {
            validator.validate(packageFile, mod, release);
        } catch (UpdateError error) {
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }

        String jobId = System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
        Path staging = paths.pluginsRoot.resolve(".staging-" + jobId);
        Path backup = paths.backupsDir.resolve(jobId);
        Path oldDir = mod.installDir;
        Path oldPackage = mod.packageFile;
        Path targetDir = paths.pluginsRoot.resolve(newBase);
        Path targetPackage = paths.pluginsRoot.resolve(newBase + ".spmod");
        Path oldDirBackup = backup.resolve("old-dir");
        Path oldPackageBackup = backup.resolve("old.spmod");
        Path targetDirBackup = backup.resolve("target-dir");
        boolean movedOldDir = false;
        boolean movedTargetDir = false;
        boolean createdTargetDir = false;
        boolean createdTargetPackage = false;

        try {
            Files.createDirectories(backup);
            // Extract into a staging directory first so a bad package cannot
            // damage the current installation.
            validator.extract(packageFile, staging);
            if (oldPackage != null && Files.isRegularFile(oldPackage)) {
                Files.copy(oldPackage, oldPackageBackup, StandardCopyOption.REPLACE_EXISTING);
            }
            if (oldDir != null && Files.exists(oldDir)) {
                move(oldDir, oldDirBackup);
                movedOldDir = true;
            }
            if (Files.exists(targetDir) && !targetDir.equals(oldDir)) {
                move(targetDir, targetDirBackup);
                movedTargetDir = true;
            }
            move(staging, targetDir);
            createdTargetDir = true;
            if (Files.exists(targetPackage) && !isSamePath(targetPackage, oldPackage)) {
                Files.deleteIfExists(targetPackage);
            }
            Files.copy(packageFile, targetPackage, StandardCopyOption.REPLACE_EXISTING);
            createdTargetPackage = true;
            IOException oldPkgDeleteFailure = null;
            if (oldPackage != null && Files.isRegularFile(oldPackage) && !isSamePath(oldPackage, targetPackage)) {
                try {
                    Files.deleteIfExists(oldPackage);
                } catch (IOException deleteFailure) {
                    oldPkgDeleteFailure = deleteFailure;
                    Log.warn("[Install] 旧 .spmod 删除失败（可能被占用）: pluginId=" + mod.id
                            + " jobId=" + jobId
                            + " oldPackage=" + oldPackage.toAbsolutePath().normalize()
                            + " exType=" + deleteFailure.getClass().getName()
                            + " reason=" + deleteFailure.getMessage());
                }
            }
            // Re-verify disk state: check if dual .spmod conflict remains after installation.
            boolean oldPackageStillExists = oldPackage != null
                    && Files.isRegularFile(oldPackage)
                    && !isSamePath(oldPackage, targetPackage);
            boolean newPackageVerified = Files.isRegularFile(targetPackage) && Files.isDirectory(targetDir);
            // If the old .spmod was backed up, the old directory is redundant.
            if (Files.isRegularFile(oldPackageBackup)) {
                deleteRecursively(oldDirBackup);
            }
            if (settings.backupEnabled) {
                backups.write(backup, jobId, mod, mod.version, newVersion, "direct", "complete");
                cleanupBackups();
            } else {
                deleteRecursively(backup);
            }
            if (oldPackageStillExists) {
                Log.warn("[Install] 检测到双包残留冲突，禁止误报 DIRECT 完全成功: pluginId=" + mod.id
                        + " jobId=" + jobId
                        + " oldPackage=" + oldPackage.toAbsolutePath().normalize()
                        + " targetPackage=" + targetPackage.toAbsolutePath().normalize()
                        + " newPackageVerified=" + newPackageVerified);
                if (allowDeferred) {
                    return deferOldPackageCleanup(mod, oldPackage, targetPackage, newVersion, jobId, oldPkgDeleteFailure);
                }
                UpdateError conflictErr = UpdateError.of(
                        "INS-OLD-PACKAGE-LOCKED",
                        "新版本文件已写入，但旧版 .spmod 因被占用无法删除，存在双包冲突: " + oldPackage.getFileName(),
                        "请勿删除新版本文件；关闭 Salt Player 后手动移除旧包 " + oldPackage.toAbsolutePath().normalize() + " 或重启后重试。",
                        oldPkgDeleteFailure);
                return new InstallOutcome(Status.FAILED, conflictErr.userMessage(), conflictErr, targetDir, jobId);
            }
            String message = "已替换 " + mod.displayName() + " 的文件（" + mod.version + " → " + newVersion
                    + "）。如果播放器仍显示旧版本，重启后生效。";
            Log.info(message);
            return new InstallOutcome(Status.DIRECT, message, null, targetDir, jobId);
        } catch (IOException failure) {
            boolean rollbackOk = rollback(mod.id, jobId, backup, staging, oldDir, oldDirBackup, targetDir,
                    targetDirBackup, targetPackage, oldPackage, oldPackageBackup,
                    movedOldDir, movedTargetDir, createdTargetDir, createdTargetPackage);
            if (rollbackOk) {
                if (!settings.backupEnabled) {
                    deleteRecursively(backup);
                }
            } else {
                preserveFailedRollbackBackup(backup, jobId, mod, newVersion, "direct", failure);
            }
            boolean locked = isLocked(failure);
            Log.warn("直接安装失败" + (locked ? "（文件被占用）" : "") + " rollbackOk=" + rollbackOk + ": " + failure);
            if (locked && allowDeferred && rollbackOk) {
                return defer(mod, packageFile, release, newBase, jobId,
                        "文件正在被 Salt Player 占用，已转为关闭后安装。");
            }
            UpdateError error = UpdateError.of(locked ? "INS-LOCKED" : "INS-FAILED",
                    !rollbackOk
                            ? "安装失败且回滚未完全成功，已永久保留恢复备份目录: " + backup.toAbsolutePath().normalize()
                            : (locked ? "插件文件正在被占用，无法直接替换" : "安装失败: " + failure.getMessage()),
                    !rollbackOk
                            ? "请勿删除备份目录 " + backup.toAbsolutePath().normalize() + "，关闭 Salt Player 后手动恢复旧版本。"
                            : (locked ? "关闭 Salt Player 后重试，或允许插件在关闭后自动安装。"
                                    : "检查磁盘空间、文件权限，或查看日志。"), failure);
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        } catch (UpdateError error) {
            boolean rollbackOk = rollback(mod.id, jobId, backup, staging, oldDir, oldDirBackup, targetDir,
                    targetDirBackup, targetPackage, oldPackage, oldPackageBackup,
                    movedOldDir, movedTargetDir, createdTargetDir, createdTargetPackage);
            if (rollbackOk) {
                if (!settings.backupEnabled) {
                    deleteRecursively(backup);
                }
            } else {
                preserveFailedRollbackBackup(backup, jobId, mod, newVersion, "direct", error);
            }
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        } finally {
            deleteRecursively(staging);
        }
    }

    /** Installs a plugin that is not currently present (market install). */
    public InstallOutcome installNew(PackageValidator.PackageInfo info, Path packageFile,
                                     ReleaseInfo release, boolean allowDeferred) {
        try {
            validator.inspectNew(packageFile, release);
        } catch (UpdateError error) {
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }
        String base = (info.id() + "-" + info.version()).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        Path targetDir = paths.pluginsRoot.resolve(base);
        Path targetPackage = paths.pluginsRoot.resolve(base + ".spmod");
        Path staging = paths.pluginsRoot.resolve(".staging-new-" + UUID.randomUUID());
        if (Files.exists(targetDir) || Files.exists(targetPackage)) {
            UpdateError error = UpdateError.of("INS-EXISTS",
                    "插件目录已存在: " + base,
                    "如果这是已安装插件，请先在“已安装模组”里使用更新；或手动删除旧目录后重试。");
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }
        try {
            validator.extract(packageFile, staging);
            move(staging, targetDir);
            Files.copy(packageFile, targetPackage, StandardCopyOption.REPLACE_EXISTING);
            String message = "已安装 " + info.name() + "（" + info.version() + "）。重启 Salt Player 后生效。";
            Log.info(message);
            return new InstallOutcome(Status.DIRECT, message, null, targetDir, "");
        } catch (UpdateError error) {
            deleteRecursively(staging);
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        } catch (IOException failure) {
            deleteRecursively(staging);
            deleteRecursively(targetDir);
            try {
                Files.deleteIfExists(targetPackage);
            } catch (IOException ignored) {
                // Ignore.
            }
            UpdateError error = UpdateError.of("INS-NEW-FAILED",
                    "安装新插件失败: " + failure.getMessage(),
                    "检查磁盘空间、文件权限或日志。", failure);
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }
    }

    public InstallOutcome deferForSelf(ModInfo mod, Path packageFile, ReleaseInfo release,
                                       BiConsumer<Integer, Integer> progress) {
        String newVersion = release == null ? "unknown" : release.displayVersion();
        String newBase = artifactName(mod, newVersion);
        try {
            validator.validate(packageFile, mod, release);
        } catch (UpdateError error) {
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }
        String jobId = System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return defer(mod, packageFile, release, newBase, jobId,
                "自更新已准备，关闭 Salt Player 后安装。", progress);
    }

    private InstallOutcome defer(ModInfo mod, Path packageFile, ReleaseInfo release,
                                 String newBase, String jobId, String reason) {
        return defer(mod, packageFile, release, newBase, jobId, reason, null);
    }

    private InstallOutcome defer(ModInfo mod, Path packageFile, ReleaseInfo release,
                                 String newBase, String jobId, String reason,
                                 BiConsumer<Integer, Integer> progress) {
        try {
            Path jobDir = paths.jobsDir.resolve(jobId);
            Files.createDirectories(jobDir);
            Path pendingFlag = paths.updatesDir.resolve("pending-" + jobId + ".flag");
            Files.writeString(pendingFlag, "installing", StandardCharsets.UTF_8);
            Path stagedPackage = jobDir.resolve("package.spmod");
            Files.copy(packageFile, stagedPackage, StandardCopyOption.REPLACE_EXISTING);
            Path stagedDir = jobDir.resolve("staged");
            validator.extract(packageFile, stagedDir, progress);
            Path jobFile = jobDir.resolve("job.json");
            Path physicalPackage = paths.physicalJobsDir.resolve(jobId).resolve("package.spmod");
            Path physicalJobFile = paths.physicalJobsDir.resolve(jobId).resolve("job.json");
            String oldPackageName = mod.packageFile == null ? "" : mod.packageFile.getFileName().toString();
            String oldDirName = mod.installDir == null ? "" : mod.installDir.getFileName().toString();
            String appCommand = ProcessHandle.current().info().command().orElse("");
            String packageFamily = paths.packageFamilyName();
            String newVersion = release == null ? "unknown" : release.displayVersion();
            String jobJson = Json.write(Json.object(
                    "id", jobId,
                    "pluginId", mod.id,
                    "pluginName", mod.displayName(),
                    "oldVersion", mod.version,
                    "newVersion", newVersion,
                    "sourceDownloadName", packageFile.getFileName().toString(),
                    "pluginsRoot", paths.physicalPluginsRoot.toString(),
                    "backupsDir", paths.physicalBackupsDir.toString(),
                    "oldDirName", oldDirName,
                    "oldPackageName", oldPackageName,
                    "newDirName", newBase,
                    "newPackageName", newBase + ".spmod",
                    "packagePath", physicalPackage.toString(),
                    "stagedDir", paths.physicalJobsDir.resolve(jobId).resolve("staged").toString(),
                    "pid", ProcessHandle.current().pid(),
                    "appCommand", appCommand,
                    "packageFamily", packageFamily,
                    "restart", settings.autoRestart,
                    "backupEnabled", settings.backupEnabled,
                    "createdAt", System.currentTimeMillis()
            ));
            Files.writeString(jobFile, jobJson, StandardCharsets.UTF_8);
            writeInstallScript();
            launchHelper(physicalJobFile);
            String message = reason + " 关闭 Salt Player 后会自动安装"
                    + (settings.autoRestart ? "并重新启动" : "") + "。任务 " + jobId;
            Log.info(message);
            return new InstallOutcome(Status.DEFERRED, message, null, null, jobId);
        } catch (Exception failure) {
            try {
                Files.deleteIfExists(paths.updatesDir.resolve("pending-" + jobId + ".flag"));
            } catch (IOException ignored) {
                // Ignore.
            }
            Log.error("创建延迟安装任务失败", failure);
            UpdateError error = UpdateError.of("INS-DEFER", "无法创建关闭后安装任务: " + failure.getMessage(),
                    "检查插件数据目录权限，或改用“仅下载”后手动导入。", failure);
            return new InstallOutcome(Status.FAILED, error.userMessage(), error, null, "");
        }
    }

    /** Starts a detached helper that waits for this process and relaunches Salt Player. */
    public boolean restartAfterExit() throws IOException {
        Log.info("[UPDATE] event=RESTART_REQUESTED pid=" + ProcessHandle.current().pid()
                + " thread=" + Thread.currentThread().getName() + " ts=" + System.currentTimeMillis());
        if (!RestartGuard.allow(paths.restartHistoryFile)) {
            Log.warn("[UPDATE] event=RESTART_FAILED reason=restart-guard-throttled ts=" + System.currentTimeMillis());
            return false;
        }
        String powerShell = findPowerShell();
        if (powerShell == null) {
            Log.warn("[UPDATE] event=RESTART_FAILED reason=powershell-not-found ts=" + System.currentTimeMillis());
            throw new IOException("找不到 powershell.exe 或 pwsh.exe");
        }
        String family = paths.packageFamilyName();
        String appCommand = ProcessHandle.current().info().command().orElse("");
        String script = RESTART_SCRIPT
                .replace("@@PID@@", Long.toString(ProcessHandle.current().pid()))
                .replace("@@FAMILY@@", psQuote(family))
                .replace("@@APP@@", psQuote(appCommand));
        Path logicalScript = paths.updatesDir.resolve("restart.ps1");
        Path physicalScript = paths.physicalUpdatesDir.resolve("restart.ps1");
        Files.createDirectories(logicalScript.getParent());
        Files.writeString(logicalScript, script, StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder(
                powerShell,
                "-NoProfile",
                "-ExecutionPolicy", "Bypass",
                "-WindowStyle", "Hidden",
                "-File", physicalScript.toString()
        );
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(
                paths.physicalUpdatesDir.resolve("restart-launch.log").toFile()));
        try {
            Process process = builder.start();
            Log.info("[UPDATE] event=RESTART_ACCEPTED helperPid=" + process.pid()
                    + " script=" + physicalScript + " ts=" + System.currentTimeMillis());
            return true;
        } catch (IOException ex) {
            Log.error("[UPDATE] event=RESTART_FAILED reason=process-start-failed msg=" + ex.getMessage(), ex);
            throw ex;
        }
    }

    private static String psQuote(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private void launchHelper(Path jobFile) throws IOException {
        String powerShell = findPowerShell();
        if (powerShell == null) {
            throw new IOException("找不到 powershell.exe 或 pwsh.exe");
        }
        ProcessBuilder builder = new ProcessBuilder(
                powerShell,
                "-NoProfile",
                "-ExecutionPolicy", "Bypass",
                "-WindowStyle", "Hidden",
                "-File", paths.physicalInstallScript.toString(),
                "-JobFile", jobFile.toString()
        );
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(paths.physicalUpdatesDir.resolve("install-launch.log").toFile()));
        Process process = builder.start();
        Log.info("延迟安装助手已启动: pid=" + process.pid() + " script=" + paths.physicalInstallScript);
    }

    private static String findPowerShell() {
        for (String candidate : new String[]{"powershell.exe", "pwsh.exe"}) {
            Process process = null;
            try {
                process = new ProcessBuilder(candidate, "-NoProfile", "-Command", "exit 0")
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
                if (process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0) {
                    return candidate;
                }
                if (process.isAlive()) {
                    Log.warn("探测 " + candidate + " 超时（5s），强制终止探测进程");
                    process.destroyForcibly();
                }
            } catch (Exception ignored) {
                if (process != null && process.isAlive()) {
                    process.destroyForcibly();
                }
            }
        }
        return null;
    }

    private InstallOutcome deferOldPackageCleanup(ModInfo mod, Path oldPackage, Path targetPackage,
                                                  String newVersion, String jobId, Throwable cause) {
        try {
            Path jobDir = paths.jobsDir.resolve(jobId);
            Files.createDirectories(jobDir);
            Path pendingFlag = paths.updatesDir.resolve("pending-" + jobId + ".flag");
            Files.writeString(pendingFlag, "cleanup-old-package", StandardCharsets.UTF_8);
            Path jobFile = jobDir.resolve("job.json");
            Path physicalJobFile = paths.physicalJobsDir.resolve(jobId).resolve("job.json");
            String appCommand = ProcessHandle.current().info().command().orElse("");
            String packageFamily = paths.packageFamilyName();
            String jobJson = Json.write(Json.object(
                    "id", jobId,
                    "mode", "cleanup-old-package",
                    "pluginId", mod.id,
                    "pluginName", mod.displayName(),
                    "oldVersion", mod.version,
                    "newVersion", newVersion,
                    "pluginsRoot", paths.physicalPluginsRoot.toString(),
                    "backupsDir", paths.physicalBackupsDir.toString(),
                    "oldPackageName", oldPackage.getFileName().toString(),
                    "newPackageName", targetPackage.getFileName().toString(),
                    "pid", ProcessHandle.current().pid(),
                    "appCommand", appCommand,
                    "packageFamily", packageFamily,
                    "restart", settings.autoRestart,
                    "backupEnabled", settings.backupEnabled,
                    "createdAt", System.currentTimeMillis()
            ));
            Files.writeString(jobFile, jobJson, StandardCharsets.UTF_8);
            writeInstallScript();
            launchHelper(physicalJobFile);
            String msg = "新版本文件已写入，但旧版 .spmod 被占用，已安排在关闭 Salt Player 后自动清理旧包（任务 " + jobId + "）。";
            Log.info("[Install] " + msg + " pluginId=" + mod.id + " oldPackage=" + oldPackage.toAbsolutePath().normalize());
            return new InstallOutcome(Status.DEFERRED, msg, null, null, jobId);
        } catch (Exception failure) {
            try {
                Files.deleteIfExists(paths.updatesDir.resolve("pending-" + jobId + ".flag"));
            } catch (IOException ignored) {
            }
            Log.error("[Install] 创建旧包延迟清理任务失败: pluginId=" + mod.id + " jobId=" + jobId
                    + " oldPackage=" + oldPackage.toAbsolutePath().normalize(), failure);
            UpdateError err = UpdateError.of("INS-OLD-PACKAGE-LOCKED",
                    "新版本文件已写入，但旧版 .spmod 被占用且无法创建延迟清理任务: " + oldPackage.getFileName(),
                    "请勿删除新版本文件；关闭 Salt Player 后手动移除旧包 " + oldPackage.toAbsolutePath().normalize(),
                    cause != null ? cause : failure);
            return new InstallOutcome(Status.FAILED, err.userMessage(), err, null, "");
        }
    }

    private void preserveFailedRollbackBackup(Path backup, String jobId, ModInfo mod,
                                              String newVersion, String source, Throwable cause) {
        Log.error("[Install] 回滚失败，已强制保留恢复备份目录（不受 backupEnabled 影响）: pluginId="
                + (mod != null ? mod.id : "") + " jobId=" + jobId
                + " backup=" + (backup != null ? backup.toAbsolutePath().normalize() : "null")
                + " exType=" + (cause != null ? cause.getClass().getName() : "none")
                + " reason=" + (cause != null ? cause.getMessage() : ""), cause);
        boolean written = backups.write(backup, jobId, mod, mod != null ? mod.version : "",
                newVersion, source, BackupStore.STATUS_ROLLBACK_FAILED);
        if (!written) {
            Log.error("[Install] 写入 rollback_failed 元数据失败，备份目录仍受缺失/异常元数据保护，禁止自动清理: backup="
                    + (backup != null ? backup.toAbsolutePath().normalize() : "null"), null);
        }
    }

    /**
     * OS-aware safe path equality check (handles Windows case-insensitivity, normalization,
     * and symlinks without throwing when either file does not exist).
     */
    public static boolean isSamePath(Path a, Path b) {
        if (a == null || b == null) {
            return false;
        }
        try {
            Path na = a.toAbsolutePath().normalize();
            Path nb = b.toAbsolutePath().normalize();
            if (Files.exists(na) && Files.exists(nb)) {
                try {
                    return Files.isSameFile(na, nb);
                } catch (IOException ignored) {
                    // Fall through to normalized string comparison.
                }
            }
            boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            return isWindows
                    ? na.toString().equalsIgnoreCase(nb.toString())
                    : na.equals(nb);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean rollback(String pluginId, String jobId, Path backup,
                             Path staging, Path oldDir, Path oldDirBackup, Path targetDir,
                             Path targetDirBackup, Path targetPackage, Path oldPackage,
                             Path oldPackageBackup, boolean movedOldDir, boolean movedTargetDir,
                             boolean createdTargetDir, boolean createdTargetPackage) {
        deleteRecursively(staging);
        boolean allOk = true;
        if (createdTargetDir && targetDir != null && Files.exists(targetDir)) {
            try {
                deleteRecursivelyStrict(targetDir);
            } catch (IOException failure) {
                allOk = false;
                Log.error("[Install] 回滚删除新目录失败: pluginId=" + pluginId + " jobId=" + jobId
                        + " backup=" + backup + " targetDir=" + targetDir
                        + " exType=" + failure.getClass().getName() + " reason=" + failure.getMessage(), failure);
            }
        }
        if (movedOldDir && Files.exists(oldDirBackup) && oldDir != null) {
            try {
                move(oldDirBackup, oldDir);
            } catch (IOException failure) {
                allOk = false;
                Log.error("[Install] 回滚恢复旧目录失败: pluginId=" + pluginId + " jobId=" + jobId
                        + " backup=" + backup + " oldDir=" + oldDir
                        + " exType=" + failure.getClass().getName() + " reason=" + failure.getMessage(), failure);
            }
        }
        if (movedTargetDir && Files.exists(targetDirBackup) && targetDir != null) {
            try {
                move(targetDirBackup, targetDir);
            } catch (IOException failure) {
                allOk = false;
                Log.error("[Install] 回滚恢复目标目录失败: pluginId=" + pluginId + " jobId=" + jobId
                        + " backup=" + backup + " targetDir=" + targetDir
                        + " exType=" + failure.getClass().getName() + " reason=" + failure.getMessage(), failure);
            }
        }
        if (createdTargetPackage && targetPackage != null) {
            try {
                Files.deleteIfExists(targetPackage);
            } catch (IOException failure) {
                allOk = false;
                Log.error("[Install] 回滚删除新包失败: pluginId=" + pluginId + " jobId=" + jobId
                        + " backup=" + backup + " targetPackage=" + targetPackage
                        + " exType=" + failure.getClass().getName() + " reason=" + failure.getMessage(), failure);
            }
        }
        if (oldPackage != null && Files.isRegularFile(oldPackageBackup)) {
            try {
                Files.copy(oldPackageBackup, oldPackage, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                allOk = false;
                Log.error("[Install] 回滚恢复旧包失败: pluginId=" + pluginId + " jobId=" + jobId
                        + " backup=" + backup + " oldPackage=" + oldPackage
                        + " exType=" + failure.getClass().getName() + " reason=" + failure.getMessage(), failure);
            }
        }
        return allOk;
    }

    private static void deleteRecursivelyStrict(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        List<Path> items;
        try (Stream<Path> stream = Files.walk(path)) {
            items = stream.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path item : items) {
            Files.deleteIfExists(item);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailure) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String artifactName(ModInfo mod, String newVersion) {
        String base = mod.dirName == null || mod.dirName.isBlank() ? mod.id : mod.dirName;
        String oldVersion = mod.version == null ? "" : mod.version;
        if (!oldVersion.isBlank()) {
            int index = base.lastIndexOf(oldVersion);
            if (index >= 0) {
                base = base.substring(0, index) + newVersion + base.substring(index + oldVersion.length());
            } else {
                String vOld = "v" + oldVersion;
                index = base.lastIndexOf(vOld);
                if (index >= 0) {
                    base = base.substring(0, index) + "v" + newVersion + base.substring(index + vOld.length());
                } else {
                    base = base + "-" + newVersion;
                }
            }
        } else {
            base = base + "-" + newVersion;
        }
        base = base.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (base.isBlank() || base.equals(".") || base.equals("..")) {
            base = mod.id + "-" + newVersion;
        }
        return base;
    }

    /** Removes completed deferred job folders; pending jobs are never touched. */
    private void cleanupCompletedJobs() {
        if (!Files.isDirectory(paths.jobsDir)) {
            return;
        }
        long now = System.currentTimeMillis();
        try (Stream<Path> stream = Files.list(paths.jobsDir)) {
            for (Path job : stream.filter(Files::isDirectory).toList()) {
                String id = job.getFileName().toString();
                if (Files.exists(paths.updatesDir.resolve("pending-" + id + ".flag"))) {
                    continue;
                }
                try {
                    long age = now - Files.getLastModifiedTime(job).toMillis();
                    if (age < 10L * 60L * 1000L) {
                        continue;
                    }
                    deleteRecursively(job);
                    Log.info("已清理完成的安装任务: " + id);
                } catch (IOException failure) {
                    Log.warn("清理安装任务失败: " + job + " " + failure.getMessage());
                }
            }
        } catch (IOException failure) {
            Log.warn("扫描安装任务失败: " + failure.getMessage());
        }
    }

    public InstallStats jobStats() {
        int entries = 0;
        long bytes = 0;
        try (Stream<Path> stream = Files.list(paths.jobsDir)) {
            for (Path child : stream.toList()) {
                entries++;
                bytes += sizeOf(child);
            }
        } catch (IOException failure) {
            Log.warn("读取安装任务统计失败: " + failure.getMessage());
        }
        return new InstallStats(entries, bytes);
    }

    public record InstallStats(int entries, long bytes) {
    }

    private void cleanupBackups() {
        if (!settings.backupEnabled) {
            clearBackups();
            return;
        }
        try (Stream<Path> stream = Files.list(paths.backupsDir)) {
            List<Path> backups = stream.filter(Files::isDirectory)
                    .filter(p -> !BackupStore.isProtectedBackup(p))
                    .sorted(Comparator.comparingLong(this::lastModified).reversed())
                    .toList();
            for (int i = Math.max(1, settings.maxBackups); i < backups.size(); i++) {
                deleteRecursively(backups.get(i));
            }
        } catch (IOException failure) {
            Log.warn("清理旧备份失败: " + failure);
        }
    }

    public BackupStats backupStats() {
        // Same read-only scanner as the restore window: valid traditional backups plus
        // completed, integrity-verified hot-update guard backups. Cleanup policies are untouched.
        BackupStore.ScanResult scan = backups.scan();
        return new BackupStats(scan.count(), scan.totalBytes(), scan.error());
    }

    public int clearBackups() {
        int removed = 0;
        try (Stream<Path> stream = Files.list(paths.backupsDir)) {
            for (Path child : stream.toList()) {
                if (BackupStore.isProtectedBackup(child)) {
                    if (!dev.saltupdater.host.HotUpdateGuardStore.GUARD_DIR_NAME
                            .equalsIgnoreCase(child.getFileName().toString())) {
                        Log.warn("[Install] 保护异常/回滚失败备份，跳过自动清理: " + child.toAbsolutePath().normalize());
                    }
                    continue;
                }
                deleteRecursively(child);
                removed++;
            }
        } catch (IOException failure) {
            Log.warn("清理全部备份失败: " + failure);
        }
        return removed;
    }

    private long sizeOf(Path path) {
        if (path == null || !Files.exists(path)) {
            return 0;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            return stream.filter(Files::isRegularFile).mapToLong(file -> {
                try {
                    return Files.size(file);
                } catch (IOException failure) {
                    return 0;
                }
            }).sum();
        } catch (IOException failure) {
            return 0;
        }
    }

    private long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException failure) {
            return 0;
        }
    }

    public List<InstallResult> collectResults() {
        List<InstallResult> results = new ArrayList<>();
        try (Stream<Path> stream = Files.list(paths.updatesDir)) {
            List<Path> files = stream
                    .filter(path -> path.getFileName().toString().startsWith("install-result-"))
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .toList();
            for (Path file : files) {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    if (text.startsWith("\uFEFF")) {
                        text = text.substring(1);
                    }
                    Object root = Json.parse(text);
                    String status = Json.string(Json.get(root, "status"), "unknown");
                    results.add(new InstallResult(
                            Json.string(Json.get(root, "jobId"), ""),
                            status,
                            Json.string(Json.get(root, "message"), ""),
                            Json.string(Json.get(root, "pluginName"), ""),
                            Json.string(Json.get(root, "newVersion"), ""),
                            Json.number(Json.get(root, "timestamp"), 0)
                    ));
                    String resultJobId = Json.string(Json.get(root, "jobId"), "");
                    if (!resultJobId.isBlank()) {
                        Files.deleteIfExists(paths.updatesDir.resolve("pending-" + resultJobId + ".flag"));
                    }
                    Files.deleteIfExists(file);
                } catch (Exception failure) {
                    Log.warn("读取安装结果失败: " + file + " " + failure);
                }
            }
        } catch (IOException failure) {
            Log.warn("扫描安装结果失败: " + failure);
        }
        return results;
    }

    private void writeInstallScript() throws IOException {
        String script = INSTALL_SCRIPT;
        if (Files.isRegularFile(paths.installScript)) {
            String existing = Files.readString(paths.installScript, StandardCharsets.UTF_8);
            if (existing.equals(script)) {
                return;
            }
        }
        Files.writeString(paths.installScript, script, StandardCharsets.UTF_8);
    }

    private static boolean isLocked(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof AccessDeniedException) {
                return true;
            }
            if (current instanceof FileSystemException fs) {
                String reason = fs.getReason();
                String message = fs.getMessage();
                if ((reason != null && (reason.contains("另一个程序") || reason.toLowerCase(Locale.ROOT).contains("being used")))
                        || (message != null && (message.contains("另一个程序") || message.toLowerCase(Locale.ROOT).contains("being used")))) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // Ignore.
                }
            });
        } catch (IOException ignored) {
            // Ignore.
        }
    }

    private static final String RESTART_SCRIPT = """
            $pidToWait = @@PID@@
            try { Wait-Process -Id $pidToWait -ErrorAction SilentlyContinue } catch { }
            Start-Sleep -Milliseconds 900
            $started = $false
            $family = '@@FAMILY@@'
            if ($family) {
                try {
                    Start-Process 'explorer.exe' -ArgumentList ('shell:AppsFolder\\' + $family + '!SaltPlayerforWindows')
                    $started = $true
                } catch { }
            }
            if (-not $started -and $family) {
                try {
                    $package = Get-AppxPackage | Where-Object { $_.PackageFamilyName -eq $family } | Select-Object -First 1
                    if ($package) {
                        $manifest = Get-AppxPackageManifest $package
                        $appId = $manifest.Package.Applications.Application.Id | Select-Object -First 1
                        if ($appId) {
                            Start-Process 'explorer.exe' -ArgumentList ('shell:AppsFolder\\' + $family + '!' + $appId)
                            $started = $true
                        }
                    }
                } catch { }
            }
            if (-not $started) {
                $app = '@@APP@@'
                try {
                    if ($app -and (Test-Path -LiteralPath $app)) {
                        Start-Process -FilePath $app
                        $started = $true
                    }
                } catch { }
            }
            if (-not $started -and $family) {
                try {
                    Start-Process 'explorer.exe' -ArgumentList ('shell:AppsFolder\\' + $family + '!App')
                } catch { }
            }
            """;

    private static final String INSTALL_SCRIPT = """
            param([Parameter(Mandatory=$true)][string]$JobFile)
            $ErrorActionPreference = 'Stop'
            $jobDir = Split-Path -Parent $JobFile
            $jobsRoot = Split-Path -Parent $jobDir
            $updatesDir = Split-Path -Parent $jobsRoot
            $logFile = Join-Path $updatesDir 'install.log'
            $job = Get-Content -LiteralPath $JobFile -Raw -Encoding UTF8 | ConvertFrom-Json
            $resultFile = Join-Path $updatesDir ('install-result-' + $job.id + '.json')
            $pendingFile = Join-Path $updatesDir ('pending-' + $job.id + '.flag')
            function Write-Log([string]$Message) {
                $line = '[' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + '] ' + $Message
                Add-Content -LiteralPath $logFile -Value $line -Encoding UTF8
            }
            $utf8 = New-Object System.Text.UTF8Encoding($false)
            function Write-Result([string]$Status, [string]$Message) {
                $data = [ordered]@{
                    jobId = $job.id
                    status = $Status
                    message = $Message
                    pluginName = $job.pluginName
                    newVersion = $job.newVersion
                    timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                }
                [System.IO.File]::WriteAllText($resultFile, ($data | ConvertTo-Json -Compress), $utf8)
            }
            function Safe-Name([string]$Name) {
                return ($Name -and [IO.Path]::GetFileName($Name) -eq $Name -and $Name -ne '.' -and $Name -ne '..')
            }
            $ok = $false
            $newDir = $null
            $oldDir = $null
            $oldPkg = $null
            $newPkg = $null
            $backup = Join-Path $job.backupsDir $job.id
            $oldDirBackup = Join-Path $backup 'old-dir'
            $targetDirBackup = Join-Path $backup 'target-dir'
            $oldPkgBackup = Join-Path $backup 'old.spmod'
            try {
                Write-Log ('job ' + $job.id + ' start; waiting for pid ' + $job.pid)
                $targetPid = [int]$job.pid
                if ($targetPid -gt 0) {
                    $process = Get-Process -Id $targetPid -ErrorAction SilentlyContinue
                    if ($process -and -not $process.WaitForExit(900000)) {
                        throw 'Salt Player did not exit within 15 minutes.'
                    }
                }
                $appName = if ($job.appCommand) { [System.IO.Path]::GetFileNameWithoutExtension($job.appCommand) } else { '' }
                $waitStarted = [DateTime]::UtcNow
                $quietSeconds = 0
                while ($quietSeconds -lt 5) {
                    if ($appName -and (Get-Process -Name $appName -ErrorAction SilentlyContinue)) {
                        $quietSeconds = 0
                    } else {
                        $quietSeconds++
                    }
                    if (([DateTime]::UtcNow - $waitStarted).TotalMinutes -gt 15) {
                        throw 'Salt Player was reopened before installation could start.'
                    }
                    Start-Sleep -Seconds 1
                }
                $lockPath = Join-Path $updatesDir 'install.lock'
                $lockStream = $null
                $lockWait = 0
                while (-not $lockStream) {
                    try {
                        $lockStream = [System.IO.File]::Open($lockPath,
                            [System.IO.FileMode]::OpenOrCreate,
                            [System.IO.FileAccess]::ReadWrite,
                            [System.IO.FileShare]::None)
                    } catch {
                        Start-Sleep -Milliseconds 400
                        $lockWait += 400
                        if ($lockWait -gt 900000) {
                            throw 'another install task is still running'
                        }
                    }
                }
                if ($job.mode -eq 'cleanup-old-package') {
                    $root = $job.pluginsRoot
                    if (-not (Test-Path -LiteralPath $root)) { throw ('plugins root missing: ' + $root) }
                    if (-not (Safe-Name $job.oldPackageName)) { throw 'invalid old package name' }
                    if (-not (Safe-Name $job.newPackageName)) { throw 'invalid new package name' }
                    $oldPkg = Join-Path $root $job.oldPackageName
                    $newPkg = Join-Path $root $job.newPackageName
                    if ((Test-Path -LiteralPath $newPkg) -and ($oldPkg -ne $newPkg) -and (Test-Path -LiteralPath $oldPkg)) {
                        Remove-Item -LiteralPath $oldPkg -Force
                        Write-Log ('cleaned locked old package: ' + $oldPkg)
                    }
                    $ok = $true
                    Write-Result 'ok' ('Cleaned old package for ' + $job.pluginName)
                    Remove-Item -LiteralPath $pendingFile -Force -ErrorAction SilentlyContinue
                    Remove-Item -LiteralPath $jobDir -Recurse -Force -ErrorAction SilentlyContinue
                    Write-Log ('job ' + $job.id + ' cleanup-old-package ok')
                } else {
                if (-not (Safe-Name $job.newDirName)) { throw 'invalid new directory name' }
                if ($job.oldDirName -and -not (Safe-Name $job.oldDirName)) { throw 'invalid old directory name' }
                $root = $job.pluginsRoot
                if (-not (Test-Path -LiteralPath $root)) { throw ('plugins root missing: ' + $root) }
                if (-not (Test-Path -LiteralPath $job.packagePath)) { throw ('staged package missing: ' + $job.packagePath) }
                $newDir = Join-Path $root $job.newDirName
                $newPkg = Join-Path $root $job.newPackageName
                $oldDir = if ($job.oldDirName) { Join-Path $root $job.oldDirName } else { $null }
                $oldPkg = if ($job.oldPackageName) { Join-Path $root $job.oldPackageName } else { $null }
                New-Item -ItemType Directory -Force -Path $backup | Out-Null
                if ($oldPkg -and (Test-Path -LiteralPath $oldPkg)) {
                    Copy-Item -LiteralPath $oldPkg -Destination $oldPkgBackup -Force
                }
                if ($oldDir -and (Test-Path -LiteralPath $oldDir)) {
                    Move-Item -LiteralPath $oldDir -Destination $oldDirBackup -Force
                }
                if (Test-Path -LiteralPath $newDir) {
                    Move-Item -LiteralPath $newDir -Destination $targetDirBackup -Force
                }
                if ($job.stagedDir -and (Test-Path -LiteralPath $job.stagedDir)) {
                    Move-Item -LiteralPath $job.stagedDir -Destination $newDir -Force
                } else {
                    Add-Type -AssemblyName System.IO.Compression.FileSystem
                    [System.IO.Compression.ZipFile]::ExtractToDirectory($job.packagePath, $newDir)
                }
                Copy-Item -LiteralPath $job.packagePath -Destination $newPkg -Force
                if ($oldPkg -and $oldPkg -ne $newPkg -and (Test-Path -LiteralPath $oldPkg)) {
                    Remove-Item -LiteralPath $oldPkg -Force
                }
                if (Test-Path -LiteralPath $oldPkgBackup) {
                    Remove-Item -LiteralPath $oldDirBackup -Recurse -Force -ErrorAction SilentlyContinue
                }
                $ok = $true
                if ($job.sourceDownloadName) {
                    try {
                        $downloadPath = Join-Path (Join-Path $updatesDir 'downloads') $job.sourceDownloadName
                        if (Test-Path -LiteralPath $downloadPath) {
                            Remove-Item -LiteralPath $downloadPath -Force
                            Write-Log ('removed download after successful install: ' + $downloadPath)
                        }
                    } catch {
                        Write-Log ('could not remove download: ' + $_.Exception.Message)
                    }
                }
                if ($job.backupEnabled) {
                    try {
                        $backupMeta = Join-Path $backup 'backup.json'
                        $backupMetaTmp = Join-Path $backup '.backup.json.tmp'
                        $backupJson = [ordered]@{
                            schema = 1
                            jobId = $job.id
                            pluginId = $job.pluginId
                            pluginName = $job.pluginName
                            oldVersion = $job.oldVersion
                            newVersion = $job.newVersion
                            createdAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                            source = 'deferred'
                            status = 'complete'
                            package = 'old.spmod'
                            packagePresent = (Test-Path -LiteralPath $oldPkgBackup)
                        } | ConvertTo-Json -Compress
                        [System.IO.File]::WriteAllText($backupMetaTmp, $backupJson, $utf8)
                        Move-Item -LiteralPath $backupMetaTmp -Destination $backupMeta -Force
                    } catch {
                        Remove-Item -LiteralPath (Join-Path $backup '.backup.json.tmp') -Force -ErrorAction SilentlyContinue
                        Write-Log ('could not write backup metadata: ' + $_.Exception.Message)
                    }
                }
                Write-Result 'ok' ('Updated ' + $job.pluginName + ' to ' + $job.newVersion)
                Remove-Item -LiteralPath $pendingFile -Force -ErrorAction SilentlyContinue
                Remove-Item -LiteralPath $jobDir -Recurse -Force -ErrorAction SilentlyContinue
                if (-not $job.backupEnabled) {
                    Remove-Item -LiteralPath $backup -Recurse -Force -ErrorAction SilentlyContinue
                }
                Write-Log ('job ' + $job.id + ' ok')
                }
            } catch {
                $message = $_.Exception.Message
                $rollbackOk = $true
                Write-Log ('job ' + $job.id + ' failed: ' + $message)
                try {
                    if ($newDir -and (Test-Path -LiteralPath $newDir) -and -not (Test-Path -LiteralPath $targetDirBackup)) {
                        Remove-Item -LiteralPath $newDir -Recurse -Force
                    }
                } catch {
                    $rollbackOk = $false
                    Write-Log ('rollback remove newDir failed: ' + $_.Exception.Message)
                }
                try {
                    if (Test-Path -LiteralPath $oldDirBackup) {
                        Move-Item -LiteralPath $oldDirBackup -Destination $oldDir -Force
                    }
                } catch {
                    $rollbackOk = $false
                    Write-Log ('rollback restore oldDir failed: ' + $_.Exception.Message)
                }
                try {
                    if (Test-Path -LiteralPath $targetDirBackup) {
                        Move-Item -LiteralPath $targetDirBackup -Destination $newDir -Force
                    }
                } catch {
                    $rollbackOk = $false
                    Write-Log ('rollback restore targetDir failed: ' + $_.Exception.Message)
                }
                try {
                    if ($newPkg -and (Test-Path -LiteralPath $newPkg) -and $newPkg -ne $oldPkg) {
                        Remove-Item -LiteralPath $newPkg -Force
                    }
                } catch {
                    $rollbackOk = $false
                    Write-Log ('rollback remove newPkg failed: ' + $_.Exception.Message)
                }
                try {
                    if ($oldPkgBackup -and (Test-Path -LiteralPath $oldPkgBackup) -and $oldPkg) {
                        Copy-Item -LiteralPath $oldPkgBackup -Destination $oldPkg -Force
                    }
                } catch {
                    $rollbackOk = $false
                    Write-Log ('rollback restore oldPkg failed: ' + $_.Exception.Message)
                }
                if ($rollbackOk -and -not $job.backupEnabled) {
                    Remove-Item -LiteralPath $backup -Recurse -Force -ErrorAction SilentlyContinue
                } elseif (-not $rollbackOk -and (Test-Path -LiteralPath $backup)) {
                    try {
                        $backupMeta = Join-Path $backup 'backup.json'
                        $backupMetaTmp = Join-Path $backup '.backup.json.tmp'
                        $backupJson = [ordered]@{
                            schema = 1
                            jobId = $job.id
                            pluginId = $job.pluginId
                            pluginName = $job.pluginName
                            oldVersion = $job.oldVersion
                            newVersion = $job.newVersion
                            createdAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                            source = 'deferred'
                            status = 'rollback_failed'
                            package = 'old.spmod'
                            packagePresent = (Test-Path -LiteralPath $oldPkgBackup)
                        } | ConvertTo-Json -Compress
                        [System.IO.File]::WriteAllText($backupMetaTmp, $backupJson, $utf8)
                        Move-Item -LiteralPath $backupMetaTmp -Destination $backupMeta -Force
                        Write-Log ('preserved rollback_failed backup: ' + $backup)
                    } catch {
                        Remove-Item -LiteralPath (Join-Path $backup '.backup.json.tmp') -Force -ErrorAction SilentlyContinue
                        Write-Log ('could not write rollback_failed metadata (backup still preserved): ' + $_.Exception.Message)
                    }
                }
                Write-Result 'error' $message
                Remove-Item -LiteralPath $pendingFile -Force -ErrorAction SilentlyContinue
                if ($rollbackOk) {
                    Remove-Item -LiteralPath $jobDir -Recurse -Force -ErrorAction SilentlyContinue
                }
            }
            $pendingLeft = @(Get-ChildItem -LiteralPath $updatesDir -Filter 'pending-*.flag' -File -ErrorAction SilentlyContinue).Count
            if ($lockStream) {
                $lockStream.Dispose()
            }
            if ($ok -and $job.restart -and $pendingLeft -eq 0) {
                $restartHistory = Join-Path $updatesDir 'restart-history.txt'
                $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
                $recent = @()
                if (Test-Path -LiteralPath $restartHistory) {
                    $recent = @(Get-Content -LiteralPath $restartHistory -ErrorAction SilentlyContinue |
                        ForEach-Object { try { [long]$_ } catch { 0 } } |
                        Where-Object { $now - $_ -ge 0 -and $now - $_ -lt 600 })
                }
                if ($recent.Count -ge 2) {
                    Write-Log ('automatic restart suppressed to avoid host safe mode; recent=' + $recent.Count)
                } else {
                Add-Content -LiteralPath $restartHistory -Value $now -Encoding ASCII
                Start-Sleep -Seconds 1
                $started = $false
                if ($job.packageFamily) {
                    try {
                        Start-Process 'explorer.exe' -ArgumentList ('shell:AppsFolder\\' + $job.packageFamily + '!SaltPlayerforWindows')
                        $started = $true
                    } catch {
                        Write-Log ('restart known app id failed: ' + $_.Exception.Message)
                    }
                }
                if (-not $started -and $job.packageFamily) {
                    try {
                        $package = Get-AppxPackage | Where-Object { $_.PackageFamilyName -eq $job.packageFamily } | Select-Object -First 1
                        if ($package) {
                            $manifest = Get-AppxPackageManifest $package
                            $appId = $manifest.Package.Applications.Application.Id | Select-Object -First 1
                            if ($appId) {
                                Start-Process 'explorer.exe' -ArgumentList ('shell:AppsFolder\\' + $job.packageFamily + '!' + $appId)
                                $started = $true
                            }
                        }
                    } catch {
                        Write-Log ('restart package failed: ' + $_.Exception.Message)
                    }
                }
                if (-not $started -and $job.appCommand -and (Test-Path -LiteralPath $job.appCommand)) {
                    try {
                        Start-Process -FilePath $job.appCommand
                        $started = $true
                    } catch {
                        Write-Log ('restart appCommand failed: ' + $_.Exception.Message)
                    }
                }
                if (-not $started) {
                    Write-Log 'restart skipped; please start Salt Player manually'
                }
                }
            }
            """;
}
