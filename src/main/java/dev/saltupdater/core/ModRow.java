package dev.saltupdater.core;

import java.nio.file.Path;
import java.time.Instant;

/** Mutable UI/service state for one installed mod. */
public final class ModRow {
    public enum Status {
        UNKNOWN("未检查", 0),
        NO_REPO("未设置仓库", 1),
        CHECKING("检查中", 2),
        UP_TO_DATE("已是最新", 3),
        UPDATE_AVAILABLE("可更新", 4),
        DOWNLOADING("下载中", 5),
        DOWNLOADED("等待安装", 6),
        INSTALLING("安装中", 7),
        INSTALLED("已安装", 8),
        DEFERRED("已排队", 9),
        CANCELLED("已取消", 10),
        ERROR("失败", 11);

        public final String label;
        public final int order;

        Status(String label, int order) {
            this.label = label;
            this.order = order;
        }
    }

    public final ModInfo mod;
    public Status status = Status.UNKNOWN;
    public String message = "尚未检查更新";
    public String repoUrl = "";
    public RepoStore.GitHubRepo repo;
    public ReleaseInfo release;
    public AssetInfo asset;
    public Path downloaded;
    public UpdateError error;
    public int percent = -1;
    public long done;
    public long total;
    public double bytesPerSecond;
    public String installedVersion = "";
    public long checkedAt;
    public boolean ignored;

    public ModRow(ModInfo mod) {
        this.mod = mod;
    }

    public boolean hasUpdate() {
        return status == Status.UPDATE_AVAILABLE
                || status == Status.DOWNLOADING
                || status == Status.DOWNLOADED;
    }

    public boolean canDownload() {
        return status == Status.UPDATE_AVAILABLE || status == Status.CANCELLED;
    }

    public boolean canInstall() {
        return status == Status.DOWNLOADED && downloaded != null;
    }

    public String latestVersion() {
        return release == null ? "" : release.displayVersion();
    }

    public String versionPair() {
        return mod.version + "  →  " + (release == null ? "?" : release.displayVersion());
    }

    public String checkedAtText() {
        if (checkedAt <= 0) {
            return "尚未检查";
        }
        return java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")
                .withZone(java.time.ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(checkedAt));
    }

    public void resetForCheck() {
        error = null;
        release = null;
        asset = null;
        downloaded = null;
        percent = -1;
        done = 0;
        total = 0;
        bytesPerSecond = 0;
        ignored = false;
        status = Status.UNKNOWN;
        message = "准备检查";
    }
}
