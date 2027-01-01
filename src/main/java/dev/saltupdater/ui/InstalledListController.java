package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.UiDispatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * UI-agnostic, thread-safe coordinator for the Installed Plugins List window.
 *
 * <p>Reads atomic {@link ModRow#liveSnapshot()}s, subscribes to the shared
 * {@link DownloadManagerController}, and synchronizes installed plugin changes
 * to an optional {@link MarketController} and {@link PluginDetailController} so
 * all views remain consistent.</p>
 */
public final class InstalledListController {
    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    public interface Actions {
        default void onRefreshAll() {
        }

        default void onCheckAll() {
        }

        default void onOpenDetail(ModRow row) {
        }

        default void onUpdate(ModRow row) {
        }

        default void onUninstall(ModRow row) {
        }

        default void onIgnoreThis(ModRow row) {
        }

        default void onIgnorePermanent(ModRow row) {
        }

        default void onRestoreIgnore(ModRow row) {
        }
    }

    private final DownloadManagerController downloadController;
    private final MarketController marketController;
    private final PluginDetailController detailController;
    private final Actions actions;
    private final UiDispatcher uiDispatcher;

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<InstalledListState>> observers = new CopyOnWriteArrayList<>();

    private final Map<String, ModRow> rowById = new LinkedHashMap<>();
    private List<ModRow> allRows = List.of();
    private String query = "";
    private String category = "全部";
    private String sortMode = "STATUS";
    private boolean loading = false;
    private String selectedPluginId = "";
    private String errorText = "";
    private DownloadManagerState latestDownloadState = DownloadManagerState.empty();

    private volatile InstalledListState currentState = InstalledListState.empty();
    private DownloadManagerController.Subscription downloadSub;
    private final AtomicLong publishedCount = new AtomicLong();

    public InstalledListController(
            DownloadManagerController downloadController,
            MarketController marketController,
            PluginDetailController detailController,
            Actions actions,
            UiDispatcher uiDispatcher) {
        this.downloadController = downloadController;
        this.marketController = marketController;
        this.detailController = detailController;
        this.actions = actions != null ? actions : new Actions() {};
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
    }

    public InstalledListState state() {
        return currentState;
    }

    public int observerCount() {
        return observers.size();
    }

    public long publishedCount() {
        return publishedCount.get();
    }

    public boolean isAttachedToDownloadController() {
        synchronized (stateLock) {
            return downloadSub != null && !downloadSub.isCancelled();
        }
    }

    public Subscription subscribe(Consumer<InstalledListState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        ensureDownloadSubscription();
        refreshNow();
        InstalledListState latest = currentState;
        uiDispatcher.dispatch(() -> {
            if (observers.contains(observer)) observer.accept(latest);
        });
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return new Subscription() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    observers.remove(observer);
                    ensureDownloadSubscription();
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    /** Replaces the installed rows list and synchronizes MarketController immediately. */
    public void setRows(List<ModRow> rows) {
        setRows(rows, true);
    }

    /**
     * Replaces the installed rows list; callers that synchronize {@link MarketController}
     * with live host runtime info and a monotonic generation token may pass {@code syncMarket=false}.
     */
    public void setRows(List<ModRow> rows, boolean syncMarket) {
        List<ModRow> copy = rows == null ? List.of() : List.copyOf(rows);
        InstalledListState next;
        synchronized (stateLock) {
            this.allRows = copy;
            this.rowById.clear();
            for (ModRow r : copy) {
                if (r != null && r.mod != null && r.mod.id != null) {
                    this.rowById.put(r.mod.id, r);
                }
            }
            if (!selectedPluginId.isEmpty() && !rowById.containsKey(selectedPluginId)) {
                selectedPluginId = "";
            }
            next = rebuildStateLocked();
            this.currentState = next;
        }
        if (syncMarket && marketController != null) {
            marketController.syncInstalledRows(copy);
        }
        publish(next);
    }

    public void refreshNow() {
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            if (downloadController != null) {
                latestDownloadState = downloadController.state();
            }
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setQuery(String newQuery) {
        String q = newQuery == null ? "" : newQuery;
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            this.query = q;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setCategory(String newCategory) {
        String c = (newCategory == null || newCategory.isBlank()) ? "全部" : newCategory;
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            this.category = c;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setSortMode(String newSort) {
        String s = (newSort == null || newSort.isBlank()) ? "STATUS" : newSort.toUpperCase(Locale.ROOT);
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            this.sortMode = s;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public String resolveRepoUrl(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) return "";
        ModRow target;
        synchronized (stateLock) {
            target = rowById.get(pluginId);
        }
        if (target == null) return "";
        ModRow.StateSnapshot snap = target.liveSnapshot();
        String repo = snap.repoUrl();
        if (repo == null || repo.isBlank()) {
            repo = target.mod != null ? target.mod.repoCandidate() : "";
        }
        return repo == null ? "" : repo.trim();
    }

    public void selectPlugin(String pluginId) {
        ModRow target;
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            this.selectedPluginId = pluginId == null ? "" : pluginId;
            target = rowById.get(this.selectedPluginId);
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (detailController != null && target != null) {
            detailController.selectRow(target);
        }
        if (changed) publish(next);
    }

    public void triggerOpenDetail(String pluginId) {
        ModRow row = getRow(pluginId);
        if (row != null) {
            if (detailController != null) detailController.selectRow(row);
            actions.onOpenDetail(row);
        }
    }

    public void triggerUpdate(String pluginId) {
        ModRow row = getRow(pluginId);
        if (row != null) actions.onUpdate(row);
    }

    public void triggerUninstall(String pluginId) {
        ModRow row = getRow(pluginId);
        if (row != null) actions.onUninstall(row);
    }

    public void triggerRefreshAll() {
        actions.onRefreshAll();
    }

    public void triggerCheckAll() {
        actions.onCheckAll();
    }

    public void dispose() {
        observers.clear();
        ensureDownloadSubscription();
    }

    private ModRow getRow(String pluginId) {
        synchronized (stateLock) {
            return pluginId == null ? null : rowById.get(pluginId);
        }
    }

    private void onDownloadState(DownloadManagerState dlState) {
        InstalledListState next;
        boolean changed;
        synchronized (stateLock) {
            this.latestDownloadState = dlState != null ? dlState : DownloadManagerState.empty();
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    private InstalledListState rebuildStateLocked() {
        Map<String, DownloadTaskSnapshot> dlMap = new LinkedHashMap<>();
        if (latestDownloadState != null) {
            for (DownloadTaskSnapshot t : latestDownloadState.tasks()) {
                dlMap.put(t.taskId(), t);
            }
        }
        String needle = query.trim().toLowerCase(Locale.ROOT);
        int updatable = 0;
        List<InstalledItemSnapshot> filtered = new ArrayList<>();
        for (ModRow row : allRows) {
            if (row == null || row.mod == null) continue;
            DownloadTaskSnapshot dl = dlMap.get(row.mod.id);
            InstalledItemSnapshot snap = InstalledItemSnapshot.fromModRow(row, dl);
            if (snap.hasUpdate && !snap.ignored) updatable++;
            if (!MarketController.matchesCategory(category, snap.displayName + " " + snap.pluginId, snap.description)) {
                continue;
            }
            if (!needle.isEmpty()) {
                String hay = (snap.displayName + " " + snap.pluginId + " " + snap.provider + " " + snap.description)
                        .toLowerCase(Locale.ROOT);
                if (!hay.contains(needle)) continue;
            }
            filtered.add(snap);
        }
        Comparator<InstalledItemSnapshot> cmp = switch (sortMode) {
            case "NAME" -> Comparator.comparing(s -> s.displayName, String.CASE_INSENSITIVE_ORDER);
            case "CHECKED" -> Comparator.comparingLong((InstalledItemSnapshot s) -> s.checkedAtMs).reversed();
            default -> Comparator.comparingInt((InstalledItemSnapshot s) -> statusPriority(s.status))
                    .thenComparing(s -> s.displayName, String.CASE_INSENSITIVE_ORDER);
        };
        filtered.sort(cmp);
        return new InstalledListState(
                query, category, sortMode, loading,
                allRows.size(), updatable, filtered,
                selectedPluginId, errorText, System.currentTimeMillis()
        );
    }

    private static int statusPriority(ModRow.Status st) {
        return switch (st) {
            case DOWNLOADING, INSTALLING -> 0;
            case UPDATE_AVAILABLE, DOWNLOADED -> 1;
            case ERROR -> 2;
            case DEFERRED -> 3;
            case UP_TO_DATE, INSTALLED -> 4;
            default -> 5;
        };
    }

    private void ensureDownloadSubscription() {
        if (downloadController == null) return;
        DownloadManagerController.Subscription toCancel = null;
        boolean needSub = false;
        synchronized (stateLock) {
            boolean hasObs = !observers.isEmpty();
            if (hasObs && (downloadSub == null || downloadSub.isCancelled())) needSub = true;
            else if (!hasObs && downloadSub != null) {
                toCancel = downloadSub;
                downloadSub = null;
            }
        }
        if (toCancel != null) toCancel.cancel();
        if (needSub) {
            DownloadManagerController.Subscription sub = downloadController.subscribe(this::onDownloadState);
            synchronized (stateLock) {
                if (observers.isEmpty()) sub.cancel();
                else downloadSub = sub;
            }
        }
    }

    private void publish(InstalledListState state) {
        if (observers.isEmpty()) return;
        publishedCount.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<InstalledListState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }
}
