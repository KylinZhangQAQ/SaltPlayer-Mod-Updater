package dev.saltupdater.core;

import java.nio.file.Path;

/** One retained installation backup. */
public record BackupEntry(
        String jobId,
        String pluginId,
        String pluginName,
        String oldVersion,
        String newVersion,
        long createdAt,
        Path directory,
        Path packageFile,
        boolean restorable,
        String reason
) {
    public boolean samePlugin(String id) {
        return pluginId != null && pluginId.equals(id);
    }
}
