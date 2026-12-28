package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable, UI-agnostic snapshot of one installed plugin row for the
 * Compose Installed List window, derived atomically from {@link ModRow#liveSnapshot()}
 * and enriched with live {@link DownloadTaskSnapshot} progress.
 */
public final class InstalledItemSnapshot {
    public final String pluginId;
    public final String displayName;
    public final String provider;
    public final String description;
    public final String installedVersion;
    public final String latestVersion;
    public final String checkedAtText;
    public final String avatarUrl;
    public final String avatarInitial;
    public final ModRow.Status status;
    public final String statusLabel;
    public final String message;
    public final boolean enabled;
    public final boolean ignored;
    public final boolean hasUpdate;
    public final int downloadPercent;
    public final boolean downloading;
    public final String errorText;
    public final long checkedAtMs;

    public InstalledItemSnapshot(
            String pluginId,
            String displayName,
            String provider,
            String description,
            String installedVersion,
            String latestVersion,
            String checkedAtText,
            String avatarUrl,
            String avatarInitial,
            ModRow.Status status,
            String statusLabel,
            String message,
            boolean enabled,
            boolean ignored,
            boolean hasUpdate,
            int downloadPercent,
            boolean downloading,
            String errorText,
            long checkedAtMs) {
        this.pluginId = safe(pluginId);
        this.displayName = safe(displayName);
        this.provider = safe(provider);
        this.description = safe(description);
        this.installedVersion = safe(installedVersion);
        this.latestVersion = safe(latestVersion);
        this.checkedAtText = safe(checkedAtText);
        this.avatarUrl = safe(avatarUrl);
        this.avatarInitial = safe(avatarInitial);
        this.status = status != null ? status : ModRow.Status.UNKNOWN;
        this.statusLabel = safe(statusLabel);
        this.message = safe(message);
        this.enabled = enabled;
        this.ignored = ignored;
        this.hasUpdate = hasUpdate;
        this.downloadPercent = downloadPercent;
        this.downloading = downloading;
        this.errorText = safe(errorText);
        this.checkedAtMs = checkedAtMs;
    }

    public static InstalledItemSnapshot fromModRow(ModRow row, DownloadTaskSnapshot syncedDownload) {
        ModRow.StateSnapshot snap = row.liveSnapshot();
        String id = safe(row.mod.id);
        String name = safe(row.mod.displayName());
        if (name.isEmpty()) name = id;
        String provider = safe(row.mod.provider).isEmpty() ? "未知作者" : safe(row.mod.provider);
        String repo = snap.repoUrl().isBlank() ? safe(row.mod.repoCandidate()) : snap.repoUrl();
        String owner = PluginDetailSnapshot.githubOwner(repo);
        String avatarUrl = owner != null ? "https://avatars.githubusercontent.com/" + owner : "";
        String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.ROOT);

        ModRow.Status st = syncedDownload != null && syncedDownload.status() != null
                ? syncedDownload.status() : snap.status();
        boolean dlActive = st == ModRow.Status.DOWNLOADING;
        int pct = syncedDownload != null && syncedDownload.percent() >= 0
                ? syncedDownload.percent() : snap.percent();
        String msg = syncedDownload != null && !syncedDownload.metaText().isBlank()
                ? syncedDownload.metaText() : snap.message();
        String err = syncedDownload != null && !syncedDownload.errorText().isBlank()
                ? syncedDownload.errorText()
                : (snap.error() != null ? DownloadTaskSnapshot.formatError(snap.error()) : "");

        return new InstalledItemSnapshot(
                id, name, provider, safe(row.mod.description),
                safe(row.mod.version), snap.latestVersion(), snap.checkedAtText(),
                avatarUrl, initial, st, st.label, msg,
                row.mod.enabled, snap.ignored(), snap.hasUpdate(),
                pct, dlActive, err, snap.checkedAt()
        );
    }

    public boolean sameContent(InstalledItemSnapshot other) {
        if (this == other) return true;
        if (other == null) return false;
        return enabled == other.enabled
                && ignored == other.ignored
                && hasUpdate == other.hasUpdate
                && downloading == other.downloading
                && downloadPercent == other.downloadPercent
                && status == other.status
                && checkedAtMs == other.checkedAtMs
                && Objects.equals(pluginId, other.pluginId)
                && Objects.equals(displayName, other.displayName)
                && Objects.equals(provider, other.provider)
                && Objects.equals(installedVersion, other.installedVersion)
                && Objects.equals(latestVersion, other.latestVersion)
                && Objects.equals(message, other.message)
                && Objects.equals(errorText, other.errorText);
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }
}
