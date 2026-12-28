package dev.saltupdater.ui;

import java.util.Objects;

/**
 * Immutable overall state for the Plugin Detail view.
 *
 * <p>Carries the selected {@link PluginDetailSnapshot}, the synced
 * {@link DownloadTaskSnapshot} (from the shared {@link DownloadManagerController}),
 * selection generation for stale-callback isolation, and transient action state.</p>
 */
public final class PluginDetailState {
    public final long selectionGeneration;
    public final PluginDetailSnapshot plugin;
    public final DownloadTaskSnapshot activeDownload;
    public final boolean loading;
    public final boolean actionInFlight;
    public final String statusNotice;
    public final String actionError;
    public final long updatedAtMs;

    public PluginDetailState(
            long selectionGeneration,
            PluginDetailSnapshot plugin,
            DownloadTaskSnapshot activeDownload,
            boolean loading,
            boolean actionInFlight,
            String statusNotice,
            String actionError,
            long updatedAtMs) {
        this.selectionGeneration = selectionGeneration;
        this.plugin = plugin;
        this.activeDownload = activeDownload;
        this.loading = loading;
        this.actionInFlight = actionInFlight;
        this.statusNotice = statusNotice == null ? "" : statusNotice;
        this.actionError = actionError == null ? "" : actionError;
        this.updatedAtMs = updatedAtMs;
    }

    public static PluginDetailState empty() {
        return new PluginDetailState(0L, null, null, false, false, "", "", System.currentTimeMillis());
    }

    public boolean hasPlugin() {
        return plugin != null;
    }

    public boolean sameVisualState(PluginDetailState other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        boolean samePlugin = (plugin == null && other.plugin == null)
                || (plugin != null && plugin.sameContent(other.plugin));
        boolean sameDl = (activeDownload == null && other.activeDownload == null)
                || (activeDownload != null && activeDownload.sameContent(other.activeDownload));
        return selectionGeneration == other.selectionGeneration
                && loading == other.loading
                && actionInFlight == other.actionInFlight
                && samePlugin
                && sameDl
                && Objects.equals(statusNotice, other.statusNotice)
                && Objects.equals(actionError, other.actionError);
    }
}
