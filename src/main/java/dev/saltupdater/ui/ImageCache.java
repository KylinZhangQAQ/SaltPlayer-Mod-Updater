package dev.saltupdater.ui;

import dev.saltupdater.core.ProxySupport;
import dev.saltupdater.core.Settings;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Small asynchronous image loader used by the plugin market cards. */
public final class ImageCache {
    private final Settings settings;
    private final Theme theme;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "spw-market-images");
        thread.setDaemon(true);
        return thread;
    });
    // Dedicated pool for README images & badges so bulk market-list icon downloads never starve README rendering.
    private final ExecutorService mediaPool = Executors.newFixedThreadPool(6, runnable -> {
        Thread thread = new Thread(runnable, "spw-readme-media");
        thread.setDaemon(true);
        return thread;
    });
    // Dedicated CPU-bound pool for off-EDT HiDPI raster downsampling & SVG rasterization.
    private final ExecutorService renderPool = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)), runnable -> {
                Thread thread = new Thread(runnable, "spw-image-render");
                thread.setDaemon(true);
                return thread;
            });
    private final Object mediaLock = new Object();
    private final Object renderLock = new Object();
    private final Map<String, java.util.List<Runnable>> renderWaiters = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong scaledHits = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong scaledMisses = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong dedupedRenderRequests = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong completedRenderTasks = new java.util.concurrent.atomic.AtomicLong();
    private static final int MAX_MEDIA_CACHE_ENTRIES = 48;
    private static final int MAX_SCALED_CACHE_ENTRIES = 96;
    private static final long MEDIA_FAIL_COOLDOWN_MS = 60_000L;
    private final Map<String, ImageIcon> cache = new ConcurrentHashMap<>();
    private final Map<String, MediaResult> mediaCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MediaResult> eldest) {
                    return size() > MAX_MEDIA_CACHE_ENTRIES;
                }
            });
    private final Map<String, BufferedImage> scaledCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
                    return size() > MAX_SCALED_CACHE_ENTRIES;
                }
            });
    private final Map<String, Boolean> loading = new ConcurrentHashMap<>();
    private final Map<String, Long> failed = new ConcurrentHashMap<>();
    private final Map<String, java.util.List<Consumer<ImageIcon>>> waiters = new ConcurrentHashMap<>();
    private final Map<String, java.util.List<Consumer<MediaResult>>> mediaWaiters = new ConcurrentHashMap<>();

    public record MediaResult(
            ImageIcon icon,
            byte[] svgBytes,
            BufferedImage rasterImage,
            boolean animatedGif,
            int naturalWidth,
            int naturalHeight,
            boolean failed
    ) {
        public boolean isSvg() {
            return svgBytes != null && svgBytes.length > 0;
        }

        public static MediaResult fail() {
            return new MediaResult(null, null, null, false, 0, 0, true);
        }
    }

    public ImageCache(Settings settings, Theme theme) {
        this.settings = settings;
        this.theme = theme;
    }

    public void load(String url, int width, int height, Consumer<ImageIcon> callback) {
        if (pool.isShutdown()) {
            return;
        }
        if (url == null || url.isBlank()) {
            SwingUtilities.invokeLater(() -> callback.accept(placeholder("?", theme.accent, width, height)));
            return;
        }
        String key = url + "|" + width + "x" + height;
        ImageIcon cached = cache.get(key);
        if (cached != null) {
            SwingUtilities.invokeLater(() -> callback.accept(cached));
            return;
        }
        if (loading.putIfAbsent(key, Boolean.TRUE) != null) {
            waiters.computeIfAbsent(key, ignored -> new java.util.concurrent.CopyOnWriteArrayList<>())
                    .add(callback);
            return;
        }
        try {
            pool.execute(() -> {
            ImageIcon icon = null;
            try {
                BufferedImage image = read(url);
                if (image != null) {
                    icon = new ImageIcon(scale(image, width, height));
                }
            } catch (Exception ignored) {
                // Placeholder below.
            } finally {
                loading.remove(key);
            }
            ImageIcon result = icon == null
                    ? placeholder("?", theme.accent, width, height)
                    : icon;
            if (icon == null) {
                failed.put(key, System.currentTimeMillis());
                cache.remove(key);
            } else {
                cache.put(key, result);
            }
            java.util.List<Consumer<ImageIcon>> pending = waiters.remove(key);
            SwingUtilities.invokeLater(() -> {
                callback.accept(result);
                if (pending != null) {
                    for (Consumer<ImageIcon> waiter : pending) {
                        waiter.accept(result);
                    }
                }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            loading.remove(key);
        }
    }

    /** Loads the untouched source image; callers draw it at the target size. */
    public void loadOriginal(String url, int fallbackWidth, int fallbackHeight,
                             Consumer<ImageIcon> callback) {
        if (pool.isShutdown()) {
            return;
        }
        if (url == null || url.isBlank()) {
            SwingUtilities.invokeLater(() -> callback.accept(
                    placeholder("?", theme.accent, fallbackWidth, fallbackHeight)));
            return;
        }
        String key = url + "|original";
        ImageIcon cached = cache.get(key);
        if (cached != null) {
            SwingUtilities.invokeLater(() -> callback.accept(cached));
            return;
        }
        if (loading.putIfAbsent(key, Boolean.TRUE) != null) {
            waiters.computeIfAbsent(key, ignored -> new java.util.concurrent.CopyOnWriteArrayList<>())
                    .add(callback);
            return;
        }
        try {
            pool.execute(() -> {
            ImageIcon icon = null;
            try {
                BufferedImage image = read(url);
                if (image != null) {
                    icon = new ImageIcon(image);
                }
            } catch (Exception ignored) {
                // Placeholder below.
            } finally {
                loading.remove(key);
            }
            ImageIcon result = icon == null
                    ? placeholder("?", theme.accent, fallbackWidth, fallbackHeight)
                    : icon;
            if (icon == null) {
                failed.put(key, System.currentTimeMillis());
                cache.remove(key);
            } else {
                cache.put(key, result);
            }
            java.util.List<Consumer<ImageIcon>> pending = waiters.remove(key);
            SwingUtilities.invokeLater(() -> {
                callback.accept(result);
                if (pending != null) {
                    for (Consumer<ImageIcon> waiter : pending) {
                        waiter.accept(result);
                    }
                }
            });
        });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            loading.remove(key);
        }
    }

    /**
     * Loads a remote image or animated GIF for Markdown rendering. Animated GIFs
     * preserve their raw bytes so Swing animates frames natively.
     */
    public void loadMedia(String url, Consumer<MediaResult> callback) {
        if (mediaPool.isShutdown()) {
            return;
        }
        if (url == null || url.isBlank()) {
            SwingUtilities.invokeLater(() -> callback.accept(MediaResult.fail()));
            return;
        }
        String key = url + "|media";
        synchronized (mediaLock) {
            MediaResult cached = mediaCache.get(key);
            if (cached != null) {
                SwingUtilities.invokeLater(() -> callback.accept(cached));
                return;
            }
            Long failedAt = failed.get(key);
            if (failedAt != null && System.currentTimeMillis() - failedAt < MEDIA_FAIL_COOLDOWN_MS) {
                SwingUtilities.invokeLater(() -> callback.accept(MediaResult.fail()));
                return;
            }
            java.util.List<Consumer<MediaResult>> inFlight = mediaWaiters.get(key);
            if (inFlight != null) {
                inFlight.add(callback);
                return;
            }
            java.util.List<Consumer<MediaResult>> list = new java.util.ArrayList<>();
            list.add(callback);
            mediaWaiters.put(key, list);
        }
        try {
            mediaPool.execute(() -> {
                MediaResult result = MediaResult.fail();
                try {
                    result = readMedia(url);
                } catch (Throwable failure) {
                    dev.saltupdater.core.Log.warn("README 图片加载失败 (" + url + "): " + failure);
                    result = MediaResult.fail();
                }
                if (result == null) {
                    result = MediaResult.fail();
                }
                java.util.List<Consumer<MediaResult>> callbacks;
                synchronized (mediaLock) {
                    if (result.failed()) {
                        failed.put(key, System.currentTimeMillis());
                        mediaCache.remove(key);
                    } else {
                        failed.remove(key);
                        mediaCache.put(key, result);
                    }
                    callbacks = mediaWaiters.remove(key);
                }
                if (callbacks == null || callbacks.isEmpty()) {
                    return;
                }
                MediaResult finalResult = result;
                SwingUtilities.invokeLater(() -> {
                    for (Consumer<MediaResult> waiter : callbacks) {
                        try {
                            waiter.accept(finalResult);
                        } catch (Throwable ignored) {
                            // Never let one stale/broken consumer block remaining waiters.
                        }
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            synchronized (mediaLock) {
                mediaWaiters.remove(key);
            }
        }
    }

    public ImageIcon placeholder(String text, Color color, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.fillRoundRect(0, 0, width - 1, height - 1, 32, 32);
            g.setColor(Color.WHITE);
            g.setFont(theme.title.deriveFont(java.awt.Font.BOLD, Math.max(16f, height / 3f)));
            java.awt.FontMetrics metrics = g.getFontMetrics();
            int x = (width - metrics.stringWidth(text)) / 2;
            int y = (height - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, x, y);
        } finally {
            g.dispose();
        }
        return new ImageIcon(image);
    }

    /** Allows the next refresh to retry URLs that previously failed. */
    public void clearFailed() {
        failed.clear();
    }

    /** Non-blocking cache lookup for a physical-pixel SVG raster; never blocks EDT. */
    public BufferedImage peekScaledSvg(String url, byte[] svgBytes, int physW, int physH) {
        if (svgBytes == null || svgBytes.length == 0 || physW <= 0 || physH <= 0) {
            return null;
        }
        String key = svgCacheKey(url, svgBytes, physW, physH);
        BufferedImage cached = scaledCache.get(key);
        if (cached != null) {
            scaledHits.incrementAndGet();
        } else {
            scaledMisses.incrementAndGet();
        }
        return cached;
    }

    /** Non-blocking cache lookup for a physical-pixel scaled raster; never blocks EDT. */
    public BufferedImage peekScaledRaster(String url, BufferedImage source, int physW, int physH) {
        if (source == null || physW <= 0 || physH <= 0) {
            return null;
        }
        if (source.getWidth() == physW && source.getHeight() == physH) {
            scaledHits.incrementAndGet();
            return source;
        }
        String key = rasterCacheKey(url, source, physW, physH);
        BufferedImage cached = scaledCache.get(key);
        if (cached != null) {
            scaledHits.incrementAndGet();
        } else {
            scaledMisses.incrementAndGet();
        }
        return cached;
    }

    /**
     * Asynchronously rasterizes an SVG at exact physical pixels on {@code renderPool}
     * with per-key task deduplication. Invokes {@code onReady} on the EDT when cached.
     */
    public void requestSvgAsync(String url, byte[] svgBytes, int physW, int physH, Runnable onReady) {
        if (renderPool.isShutdown() || svgBytes == null || svgBytes.length == 0 || physW <= 0 || physH <= 0) {
            return;
        }
        String key = svgCacheKey(url, svgBytes, physW, physH);
        submitRenderTask(key, () -> SvgRenderer.renderToSize(svgBytes, physW, physH), onReady);
    }

    /**
     * Asynchronously downsamples a raster image at exact physical pixels on {@code renderPool}
     * with per-key task deduplication. Invokes {@code onReady} on the EDT when cached.
     */
    public void requestRasterAsync(String url, BufferedImage source, int physW, int physH, Runnable onReady) {
        if (renderPool.isShutdown() || source == null || physW <= 0 || physH <= 0) {
            return;
        }
        if (source.getWidth() == physW && source.getHeight() == physH) {
            if (onReady != null) {
                SwingUtilities.invokeLater(onReady);
            }
            return;
        }
        String key = rasterCacheKey(url, source, physW, physH);
        submitRenderTask(key, () -> progressiveScale(source, physW, physH), onReady);
    }

    private void submitRenderTask(String key, java.util.function.Supplier<BufferedImage> producer, Runnable onReady) {
        synchronized (renderLock) {
            if (scaledCache.get(key) != null) {
                if (onReady != null) {
                    SwingUtilities.invokeLater(onReady);
                }
                return;
            }
            java.util.List<Runnable> inFlight = renderWaiters.get(key);
            if (inFlight != null) {
                dedupedRenderRequests.incrementAndGet();
                if (onReady != null) {
                    inFlight.add(onReady);
                }
                return;
            }
            java.util.List<Runnable> list = new java.util.ArrayList<>();
            if (onReady != null) {
                list.add(onReady);
            }
            renderWaiters.put(key, list);
        }
        try {
            renderPool.execute(() -> {
                BufferedImage rendered = null;
                try {
                    rendered = producer.get();
                } catch (Throwable failure) {
                    dev.saltupdater.core.Log.warn("后台图片渲染失败 (" + key + "): " + failure);
                }
                java.util.List<Runnable> callbacks;
                synchronized (renderLock) {
                    if (rendered != null) {
                        scaledCache.put(key, rendered);
                    }
                    callbacks = renderWaiters.remove(key);
                }
                completedRenderTasks.incrementAndGet();
                if (rendered == null || callbacks == null || callbacks.isEmpty()) {
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    for (Runnable cb : callbacks) {
                        try {
                            cb.run();
                        } catch (Throwable ignored) {
                            // Never let one stale callback block remaining waiters.
                        }
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            synchronized (renderLock) {
                renderWaiters.remove(key);
            }
        }
    }

    public long scaledCacheHits() {
        return scaledHits.get();
    }

    public long scaledCacheMisses() {
        return scaledMisses.get();
    }

    public long dedupedRenderRequests() {
        return dedupedRenderRequests.get();
    }

    public long completedRenderTasks() {
        return completedRenderTasks.get();
    }

    public int scaledCacheSize() {
        return scaledCache.size();
    }

    private static String svgCacheKey(String url, byte[] svgBytes, int physW, int physH) {
        String id = (url != null && !url.isBlank()) ? url : ("anon-svg-" + System.identityHashCode(svgBytes));
        return id + "|svg|" + physW + "x" + physH;
    }

    private static String rasterCacheKey(String url, BufferedImage source, int physW, int physH) {
        String id = (url != null && !url.isBlank()) ? url : ("anon-img-" + System.identityHashCode(source));
        return id + "|img|" + physW + "x" + physH;
    }

    /** Rasterizes and caches an SVG at exact physical pixel dimensions (1:1 device pixels). */
    public BufferedImage getOrRenderSvg(String url, byte[] svgBytes, int physW, int physH) {
        if (svgBytes == null || svgBytes.length == 0 || physW <= 0 || physH <= 0) {
            return null;
        }
        String key = svgCacheKey(url, svgBytes, physW, physH);
        BufferedImage cached = scaledCache.get(key);
        if (cached != null) {
            return cached;
        }
        BufferedImage rendered = SvgRenderer.renderToSize(svgBytes, physW, physH);
        if (rendered != null) {
            scaledCache.put(key, rendered);
        }
        return rendered;
    }

    /**
     * Scales and caches a raster image directly from its full-resolution source
     * to exact physical pixel dimensions using progressive bicubic downsampling.
     */
    public BufferedImage getOrScaleRaster(String url, BufferedImage source, int physW, int physH) {
        if (source == null || physW <= 0 || physH <= 0) {
            return null;
        }
        if (source.getWidth() == physW && source.getHeight() == physH) {
            return source;
        }
        String key = rasterCacheKey(url, source, physW, physH);
        BufferedImage cached = scaledCache.get(key);
        if (cached != null) {
            return cached;
        }
        BufferedImage scaled = progressiveScale(source, physW, physH);
        if (scaled != null) {
            scaledCache.put(key, scaled);
        }
        return scaled;
    }

    private static BufferedImage progressiveScale(BufferedImage src, int targetW, int targetH) {
        BufferedImage current = src;
        int w = src.getWidth();
        int h = src.getHeight();
        // Multi-step halving avoids aliasing when downscaling high-res screenshots.
        while (w / 2 >= targetW && h / 2 >= targetH) {
            w = Math.max(targetW, w / 2);
            h = Math.max(targetH, h / 2);
            current = drawScaled(current, w, h);
        }
        if (w != targetW || h != targetH) {
            current = drawScaled(current, targetW, targetH);
        }
        return current;
    }

    private static BufferedImage drawScaled(BufferedImage src, int width, int height) {
        BufferedImage dst = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
            g.drawImage(src, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    public void close() {
        pool.shutdownNow();
        mediaPool.shutdownNow();
        renderPool.shutdownNow();
        cache.clear();
        synchronized (mediaLock) {
            mediaCache.clear();
            mediaWaiters.clear();
        }
        synchronized (renderLock) {
            scaledCache.clear();
            renderWaiters.clear();
        }
        failed.clear();
        loading.clear();
        waiters.clear();
    }

    private record FetchedMedia(byte[] bytes, String contentType) {
    }

    private MediaResult readMedia(String url) throws Exception {
        FetchedMedia fetched = fetchBytes(url);
        if (fetched == null || fetched.bytes() == null || fetched.bytes().length == 0) {
            return MediaResult.fail();
        }
        byte[] bytes = fetched.bytes();
        String ct = fetched.contentType() == null ? "" : fetched.contentType().toLowerCase(java.util.Locale.ROOT);
        // Reject HTML error pages instead of trying to decode them as images.
        if (ct.contains("text/html") || looksLikeHtml(bytes)) {
            dev.saltupdater.core.Log.warn("README 图片返回非图片内容 (content-type=" + ct + "): " + url);
            return MediaResult.fail();
        }
        if (isGif(bytes)) {
            ImageIcon gif = new ImageIcon(bytes);
            int w = gif.getIconWidth();
            int h = gif.getIconHeight();
            if (w > 0 && h > 0) {
                return new MediaResult(gif, null, null, true, w, h, false);
            }
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (ct.contains("svg") || lower.contains(".svg") || looksLikeSvg(bytes)) {
            java.awt.Dimension size = SvgRenderer.naturalSize(bytes, 160);
            if (size != null) {
                BufferedImage preview = SvgRenderer.renderToSize(bytes, size.width, size.height);
                if (preview != null) {
                    return new MediaResult(new ImageIcon(preview), bytes, null, false,
                            size.width, size.height, false);
                }
            }
        }
        BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        if (image != null) {
            return new MediaResult(new ImageIcon(image), null, image, false,
                    image.getWidth(), image.getHeight(), false);
        }
        dev.saltupdater.core.Log.warn("README 图片格式不受支持或解码失败 (content-type=" + ct + ", bytes=" + bytes.length + "): " + url);
        return MediaResult.fail();
    }

    private FetchedMedia fetchBytes(String url) throws Exception {
        String current = toAsciiUrl(url);
        Proxy proxy = ProxySupport.resolve(settings.proxy);
        for (int redirect = 0; redirect < 6; redirect++) {
            URLConnection opened = proxy == null
                    ? URI.create(current).toURL().openConnection()
                    : URI.create(current).toURL().openConnection(proxy);
            if (!(opened instanceof HttpURLConnection http)) {
                return null;
            }
            http.setConnectTimeout(8_000);
            http.setReadTimeout(15_000);
            http.setInstanceFollowRedirects(false);
            http.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
            http.setRequestProperty("Accept", "image/gif,image/png,image/jpeg,image/webp,image/svg+xml,image/*,*/*;q=0.8");
            if (current.toLowerCase(java.util.Locale.ROOT).contains("steamusercontent.com")
                    || current.toLowerCase(java.util.Locale.ROOT).contains("steamcommunity.com")) {
                http.setRequestProperty("Referer", "https://steamcommunity.com/");
            }
            try {
                int code = http.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = http.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        return null;
                    }
                    current = toAsciiUrl(URI.create(current).resolve(location).toString());
                    continue;
                }
                if (code < 200 || code >= 300) {
                    dev.saltupdater.core.Log.warn("README 图片 HTTP " + code + ": " + url);
                    return null;
                }
                String contentType = http.getContentType();
                try (InputStream input = http.getInputStream()) {
                    if (input == null) {
                        return null;
                    }
                    // Guard against huge (>16MB) remote assets.
                    java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int total = 0;
                    int read;
                    while ((read = input.read(chunk)) >= 0) {
                        total += read;
                        if (total > 16 * 1024 * 1024) {
                            dev.saltupdater.core.Log.warn("README 图片超过 16MB 上限，已跳过: " + url);
                            return null;
                        }
                        buffer.write(chunk, 0, read);
                    }
                    return new FetchedMedia(buffer.toByteArray(), contentType);
                }
            } finally {
                http.disconnect();
            }
        }
        return null;
    }

    private static String toAsciiUrl(String raw) {
        if (raw == null) {
            return "";
        }
        try {
            return URI.create(raw.trim().replace(" ", "%20")).toASCIIString();
        } catch (Exception ignored) {
            return raw.trim();
        }
    }

    private static boolean looksLikeHtml(byte[] bytes) {
        int len = Math.min(bytes.length, 256);
        String head = new String(bytes, 0, len, java.nio.charset.StandardCharsets.UTF_8)
                .trim().toLowerCase(java.util.Locale.ROOT);
        return head.startsWith("<!doctype html") || head.startsWith("<html");
    }

    private static boolean isGif(byte[] bytes) {
        return bytes.length >= 6
                && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F'
                && bytes[3] == '8' && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
    }

    private static boolean looksLikeSvg(byte[] bytes) {
        int len = Math.min(bytes.length, 256);
        String head = new String(bytes, 0, len, java.nio.charset.StandardCharsets.UTF_8)
                .toLowerCase(java.util.Locale.ROOT);
        return head.contains("<svg");
    }

    private BufferedImage read(String url) throws Exception {
        Proxy proxy = ProxySupport.resolve(settings.proxy);
        URLConnection opened = proxy == null
                ? URI.create(url).toURL().openConnection()
                : URI.create(url).toURL().openConnection(proxy);
        if (!(opened instanceof HttpURLConnection http)) {
            return null;
        }
        http.setConnectTimeout(10_000);
        http.setReadTimeout(20_000);
        http.setInstanceFollowRedirects(true);
        http.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
        http.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8");
        http.setRequestProperty("Referer", "https://steamcommunity.com/");
        try (InputStream input = http.getInputStream()) {
            if (input == null) {
                return null;
            }
            byte[] bytes = input.readAllBytes();
            java.awt.image.BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (image != null) {
                return image;
            }
            String type = http.getContentType();
            if (url.toLowerCase(java.util.Locale.ROOT).contains(".svg")
                    || (type != null && type.toLowerCase(java.util.Locale.ROOT).contains("svg"))) {
                return SvgRenderer.render(bytes, 600);
            }
            return null;
        } finally {
            http.disconnect();
        }
    }

    private BufferedImage scale(BufferedImage source, int width, int height) {
        double scale = Math.min(width / (double) source.getWidth(), height / (double) source.getHeight());
        int targetWidth = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int targetHeight = Math.max(1, (int) Math.round(source.getHeight() * scale));
        Image scaled = source.getScaledInstance(targetWidth, targetHeight, Image.SCALE_SMOOTH);
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setColor(theme.surfaceAlt);
            g.fillRoundRect(0, 0, width, height, 14, 14);
            g.drawImage(scaled, (width - targetWidth) / 2, (height - targetHeight) / 2, null);
        } finally {
            g.dispose();
        }
        return result;
    }
}
