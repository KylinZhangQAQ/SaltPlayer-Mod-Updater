package dev.saltupdater.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLConnection;
import java.util.Locale;

/**
 * Pure {@code java.base} ({@link HttpURLConnection}) implementation of {@link MediaRepository}
 * compatible with Salt Player's custom jlink runtime (which omits {@code java.net.http}).
 *
 * <p>Preserves OpenJDK HTTP Keep-Alive socket pooling by draining and closing response streams
 * instead of calling {@code disconnect()} on normal responses, raises {@code http.maxConnections}
 * to support concurrent avatar + media pools, follows safe HTTP/HTTPS redirects, applies Steam
 * Referer compatibility, retries transient network/5xx errors once, and emits lightweight
 * slow/error diagnostics.</p>
 */
public final class HttpMediaRepository implements MediaRepository {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 6_000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 12_000;
    public static final int DEFAULT_MAX_REDIRECTS = 6;
    public static final int DEFAULT_MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_TRANSIENT_RETRIES = 1;
    private static final long RETRY_BACKOFF_MS = 250L;
    private static final long SLOW_LOG_THRESHOLD_MS = 1_500L;

    static {
        // Ensure OpenJDK's built-in KeepAliveCache stays enabled and sized for concurrent avatar + media pools.
        if (System.getProperty("http.keepAlive") == null) {
            System.setProperty("http.keepAlive", "true");
        }
        if (System.getProperty("http.maxConnections") == null) {
            System.setProperty("http.maxConnections", "16");
        }
    }

    private final Settings settings;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int maxRedirects;
    private final int maxBytes;

    public HttpMediaRepository(Settings settings) {
        this(settings, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS,
                DEFAULT_MAX_REDIRECTS, DEFAULT_MAX_BYTES);
    }

    public HttpMediaRepository(Settings settings, int connectTimeoutMs, int readTimeoutMs,
                               int maxRedirects, int maxBytes) {
        this.settings = settings;
        this.connectTimeoutMs = Math.max(100, connectTimeoutMs);
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
        this.maxRedirects = Math.max(1, maxRedirects);
        this.maxBytes = Math.max(1024, maxBytes);
    }

    @Override
    public FetchResult fetch(String url) {
        if (url == null || url.isBlank()) {
            return FetchResult.invalidUrl("空链接");
        }
        String initial = toAsciiUrl(url);
        if (!HttpReadmeRepository.isSafeHttpUri(initial)) {
            return FetchResult.invalidUrl("不支持的媒体协议: " + url);
        }

        long overallStartMs = System.currentTimeMillis();
        FetchResult lastFailure = null;
        for (int attempt = 0; attempt <= MAX_TRANSIENT_RETRIES; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(RETRY_BACKOFF_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return FetchResult.networkError("图片请求被中断", ie);
                }
            }
            FetchResult res = fetchOnce(url, initial, attempt);
            if (res.isSuccess()) {
                long elapsed = System.currentTimeMillis() - overallStartMs;
                if (elapsed >= SLOW_LOG_THRESHOLD_MS || attempt > 0) {
                    Log.info("[MEDIA-HTTP] ok url=" + summarizeUrl(url)
                            + " bytes=" + (res.bytes() != null ? res.bytes().length : 0)
                            + " elapsedMs=" + elapsed + " attempts=" + (attempt + 1));
                }
                return res;
            }
            lastFailure = res;
            if (!isRetryable(res) || attempt >= MAX_TRANSIENT_RETRIES) {
                long elapsed = System.currentTimeMillis() - overallStartMs;
                Log.info("[MEDIA-HTTP] fail url=" + summarizeUrl(url)
                        + " outcome=" + res.outcome()
                        + " http=" + res.httpStatus()
                        + " elapsedMs=" + elapsed
                        + " attempts=" + (attempt + 1)
                        + " msg=" + res.errorMessage());
                return res;
            }
        }
        return lastFailure != null ? lastFailure : FetchResult.networkError("图片网络异常", null);
    }

    private static boolean isRetryable(FetchResult res) {
        if (res == null) return false;
        if (res.outcome() == Outcome.NETWORK_ERROR) return true;
        int code = res.httpStatus();
        return res.outcome() == Outcome.HTTP_ERROR && (code == 429 || code == 502 || code == 503 || code == 504);
    }

    private FetchResult fetchOnce(String originalUrl, String startUrl, int attempt) {
        String current = startUrl;
        try {
            Proxy proxy = settings != null ? ProxySupport.resolve(settings.proxy) : null;
            for (int redirect = 0; redirect < maxRedirects; redirect++) {
                if (!HttpReadmeRepository.isSafeHttpUri(current)) {
                    return FetchResult.invalidUrl("重定向目标协议不受支持");
                }
                URLConnection opened = proxy == null
                        ? URI.create(current).toURL().openConnection()
                        : URI.create(current).toURL().openConnection(proxy);
                if (!(opened instanceof HttpURLConnection http)) {
                    return FetchResult.invalidUrl("非 HTTP/HTTPS 连接");
                }
                http.setConnectTimeout(connectTimeoutMs);
                http.setReadTimeout(readTimeoutMs);
                http.setInstanceFollowRedirects(false);
                http.setRequestProperty("Connection", "keep-alive");
                http.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
                http.setRequestProperty("Accept",
                        "image/gif,image/png,image/jpeg,image/webp,image/svg+xml,image/*,*/*;q=0.8");
                String lower = current.toLowerCase(Locale.ROOT);
                if (lower.contains("steamusercontent.com") || lower.contains("steamcommunity.com")) {
                    http.setRequestProperty("Referer", "https://steamcommunity.com/");
                }

                boolean mustDisconnect = false;
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        drainQuietly(http.getInputStream());
                        String location = http.getHeaderField("Location");
                        if (location == null || location.isBlank()) {
                            return FetchResult.httpError(code, "重定向缺少 Location");
                        }
                        current = toAsciiUrl(URI.create(current).resolve(location).toString());
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        drainQuietly(http.getErrorStream());
                        if (attempt >= MAX_TRANSIENT_RETRIES) {
                            Log.warn("媒体图片 HTTP " + code + ": " + summarizeUrl(originalUrl));
                        }
                        return FetchResult.httpError(code, "HTTP " + code);
                    }
                    String contentType = http.getContentType();
                    try (InputStream input = http.getInputStream()) {
                        if (input == null) {
                            return FetchResult.empty(code);
                        }
                        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                        byte[] chunk = new byte[8192];
                        int total = 0;
                        int read;
                        while ((read = input.read(chunk)) >= 0) {
                            total += read;
                            if (total > maxBytes) {
                                mustDisconnect = true;
                                Log.warn("媒体图片超过上限 (" + maxBytes + " bytes)，已跳过: " + summarizeUrl(originalUrl));
                                return FetchResult.tooLarge(maxBytes);
                            }
                            buffer.write(chunk, 0, read);
                        }
                        byte[] bytes = buffer.toByteArray();
                        if (bytes.length == 0) {
                            return FetchResult.empty(code);
                        }
                        return FetchResult.ok(bytes, contentType, code);
                    }
                } catch (IOException ioEx) {
                    mustDisconnect = true;
                    throw ioEx;
                } finally {
                    // Only tear down the socket on aborted/broken streams so healthy connections
                    // return cleanly to OpenJDK's KeepAliveCache pool for reuse.
                    if (mustDisconnect) {
                        http.disconnect();
                    }
                }
            }
            return FetchResult.httpError(310, "重定向次数过多");
        } catch (SocketTimeoutException timeout) {
            return FetchResult.networkError("图片请求超时", timeout);
        } catch (Exception ex) {
            return FetchResult.networkError("图片网络异常: " + ex.getMessage(), ex);
        }
    }

    private static void drainQuietly(InputStream in) {
        if (in == null) return;
        try (InputStream stream = in) {
            byte[] buf = new byte[2048];
            int drained = 0;
            while (drained < 65_536) {
                int r = stream.read(buf);
                if (r < 0) break;
                drained += r;
            }
        } catch (IOException ignored) {
        }
    }

    static String summarizeUrl(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            URI uri = URI.create(raw.trim());
            String host = uri.getHost() != null ? uri.getHost() : "";
            String path = uri.getPath() != null ? uri.getPath() : "";
            if (path.length() > 48) {
                path = path.substring(0, 48) + "...";
            }
            return host + path;
        } catch (Exception ignored) {
            return raw.length() > 64 ? raw.substring(0, 64) + "..." : raw;
        }
    }

    static String toAsciiUrl(String raw) {
        if (raw == null) {
            return "";
        }
        try {
            return URI.create(raw.trim().replace(" ", "%20")).toASCIIString();
        } catch (Exception ignored) {
            return raw.trim();
        }
    }
}
