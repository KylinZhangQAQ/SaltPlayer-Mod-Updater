package dev.saltupdater.ui;

import java.util.List;

/**
 * Immutable UI state snapshot for the Download Manager window.
 * Contains zero Swing, AWT, or Compose references.
 */
public record DownloadManagerState(
        List<DownloadTaskSnapshot> tasks,
        int totalCount,
        int activeCount,
        int successCount,
        int failedCount,
        long updatedAt) {

    public DownloadManagerState {
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
    }

    public static DownloadManagerState empty() {
        return new DownloadManagerState(List.of(), 0, 0, 0, 0, 0L);
    }

    public static DownloadManagerState of(List<DownloadTaskSnapshot> sortedTasks, long nowMillis) {
        List<DownloadTaskSnapshot> copy = sortedTasks == null ? List.of() : List.copyOf(sortedTasks);
        int active = 0;
        int success = 0;
        int failed = 0;
        for (DownloadTaskSnapshot t : copy) {
            if (t.isActive()) {
                active++;
            }
            if (t.isSuccess()) {
                success++;
            }
            if (t.isFailed()) {
                failed++;
            }
        }
        return new DownloadManagerState(copy, copy.size(), active, success, failed, nowMillis);
    }

    public boolean sameTasks(DownloadManagerState other) {
        if (other == null || tasks.size() != other.tasks.size()) {
            return false;
        }
        for (int i = 0; i < tasks.size(); i++) {
            if (!tasks.get(i).sameContent(other.tasks.get(i))) {
                return false;
            }
        }
        return true;
    }
}
