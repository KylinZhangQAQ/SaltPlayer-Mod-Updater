package dev.saltupdater.core;

/**
 * Aggregated result of a user-requested cache clear across image-byte,
 * decoded-image and content caches.
 */
public record CacheClearResult(
        boolean success,
        String detail,
        int diskFilesDeleted,
        int diskFilesFailed,
        int memoryEntries,
        int decodedEntries,
        int contentEntries) {

    public CacheClearResult {
        detail = detail == null ? "" : detail;
        diskFilesDeleted = Math.max(0, diskFilesDeleted);
        diskFilesFailed = Math.max(0, diskFilesFailed);
        memoryEntries = Math.max(0, memoryEntries);
        decodedEntries = Math.max(0, decodedEntries);
        contentEntries = Math.max(0, contentEntries);
    }

    public static CacheClearResult success(int diskFilesDeleted, int memoryEntries,
                                           int decodedEntries, int contentEntries) {
        return new CacheClearResult(
                true,
                "全部缓存已清理",
                diskFilesDeleted,
                0,
                memoryEntries,
                decodedEntries,
                contentEntries
        );
    }

    public static CacheClearResult failed(String detail, int diskFilesDeleted, int diskFilesFailed,
                                          int memoryEntries, int decodedEntries, int contentEntries) {
        return new CacheClearResult(
                false,
                detail,
                diskFilesDeleted,
                diskFilesFailed,
                memoryEntries,
                decodedEntries,
                contentEntries
        );
    }

    public static CacheClearResult failure(String detail) {
        return failed(detail, 0, 0, 0, 0, 0);
    }

    public static CacheClearResult inProgress() {
        return failure("缓存清理正在进行");
    }
}
