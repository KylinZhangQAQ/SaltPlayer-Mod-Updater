package dev.saltupdater.ui;

import dev.saltupdater.core.ReadmeRepository;
import dev.saltupdater.core.UiDispatcher;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Lightweight UI-agnostic coordinator for README document loading, navigation
 * history, out-of-order request cancellation, and state publication.
 * Contains zero Swing or AWT imports.
 */
public final class ReadmeController {
    private record HistoryEntry(
            String docPath,
            String webUrl,
            String rawMarkdown,
            MarkdownDocument document,
            int scrollY) {
    }

    private final ReadmeRepository repository;
    private final UiDispatcher uiDispatcher;
    private final Executor ioExecutor;
    private final CopyOnWriteArrayList<Consumer<ReadmeState>> listeners = new CopyOnWriteArrayList<>();
    private final Deque<HistoryEntry> history = new ArrayDeque<>();
    private final AtomicLong requestSeq = new AtomicLong();
    private final AtomicBoolean disposed = new AtomicBoolean();
    private final AtomicReference<CompletableFuture<?>> activeFuture = new AtomicReference<>();
    private volatile ReadmeState currentState;
    private volatile String lastRootRepoFullName = "";
    private volatile String lastRootRepoHtmlUrl = "";
    private volatile String lastRootInitialWebUrl = "";

    public ReadmeController(ReadmeRepository repository, UiDispatcher uiDispatcher) {
        this(repository, uiDispatcher, ForkJoinPool.commonPool());
    }

    public ReadmeController(ReadmeRepository repository, UiDispatcher uiDispatcher, Executor ioExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.currentState = ReadmeState.idle("", "");
    }

    public ReadmeState state() {
        return currentState;
    }

    public void addListener(Consumer<ReadmeState> listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(Consumer<ReadmeState> listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public boolean canGoBack() {
        synchronized (history) {
            return !history.isEmpty();
        }
    }

    public boolean isDisposed() {
        return disposed.get();
    }

    /**
     * Sets the initial root README document (already fetched/parsed by caller)
     * and cancels any in-flight repository document request.
     */
    public void setInitialDocument(MarkdownDocument document, String repoHtmlUrl, String initialWebUrl) {
        if (disposed.get()) {
            return;
        }
        long seq = requestSeq.incrementAndGet();
        cancelActiveFuture();
        synchronized (history) {
            history.clear();
        }
        ReadmeState next = new ReadmeState(
                ReadmeState.Status.READY,
                seq,
                repoHtmlUrl == null ? "" : repoHtmlUrl,
                "README.md",
                initialWebUrl == null ? "" : initialWebUrl,
                "",
                document,
                "",
                "",
                false,
                0,
                false);
        publish(next);
    }

    /**
     * Asynchronously fetches and parses the root README.md for a GitHub repository
     * when no pre-parsed {@link MarkdownDocument} was supplied by the caller.
     */
    public void loadRootReadme(String repoFullName, String repoHtmlUrl, String initialWebUrl) {
        if (disposed.get()) {
            return;
        }
        this.lastRootRepoFullName = repoFullName == null ? "" : repoFullName;
        this.lastRootRepoHtmlUrl = repoHtmlUrl == null ? "" : repoHtmlUrl;
        this.lastRootInitialWebUrl = initialWebUrl == null ? "" : initialWebUrl;
        String slug = extractSlug(repoFullName, repoHtmlUrl);
        String safeRepoUrl = repoHtmlUrl == null ? "" : repoHtmlUrl.trim();
        if (safeRepoUrl.isEmpty() && !slug.isEmpty()) {
            safeRepoUrl = "https://github.com/" + slug;
        }
        String safeWebUrl = (initialWebUrl != null && !initialWebUrl.isBlank())
                ? initialWebUrl
                : (safeRepoUrl.isEmpty() ? "" : safeRepoUrl + "#readme");

        long seq = requestSeq.incrementAndGet();
        cancelActiveFuture();
        synchronized (history) {
            history.clear();
        }
        if (slug.isEmpty()) {
            publish(new ReadmeState(
                    ReadmeState.Status.ERROR,
                    seq,
                    safeRepoUrl,
                    "README.md",
                    safeWebUrl,
                    "",
                    MarkdownDocument.parse("未提供有效的 GitHub 仓库地址，无法加载 README。"),
                    "",
                    "缺少 GitHub 仓库地址",
                    false,
                    0,
                    false));
            return;
        }

        final String finalRepoUrl = safeRepoUrl;
        final String finalWebUrl = safeWebUrl;
        publish(new ReadmeState(
                ReadmeState.Status.LOADING,
                seq,
                finalRepoUrl,
                "README.md",
                finalWebUrl,
                "",
                null,
                "",
                "",
                false,
                0,
                false));

        CompletableFuture<ReadmeRepository.FetchResult> future = CompletableFuture.supplyAsync(
                () -> repository.fetchRepoReadme(slug, "reader"), ioExecutor);
        activeFuture.set(future);

        future.whenComplete((result, err) -> uiDispatcher.dispatch(() -> {
            if (disposed.get() || seq != requestSeq.get()) {
                return;
            }
            if (err != null) {
                String msg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
                publish(new ReadmeState(
                        ReadmeState.Status.ERROR,
                        seq,
                        finalRepoUrl,
                        "README.md",
                        finalWebUrl,
                        "",
                        buildErrorFallbackDocument("README.md"),
                        "",
                        msg,
                        false,
                        0,
                        false));
                return;
            }
            if (result == null || !result.isSuccess()) {
                String msg = result == null ? "未能加载 README.md" : result.errorMessage();
                publish(new ReadmeState(
                        ReadmeState.Status.ERROR,
                        seq,
                        finalRepoUrl,
                        "README.md",
                        finalWebUrl,
                        "",
                        buildErrorFallbackDocument("README.md"),
                        "",
                        msg,
                        false,
                        0,
                        false));
                return;
            }
            MarkdownDocument parsed = MarkdownDocument.parse(result.rawMarkdown());
            publish(new ReadmeState(
                    ReadmeState.Status.READY,
                    seq,
                    finalRepoUrl,
                    "README.md",
                    finalWebUrl,
                    result.rawMarkdown(),
                    parsed,
                    "",
                    "",
                    false,
                    0,
                    false));
        }));
    }

    /**
     * Automatically reloads the root README if this controller is currently in
     * {@link ReadmeState.Status#ERROR} state (for example, after the user updates
     * an expired GitHub Token). Never discards an already-loaded document.
     */
    public boolean reloadIfError() {
        if (disposed.get()) {
            return false;
        }
        ReadmeState snap = currentState;
        if (snap == null || snap.status() != ReadmeState.Status.ERROR) {
            return false;
        }
        if ((lastRootRepoFullName == null || lastRootRepoFullName.isBlank())
                && (lastRootRepoHtmlUrl == null || lastRootRepoHtmlUrl.isBlank())) {
            return false;
        }
        loadRootReadme(lastRootRepoFullName, lastRootRepoHtmlUrl, lastRootInitialWebUrl);
        return true;
    }

    private static String extractSlug(String repoFullName, String repoHtmlUrl) {
        if (repoFullName != null && repoFullName.contains("/")) {
            String trimmed = repoFullName.trim();
            int idx = trimmed.indexOf("github.com/");
            if (idx >= 0) trimmed = trimmed.substring(idx + "github.com/".length());
            String[] p = trimmed.split("/");
            if (p.length >= 2 && !p[0].isBlank() && !p[1].isBlank()) {
                return p[0].trim() + "/" + p[1].trim().replaceAll("\\.git$", "");
            }
        }
        if (repoHtmlUrl != null && !repoHtmlUrl.isBlank()) {
            String trimmed = repoHtmlUrl.trim();
            int idx = trimmed.indexOf("github.com/");
            if (idx >= 0) {
                String tail = trimmed.substring(idx + "github.com/".length());
                String[] p = tail.split("[/?#]");
                if (p.length >= 2 && !p[0].isBlank() && !p[1].isBlank()) {
                    return p[0].trim() + "/" + p[1].trim().replaceAll("\\.git$", "");
                }
            }
        }
        return "";
    }

    /**
     * Loads a relative Markdown document from the same repository asynchronously.
     * Out-of-order responses from superseded requests are strictly ignored.
     */
    public void openRepoDoc(MarkdownDocument.RepoDocTarget target, int currentScrollY) {
        if (target == null || disposed.get()) {
            return;
        }
        long seq = requestSeq.incrementAndGet();
        cancelActiveFuture();

        ReadmeState prev = currentState;
        boolean hasHistory;
        synchronized (history) {
            if (prev != null && prev.document() != null) {
                history.push(new HistoryEntry(
                        prev.docPath(),
                        prev.webUrl(),
                        prev.rawMarkdown(),
                        prev.document(),
                        Math.max(0, currentScrollY)));
            }
            hasHistory = !history.isEmpty();
        }

        String repoUrl = prev != null ? prev.repoHtmlUrl() : "";
        String docPath = target.path() == null ? "" : target.path();
        String webUrl = target.webUrl() == null ? "" : target.webUrl();
        String anchor = target.anchor() == null ? "" : target.anchor();

        publish(new ReadmeState(
                ReadmeState.Status.LOADING,
                seq,
                repoUrl,
                docPath,
                webUrl,
                "",
                null,
                anchor,
                "",
                hasHistory,
                0,
                false));

        CompletableFuture<ReadmeRepository.FetchResult> future =
                CompletableFuture.supplyAsync(() -> repository.fetchRawMarkdown(target.rawUrl()), ioExecutor);
        activeFuture.set(future);

        future.whenComplete((result, err) -> uiDispatcher.dispatch(() -> {
            if (disposed.get() || seq != requestSeq.get()) {
                return;
            }
            boolean canBack = canGoBack();
            if (err != null) {
                String msg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
                publish(new ReadmeState(
                        ReadmeState.Status.ERROR,
                        seq,
                        repoUrl,
                        docPath,
                        webUrl,
                        "",
                        buildErrorFallbackDocument(docPath),
                        anchor,
                        msg,
                        canBack,
                        0,
                        false));
                return;
            }
            if (result == null || !result.isSuccess()) {
                String msg = result == null ? "未能加载文档" : result.errorMessage();
                publish(new ReadmeState(
                        ReadmeState.Status.ERROR,
                        seq,
                        repoUrl,
                        docPath,
                        webUrl,
                        "",
                        buildErrorFallbackDocument(docPath),
                        anchor,
                        msg,
                        canBack,
                        0,
                        false));
                return;
            }
            MarkdownDocument parsed = MarkdownDocument.parse(result.rawMarkdown());
            publish(new ReadmeState(
                    ReadmeState.Status.READY,
                    seq,
                    repoUrl,
                    docPath,
                    webUrl,
                    result.rawMarkdown(),
                    parsed,
                    anchor,
                    "",
                    canBack,
                    0,
                    false));
        }));
    }

    /**
     * Pops the previous document from history and emits its restored state.
     *
     * @return {@code true} if navigated back to a previous document, or {@code false}
     *         if history was empty (caller may close the reader window).
     */
    public boolean goBack() {
        if (disposed.get()) {
            return false;
        }
        HistoryEntry prev;
        boolean stillCanGoBack;
        synchronized (history) {
            if (history.isEmpty()) {
                return false;
            }
            prev = history.pop();
            stillCanGoBack = !history.isEmpty();
        }
        long seq = requestSeq.incrementAndGet();
        cancelActiveFuture();
        String repoUrl = currentState != null ? currentState.repoHtmlUrl() : "";
        publish(new ReadmeState(
                ReadmeState.Status.READY,
                seq,
                repoUrl,
                prev.docPath(),
                prev.webUrl(),
                prev.rawMarkdown(),
                prev.document(),
                "",
                "",
                stillCanGoBack,
                prev.scrollY(),
                true));
        return true;
    }

    /**
     * Invalidates all in-flight requests and releases listeners and history.
     */
    public void dispose() {
        if (!disposed.compareAndSet(false, true)) {
            return;
        }
        requestSeq.incrementAndGet();
        cancelActiveFuture();
        listeners.clear();
        synchronized (history) {
            history.clear();
        }
    }

    static MarkdownDocument buildErrorFallbackDocument(String docPath) {
        return MarkdownDocument.parse(
                "## 无法加载文档：" + docPath + "\n\n"
                        + "未能读取该仓库内的 Markdown 文档（可能文件不存在、分支名不同或网络受限）。\n\n"
                        + "可点击右上角「在 GitHub 打开」在浏览器查看，或点击左上角返回原 README。");
    }

    private void cancelActiveFuture() {
        CompletableFuture<?> f = activeFuture.getAndSet(null);
        if (f != null && !f.isDone()) {
            f.cancel(false);
        }
    }

    private void publish(ReadmeState state) {
        if (disposed.get()) {
            return;
        }
        currentState = state;
        for (Consumer<ReadmeState> listener : listeners) {
            listener.accept(state);
        }
    }
}
