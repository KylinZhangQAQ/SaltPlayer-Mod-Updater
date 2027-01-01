package dev.saltupdater.ui;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Generation-guarded in-memory cache for parsed market README previews.
 * Clearing is atomic with respect to late background fetch completion, so an
 * older fetch cannot repopulate a newer cache generation.
 */
public final class ReadmePreviewCache {
    private static final Object LOCK = new Object();
    private static final ConcurrentHashMap<String, MarkdownDocument> CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong GENERATION = new AtomicLong(0L);
    private static final CopyOnWriteArrayList<Consumer<Long>> LISTENERS = new CopyOnWriteArrayList<>();

    private ReadmePreviewCache() {
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static MarkdownDocument get(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        synchronized (LOCK) {
            return CACHE.get(key);
        }
    }

    /**
     * Stores [document] only when [expectedGeneration] is still current.
     * Returns false for a stale fetch after {@link #clear()} so callers can
     * discard its result instead of updating the cache or UI.
     */
    public static boolean putIfGeneration(String key, MarkdownDocument document, long expectedGeneration) {
        if (key == null || key.isBlank() || document == null) {
            return false;
        }
        synchronized (LOCK) {
            if (expectedGeneration != GENERATION.get()) {
                return false;
            }
            CACHE.put(key, document);
            return true;
        }
    }

    public static int clear() {
        int removed;
        long nextGeneration;
        List<Consumer<Long>> listeners;
        synchronized (LOCK) {
            removed = CACHE.size();
            CACHE.clear();
            nextGeneration = GENERATION.incrementAndGet();
            listeners = List.copyOf(LISTENERS);
        }
        for (Consumer<Long> listener : listeners) {
            try {
                listener.accept(nextGeneration);
            } catch (RuntimeException ignored) {
            }
        }
        return removed;
    }

    public static int size() {
        synchronized (LOCK) {
            return CACHE.size();
        }
    }

    public static void addListener(Consumer<Long> listener) {
        if (listener != null) {
            LISTENERS.addIfAbsent(listener);
        }
    }

    public static void removeListener(Consumer<Long> listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    public static int listenerCount() {
        return LISTENERS.size();
    }
}
