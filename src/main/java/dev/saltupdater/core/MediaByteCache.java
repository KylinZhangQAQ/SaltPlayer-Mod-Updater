package dev.saltupdater.core;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * UI-agnostic bounded LRU raw-byte media cache with atomic in-flight request
 * deduplication, failed-URL cooldown, and consumer-isolated cancellation.
 *
 * <p>Can be shared directly between Swing and future Compose/Skiko views without
 * any Swing or AWT dependency.</p>
 */
public final class MediaByteCache {
    public static final int DEFAULT_MAX_ENTRIES = 64;
    public static final long DEFAULT_MAX_TOTAL_BYTES = 32L * 1024L * 1024L;
    public static final long DEFAULT_FAIL_COOLDOWN_MS = 60_000L;
    public static final int DEFAULT_MAX_FAILED_ENTRIES = 512;

    public record MediaBytes(byte[] bytes, String contentType) {
        public int size() {
            return bytes == null ? 0 : bytes.length;
        }
    }

    /**
     * Consumer-local subscription handle. Cancelling a subscription suppresses
     * only this consumer's callback and NEVER cancels the shared in-flight
     * network fetch needed by other subscribers.
     */
    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    private final MediaRepository repository;
    private final int maxEntries;
    private final long maxTotalBytes;
    private final long failCooldownMs;
    private final int maxFailedEntries;
    private final Object lock = new Object();
    private final LinkedHashMap<String, MediaBytes> lru = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<String, CompletableFuture<MediaRepository.FetchResult>> inFlight = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Long> failedAt = new LinkedHashMap<>(64, 0.75f, true);
    private final AtomicLong totalCachedBytes = new AtomicLong();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();
    private final AtomicLong dedupedRequests = new AtomicLong();
    private final AtomicLong networkFetches = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();

    public MediaByteCache(MediaRepository repository) {
        this(repository, DEFAULT_MAX_ENTRIES, DEFAULT_MAX_TOTAL_BYTES, DEFAULT_FAIL_COOLDOWN_MS);
    }

    public MediaByteCache(MediaRepository repository, int maxEntries, long maxTotalBytes, long failCooldownMs) {
        this(repository, maxEntries, maxTotalBytes, failCooldownMs, DEFAULT_MAX_FAILED_ENTRIES);
    }

    public MediaByteCache(MediaRepository repository, int maxEntries, long maxTotalBytes,
                          long failCooldownMs, int maxFailedEntries) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.maxEntries = Math.max(1, maxEntries);
        this.maxTotalBytes = Math.max(4096L, maxTotalBytes);
        this.failCooldownMs = Math.max(0L, failCooldownMs);
        this.maxFailedEntries = Math.max(1, maxFailedEntries);
    }

    /** Non-blocking raw-byte lookup (updates LRU recency). */
    public MediaBytes getIfPresent(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        synchronized (lock) {
            return lru.get(url);
        }
    }

    /**
     * Synchronous fetch with cache hit, failure cooldown, and atomic in-flight
     * deduplication across concurrent callers.
     */
    public MediaRepository.FetchResult getOrFetchBlocking(String url) {
        if (url == null || url.isBlank()) {
            return MediaRepository.FetchResult.invalidUrl("空链接");
        }
        CompletableFuture<MediaRepository.FetchResult> future;
        boolean owner = false;
        synchronized (lock) {
            MediaBytes cached = lru.get(url);
            if (cached != null) {
                cacheHits.incrementAndGet();
                return MediaRepository.FetchResult.ok(cached.bytes(), cached.contentType(), 200);
            }
            if (isInFailureCooldownLocked(url, System.currentTimeMillis())) {
                return MediaRepository.FetchResult.networkError("失败冷却中", null);
            }
            CompletableFuture<MediaRepository.FetchResult> existing = inFlight.get(url);
            if (existing != null) {
                dedupedRequests.incrementAndGet();
                future = existing;
            } else {
                cacheMisses.incrementAndGet();
                future = new CompletableFuture<>();
                inFlight.put(url, future);
                owner = true;
            }
        }
        if (!owner) {
            try {
                return future.join();
            } catch (Exception ex) {
                return MediaRepository.FetchResult.networkError("等待共享请求异常", ex);
            }
        }
        MediaRepository.FetchResult result;
        try {
            networkFetches.incrementAndGet();
            result = repository.fetch(url);
            if (result == null) {
                result = MediaRepository.FetchResult.networkError("空响应对象", null);
            }
        } catch (Throwable ex) {
            result = MediaRepository.FetchResult.networkError("媒体获取异常: " + ex.getMessage(), ex);
        }
        completeInFlight(url, future, result);
        return result;
    }

    /**
     * Asynchronous fetch with atomic deduplication and consumer-isolated
     * cancellation handle.
     */
    public Subscription fetchAsync(String url, Executor ioExecutor, Consumer<MediaRepository.FetchResult> onResult) {
        Objects.requireNonNull(ioExecutor, "ioExecutor");
        Objects.requireNonNull(onResult, "onResult");
        AtomicBoolean cancelled = new AtomicBoolean();
        Subscription sub = new Subscription() {
            @Override
            public void cancel() {
                cancelled.set(true);
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
        if (url == null || url.isBlank()) {
            if (!cancelled.get()) {
                onResult.accept(MediaRepository.FetchResult.invalidUrl("空链接"));
            }
            return sub;
        }
        CompletableFuture<MediaRepository.FetchResult> future;
        boolean owner = false;
        synchronized (lock) {
            MediaBytes cached = lru.get(url);
            if (cached != null) {
                cacheHits.incrementAndGet();
                if (!cancelled.get()) {
                    onResult.accept(MediaRepository.FetchResult.ok(cached.bytes(), cached.contentType(), 200));
                }
                return sub;
            }
            if (isInFailureCooldownLocked(url, System.currentTimeMillis())) {
                if (!cancelled.get()) {
                    onResult.accept(MediaRepository.FetchResult.networkError("失败冷却中", null));
                }
                return sub;
            }
            CompletableFuture<MediaRepository.FetchResult> existing = inFlight.get(url);
            if (existing != null) {
                dedupedRequests.incrementAndGet();
                future = existing;
            } else {
                cacheMisses.incrementAndGet();
                future = new CompletableFuture<>();
                inFlight.put(url, future);
                owner = true;
            }
        }
        future.whenComplete((res, err) -> {
            if (cancelled.get()) {
                return;
            }
            MediaRepository.FetchResult safe = res != null
                    ? res
                    : MediaRepository.FetchResult.networkError("异步获取失败", err);
            onResult.accept(safe);
        });
        if (owner) {
            try {
                ioExecutor.execute(() -> {
                    MediaRepository.FetchResult result;
                    try {
                        networkFetches.incrementAndGet();
                        result = repository.fetch(url);
                        if (result == null) {
                            result = MediaRepository.FetchResult.networkError("空响应对象", null);
                        }
                    } catch (Throwable ex) {
                        result = MediaRepository.FetchResult.networkError("媒体获取异常: " + ex.getMessage(), ex);
                    }
                    completeInFlight(url, future, result);
                });
            } catch (RuntimeException rejected) {
                completeInFlight(url, future, MediaRepository.FetchResult.networkError("线程池拒绝执行", rejected));
            }
        }
        return sub;
    }

    private void completeInFlight(String url, CompletableFuture<MediaRepository.FetchResult> future,
                                  MediaRepository.FetchResult result) {
        synchronized (lock) {
            inFlight.remove(url, future);
            if (result.isSuccess()) {
                failedAt.remove(url);
                putLocked(url, new MediaBytes(result.bytes(), result.contentType()));
            } else {
                recordFailureLocked(url, System.currentTimeMillis());
            }
        }
        future.complete(result);
    }

    private void putLocked(String url, MediaBytes entry) {
        if (entry.size() > maxTotalBytes) {
            return;
        }
        MediaBytes prev = lru.put(url, entry);
        if (prev != null) {
            totalCachedBytes.addAndGet(-prev.size());
        }
        totalCachedBytes.addAndGet(entry.size());
        Iterator<Map.Entry<String, MediaBytes>> it = lru.entrySet().iterator();
        while (it.hasNext() && (lru.size() > maxEntries || totalCachedBytes.get() > maxTotalBytes)) {
            Map.Entry<String, MediaBytes> eldest = it.next();
            it.remove();
            totalCachedBytes.addAndGet(-eldest.getValue().size());
            evictions.incrementAndGet();
        }
    }

    private boolean isInFailureCooldownLocked(String url, long nowMs) {
        Long failTs = failedAt.get(url);
        if (failTs == null) {
            return false;
        }
        if (failCooldownMs <= 0L || (nowMs - failTs) >= failCooldownMs) {
            failedAt.remove(url);
            return false;
        }
        return true;
    }

    private void recordFailureLocked(String url, long nowMs) {
        failedAt.put(url, nowMs);
        if (failedAt.size() <= maxFailedEntries) {
            return;
        }
        if (failCooldownMs > 0L) {
            Iterator<Map.Entry<String, Long>> it = failedAt.entrySet().iterator();
            while (it.hasNext()) {
                if ((nowMs - it.next().getValue()) >= failCooldownMs) {
                    it.remove();
                }
            }
        }
        Iterator<Map.Entry<String, Long>> it = failedAt.entrySet().iterator();
        while (it.hasNext() && failedAt.size() > maxFailedEntries) {
            it.next();
            it.remove();
        }
    }

    public void markFailed(String url) {
        if (url != null && !url.isBlank()) {
            synchronized (lock) {
                recordFailureLocked(url, System.currentTimeMillis());
            }
        }
    }

    public void invalidate(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        synchronized (lock) {
            MediaBytes removed = lru.remove(url);
            if (removed != null) {
                totalCachedBytes.addAndGet(-removed.size());
            }
            failedAt.remove(url);
        }
    }

    public void clearFailed() {
        synchronized (lock) {
            failedAt.clear();
        }
    }

    public void clear() {
        synchronized (lock) {
            lru.clear();
            totalCachedBytes.set(0L);
            failedAt.clear();
        }
    }

    public int failedEntryCount() {
        synchronized (lock) {
            return failedAt.size();
        }
    }

    public long cacheHits() { return cacheHits.get(); }
    public long cacheMisses() { return cacheMisses.get(); }
    public long dedupedRequests() { return dedupedRequests.get(); }
    public long networkFetches() { return networkFetches.get(); }
    public long evictions() { return evictions.get(); }
    public long totalCachedBytes() { return totalCachedBytes.get(); }
    public int entryCount() {
        synchronized (lock) {
            return lru.size();
        }
    }
}
