package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubRepoItem;
import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.SteamItem;
import dev.saltupdater.core.UiDispatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * UI-agnostic, thread-safe coordinator for the Plugin Market window.
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Uses monotonic {@code searchGeneration} so slow/stale network responses
 *       never overwrite newer search queries.</li>
 *   <li>Syncs installed status from {@link ModRow} snapshots and live download
 *       progress from the shared {@link DownloadManagerController}.</li>
 *   <li>Delegates all install/open/detail/README operations to existing services
 *       via {@link Actions} without duplicating thread pools or business logic.</li>
 *   <li>Cancelling UI subscriptions detaches from {@link DownloadManagerController}
 *       without affecting background downloads.</li>
 * </ul>
 */
public final class MarketController {
    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    public interface Actions {
        default CompletableFuture<List<GitHubRepoItem>> fetchGitHub(String query) {
            return CompletableFuture.completedFuture(List.of());
        }

        default CompletableFuture<List<SteamItem>> fetchSteam(String query) {
            return CompletableFuture.completedFuture(List.of());
        }

        default void onInstallGitHub(GitHubRepoItem item) {
        }

        default CompletableFuture<List<ReleaseInfo>> fetchReleases(GitHubRepoItem item) {
            return CompletableFuture.completedFuture(List.of());
        }

        default void onInstallGitHubRelease(GitHubRepoItem item, ReleaseInfo release) {
            onInstallGitHub(item);
        }

        default void onOpenSteam(SteamItem item) {
        }

        default void onOpenDetail(MarketItemSnapshot snapshot) {
        }

        default void onOpenReadme(MarketItemSnapshot snapshot) {
        }
    }

    private final DownloadManagerController downloadController;
    private final Actions actions;
    private final UiDispatcher uiDispatcher;

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<MarketState>> observers = new CopyOnWriteArrayList<>();

    private record InstalledEntry(
            String version,
            MarketItemSnapshot.InstallStatus status,
            String detail,
            boolean updateAvailable) {
    }

    private long searchGeneration = 0L;
    private long searchRevision = 0L;
    private long installedSyncGeneration = 0L;
    private String query = "";
    private String sourceFilter = "ALL";
    private String category = "ALL";
    private String sortMode = "RECOMMENDED";
    private boolean githubLoading = false;
    private boolean steamLoading = false;
    private boolean catalogLoaded = false;
    private boolean localFilterActive = false;
    private List<GitHubRepoItem> rawGithub = List.of();
    private List<SteamItem> rawSteam = List.of();
    private final Map<String, GitHubRepoItem> githubByKey = new HashMap<>();
    private final Map<String, SteamItem> steamByKey = new HashMap<>();
    private final Map<String, InstalledEntry> installedBySlug = new HashMap<>();
    private final Map<String, InstalledEntry> installedByName = new HashMap<>();
    private final Map<String, InstalledEntry> recentOutcomeBySlug = new HashMap<>();
    private final Map<String, InstalledEntry> recentOutcomeByName = new HashMap<>();
    private DownloadManagerState latestDownloadState = DownloadManagerState.empty();
    private String selectedKey = "";
    private String githubError = "";
    private String steamError = "";

    private volatile MarketState currentState = MarketState.empty();
    private DownloadManagerController.Subscription downloadSub;
    private final AtomicLong publishedCount = new AtomicLong();
    private final AtomicLong staleDroppedCount = new AtomicLong();
    private final AtomicLong staleInstalledSyncDroppedCount = new AtomicLong();

    public MarketController(
            DownloadManagerController downloadController,
            Actions actions,
            UiDispatcher uiDispatcher) {
        this.downloadController = downloadController;
        this.actions = actions != null ? actions : new Actions() {};
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
    }

    public MarketState state() {
        return currentState;
    }

    public int observerCount() {
        return observers.size();
    }

    public long publishedCount() {
        return publishedCount.get();
    }

    public long staleDroppedCount() {
        return staleDroppedCount.get();
    }

    public long staleInstalledSyncDroppedCount() {
        return staleInstalledSyncDroppedCount.get();
    }

    public long installedSyncGeneration() {
        synchronized (stateLock) {
            return installedSyncGeneration;
        }
    }

    public long nextInstalledSyncGeneration() {
        synchronized (stateLock) {
            return ++installedSyncGeneration;
        }
    }

    public boolean isAttachedToDownloadController() {
        synchronized (stateLock) {
            return downloadSub != null && !downloadSub.isCancelled();
        }
    }

    public Subscription subscribe(Consumer<MarketState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        ensureDownloadSubscription();
        MarketState latest = currentState;
        uiDispatcher.dispatch(() -> {
            if (observers.contains(observer)) {
                observer.accept(latest);
            }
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

    /** Synchronizes installed plugin state from InstalledList / UpdateService rows. */
    public void syncInstalledRows(List<ModRow> rows) {
        syncInstalledRows(rows, null, -1L);
    }

    /**
     * Synchronizes installed plugin state fused with live host PF4J runtime states, guarded by a
     * monotonic {@code syncGeneration} so older async scan results never overwrite newer state.
     * Pass {@code syncGeneration < 0} to unconditionally advance the generation.
     */
    public boolean syncInstalledRows(
            List<ModRow> rows,
            Map<String, dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo> hostRuntimeMap,
            long syncGeneration) {
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            if (syncGeneration >= 0L && syncGeneration < installedSyncGeneration) {
                staleInstalledSyncDroppedCount.incrementAndGet();
                return false;
            }
            if (syncGeneration >= 0L) {
                installedSyncGeneration = syncGeneration;
            } else {
                installedSyncGeneration++;
            }
            installedBySlug.clear();
            installedByName.clear();
            if (rows != null) {
                for (ModRow row : rows) {
                    if (row == null || row.mod == null) continue;
                    ModRow.StateSnapshot snap = row.liveSnapshot();
                    dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo rt =
                            hostRuntimeMap != null ? hostRuntimeMap.get(row.mod.id) : null;
                    String ver = (rt != null && rt.version() != null && !rt.version().isBlank())
                            ? rt.version()
                            : (row.mod.version == null ? "" : row.mod.version);
                    String repo = snap.repoUrl().isBlank() ? row.mod.repoCandidate() : snap.repoUrl();
                    String slug = extractSlug(repo);
                    boolean hasUpd = row.hasUpdate() && !snap.ignored();
                    MarketItemSnapshot.InstallStatus st = resolveInstallStatus(row.mod.enabled, rt);
                    String detail = (st == MarketItemSnapshot.InstallStatus.FAILED && rt != null)
                            ? rt.failureMessage() : "";
                    InstalledEntry entry = new InstalledEntry(ver, st, detail, hasUpd);
                    if (!slug.isEmpty()) {
                        String key = slug.toLowerCase(Locale.ROOT);
                        installedBySlug.put(key, entry);
                        if (st.isInstalled()) {
                            recentOutcomeBySlug.remove(key);
                        }
                    }
                    if (row.mod.displayName() != null && !row.mod.displayName().isBlank()) {
                        String nameKey = row.mod.displayName().trim().toLowerCase(Locale.ROOT);
                        installedByName.put(nameKey, entry);
                        if (st.isInstalled()) {
                            recentOutcomeByName.remove(nameKey);
                        }
                    }
                }
            }
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
        return true;
    }

    /**
     * Records an authoritative native hot-install / hot-update outcome directly (advancing
     * {@code installedSyncGeneration} so any in-flight older disk scan cannot overwrite it).
     */
    public long recordHostInstallOutcome(
            String repoUrlOrSlug,
            String displayName,
            String version,
            MarketItemSnapshot.InstallStatus status,
            String detail) {
        MarketState next;
        boolean changed;
        long gen;
        synchronized (stateLock) {
            gen = ++installedSyncGeneration;
            String slug = extractSlug(repoUrlOrSlug);
            if (slug.isEmpty() && repoUrlOrSlug != null && repoUrlOrSlug.contains("/")) {
                slug = repoUrlOrSlug.trim();
            }
            MarketItemSnapshot.InstallStatus safeStatus = status != null
                    ? status : MarketItemSnapshot.InstallStatus.NOT_INSTALLED;
            InstalledEntry entry = new InstalledEntry(
                    version == null ? "" : version,
                    safeStatus,
                    detail == null ? "" : detail,
                    false
            );
            if (!slug.isEmpty()) {
                String key = slug.toLowerCase(Locale.ROOT);
                if (safeStatus == MarketItemSnapshot.InstallStatus.NOT_INSTALLED) {
                    recentOutcomeBySlug.remove(key);
                } else {
                    recentOutcomeBySlug.put(key, entry);
                }
            }
            if (displayName != null && !displayName.isBlank()) {
                String nameKey = displayName.trim().toLowerCase(Locale.ROOT);
                if (safeStatus == MarketItemSnapshot.InstallStatus.NOT_INSTALLED) {
                    recentOutcomeByName.remove(nameKey);
                } else {
                    recentOutcomeByName.put(nameKey, entry);
                }
            }
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
        return gen;
    }

    private static MarketItemSnapshot.InstallStatus resolveInstallStatus(
            boolean diskEnabled,
            dev.saltupdater.host.NativePluginImportAdapter.HostPluginRuntimeInfo rt) {
        if (rt != null && rt.state() != null) {
            return switch (rt.state()) {
                case STARTED -> MarketItemSnapshot.InstallStatus.INSTALLED_STARTED;
                case FAILED -> MarketItemSnapshot.InstallStatus.FAILED;
                default -> MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED;
            };
        }
        return diskEnabled
                ? MarketItemSnapshot.InstallStatus.INSTALLED_STARTED
                : MarketItemSnapshot.InstallStatus.INSTALLED_DISABLED;
    }

    /**
     * Explicit user search submission (Enter key, magnifying glass click, or Search button).
     * Always increments {@code searchRevision} — even when repeating the exact same keyword —
     * so UI lists deterministically reset scroll position to index 0 after the submitted
     * results enter composition and complete layout.
     */
    public long submitSearch(String newQuery) {
        final String q = newQuery == null ? "" : newQuery;
        boolean needCatalogFetch = false;
        MarketState next = null;
        final long rev;
        synchronized (stateLock) {
            this.query = q;
            this.searchRevision++;
            rev = this.searchRevision;
            if (catalogLoaded) {
                this.localFilterActive = true;
                next = rebuildStateLocked();
                this.currentState = next;
            } else if (!githubLoading && !steamLoading) {
                needCatalogFetch = true;
            } else {
                this.localFilterActive = true;
                next = rebuildStateLocked();
                this.currentState = next;
            }
        }
        if (needCatalogFetch) {
            refreshCatalogPreservingQuery();
        } else if (next != null) {
            publish(next);
        }
        return rev;
    }

    /**
     * Updates the live search query and filters/ranks the cached full market catalog
     * locally with zero extra network requests. Whenever the normalized query actually
     * changes (typing, editing, pasting, or clearing), increments {@code searchRevision}
     * so the newly filtered result list deterministically starts at index 0.
     */
    public void setQuery(String newQuery) {
        final String q = newQuery == null ? "" : newQuery;
        boolean needCatalogFetch = false;
        MarketState next = null;
        boolean changed = false;
        synchronized (stateLock) {
            String prevNorm = MarketSearchMatcher.normalize(this.query);
            String nextNorm = MarketSearchMatcher.normalize(q);
            boolean effectiveQueryChanged = !prevNorm.equals(nextNorm);
            this.query = q;
            if (effectiveQueryChanged) {
                this.searchRevision++;
            }
            if (catalogLoaded) {
                this.localFilterActive = true;
                next = rebuildStateLocked();
                changed = !next.sameVisualState(currentState);
                if (changed) currentState = next;
            } else if (!githubLoading && !steamLoading) {
                needCatalogFetch = true;
            } else {
                this.localFilterActive = true;
                next = rebuildStateLocked();
                changed = !next.sameVisualState(currentState);
                if (changed) currentState = next;
            }
        }
        if (needCatalogFetch) {
            refreshCatalogPreservingQuery();
        } else if (changed && next != null) {
            publish(next);
        }
    }

    /** Refreshes the full GitHub + Steam catalog from network while preserving the current query. */
    public long refresh() {
        return refreshCatalogPreservingQuery();
    }

    /** Drops the in-memory full catalog so a subsequent refresh cannot filter stale data. */
    public void clearCatalogCache() {
        synchronized (stateLock) {
            rawGithub = List.of();
            rawSteam = List.of();
            githubByKey.clear();
            steamByKey.clear();
            catalogLoaded = false;
            localFilterActive = false;
        }
    }

    /**
     * Clears the in-memory market catalog and reloads both sources from the
     * network. Existing search generation guards discard pre-clear responses.
     */
    public void clearCatalogCacheAndRefresh() {
        clearCatalogCache();
        refresh();
    }

    public boolean isCatalogLoaded() {
        synchronized (stateLock) {
            return catalogLoaded;
        }
    }

    private long refreshCatalogPreservingQuery() {
        final long gen;
        final MarketState loadingState;
        synchronized (stateLock) {
            this.localFilterActive = true;
            this.searchGeneration++;
            gen = this.searchGeneration;
            this.githubLoading = true;
            this.steamLoading = true;
            this.githubError = "";
            this.steamError = "";
            loadingState = rebuildStateLocked();
            this.currentState = loadingState;
        }
        publish(loadingState);
        dispatchFetch(gen, "", true);
        return gen;
    }

    /** Initiates a new search with generation-based stale-response isolation. */
    public long search(String newQuery) {
        final String q = newQuery == null ? "" : newQuery.trim();
        final long gen;
        final MarketState nextState;
        final boolean fetchFromNetwork;
        final boolean isFullCatalogFetch;
        synchronized (stateLock) {
            boolean shouldResetScroll = !q.isEmpty() || !this.query.isEmpty();
            this.query = q;
            if (shouldResetScroll) {
                this.searchRevision++;
            }
            if (catalogLoaded && !q.isEmpty()) {
                // Full catalog is already cached locally -> filter & rank instantaneously
                // without hitting GitHub Search API (which misses owner.login queries).
                this.localFilterActive = true;
                gen = this.searchGeneration;
                nextState = rebuildStateLocked();
                this.currentState = nextState;
                fetchFromNetwork = false;
                isFullCatalogFetch = false;
            } else {
                isFullCatalogFetch = q.isEmpty();
                this.localFilterActive = isFullCatalogFetch;
                this.searchGeneration++;
                gen = this.searchGeneration;
                this.githubLoading = true;
                this.steamLoading = true;
                this.githubError = "";
                this.steamError = "";
                nextState = rebuildStateLocked();
                this.currentState = nextState;
                fetchFromNetwork = true;
            }
        }
        publish(nextState);

        if (fetchFromNetwork) {
            dispatchFetch(gen, q, isFullCatalogFetch);
        }
        return gen;
    }

    private void dispatchFetch(long gen, String remoteQuery, boolean isFullCatalogFetch) {
        CompletableFuture<List<GitHubRepoItem>> ghFut;
        try {
            ghFut = actions.fetchGitHub(remoteQuery);
        } catch (RuntimeException ex) {
            ghFut = CompletableFuture.failedFuture(ex);
        }
        if (ghFut == null) ghFut = CompletableFuture.completedFuture(List.of());
        ghFut.whenComplete((list, err) -> onGitHubResult(gen, isFullCatalogFetch, list, err));

        CompletableFuture<List<SteamItem>> stFut;
        try {
            stFut = actions.fetchSteam(remoteQuery);
        } catch (RuntimeException ex) {
            stFut = CompletableFuture.failedFuture(ex);
        }
        if (stFut == null) stFut = CompletableFuture.completedFuture(List.of());
        stFut.whenComplete((list, err) -> onSteamResult(gen, isFullCatalogFetch, list, err));
    }

    public void setSourceFilter(String filter) {
        String f = filter == null ? "ALL" : filter.toUpperCase(Locale.ROOT);
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            this.sourceFilter = f;
            if ("STEAM".equals(f) && "STARS".equals(sortMode)) sortMode = "RECOMMENDED";
            if ("GITHUB".equals(f) && "SUBSCRIPTIONS".equals(sortMode)) sortMode = "RECOMMENDED";
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setCategory(String cat) {
        String c = (cat == null || cat.isBlank()) ? "ALL" : cat;
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            this.category = c;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void setSortMode(String sort) {
        String s = (sort == null || sort.isBlank()) ? "RECOMMENDED" : sort.toUpperCase(Locale.ROOT);
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            this.sortMode = s;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void selectItem(String itemKey) {
        String key = itemKey == null ? "" : itemKey;
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            this.selectedKey = key;
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    public void triggerPrimaryAction(String itemKey) {
        GitHubRepoItem gh = null;
        SteamItem st = null;
        synchronized (stateLock) {
            gh = githubByKey.get(itemKey);
            st = steamByKey.get(itemKey);
        }
        if (gh != null) {
            actions.onInstallGitHub(gh);
        } else if (st != null) {
            actions.onOpenSteam(st);
        }
    }

    /** Explicitly opens the Steam Workshop page for a Steam market item. */
    public void triggerOpenSteam(String itemKey) {
        SteamItem st;
        synchronized (stateLock) {
            st = steamByKey.get(itemKey);
        }
        if (st != null) {
            actions.onOpenSteam(st);
        }
    }

    /**
     * Explicitly triggers GitHub Release installation for either a GitHub market item
     * or a Steam Workshop item that has a recognized linked GitHub repository.
     * Always reuses {@link Actions#onInstallGitHub(GitHubRepoItem)}.
     */
    public void triggerInstallFromGitHub(String itemKey) {
        GitHubRepoItem gh;
        synchronized (stateLock) {
            gh = resolveGitHubTargetLocked(itemKey);
        }
        if (gh != null) {
            actions.onInstallGitHub(gh);
        }
    }

    /** Fetches historical GitHub Releases for a GitHub item or a Steam item with a linked GitHub repo. */
    public CompletableFuture<List<ReleaseInfo>> fetchReleasesForItem(String itemKey) {
        GitHubRepoItem gh;
        synchronized (stateLock) {
            gh = resolveGitHubTargetLocked(itemKey);
        }
        if (gh == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        CompletableFuture<List<ReleaseInfo>> future = actions.fetchReleases(gh);
        return future != null ? future : CompletableFuture.completedFuture(List.of());
    }

    /** Triggers installation of a specific historical Release for a GitHub or Steam-linked GitHub item. */
    public void triggerInstallRelease(String itemKey, ReleaseInfo release) {
        if (release == null) {
            triggerInstallFromGitHub(itemKey);
            return;
        }
        GitHubRepoItem gh;
        synchronized (stateLock) {
            gh = resolveGitHubTargetLocked(itemKey);
        }
        if (gh != null) {
            actions.onInstallGitHubRelease(gh, release);
        }
    }

    private GitHubRepoItem resolveGitHubTargetLocked(String itemKey) {
        if (itemKey == null || itemKey.isBlank()) {
            return null;
        }
        GitHubRepoItem direct = githubByKey.get(itemKey);
        if (direct != null) {
            return direct;
        }
        SteamItem st = steamByKey.get(itemKey);
        if (st == null) {
            return null;
        }
        dev.saltupdater.core.RepoStore.GitHubRepo repo = st.githubRepo();
        if (repo == null) {
            return null;
        }
        String slugLower = repo.slug().toLowerCase(Locale.ROOT);
        for (GitHubRepoItem candidate : rawGithub) {
            if (candidate != null && candidate.repo() != null
                    && slugLower.equals(candidate.repo().slug().toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return new GitHubRepoItem(
                repo.owner(),
                repo.name(),
                repo.slug(),
                st.snippet(220),
                0,
                st.updatedText(),
                repo.htmlUrl(),
                st.previewUrl() == null ? "" : st.previewUrl(),
                repo
        );
    }

    public void triggerOpenDetail(String itemKey) {
        MarketItemSnapshot target = findSnapshot(itemKey);
        if (target != null) actions.onOpenDetail(target);
    }

    public void triggerOpenReadme(String itemKey) {
        MarketItemSnapshot target = findSnapshot(itemKey);
        if (target != null && target.hasReadme) actions.onOpenReadme(target);
    }

    public void dispose() {
        observers.clear();
        ensureDownloadSubscription();
    }

    private void onGitHubResult(long gen, boolean isFullCatalogFetch, List<GitHubRepoItem> items, Throwable err) {
        MarketState next = null;
        synchronized (stateLock) {
            if (gen != searchGeneration) {
                staleDroppedCount.incrementAndGet();
                return;
            }
            this.githubLoading = false;
            if (err != null) {
                Throwable cause = err instanceof java.util.concurrent.CompletionException && err.getCause() != null
                        ? err.getCause() : err;
                this.githubError = "GitHub: " + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName());
            } else {
                this.githubError = "";
                this.rawGithub = items == null ? List.of() : List.copyOf(items);
                if (isFullCatalogFetch) {
                    this.catalogLoaded = true;
                    this.localFilterActive = true;
                }
            }
            next = rebuildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    private void onSteamResult(long gen, boolean isFullCatalogFetch, List<SteamItem> items, Throwable err) {
        MarketState next = null;
        synchronized (stateLock) {
            if (gen != searchGeneration) {
                staleDroppedCount.incrementAndGet();
                return;
            }
            this.steamLoading = false;
            if (err != null) {
                Throwable cause = err instanceof java.util.concurrent.CompletionException && err.getCause() != null
                        ? err.getCause() : err;
                this.steamError = "Steam: " + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName());
            } else {
                this.steamError = "";
                this.rawSteam = items == null ? List.of() : List.copyOf(items);
                if (isFullCatalogFetch) {
                    this.catalogLoaded = true;
                    this.localFilterActive = true;
                }
            }
            next = rebuildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    private void onDownloadState(DownloadManagerState dlState) {
        MarketState next;
        boolean changed;
        synchronized (stateLock) {
            this.latestDownloadState = dlState != null ? dlState : DownloadManagerState.empty();
            next = rebuildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    private MarketState rebuildStateLocked() {
        githubByKey.clear();
        steamByKey.clear();

        MarketSearchMatcher.ParsedQuery parsedQuery = MarketSearchMatcher.parseQuery(query);
        boolean applyLocalSearch = localFilterActive && !parsedQuery.isEmpty();
        Map<String, Integer> relevanceScores = applyLocalSearch ? new HashMap<>() : Map.of();

        List<MarketItemSnapshot> ghSnaps = new ArrayList<>();
        if (!"STEAM".equals(sourceFilter)) {
            for (GitHubRepoItem item : rawGithub) {
                if (item == null) continue;
                if (!matchesCategory(category, item.fullName(), item.description())) continue;
                int score = 0;
                if (applyLocalSearch) {
                    MarketSearchMatcher.MatchResult mr = MarketSearchMatcher.match(
                            parsedQuery, MarketSearchMatcher.SearchableItem.fromGitHub(item));
                    if (!mr.matched()) continue;
                    score = mr.score();
                }
                String slug = item.repo() != null ? item.repo().slug() : item.fullName();
                String slugKey = slug == null ? "" : slug.toLowerCase(Locale.ROOT);
                String nameKey = item.name() == null ? "" : item.name().toLowerCase(Locale.ROOT);
                InstalledEntry matched = installedBySlug.get(slugKey);
                if (matched == null) matched = installedByName.get(nameKey);
                if (matched == null) matched = recentOutcomeBySlug.get(slugKey);
                if (matched == null) matched = recentOutcomeByName.get(nameKey);
                MarketItemSnapshot.InstallStatus instStatus = matched != null
                        ? matched.status() : MarketItemSnapshot.InstallStatus.NOT_INSTALLED;
                String instVer = matched != null ? matched.version() : "";
                String instDetail = matched != null ? matched.detail() : "";
                boolean hasUpd = instStatus.isInstalled() && matched != null && matched.updateAvailable();
                DownloadTaskSnapshot dl = findActiveDownloadLocked(item.name());
                boolean dlActive = dl != null && dl.status() == ModRow.Status.DOWNLOADING;
                int dlPct = dlActive ? dl.percent() : -1;
                MarketItemSnapshot snap = MarketItemSnapshot.fromGitHub(
                        item, instStatus, instVer, instDetail, hasUpd, dlActive, dlPct);
                ghSnaps.add(snap);
                githubByKey.put(snap.itemKey, item);
                if (applyLocalSearch) relevanceScores.put(snap.itemKey, score);
            }
            sortSnapshots(ghSnaps, sortMode, relevanceScores);
        }

        List<MarketItemSnapshot> stSnaps = new ArrayList<>();
        if (!"GITHUB".equals(sourceFilter)) {
            for (SteamItem item : rawSteam) {
                if (item == null) continue;
                if (!matchesCategory(category, item.title(), item.description())) continue;
                int score = 0;
                if (applyLocalSearch) {
                    MarketSearchMatcher.MatchResult mr = MarketSearchMatcher.match(
                            parsedQuery, MarketSearchMatcher.SearchableItem.fromSteam(item));
                    if (!mr.matched()) continue;
                    score = mr.score();
                }
                dev.saltupdater.core.RepoStore.GitHubRepo linkedRepo = item.githubRepo();
                String linkedSlugKey = linkedRepo != null ? linkedRepo.slug().toLowerCase(Locale.ROOT) : "";
                String stNameKey = item.title() == null ? "" : item.title().trim().toLowerCase(Locale.ROOT);
                InstalledEntry stMatched = !linkedSlugKey.isEmpty() ? installedBySlug.get(linkedSlugKey) : null;
                if (stMatched == null) stMatched = installedByName.get(stNameKey);
                if (stMatched == null && !linkedSlugKey.isEmpty()) stMatched = recentOutcomeBySlug.get(linkedSlugKey);
                if (stMatched == null) stMatched = recentOutcomeByName.get(stNameKey);
                MarketItemSnapshot.InstallStatus stStatus = stMatched != null
                        ? stMatched.status() : MarketItemSnapshot.InstallStatus.NOT_INSTALLED;
                String instVer = stMatched != null ? stMatched.version() : "";
                String instDetail = stMatched != null ? stMatched.detail() : "";
                boolean hasUpd = stStatus.isInstalled() && stMatched != null && stMatched.updateAvailable();
                DownloadTaskSnapshot dl = linkedRepo != null ? findActiveDownloadLocked(linkedRepo.name()) : null;
                boolean dlActive = dl != null && dl.status() == ModRow.Status.DOWNLOADING;
                int dlPct = dlActive ? dl.percent() : -1;
                MarketItemSnapshot snap = MarketItemSnapshot.fromSteam(
                        item, stStatus, instVer, instDetail, hasUpd, dlActive, dlPct);
                stSnaps.add(snap);
                steamByKey.put(snap.itemKey, item);
                if (applyLocalSearch) relevanceScores.put(snap.itemKey, score);
            }
            sortSnapshots(stSnaps, sortMode, relevanceScores);
        }

        List<MarketItemSnapshot> merged = new ArrayList<>(ghSnaps.size() + stSnaps.size());
        merged.addAll(ghSnaps);
        merged.addAll(stSnaps);

        String err = buildErrorTextLocked();
        boolean loading = githubLoading || steamLoading;
        String status = loading
                ? "正在搜索插件市场…"
                : "GitHub " + ghSnaps.size() + " | Steam " + stSnaps.size();
        return new MarketState(
                searchGeneration, searchRevision, query, sourceFilter, category, sortMode,
                loading, ghSnaps.size(), stSnaps.size(), merged,
                selectedKey, err, status, System.currentTimeMillis()
        );
    }

    private DownloadTaskSnapshot findActiveDownloadLocked(String repoName) {
        if (latestDownloadState == null || repoName == null || repoName.isBlank()) return null;
        String needle = repoName.toLowerCase(Locale.ROOT);
        for (DownloadTaskSnapshot t : latestDownloadState.tasks()) {
            if (t.taskId().toLowerCase(Locale.ROOT).contains(needle)
                    || t.displayName().toLowerCase(Locale.ROOT).contains(needle)) {
                return t;
            }
        }
        return null;
    }

    private String buildErrorTextLocked() {
        if (!githubError.isEmpty() && !steamError.isEmpty()) return githubError + "\n" + steamError;
        if (!githubError.isEmpty()) return githubError;
        return steamError;
    }

    private MarketItemSnapshot findSnapshot(String key) {
        if (key == null || key.isEmpty()) return null;
        for (MarketItemSnapshot s : currentState.items) {
            if (key.equals(s.itemKey)) return s;
        }
        return null;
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

    private void publish(MarketState state) {
        if (observers.isEmpty()) return;
        publishedCount.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<MarketState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private static void sortSnapshots(
            List<MarketItemSnapshot> list,
            String sortMode,
            Map<String, Integer> relevanceScores) {
        Comparator<MarketItemSnapshot> baseCmp = switch (sortMode) {
            case "UPDATED" -> Comparator.comparing((MarketItemSnapshot s) -> s.sortUpdatedKey).reversed();
            case "NAME" -> Comparator.comparing((MarketItemSnapshot s) -> s.title, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparingLong((MarketItemSnapshot s) -> s.sortMetric).reversed();
        };
        if (relevanceScores != null && !relevanceScores.isEmpty()) {
            Comparator<MarketItemSnapshot> relCmp = Comparator.comparingInt(
                    (MarketItemSnapshot s) -> relevanceScores.getOrDefault(s.itemKey, 0)).reversed();
            list.sort(relCmp.thenComparing(baseCmp).thenComparing(s -> s.title, String.CASE_INSENSITIVE_ORDER));
        } else {
            list.sort(baseCmp.thenComparing(s -> s.title, String.CASE_INSENSITIVE_ORDER));
        }
    }

    public static boolean matchesCategory(String category, String title, String desc) {
        if (category == null || "ALL".equals(category) || "全部".equals(category)) return true;
        String text = ((title == null ? "" : title) + " " + (desc == null ? "" : desc)).toLowerCase(Locale.ROOT);
        return switch (category) {
            case "歌词", "歌词增强" -> text.contains("歌词") || text.contains("lyric") || text.contains("amll");
            case "下载", "下载工具" -> text.contains("下载") || text.contains("download") || text.contains("webdav") || text.contains("音乐库");
            case "界面", "界面美化" -> text.contains("界面") || text.contains("美化") || text.contains("主题") || text.contains("封面") || text.contains("频谱");
            case "功能", "功能增强" -> text.contains("增强") || text.contains("功能") || text.contains("控制") || text.contains("统计") || text.contains("runtime");
            default -> !(text.contains("歌词") || text.contains("lyric") || text.contains("amll")
                    || text.contains("下载") || text.contains("download") || text.contains("webdav") || text.contains("音乐库")
                    || text.contains("界面") || text.contains("美化") || text.contains("主题") || text.contains("封面") || text.contains("频谱")
                    || text.contains("增强") || text.contains("功能") || text.contains("控制") || text.contains("统计") || text.contains("runtime"));
        };
    }

    private static String extractSlug(String url) {
        if (url == null || url.isBlank()) return "";
        int idx = url.indexOf("github.com/");
        if (idx < 0) return "";
        String rest = url.substring(idx + "github.com/".length());
        String[] parts = rest.split("/");
        if (parts.length >= 2) {
            String repo = parts[1].endsWith(".git") ? parts[1].substring(0, parts[1].length() - 4) : parts[1];
            return parts[0] + "/" + repo;
        }
        return "";
    }
}
