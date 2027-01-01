package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubTokenStateManager;

import java.util.Objects;

/**
 * Immutable overall state for the Compose Settings window.
 */
public final class SettingsState {
    public final SettingsSnapshot draft;
    public final SettingsSnapshot saved;
    public final boolean dirty;
    public final boolean saving;
    public final int backupEntries;
    public final long backupBytes;
    public final String saveNotice;
    public final String saveError;
    public final long updatedAtMs;
    public final GitHubTokenStateManager.Snapshot tokenStatus;
    public final boolean cacheClearing;
    public final String cacheNotice;
    public final String cacheError;
    /** Non-blank when the backup catalog could not be read; empty hides the error line. */
    public final String backupError;

    public SettingsState(
            SettingsSnapshot draft,
            SettingsSnapshot saved,
            boolean saving,
            int backupEntries,
            long backupBytes,
            String saveNotice,
            String saveError,
            long updatedAtMs) {
        this(draft, saved, saving, backupEntries, backupBytes, saveNotice, saveError, updatedAtMs, null);
    }

    public SettingsState(
            SettingsSnapshot draft,
            SettingsSnapshot saved,
            boolean saving,
            int backupEntries,
            long backupBytes,
            String saveNotice,
            String saveError,
            long updatedAtMs,
            GitHubTokenStateManager.Snapshot tokenStatus) {
        this(draft, saved, saving, backupEntries, backupBytes, saveNotice, saveError,
                updatedAtMs, tokenStatus, false, "", "");
    }

    public SettingsState(
            SettingsSnapshot draft,
            SettingsSnapshot saved,
            boolean saving,
            int backupEntries,
            long backupBytes,
            String saveNotice,
            String saveError,
            long updatedAtMs,
            GitHubTokenStateManager.Snapshot tokenStatus,
            boolean cacheClearing,
            String cacheNotice,
            String cacheError) {
        this(draft, saved, saving, backupEntries, backupBytes, saveNotice, saveError,
                updatedAtMs, tokenStatus, cacheClearing, cacheNotice, cacheError, "");
    }

    public SettingsState(
            SettingsSnapshot draft,
            SettingsSnapshot saved,
            boolean saving,
            int backupEntries,
            long backupBytes,
            String saveNotice,
            String saveError,
            long updatedAtMs,
            GitHubTokenStateManager.Snapshot tokenStatus,
            boolean cacheClearing,
            String cacheNotice,
            String cacheError,
            String backupError) {
        this.draft = draft != null ? draft : SettingsSnapshot.defaults();
        this.saved = saved != null ? saved : SettingsSnapshot.defaults();
        this.dirty = !this.draft.sameValues(this.saved);
        this.saving = saving;
        this.backupEntries = Math.max(0, backupEntries);
        this.backupBytes = Math.max(0L, backupBytes);
        this.saveNotice = saveNotice == null ? "" : saveNotice;
        this.saveError = saveError == null ? "" : saveError;
        this.updatedAtMs = updatedAtMs;
        this.tokenStatus = tokenStatus != null ? tokenStatus : GitHubTokenStateManager.Snapshot.unconfigured();
        this.cacheClearing = cacheClearing;
        this.cacheNotice = cacheNotice == null ? "" : cacheNotice;
        this.cacheError = cacheError == null ? "" : cacheError;
        this.backupError = backupError == null ? "" : backupError;
    }

    public boolean sameVisualState(SettingsState other) {
        if (this == other) return true;
        if (other == null) return false;
        return dirty == other.dirty
                && saving == other.saving
                && backupEntries == other.backupEntries
                && backupBytes == other.backupBytes
                && draft.sameValues(other.draft)
                && saved.sameValues(other.saved)
                && Objects.equals(saveNotice, other.saveNotice)
                && Objects.equals(saveError, other.saveError)
                && Objects.equals(tokenStatus, other.tokenStatus)
                && cacheClearing == other.cacheClearing
                && Objects.equals(cacheNotice, other.cacheNotice)
                && Objects.equals(cacheError, other.cacheError)
                && Objects.equals(backupError, other.backupError);
    }
}
