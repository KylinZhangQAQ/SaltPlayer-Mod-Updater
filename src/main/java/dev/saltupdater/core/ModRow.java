package dev.saltupdater.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Mutable UI/service state for one installed mod with an atomic snapshot boundary. */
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

    /** Explicit origin of the most recent status update on a {@link ModRow}. */
    public enum ActivitySource {
        NONE,
        CHECK,
        DOWNLOAD,
        INSTALL
    }

    /**
     * Immutable, cross-thread consistent point-in-time snapshot of all mutable
     * {@link ModRow} fields. Published atomically via {@link AtomicReference}
     * so UI readers never observe torn cross-field state (fixes R311-01).
     */
    public record StateSnapshot(
            Status status,
            String message,
            String repoUrl,
            RepoStore.GitHubRepo repo,
            ReleaseInfo release,
            AssetInfo asset,
            Path downloaded,
            UpdateError error,
            int percent,
            long done,
            long total,
            double bytesPerSecond,
            String installedVersion,
            long checkedAt,
            boolean ignored,
            long revision
    ) {
        public boolean hasUpdate() {
            return status == Status.UPDATE_AVAILABLE
                    || status == Status.DOWNLOADING
                    || status == Status.DOWNLOADED;
        }

        public String latestVersion() {
            return release == null ? "" : release.displayVersion();
        }

        public String checkedAtText() {
            if (checkedAt <= 0) {
                return "尚未检查";
            }
            return java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")
                    .withZone(java.time.ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(checkedAt));
        }

        boolean matchesFields(ModRow row) {
            Status st = row.status != null ? row.status : Status.UNKNOWN;
            String msg = row.message != null ? row.message : "";
            String rUrl = row.repoUrl != null ? row.repoUrl : "";
            String instVer = row.installedVersion != null ? row.installedVersion : "";
            return status == st
                    && Objects.equals(message, msg)
                    && Objects.equals(repoUrl, rUrl)
                    && repo == row.repo
                    && release == row.release
                    && asset == row.asset
                    && Objects.equals(downloaded, row.downloaded)
                    && error == row.error
                    && percent == row.percent
                    && done == row.done
                    && total == row.total
                    && Double.compare(bytesPerSecond, row.bytesPerSecond) == 0
                    && Objects.equals(installedVersion, instVer)
                    && checkedAt == row.checkedAt
                    && ignored == row.ignored;
        }
    }

    private final Object stateLock = new Object();
    private final AtomicReference<StateSnapshot> publishedSnapshot;
    private long revisionCounter = 0L;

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
    public volatile ActivitySource lastActivity = ActivitySource.NONE;

    public ModRow(ModInfo mod) {
        this.mod = mod;
        this.publishedSnapshot = new AtomicReference<>(captureLocked(0L));
    }

    /**
     * Atomically applies an in-memory state mutation under per-row {@code stateLock}
     * and publishes an immutable {@link StateSnapshot} via {@link AtomicReference}.
     * Callers MUST NOT perform network or file I/O inside {@code mutator}.
     */
    public StateSnapshot mutate(Consumer<ModRow> mutator) {
        Objects.requireNonNull(mutator, "mutator");
        synchronized (stateLock) {
            mutator.accept(this);
            StateSnapshot snap = captureLocked(++revisionCounter);
            publishedSnapshot.set(snap);
            return snap;
        }
    }

    /** Captures current fields under per-row {@code stateLock} and atomically publishes them. */
    public StateSnapshot publishSnapshot() {
        synchronized (stateLock) {
            StateSnapshot prev = publishedSnapshot.get();
            if (prev != null && prev.matchesFields(this)) {
                return prev;
            }
            StateSnapshot snap = captureLocked(++revisionCounter);
            publishedSnapshot.set(snap);
            return snap;
        }
    }

    /** Lock-free read of the latest atomically published snapshot. */
    public StateSnapshot snapshot() {
        return publishedSnapshot.get();
    }

    /**
     * Returns the latest atomic snapshot, reconciling legacy direct-field writes
     * (e.g. Swing UI or unit tests that write public fields without {@link #mutate}).
     */
    public StateSnapshot liveSnapshot() {
        StateSnapshot current = publishedSnapshot.get();
        if (current != null && current.matchesFields(this)) {
            return current;
        }
        return publishSnapshot();
    }

    private StateSnapshot captureLocked(long rev) {
        return new StateSnapshot(
                status != null ? status : Status.UNKNOWN,
                message != null ? message : "",
                repoUrl != null ? repoUrl : "",
                repo,
                release,
                asset,
                downloaded,
                error,
                percent,
                done,
                total,
                bytesPerSecond,
                installedVersion != null ? installedVersion : "",
                checkedAt,
                ignored,
                rev
        );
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
