package dev.saltupdater.ui;

import dev.saltupdater.core.DownloadSpeedTracker;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UpdateError;

/**
 * Immutable, UI-framework-agnostic snapshot of one download task adapted from
 * mutable {@link ModRow}. Contains zero Swing, AWT, or Compose references.
 *
 * <p>Thread safety is established by {@link DownloadManagerController}'s
 * synchronized snapshot lock and generation tracking rather than relying on
 * bare reads of non-volatile {@link ModRow} fields.</p>
 */
public record DownloadTaskSnapshot(
        String taskId,
        long generation,
        String displayName,
        String version,
        ModRow.Status status,
        String statusLabel,
        int percent,
        boolean indeterminate,
        long doneBytes,
        long totalBytes,
        double bytesPerSecond,
        String metaText,
        String errorText,
        boolean canCancel,
        boolean canRemove,
        boolean cancelling,
        long startedAt,
        long updatedAt,
        String pluginId,
        PermissionAuthState permissionState,
        String permissionDetail) {

    /**
     * Explicit lifecycle state for host permission confirmation after a plugin
     * has been downloaded and hot-imported into Salt Player.
     */
    public enum PermissionAuthState {
        NONE,
        WAITING_PERMISSION,
        AUTHORIZING,
        AUTHORIZED,
        STARTED,
        FAILED
    }

    /** Backward-compatible 18-arg constructor for existing callers and tests. */
    public DownloadTaskSnapshot(
            String taskId,
            long generation,
            String displayName,
            String version,
            ModRow.Status status,
            String statusLabel,
            int percent,
            boolean indeterminate,
            long doneBytes,
            long totalBytes,
            double bytesPerSecond,
            String metaText,
            String errorText,
            boolean canCancel,
            boolean canRemove,
            boolean cancelling,
            long startedAt,
            long updatedAt) {
        this(taskId, generation, displayName, version, status, statusLabel, percent, indeterminate,
                doneBytes, totalBytes, bytesPerSecond, metaText, errorText, canCancel, canRemove,
                cancelling, startedAt, updatedAt, "", PermissionAuthState.NONE, "");
    }

    public boolean canAuthorize() {
        PermissionAuthState ps = permissionState != null ? permissionState : PermissionAuthState.NONE;
        return ps == PermissionAuthState.WAITING_PERMISSION
                || ps == PermissionAuthState.AUTHORIZING
                || ps == PermissionAuthState.FAILED;
    }

    public boolean isWaitingPermission() {
        PermissionAuthState ps = permissionState != null ? permissionState : PermissionAuthState.NONE;
        return ps == PermissionAuthState.WAITING_PERMISSION
                || ps == PermissionAuthState.AUTHORIZING
                || ps == PermissionAuthState.AUTHORIZED;
    }

    public DownloadTaskSnapshot withPermissionState(
            String realPluginId,
            PermissionAuthState nextPermState,
            String nextPermDetail,
            String overrideStatusLabel,
            String overrideMetaText) {
        PermissionAuthState safeState = nextPermState != null ? nextPermState : PermissionAuthState.NONE;
        String safePid = (realPluginId != null && !realPluginId.isBlank()) ? realPluginId : this.pluginId;
        String safeDetail = nextPermDetail != null ? nextPermDetail : "";
        String effLabel = (overrideStatusLabel != null && !overrideStatusLabel.isBlank())
                ? overrideStatusLabel : this.statusLabel;
        String effMeta = (overrideMetaText != null && !overrideMetaText.isBlank())
                ? overrideMetaText : this.metaText;
        int effPct = (safeState != PermissionAuthState.NONE && this.percent < 0) ? 100 : this.percent;
        return new DownloadTaskSnapshot(
                taskId, generation, displayName, version, status, effLabel,
                effPct, false, doneBytes, totalBytes, 0.0, effMeta, errorText,
                false, true, false, startedAt, System.currentTimeMillis(),
                safePid, safeState, safeDetail
        );
    }

    public boolean isActive() {
        return status == ModRow.Status.DOWNLOADING || status == ModRow.Status.INSTALLING;
    }

    public boolean isTerminal() {
        return isTerminalStatus(status);
    }

    public boolean isFailed() {
        return status == ModRow.Status.ERROR || (errorText != null && !errorText.isEmpty());
    }

    public boolean isSuccess() {
        return status == ModRow.Status.INSTALLED
                || status == ModRow.Status.UP_TO_DATE
                || status == ModRow.Status.DOWNLOADED;
    }

    /**
     * Human-readable per-task speed string while actively downloading
     * (e.g. "2.3 MB/s", "0 B/s", or "计算中..."). Always empty when not
     * actively downloading or when cancelling.
     */
    public String speedText() {
        if (status != ModRow.Status.DOWNLOADING || cancelling) {
            return "";
        }
        if (bytesPerSecond < 0.0) {
            return doneBytes > 0L || totalBytes > 0L ? "计算中..." : "";
        }
        return DownloadSpeedTracker.formatSpeed(bytesPerSecond);
    }

    /**
     * Checks whether a status represents a terminal outcome for a download
     * attempt (late progress callbacks cannot regress from these states).
     */
    public static boolean isTerminalStatus(ModRow.Status status) {
        if (status == null) {
            return false;
        }
        return switch (status) {
            case DOWNLOADED, INSTALLED, UP_TO_DATE, CANCELLED, ERROR, DEFERRED -> true;
            default -> false;
        };
    }

    /**
     * Builds an immutable snapshot from a mutable {@link ModRow}.
     * Callers must invoke this inside {@link DownloadManagerController}'s
     * synchronization boundary.
     */
    public static DownloadTaskSnapshot fromModRow(
            ModRow row,
            long generation,
            String detailOverride,
            long startedAt,
            boolean cancelling,
            long nowMillis) {
        return fromModRow(row, generation, detailOverride, startedAt, cancelling, nowMillis,
                false, -1.0, false);
    }

    public static DownloadTaskSnapshot fromModRow(
            ModRow row,
            long generation,
            String detailOverride,
            long startedAt,
            boolean cancelling,
            long nowMillis,
            boolean useTrackedSpeed,
            double trackedBytesPerSecond,
            boolean speedReady) {
        if (row == null) {
            return new DownloadTaskSnapshot(
                    "unknown", generation, "未知插件", "", ModRow.Status.UNKNOWN,
                    ModRow.Status.UNKNOWN.label, -1, false, 0L, 0L, 0.0,
                    "", "", false, true, false, startedAt, nowMillis);
        }
        ModRow.StateSnapshot snap = row.liveSnapshot();
        String id = (row.mod != null && row.mod.id != null && !row.mod.id.isBlank())
                ? row.mod.id
                : "unknown-" + System.identityHashCode(row);
        String name = (row.mod != null && row.mod.displayName() != null && !row.mod.displayName().isBlank())
                ? row.mod.displayName()
                : id;
        String version = (row.mod != null && row.mod.version != null) ? row.mod.version : "";
        ModRow.Status st = snap.status() != null ? snap.status() : ModRow.Status.UNKNOWN;

        int rawPct = snap.percent();
        int pct;
        if (rawPct >= 0) {
            pct = Math.min(100, rawPct);
        } else if (st == ModRow.Status.INSTALLED || st == ModRow.Status.DOWNLOADED) {
            pct = 100;
        } else {
            pct = -1;
        }
        boolean indet = (st == ModRow.Status.DOWNLOADING && pct < 0);
        long safeDone = Math.max(0L, snap.done());
        long safeTotal = Math.max(0L, snap.total());

        double effectiveSpeed;
        boolean effectiveSpeedReady;
        if (st != ModRow.Status.DOWNLOADING || cancelling) {
            effectiveSpeed = 0.0;
            effectiveSpeedReady = false;
        } else if (useTrackedSpeed) {
            effectiveSpeed = trackedBytesPerSecond;
            effectiveSpeedReady = speedReady && trackedBytesPerSecond >= 0.0;
        } else if (snap.bytesPerSecond() > 0.0) {
            effectiveSpeed = snap.bytesPerSecond();
            effectiveSpeedReady = true;
        } else {
            effectiveSpeed = -1.0;
            effectiveSpeedReady = false;
        }

        String meta;
        if (cancelling && st == ModRow.Status.DOWNLOADING) {
            meta = "正在取消...";
        } else if (st == ModRow.Status.DOWNLOADING) {
            boolean isQueueOrPrep = safeDone == 0L && detailOverride != null
                    && (detailOverride.contains("排队") || detailOverride.contains("准备"));
            if (isQueueOrPrep) {
                meta = detailOverride;
            } else if (safeDone > 0L || safeTotal > 0L || effectiveSpeedReady) {
                meta = DownloadSpeedTracker.formatProgressDetail(
                        safeDone, safeTotal, effectiveSpeed, effectiveSpeedReady);
            } else if (detailOverride != null && !detailOverride.isBlank()) {
                meta = detailOverride;
            } else if (snap.message() != null && !snap.message().isBlank()) {
                meta = snap.message();
            } else {
                meta = "正在连接...";
            }
        } else if (snap.message() != null && !snap.message().isBlank()) {
            meta = snap.message();
        } else if (detailOverride != null && !detailOverride.isBlank()) {
            meta = detailOverride;
        } else {
            meta = "";
        }

        String errText = formatError(snap.error());
        boolean canCancel = (st == ModRow.Status.DOWNLOADING);
        boolean canRemove = !canCancel;

        return new DownloadTaskSnapshot(
                id,
                generation,
                name,
                version,
                st,
                st.label,
                pct,
                indet,
                safeDone,
                safeTotal,
                effectiveSpeed,
                meta,
                errText,
                canCancel,
                canRemove,
                cancelling && canCancel,
                startedAt,
                nowMillis);
    }

    public static String formatError(UpdateError error) {
        if (error == null) {
            return "";
        }
        String code = error.code() == null ? "UNKNOWN" : error.code();
        String msg = error.userMessage() == null ? "" : error.userMessage();
        return "错误码 " + code
                + (error.httpStatus() > 0 ? " | HTTP " + error.httpStatus() : "")
                + " | " + msg;
    }

    /** Compares all user-visible fields ignoring wall-clock updatedAt. */
    public boolean sameContent(DownloadTaskSnapshot other) {
        if (other == null) {
            return false;
        }
        return generation == other.generation
                && percent == other.percent
                && indeterminate == other.indeterminate
                && doneBytes == other.doneBytes
                && totalBytes == other.totalBytes
                && Double.compare(bytesPerSecond, other.bytesPerSecond) == 0
                && canCancel == other.canCancel
                && canRemove == other.canRemove
                && cancelling == other.cancelling
                && startedAt == other.startedAt
                && status == other.status
                && permissionState == other.permissionState
                && java.util.Objects.equals(statusLabel, other.statusLabel)
                && java.util.Objects.equals(pluginId, other.pluginId)
                && java.util.Objects.equals(permissionDetail, other.permissionDetail)
                && taskId.equals(other.taskId)
                && displayName.equals(other.displayName)
                && version.equals(other.version)
                && metaText.equals(other.metaText)
                && errorText.equals(other.errorText);
    }
}
