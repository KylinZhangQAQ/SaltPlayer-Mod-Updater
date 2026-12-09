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
    private final ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "spw-market-images");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, ImageIcon> cache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> loading = new ConcurrentHashMap<>();
    private final Map<String, Long> failed = new ConcurrentHashMap<>();
    private final Map<String, java.util.List<Consumer<ImageIcon>>> waiters = new ConcurrentHashMap<>();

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

    public void close() {
        pool.shutdownNow();
        cache.clear();
        failed.clear();
        loading.clear();
        waiters.clear();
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
