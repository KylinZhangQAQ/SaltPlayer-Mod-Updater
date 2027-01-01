package dev.saltupdater.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified HTTP implementation of {@link ReadmeRepository} shared by both Market inline
 * README preview and the standalone README reader window.
 *
 * <p>Strategy:</p>
 * <ul>
 *   <li>Uses official GitHub README API ({@code GET /repos/{owner}/{repo}/readme}) first to
 *       accurately resolve default branch, case variants, and download URLs.</li>
 *   <li>Handles expired/invalid Tokens safely: reports 401 to {@link GitHubTokenStateManager}
 *       and falls back to anonymous read for public repos without leaking or deleting tokens.</li>
 *   <li>Supports bounded subdirectory fallback ({@code docs/README.md}, {@code .github/README.md},
 *       {@code README.zh-CN.md}, {@code README_CN.md}) when root README returns 404.</li>
 *   <li>Streams response body with a strict {@link #MAX_README_BYTES} (2 MiB) cap.</li>
 *   <li>Deduplicates concurrent in-flight requests for the same repository.</li>
 *   <li>Logs redacted diagnostics on failure (NEVER logs tokens or Authorization headers).</li>
 * </ul>
 */
public final class HttpReadmeRepository implements ReadmeRepository {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 15_000;
    public static final int DEFAULT_MAX_REDIRECTS = 5;
    public static final int MAX_README_BYTES = 2 * 1024 * 1024;

    private static final String[] SUBDIR_FALLBACK_PATHS = {
            "docs/README.md",
            ".github/README.md",
            "README.zh-CN.md",
            "README_CN.md"
    };

    private final Settings settings;
    private final GitHubTokenStateManager tokenStateManager;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int maxRedirects;
    private final int maxReadmeBytes;
    private final ConcurrentHashMap<String, CompletableFuture<FetchResult>> inFlightRepoFetches =
            new ConcurrentHashMap<>();

    private volatile String apiBaseUrlOverride = "";
    private volatile String rawBaseUrlOverride = "";

    public HttpReadmeRepository(Settings settings) {
        this(settings, null, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS,
                DEFAULT_MAX_REDIRECTS, MAX_README_BYTES);
    }

    public HttpReadmeRepository(Settings settings, GitHubTokenStateManager tokenStateManager) {
        this(settings, tokenStateManager, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS,
                DEFAULT_MAX_REDIRECTS, MAX_README_BYTES);
    }

    public HttpReadmeRepository(Settings settings, int connectTimeoutMs, int readTimeoutMs, int maxRedirects) {
        this(settings, null, connectTimeoutMs, readTimeoutMs, maxRedirects, MAX_README_BYTES);
    }

    public HttpReadmeRepository(Settings settings, GitHubTokenStateManager tokenStateManager,
                                int connectTimeoutMs, int readTimeoutMs, int maxRedirects, int maxReadmeBytes) {
        this.settings = settings;
        this.tokenStateManager = tokenStateManager;
        this.connectTimeoutMs = Math.max(100, connectTimeoutMs);
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
        this.maxRedirects = Math.max(1, maxRedirects);
        this.maxReadmeBytes = Math.max(1024, maxReadmeBytes);
    }

    /** Test-only base URL overrides for local mock HttpServer. */
    public HttpReadmeRepository withBaseUrlsForTest(String apiBase, String rawBase) {
        this.apiBaseUrlOverride = apiBase == null ? "" : apiBase.trim().replaceAll("/+$", "");
        this.rawBaseUrlOverride = rawBase == null ? "" : rawBase.trim().replaceAll("/+$", "");
        return this;
    }

    private String apiBase() {
        return apiBaseUrlOverride.isEmpty() ? "https://api.github.com" : apiBaseUrlOverride;
    }

    private String rawBase() {
        return rawBaseUrlOverride.isEmpty() ? "https://raw.githubusercontent.com" : rawBaseUrlOverride;
    }

    @Override
    public void clearCache() {
        inFlightRepoFetches.clear();
    }

    @Override
    public FetchResult fetchRepoReadme(String repoSlug, String source) {
        String slug = normalizeSlug(repoSlug);
        if (slug.isEmpty()) {
            return FetchResult.invalidUrl("缺少有效的 GitHub 仓库地址");
        }
        String srcLabel = (source == null || source.isBlank()) ? "unknown" : source.trim();
        long reqGen = tokenStateManager != null ? tokenStateManager.generation() : 0L;
        String dedupKey = slug.toLowerCase(Locale.ROOT) + "@" + reqGen;

        CompletableFuture<FetchResult> created = new CompletableFuture<>();
        CompletableFuture<FetchResult> existing = inFlightRepoFetches.putIfAbsent(dedupKey, created);
        if (existing != null) {
            try {
                return existing.join();
            } catch (Throwable ex) {
                return FetchResult.networkError("并发等待 README 加载失败: " + ex.getMessage(), ex);
            }
        }
        try {
            FetchResult res = fetchRepoReadmeInternal(slug, srcLabel, reqGen);
            created.complete(res);
            return res;
        } catch (Throwable ex) {
            FetchResult err = FetchResult.networkError("README 加载异常: " + ex.getMessage(), ex);
            created.complete(err);
            return err;
        } finally {
            inFlightRepoFetches.remove(dedupKey, created);
        }
    }

    private FetchResult fetchRepoReadmeInternal(String slug, String source, long reqGen) {
        long startMs = System.currentTimeMillis();
        int slash = slug.indexOf('/');
        String owner = slug.substring(0, slash);
        String repo = slug.substring(slash + 1);
        String apiUrl = apiBase() + "/repos/" + encodePathSegment(owner) + "/" + encodePathSegment(repo) + "/readme";

        String token = currentToken();
        boolean tokenKnownExpired = tokenStateManager != null
                && tokenStateManager.snapshot().status() == GitHubTokenStateManager.TokenStatus.EXPIRED_OR_INVALID;
        boolean tryWithAuth = !token.isEmpty() && !tokenKnownExpired;

        // Channel 1: Official GitHub README API
        ApiResponse apiResp = requestGitHubApi(apiUrl, tryWithAuth ? token : "", reqGen, "README:" + source + ":" + slug);
        if (apiResp.ioError != null) {
            GitHubApiErrorClassifier.Classification c = GitHubApiErrorClassifier.classify(
                    0, "", null, null, null, null, tryWithAuth, apiResp.ioError);
            logReadmeResult(slug, source, "api-readme", "README", 0, c.category().name(),
                    System.currentTimeMillis() - startMs, tryWithAuth, false, "FAIL:" + c.userMessage());
            return FetchResult.networkError(c.userMessage(), apiResp.ioError);
        }

        if (apiResp.status >= 200 && apiResp.status < 300) {
            FetchResult parsed = parseReadmeApiJson(apiResp.body, slug, source, "api-readme",
                    tryWithAuth, false, startMs, apiResp.status);
            if (parsed.isSuccess() || parsed.outcome() == Outcome.TOO_LARGE
                    || parsed.outcome() == Outcome.DECODE_ERROR || parsed.outcome() == Outcome.EMPTY) {
                return parsed;
            }
        }

        // Handle 401 with token: report global Token expiration, then try anonymous fallback for public repo!
        if (apiResp.status == 401 && tryWithAuth) {
            ApiResponse anonApi = requestGitHubApi(apiUrl, "", reqGen, "README-anon:" + source + ":" + slug);
            if (anonApi.ioError == null && anonApi.status >= 200 && anonApi.status < 300) {
                FetchResult parsed = parseReadmeApiJson(anonApi.body, slug, source, "api-readme-anon-fallback",
                        false, true, startMs, anonApi.status);
                if (parsed.isSuccess()) {
                    return parsed;
                }
            }
            // Try anonymous raw fallback (handles anonymous API rate-limit while repo is public)
            FetchResult anonRaw = tryAnonymousRawCandidates(slug, source, startMs, true);
            if (anonRaw != null && anonRaw.isSuccess()) {
                return anonRaw;
            }
            // Private repo or truly inaccessible without valid token -> surface clear 401 auth error!
            logReadmeResult(slug, source, "api-readme", "README", 401, "TOKEN_INVALID_OR_EXPIRED",
                    System.currentTimeMillis() - startMs, true, true, "FAIL:401");
            return FetchResult.httpError(401, "GitHub Token 无效或已过期，无法读取该仓库 README");
        }

        // If token was already known expired, try anonymous API first then anonymous raw
        if (tokenKnownExpired) {
            FetchResult anonRaw = tryAnonymousRawCandidates(slug, source, startMs, true);
            if (anonRaw != null && anonRaw.isSuccess()) {
                return anonRaw;
            }
            if (apiResp.status == 404) {
                logReadmeResult(slug, source, "api-readme-anon", "README", 401, "TOKEN_INVALID_OR_EXPIRED",
                        System.currentTimeMillis() - startMs, false, true, "FAIL:private-or-missing-with-expired-token");
                return FetchResult.httpError(401, "GitHub Token 已失效，私有仓库或受限内容无法访问，请重新配置 Token");
            }
        }

        // Rate limit (403/429) on API -> try anonymous raw.githubusercontent.com fallback
        if (apiResp.classification != null && apiResp.classification.isRateLimit()) {
            FetchResult anonRaw = tryAnonymousRawCandidates(slug, source, startMs, true);
            if (anonRaw != null && anonRaw.isSuccess()) {
                return anonRaw;
            }
            logReadmeResult(slug, source, "api-readme", "README", apiResp.status,
                    apiResp.classification.category().name(),
                    System.currentTimeMillis() - startMs, tryWithAuth, true, "FAIL:rate-limited");
            return FetchResult.httpError(apiResp.status, apiResp.classification.userMessage());
        }

        // 404 on root README -> bounded compatible subdirectory/localized candidates via Contents API
        if (apiResp.status == 404) {
            for (String subPath : SUBDIR_FALLBACK_PATHS) {
                String subApiUrl = apiBase() + "/repos/" + encodePathSegment(owner) + "/" + encodePathSegment(repo)
                        + "/contents/" + encodeRelativePath(subPath);
                ApiResponse subResp = requestGitHubApi(subApiUrl, tryWithAuth ? token : "", reqGen,
                        "README-sub:" + source + ":" + slug);
                if (subResp.ioError == null && subResp.status >= 200 && subResp.status < 300) {
                    FetchResult parsed = parseReadmeApiJson(subResp.body, slug, source, "api-contents:" + subPath,
                            tryWithAuth, true, startMs, subResp.status);
                    if (parsed.isSuccess() || parsed.outcome() == Outcome.TOO_LARGE
                            || parsed.outcome() == Outcome.DECODE_ERROR || parsed.outcome() == Outcome.EMPTY) {
                        return parsed;
                    }
                }
                if (subResp.ioError != null || (subResp.classification != null && subResp.classification.isRateLimit())) {
                    break;
                }
            }
            // Final raw fallback for repositories with unusual API behavior
            FetchResult rawFallback = tryAnonymousRawCandidates(slug, source, startMs, true);
            if (rawFallback != null && rawFallback.isSuccess()) {
                return rawFallback;
            }
            logReadmeResult(slug, source, "api-readme", "README", 404, "NOT_FOUND",
                    System.currentTimeMillis() - startMs, tryWithAuth, true, "FAIL:404");
            return FetchResult.httpError(404, "该仓库未找到 README 文件（HTTP 404）");
        }

        // Other HTTP errors (403 permission, 5xx, etc.)
        String errMsg = apiResp.classification != null
                ? apiResp.classification.userMessage()
                : ("HTTP 请求失败 (" + apiResp.status + ")");
        String cat = apiResp.classification != null ? apiResp.classification.category().name() : "HTTP_OTHER";
        logReadmeResult(slug, source, "api-readme", "README", apiResp.status, cat,
                System.currentTimeMillis() - startMs, tryWithAuth, false, "FAIL:" + errMsg);
        return FetchResult.httpError(apiResp.status, errMsg);
    }

    private FetchResult tryAnonymousRawCandidates(String slug, String source, long startMs, boolean isFallback) {
        String[] paths = {"HEAD/README.md", "main/README.md", "master/README.md", "HEAD/readme.md", "HEAD/docs/README.md"};
        FetchResult last = null;
        for (String rel : paths) {
            String url = rawBase() + "/" + slug + "/" + rel;
            FetchResult res = fetchRawMarkdownInternal(url, false, source, slug);
            if (res.isSuccess()) {
                logReadmeResult(slug, source, "raw-anon", rel, res.httpStatus(), "OK",
                        System.currentTimeMillis() - startMs, false, isFallback, "OK");
                return res;
            }
            last = res;
            if (res.outcome() == Outcome.NETWORK_ERROR || res.outcome() == Outcome.TOO_LARGE) {
                return res;
            }
        }
        return last;
    }

    private FetchResult parseReadmeApiJson(String body, String slug, String source, String channel,
                                           boolean usedAuth, boolean fallbackUsed, long startMs, int httpStatus) {
        Map<String, Object> map;
        try {
            map = Json.parseObject(body);
        } catch (Exception parseErr) {
            logReadmeResult(slug, source, channel, "README", httpStatus, "DECODE_ERROR",
                    System.currentTimeMillis() - startMs, usedAuth, fallbackUsed, "FAIL:json-parse");
            return FetchResult.decodeError(httpStatus, "README 响应 JSON 解析失败", parseErr);
        }
        String docPath = Json.string(map.get("path"), "README.md");
        long declaredSize = Json.number(map.get("size"), 0L);
        if (declaredSize > maxReadmeBytes) {
            logReadmeResult(slug, source, channel, docPath, httpStatus, "TOO_LARGE",
                    System.currentTimeMillis() - startMs, usedAuth, fallbackUsed,
                    "FAIL:size=" + declaredSize + ">limit=" + maxReadmeBytes);
            return FetchResult.tooLarge(httpStatus,
                    "README 文件过大（超过 " + (maxReadmeBytes / (1024 * 1024)) + " MB 限制），请点击在浏览器打开查看");
        }
        String encoding = Json.string(map.get("encoding"), "");
        String content = Json.string(map.get("content"), "");
        String downloadUrl = Json.string(map.get("download_url"), "");

        if ("base64".equalsIgnoreCase(encoding) && !content.isBlank()) {
            try {
                String normalized = content.replaceAll("\\s", "");
                byte[] decoded = Base64.getDecoder().decode(normalized);
                if (decoded.length > maxReadmeBytes) {
                    logReadmeResult(slug, source, channel, docPath, httpStatus, "TOO_LARGE",
                            System.currentTimeMillis() - startMs, usedAuth, fallbackUsed, "FAIL:decoded-too-large");
                    return FetchResult.tooLarge(httpStatus,
                            "README 文件过大（超过 " + (maxReadmeBytes / (1024 * 1024)) + " MB 限制），请点击在浏览器打开查看");
                }
                String text = new String(decoded, StandardCharsets.UTF_8);
                if (text.isBlank()) {
                    logReadmeResult(slug, source, channel, docPath, httpStatus, "EMPTY",
                            System.currentTimeMillis() - startMs, usedAuth, fallbackUsed, "EMPTY");
                    return FetchResult.empty(httpStatus);
                }
                return FetchResult.ok(text, httpStatus);
            } catch (IllegalArgumentException badBase64) {
                logReadmeResult(slug, source, channel, docPath, httpStatus, "DECODE_ERROR",
                        System.currentTimeMillis() - startMs, usedAuth, fallbackUsed, "FAIL:base64-decode");
                return FetchResult.decodeError(httpStatus, "README Base64 内容解码失败", badBase64);
            }
        }
        if (!downloadUrl.isBlank()) {
            FetchResult dl = fetchRawMarkdownInternal(downloadUrl, false, source, slug);
            if (!dl.isSuccess() && usedAuth) {
                dl = fetchRawMarkdownInternal(downloadUrl, true, source, slug);
            }
            return dl;
        }
        if (!content.isBlank()) {
            return FetchResult.ok(content, httpStatus);
        }
        logReadmeResult(slug, source, channel, docPath, httpStatus, "EMPTY",
                System.currentTimeMillis() - startMs, usedAuth, fallbackUsed, "EMPTY");
        return FetchResult.empty(httpStatus);
    }

    @Override
    public FetchResult fetchRawMarkdown(String rawUrl) {
        boolean tokenKnownExpired = tokenStateManager != null
                && tokenStateManager.snapshot().status() == GitHubTokenStateManager.TokenStatus.EXPIRED_OR_INVALID;
        // For public raw.githubusercontent.com, prefer anonymous first so an expired token never poisons public reads
        boolean preferAuth = !tokenKnownExpired && !isRawGitHubHost(rawUrl);
        FetchResult first = fetchRawMarkdownInternal(rawUrl, preferAuth, "raw-doc", "");
        if (!preferAuth && first.outcome() == Outcome.HTTP_ERROR
                && (first.httpStatus() == 401 || first.httpStatus() == 403 || first.httpStatus() == 404)
                && !currentToken().isEmpty() && !tokenKnownExpired) {
            // Private repo raw URL retry with token
            return fetchRawMarkdownInternal(rawUrl, true, "raw-doc", "");
        }
        return first;
    }

    private FetchResult fetchRawMarkdownInternal(String rawUrl, boolean sendAuth, String source, String slugHint) {
        long startMs = System.currentTimeMillis();
        String encodedUrl = encodeUrlSafely(rawUrl);
        if (!isSafeHttpUri(encodedUrl)) {
            logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(rawUrl), -1, "INVALID_URL",
                    System.currentTimeMillis() - startMs, sendAuth, false, "FAIL:invalid-url");
            return FetchResult.invalidUrl("不支持或无效的文档链接");
        }
        long reqGen = tokenStateManager != null ? tokenStateManager.generation() : 0L;
        String token = sendAuth ? currentToken() : "";
        boolean usedAuth = false;
        try {
            String current = encodedUrl;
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
                boolean sentHere = false;
                if (!token.isEmpty() && isAllowedAuthHost(current)) {
                    http.setRequestProperty("Authorization", "Bearer " + token);
                    sentHere = true;
                    usedAuth = true;
                }
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String loc = http.getHeaderField("Location");
                        if (loc == null || loc.isBlank()) {
                            return FetchResult.httpError(code, "重定向响应缺少 Location");
                        }
                        current = encodeUrlSafely(URI.create(current).resolve(loc).toString());
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        String errBody = readBoundedString(http.getErrorStream(), 8192);
                        GitHubApiErrorClassifier.Classification c = GitHubApiErrorClassifier.classify(
                                code, errBody,
                                http.getHeaderField("X-RateLimit-Limit"),
                                http.getHeaderField("X-RateLimit-Remaining"),
                                http.getHeaderField("X-RateLimit-Reset"),
                                http.getHeaderField("Retry-After"),
                                sentHere, null);
                        if (tokenStateManager != null) {
                            if (c.isAuthFailure()) {
                                tokenStateManager.reportAuthFailure(reqGen, sentHere, "README-raw:" + source);
                            } else if (c.isRateLimit()) {
                                tokenStateManager.reportRateLimited(reqGen, sentHere, c.rateLimit(), c.rateRemaining(),
                                        c.rateResetEpochSec(), c.retryAfterSec(), "README-raw:" + source);
                            }
                        }
                        logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(current), code, c.category().name(),
                                System.currentTimeMillis() - startMs, sentHere, false, "FAIL:" + c.userMessage());
                        return FetchResult.httpError(code, c.userMessage());
                    }
                    long contentLength = http.getContentLengthLong();
                    if (contentLength > maxReadmeBytes) {
                        logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(current), code, "TOO_LARGE",
                                System.currentTimeMillis() - startMs, sentHere, false, "FAIL:content-length=" + contentLength);
                        return FetchResult.tooLarge(code,
                                "README 文件过大（超过 " + (maxReadmeBytes / (1024 * 1024)) + " MB 限制），请点击在浏览器打开查看");
                    }
                    Charset charset = resolveCharset(http.getContentType());
                    try (InputStream in = http.getInputStream()) {
                        if (in == null) {
                            return FetchResult.empty(code);
                        }
                        byte[] bytes = readBoundedBytes(in, maxReadmeBytes);
                        if (bytes == null) {
                            logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(current), code, "TOO_LARGE",
                                    System.currentTimeMillis() - startMs, sentHere, false, "FAIL:stream-over-limit");
                            return FetchResult.tooLarge(code,
                                    "README 文件过大（超过 " + (maxReadmeBytes / (1024 * 1024)) + " MB 限制），请点击在浏览器打开查看");
                        }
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
            logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(rawUrl), 0, "NETWORK_TIMEOUT",
                    System.currentTimeMillis() - startMs, usedAuth, false, "FAIL:timeout");
            return FetchResult.networkError("请求超时，请检查网络连接或代理配置", timeout);
        } catch (Exception ex) {
            String safeMsg = GitHubClient.sanitizeSecret(ex.getMessage(), token);
            logReadmeResult(slugHint, source, "raw", sanitizeUrlForLog(rawUrl), 0, "NETWORK_ERROR",
                    System.currentTimeMillis() - startMs, usedAuth, false, "FAIL:" + ex.getClass().getSimpleName());
            return FetchResult.networkError("网络请求异常: " + safeMsg, ex);
        }
    }

    private record ApiResponse(int status, String body, GitHubApiErrorClassifier.Classification classification,
                               Throwable ioError) {
    }

    private ApiResponse requestGitHubApi(String url, String token, long reqGen, String sourceTag) {
        String current = url;
        boolean sentToken = false;
        try {
            Proxy proxy = settings != null ? ProxySupport.resolve(settings.proxy) : null;
            for (int redirect = 0; redirect < maxRedirects; redirect++) {
                URLConnection opened = proxy == null
                        ? URI.create(current).toURL().openConnection()
                        : URI.create(current).toURL().openConnection(proxy);
                if (!(opened instanceof HttpURLConnection http)) {
                    return new ApiResponse(0, "", null, new IOException("非 HTTP 连接"));
                }
                http.setConnectTimeout(connectTimeoutMs);
                http.setReadTimeout(readTimeoutMs);
                http.setInstanceFollowRedirects(false);
                http.setRequestProperty("Accept", "application/vnd.github+json");
                http.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                http.setRequestProperty("User-Agent", "SaltPlayer-ModUpdater/1.0");
                if (token != null && !token.isBlank() && isAllowedAuthHost(current)) {
                    http.setRequestProperty("Authorization", "Bearer " + token.trim());
                    sentToken = true;
                }
                try {
                    int code = http.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String loc = http.getHeaderField("Location");
                        if (loc == null || loc.isBlank()) {
                            return new ApiResponse(code, "", null, null);
                        }
                        current = URI.create(current).resolve(loc).toString();
                        continue;
                    }
                    if (code >= 200 && code < 300) {
                        // Allow up to 4MB JSON envelope for 2MB base64 README (~2.7MB base64)
                        byte[] bytes = readBoundedBytes(http.getInputStream(), Math.max(4 * 1024 * 1024, maxReadmeBytes * 2));
                        if (bytes == null) {
                            return new ApiResponse(code, "{\"size\":" + (maxReadmeBytes + 1L) + "}", null, null);
                        }
                        if (tokenStateManager != null && sentToken) {
                            tokenStateManager.reportAuthenticatedSuccess(reqGen, true,
                                    parseIntSafe(http.getHeaderField("X-RateLimit-Limit"), 0),
                                    parseIntSafe(http.getHeaderField("X-RateLimit-Remaining"), -1),
                                    parseLongSafe(http.getHeaderField("X-RateLimit-Reset"), 0L));
                        }
                        return new ApiResponse(code, new String(bytes, StandardCharsets.UTF_8), null, null);
                    }
                    String errBody = readBoundedString(http.getErrorStream(), 8192);
                    GitHubApiErrorClassifier.Classification c = GitHubApiErrorClassifier.classify(
                            code, errBody,
                            http.getHeaderField("X-RateLimit-Limit"),
                            http.getHeaderField("X-RateLimit-Remaining"),
                            http.getHeaderField("X-RateLimit-Reset"),
                            http.getHeaderField("Retry-After"),
                            sentToken, null);
                    if (tokenStateManager != null) {
                        if (c.isAuthFailure()) {
                            tokenStateManager.reportAuthFailure(reqGen, sentToken, sourceTag);
                        } else if (c.isRateLimit()) {
                            tokenStateManager.reportRateLimited(reqGen, sentToken, c.rateLimit(), c.rateRemaining(),
                                    c.rateResetEpochSec(), c.retryAfterSec(), sourceTag);
                        }
                    }
                    return new ApiResponse(code, errBody, c, null);
                } finally {
                    http.disconnect();
                }
            }
            return new ApiResponse(310, "", null, null);
        } catch (Throwable ex) {
            return new ApiResponse(0, "", null, ex);
        }
    }

    /** Returns null if stream exceeds {@code maxBytes}. */
    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buf)) >= 0) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static String readBoundedString(InputStream in, int maxBytes) {
        if (in == null) return "";
        try (InputStream stream = in) {
            byte[] bytes = stream.readNBytes(maxBytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    private String currentToken() {
        return settings != null && settings.githubToken != null ? settings.githubToken.trim() : "";
    }

    private boolean isAllowedAuthHost(String url) {
        if (!apiBaseUrlOverride.isEmpty() && url.startsWith(apiBaseUrlOverride)) {
            return true;
        }
        if (!rawBaseUrlOverride.isEmpty() && url.startsWith(rawBaseUrlOverride)) {
            return true;
        }
        try {
            String host = URI.create(url).getHost();
            return host != null && (host.equalsIgnoreCase("raw.githubusercontent.com")
                    || host.equalsIgnoreCase("github.com")
                    || host.equalsIgnoreCase("api.github.com"));
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isRawGitHubHost(String url) {
        if (url == null) return false;
        if (!rawBaseUrlOverride.isEmpty() && url.startsWith(rawBaseUrlOverride)) {
            return true;
        }
        try {
            String host = URI.create(encodeUrlSafely(url)).getHost();
            return host != null && host.equalsIgnoreCase("raw.githubusercontent.com");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void logReadmeResult(String slug, String source, String channel, String path,
                                        int httpStatus, String category, long elapsedMs,
                                        boolean usedAuth, boolean fallbackUsed, String result) {
        String safeMsg = "[README] repo=" + (slug == null || slug.isBlank() ? "-" : slug)
                + " source=" + source
                + " channel=" + channel
                + " path=" + GitHubClient.sanitizeSecret(path, null)
                + " http=" + httpStatus
                + " category=" + category
                + " elapsedMs=" + elapsedMs
                + " auth=" + usedAuth
                + " fallback=" + fallbackUsed
                + " result=" + GitHubClient.sanitizeSecret(result, null);
        if ("OK".equals(category)) {
            Log.info(safeMsg);
        } else {
            Log.warn(safeMsg);
        }
    }

    /** Strips query string / credentials before logging any URL. */
    static String sanitizeUrlForLog(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return "";
        String clean = GitHubClient.sanitizeSecret(rawUrl.trim(), null);
        int q = clean.indexOf('?');
        if (q >= 0) {
            clean = clean.substring(0, q);
        }
        return clean;
    }

    /**
     * Safely encodes Chinese, spaces, parentheses, brackets and special characters per URI
     * path segment without double-encoding existing {@code %XX} escapes.
     */
    public static String encodeUrlSafely(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String trimmed = rawUrl.trim();
        int schemeIdx = trimmed.indexOf("://");
        if (schemeIdx <= 0) {
            return trimmed;
        }
        int pathStart = trimmed.indexOf('/', schemeIdx + 3);
        if (pathStart < 0) {
            return trimmed;
        }
        String authorityPart = trimmed.substring(0, pathStart);
        String rest = trimmed.substring(pathStart);
        String suffix = "";
        int qIdx = rest.indexOf('?');
        int hIdx = rest.indexOf('#');
        int cut = -1;
        if (qIdx >= 0 && hIdx >= 0) cut = Math.min(qIdx, hIdx);
        else if (qIdx >= 0) cut = qIdx;
        else if (hIdx >= 0) cut = hIdx;
        String pathOnly = rest;
        if (cut >= 0) {
            pathOnly = rest.substring(0, cut);
            suffix = rest.substring(cut);
        }
        String[] segments = pathOnly.split("/", -1);
        StringBuilder sb = new StringBuilder(authorityPart);
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) sb.append('/');
            String seg = segments[i];
            if (!seg.isEmpty()) {
                sb.append(encodeSegmentPreservingEscapes(seg));
            }
        }
        sb.append(suffix);
        return sb.toString();
    }

    private static String encodeSegmentPreservingEscapes(String seg) {
        StringBuilder out = new StringBuilder(seg.length());
        int i = 0;
        while (i < seg.length()) {
            char ch = seg.charAt(i);
            if (ch == '%' && i + 2 < seg.length()
                    && isHex(seg.charAt(i + 1)) && isHex(seg.charAt(i + 2))) {
                out.append(seg, i, i + 3);
                i += 3;
            } else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                out.append(ch);
                i++;
            } else {
                String encoded = URLEncoder.encode(String.valueOf(ch), StandardCharsets.UTF_8)
                        .replace("+", "%20");
                out.append(encoded);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static String encodePathSegment(String seg) {
        return URLEncoder.encode(seg, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeRelativePath(String relPath) {
        String[] parts = relPath.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(encodePathSegment(parts[i]));
        }
        return sb.toString();
    }

    private static String normalizeSlug(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String t = raw.trim();
        int idx = t.indexOf("github.com/");
        if (idx >= 0) t = t.substring(idx + "github.com/".length());
        String[] parts = t.split("[/?#]");
        if (parts.length >= 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
            return parts[0].trim() + "/" + parts[1].trim().replaceAll("\\.git$", "");
        }
        return "";
    }

    static boolean isSafeHttpUri(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(encodeUrlSafely(raw));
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

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
