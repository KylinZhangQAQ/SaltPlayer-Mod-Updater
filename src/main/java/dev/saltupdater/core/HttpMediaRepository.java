package dev.saltupdater.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLConnection;
import java.util.Locale;

/**
 * Standard HTTP implementation of {@link MediaRepository} using {@link ProxySupport}
 * with redirect following (including HTTP->HTTPS), 16MB size protection, Steam
 * Referer compatibility, and strict stream/connection cleanup.
 */
public final class HttpMediaRepository implements MediaRepository {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 8_000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 15_000;
    public static final int DEFAULT_MAX_REDIRECTS = 6;
    public static final int DEFAULT_MAX_BYTES = 16 * 1024 * 1024;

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
        String current = toAsciiUrl(url);
        if (!HttpReadmeRepository.isSafeHttpUri(current)) {
            return FetchResult.invalidUrl("不支持的媒体协议: " + url);
        }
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
                http.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
                http.setRequestProperty("Accept",
                        "image/gif,image/png,image/jpeg,image/webp,image/svg+xml,image/*,*/*;q=0.8");
                String lower = current.toLowerCase(Locale.ROOT);
                if (lower.contains("steamusercontent.com") || lower.contains("steamcommunity.com")) {
                    http.setRequestProperty("Referer", "https://steamcommunity.com/");
                }
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String location = http.getHeaderField("Location");
                        if (location == null || location.isBlank()) {
                            return FetchResult.httpError(code, "重定向缺少 Location");
                        }
                        current = toAsciiUrl(URI.create(current).resolve(location).toString());
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        Log.warn("README 图片 HTTP " + code + ": " + url);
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
                                Log.warn("README 图片超过上限 (" + maxBytes + " bytes)，已跳过: " + url);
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
                } finally {
                    http.disconnect();
                }
            }
            return FetchResult.httpError(310, "重定向次数过多");
        } catch (SocketTimeoutException timeout) {
            return FetchResult.networkError("图片请求超时", timeout);
        } catch (Exception ex) {
            return FetchResult.networkError("图片网络异常: " + ex.getMessage(), ex);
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
