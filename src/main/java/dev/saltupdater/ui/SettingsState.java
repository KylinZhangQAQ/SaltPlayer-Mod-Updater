package dev.saltupdater.ui;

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

    public SettingsState(
            SettingsSnapshot draft,
            SettingsSnapshot saved,
            boolean saving,
            int backupEntries,
            long backupBytes,
            String saveNotice,
            String saveError,
            long updatedAtMs) {
        this.draft = draft != null ? draft : SettingsSnapshot.defaults();
        this.saved = saved != null ? saved : SettingsSnapshot.defaults();
        this.dirty = !this.draft.sameValues(this.saved);
        this.saving = saving;
        this.backupEntries = Math.max(0, backupEntries);
        this.backupBytes = Math.max(0L, backupBytes);
        this.saveNotice = saveNotice == null ? "" : saveNotice;
        this.saveError = saveError == null ? "" : saveError;
        this.updatedAtMs = updatedAtMs;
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
                && Objects.equals(saveError, other.saveError);
    }
}
