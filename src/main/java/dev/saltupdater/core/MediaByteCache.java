package dev.saltupdater.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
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
 * UI-agnostic bounded LRU raw-byte media cache with optional bounded disk cache,
 * atomic in-flight request deduplication, failed-URL cooldown, and consumer-isolated cancellation.
 *
 * <p>Can be shared directly between Swing and future Compose/Skiko views without
 * any Swing or AWT dependency.</p>
 */
public final class MediaByteCache {
    public static final int DEFAULT_MAX_ENTRIES = 256;
    public static final long DEFAULT_MAX_TOTAL_BYTES = 48L * 1024L * 1024L;
    public static final long DEFAULT_FAIL_COOLDOWN_MS = 15_000L;
    public static final int DEFAULT_MAX_FAILED_ENTRIES = 512;
    private static final long DEFAULT_DISK_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long MAX_DISK_ENTRY_BYTES = 8L * 1024L * 1024L;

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
    private final Object diskLock = new Object();
    private final LinkedHashMap<String, MediaBytes> lru = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<String, CompletableFuture<MediaRepository.FetchResult>> inFlight = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Long> failedAt = new LinkedHashMap<>(64, 0.75f, true);
    private final AtomicLong generation = new AtomicLong(0L);
    private final AtomicLong totalCachedBytes = new AtomicLong();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong diskHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();
    private final AtomicLong dedupedRequests = new AtomicLong();
    private final AtomicLong networkFetches = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();
    private volatile Path diskCacheDir;

    /** Enables an optional bounded disk cache directory for cross-restart avatar/image persistence. */
    public MediaByteCache withDiskCache(Path dir) {
        if (dir != null) {
            try {
                Path normalized = dir.toAbsolutePath().normalize();
                Files.createDirectories(normalized);
                this.diskCacheDir = normalized;
            } catch (Exception ex) {
                Log.warn("无法创建媒体磁盘缓存目录: " + ex.getMessage());
            }
        }
        return this;
    }

    public long diskHits() {
        return diskHits.get();
    }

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
        long requestGen;
        synchronized (lock) {
            requestGen = generation.get();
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
        MediaRepository.FetchResult result = null;
        try {
            MediaBytes fromDisk = readFromDisk(url, requestGen);
            if (fromDisk != null) {
                diskHits.incrementAndGet();
                result = MediaRepository.FetchResult.ok(fromDisk.bytes(), fromDisk.contentType(), 200);
            } else {
                networkFetches.incrementAndGet();
                result = repository.fetch(url);
                if (result == null) {
                    result = MediaRepository.FetchResult.networkError("空响应对象", null);
                } else if (result.isSuccess()) {
                    writeToDisk(url, result.bytes(), result.contentType(), requestGen);
                }
            }
        } catch (Throwable ex) {
            result = MediaRepository.FetchResult.networkError("媒体获取异常: " + ex.getMessage(), ex);
        }
        completeInFlight(url, future, result, requestGen);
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
        long requestGen;
        synchronized (lock) {
            requestGen = generation.get();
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
                        MediaBytes fromDisk = readFromDisk(url, requestGen);
                        if (fromDisk != null) {
                            diskHits.incrementAndGet();
                            result = MediaRepository.FetchResult.ok(fromDisk.bytes(), fromDisk.contentType(), 200);
                        } else {
                            networkFetches.incrementAndGet();
                            result = repository.fetch(url);
                            if (result == null) {
                                result = MediaRepository.FetchResult.networkError("空响应对象", null);
                            } else if (result.isSuccess()) {
                                writeToDisk(url, result.bytes(), result.contentType(), requestGen);
                            }
                        }
                    } catch (Throwable ex) {
                        result = MediaRepository.FetchResult.networkError("媒体获取异常: " + ex.getMessage(), ex);
                    }
                    completeInFlight(url, future, result, requestGen);
                });
            } catch (RuntimeException rejected) {
                completeInFlight(url, future, MediaRepository.FetchResult.networkError("线程池拒绝执行", rejected), requestGen);
            }
        }
        return sub;
    }

    private MediaBytes readFromDisk(String url, long requestGen) {
        Path dir = diskCacheDir;
        if (dir == null || url == null || url.isBlank()) {
            return null;
        }
        synchronized (diskLock) {
            if (requestGen != generation.get()) {
                return null;
            }
            try {
                String key = sha256Hex(url);
                Path dataFile = dir.resolve(key + ".bin");
                if (!Files.isRegularFile(dataFile, LinkOption.NOFOLLOW_LINKS)) {
                    return null;
                }
                long modified = Files.getLastModifiedTime(dataFile).toMillis();
                if (System.currentTimeMillis() - modified > DEFAULT_DISK_TTL_MS) {
                    Files.deleteIfExists(dataFile);
                    Files.deleteIfExists(dir.resolve(key + ".ct"));
                    return null;
                }
                long size = Files.size(dataFile);
                if (size <= 0L || size > MAX_DISK_ENTRY_BYTES) {
                    return null;
                }
                byte[] bytes = Files.readAllBytes(dataFile);
                Path ctFile = dir.resolve(key + ".ct");
                String ct = Files.isRegularFile(ctFile, LinkOption.NOFOLLOW_LINKS)
                        ? Files.readString(ctFile, StandardCharsets.UTF_8).trim()
                        : "";
                return new MediaBytes(bytes, ct);
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private void writeToDisk(String url, byte[] bytes, String contentType, long requestGen) {
        Path dir = diskCacheDir;
        if (dir == null || url == null || bytes == null || bytes.length == 0 || bytes.length > MAX_DISK_ENTRY_BYTES) {
            return;
        }
        synchronized (diskLock) {
            if (requestGen != generation.get()) {
                return;
            }
            try {
                String key = sha256Hex(url);
                Path tmp = dir.resolve(key + ".bin.tmp");
                Path target = dir.resolve(key + ".bin");
                Files.write(tmp, bytes);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                if (contentType != null && !contentType.isBlank()) {
                    Files.writeString(dir.resolve(key + ".ct"), contentType.trim(), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String sha256Hex(String text) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private void completeInFlight(String url, CompletableFuture<MediaRepository.FetchResult> future,
                                  MediaRepository.FetchResult result, long requestGen) {
        synchronized (lock) {
            inFlight.remove(url, future);
            if (requestGen == generation.get()) {
                if (result.isSuccess()) {
                    failedAt.remove(url);
                    putLocked(url, new MediaBytes(result.bytes(), result.contentType()));
                } else {
                    recordFailureLocked(url, System.currentTimeMillis());
                }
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

    /**
     * Clears only the in-memory byte cache and in-flight/failure indexes.
     * Disk cache remains intact across plugin shutdown; user-requested full
     * clearing uses {@link #clearAllCaches(Path)}.
     */
    public void clear() {
        synchronized (lock) {
            generation.incrementAndGet();
            lru.clear();
            totalCachedBytes.set(0L);
            failedAt.clear();
            inFlight.clear();
        }
    }

    /** Result details for a full image-byte cache clear. */
    public record ClearReport(
            boolean success,
            boolean diskConfigured,
            int memoryEntriesCleared,
            int deletedFiles,
            int failedFiles,
            int skippedEntries,
            String detail) {
    }

    /**
     * Clears L1 memory, failure cooldown, in-flight request index and all
     * regular files in the plugin-owned {@code media-cache} directory.
     *
     * @param trustedDataRoot optional plugin data directory. When supplied, the
     *                        cache directory must resolve exactly to
     *                        {@code <trustedDataRoot>/media-cache}.
     */
    public ClearReport clearAllCaches(Path trustedDataRoot) {
        int memoryEntries;
        synchronized (lock) {
            generation.incrementAndGet();
            memoryEntries = lru.size();
            lru.clear();
            totalCachedBytes.set(0L);
            failedAt.clear();
            inFlight.clear();
        }

        Path dir = diskCacheDir;
        if (dir == null) {
            return new ClearReport(true, false, memoryEntries, 0, 0, 0, "未配置磁盘图片缓存，已清空内存缓存");
        }

        int deleted = 0;
        int failed = 0;
        int skipped = 0;
        StringBuilder detail = new StringBuilder();
        synchronized (diskLock) {
            Path normalized = dir.toAbsolutePath().normalize();
            if (!"media-cache".equals(normalized.getFileName() == null ? "" : normalized.getFileName().toString())) {
                return new ClearReport(false, true, memoryEntries, 0, 1, 0,
                        "磁盘缓存目录不安全（非 media-cache）: " + normalized);
            }
            if (trustedDataRoot != null) {
                Path trusted = trustedDataRoot.toAbsolutePath().normalize();
                Path expected = trusted.resolve("media-cache").normalize();
                if (!normalized.equals(expected)) {
                    return new ClearReport(false, true, memoryEntries, 0, 1, 0,
                            "磁盘缓存目录越界（期望 " + expected + "，实际 " + normalized + "）");
                }
            }
            if (Files.isSymbolicLink(normalized)) {
                return new ClearReport(false, true, memoryEntries, 0, 1, 0,
                        "磁盘缓存目录是符号链接，已拒绝清理: " + normalized);
            }
            if (!Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
                return new ClearReport(true, true, memoryEntries, 0, 0, 0, "磁盘缓存目录不存在，无需删除");
            }
            if (!Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
                return new ClearReport(false, true, memoryEntries, 0, 1, 0,
                        "磁盘缓存路径不是目录: " + normalized);
            }
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(normalized)) {
                for (Path entry : entries) {
                    if (Files.isSymbolicLink(entry) || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        skipped++;
                        if (detail.length() > 0) detail.append("; ");
                        detail.append("跳过非普通文件: ").append(entry.getFileName());
                        continue;
                    }
                    try {
                        if (Files.deleteIfExists(entry)) {
                            deleted++;
                        }
                    } catch (Exception ex) {
                        failed++;
                        if (detail.length() > 0) detail.append("; ");
                        detail.append("删除失败: ").append(entry.getFileName())
                                .append(" (").append(ex.getClass().getSimpleName()).append(")");
                    }
                }
            } catch (Exception ex) {
                failed++;
                if (detail.length() > 0) detail.append("; ");
                detail.append("读取缓存目录失败: ").append(ex.getClass().getSimpleName());
            }
        }
        boolean success = failed == 0 && skipped == 0;
        String message = success
                ? "已清空内存缓存并删除 " + deleted + " 个磁盘缓存文件"
                : "部分缓存未完成清理（删除 " + deleted + "，失败 " + failed + "，跳过 " + skipped + "）"
                + (detail.length() > 0 ? ": " + detail : "");
        return new ClearReport(success, true, memoryEntries, deleted, failed, skipped, message);
    }

    /** Convenience overload using the configured cache directory itself. */
    public ClearReport clearAllCaches() {
        return clearAllCaches(null);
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
