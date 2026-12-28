package dev.saltupdater.core;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Standard HTTP implementation of {@link ReadmeRepository} using the project's
 * {@link ProxySupport} and {@link Settings} without any Swing/AWT dependency.
 */
public final class HttpReadmeRepository implements ReadmeRepository {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 15_000;
    public static final int DEFAULT_MAX_REDIRECTS = 5;

    private final Settings settings;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int maxRedirects;

    public HttpReadmeRepository(Settings settings) {
        this(settings, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS, DEFAULT_MAX_REDIRECTS);
    }

    public HttpReadmeRepository(Settings settings, int connectTimeoutMs, int readTimeoutMs, int maxRedirects) {
        this.settings = settings;
        this.connectTimeoutMs = Math.max(100, connectTimeoutMs);
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
        this.maxRedirects = Math.max(1, maxRedirects);
    }

    @Override
    public FetchResult fetchRawMarkdown(String rawUrl) {
        if (!isSafeHttpUri(rawUrl)) {
            return FetchResult.invalidUrl("不支持或无效的外部链接");
        }
        try {
            String current = URI.create(rawUrl.trim().replace(" ", "%20")).toASCIIString();
            Proxy proxy = settings != null ? ProxySupport.resolve(settings.proxy) : null;
            for (int redirect = 0; redirect < maxRedirects; redirect++) {
                if (!isSafeHttpUri(current)) {
                    return FetchResult.invalidUrl("重定向目标地址不受支持");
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
                http.setRequestProperty("User-Agent", "salt-updater");
                if (settings != null && settings.githubToken != null && !settings.githubToken.isBlank()) {
                    String host = URI.create(current).getHost();
                    if (host != null && (host.equalsIgnoreCase("raw.githubusercontent.com")
                            || host.equalsIgnoreCase("github.com")
                            || host.equalsIgnoreCase("api.github.com"))) {
                        http.setRequestProperty("Authorization", "Bearer " + settings.githubToken.trim());
                    }
                }
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String loc = http.getHeaderField("Location");
                        if (loc == null || loc.isBlank()) {
                            return FetchResult.httpError(code, "重定向响应缺少 Location");
                        }
                        current = URI.create(current).resolve(loc).toASCIIString();
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        return FetchResult.httpError(code, "HTTP 请求失败 (" + code + ")");
                    }
                    Charset charset = resolveCharset(http.getContentType());
                    try (InputStream in = http.getInputStream()) {
                        if (in == null) {
                            return FetchResult.empty(code);
                        }
                        byte[] bytes = in.readAllBytes();
                        if (bytes.length == 0) {
                            return FetchResult.empty(code);
                        }
                        String text = new String(bytes, charset);
                        if (text.isBlank()) {
                            return FetchResult.empty(code);
                        }
                        return FetchResult.ok(text, code);
                    }
                } finally {
                    http.disconnect();
                }
            }
            return FetchResult.httpError(310, "重定向次数过多");
        } catch (SocketTimeoutException timeout) {
            return FetchResult.networkError("请求超时", timeout);
        } catch (Exception ex) {
            return FetchResult.networkError("网络请求异常: " + ex.getMessage(), ex);
        }
    }

    static boolean isSafeHttpUri(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim().replace(" ", "%20"));
            String scheme = uri.getScheme();
            if (scheme == null) {
                return false;
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            return ("http".equals(lower) || "https".equals(lower))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (Exception ignored) {
            return false;
        }
    }

    static Charset resolveCharset(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        String[] parts = contentType.split(";");
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String name = trimmed.substring("charset=".length()).trim();
                if (name.startsWith("\"") && name.endsWith("\"") && name.length() >= 2) {
                    name = name.substring(1, name.length() - 1).trim();
                }
                if (!name.isEmpty()) {
                    try {
                        return Charset.forName(name);
                    } catch (Exception ignored) {
                        return StandardCharsets.UTF_8;
                    }
                }
            }
        }
        return StandardCharsets.UTF_8;
    }
}
