package dev.saltupdater.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;

/** GitHub REST client implemented on java.base only. */
public final class GitHubClient {
    private static final String USER_AGENT = "SaltPlayer-ModUpdater/1.0";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final long TOTAL_REQUEST_TIMEOUT_MS = 20_000L;
    private static final int MAX_BODY = 4 * 1024 * 1024;

    /**
     * Cooperative + forceful cancellation token for in-flight GitHub API calls.
     * Calling {@link #cancel(String)} immediately disconnects all registered
     * {@link HttpURLConnection} instances so threads blocked on half-open sockets
     * after Windows sleep/resume unblock promptly.
     */
    public static final class RequestCancelToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final Set<HttpURLConnection> activeConnections = ConcurrentHashMap.newKeySet();
        private volatile String cancelReason = "";

        public boolean isCancelled() {
            return cancelled.get();
        }

        public String cancelReason() {
            return cancelReason;
        }

        public void cancel(String reason) {
            this.cancelReason = reason == null ? "" : reason;
            if (cancelled.compareAndSet(false, true)) {
                for (HttpURLConnection conn : activeConnections) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                        // Best-effort disconnect to unblock socket I/O.
                    }
                }
                activeConnections.clear();
            }
        }

        void register(HttpURLConnection conn) {
            if (conn == null) return;
            activeConnections.add(conn);
            if (cancelled.get()) {
                activeConnections.remove(conn);
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }

        void unregister(HttpURLConnection conn) {
            if (conn != null) {
                activeConnections.remove(conn);
            }
        }
    }

    private final Settings settings;
    private final GitHubTokenStateManager tokenStateManager;
    private volatile String apiBaseUrlOverride = "";

    /**
     * Structured result of live GitHub Token verification via {@code GET /user}.
     * Never contains the raw token string.
     */
    public record TokenVerificationResult(
            boolean valid,
            String username,
            String tokenType,
            int rateLimit,
            int rateRemaining,
            String errorKind,
            String message,
            String hint
    ) {
    }

    public GitHubClient(Settings settings) {
        this(settings, null);
    }

    public GitHubClient(Settings settings, GitHubTokenStateManager tokenStateManager) {
        this.settings = settings;
        this.tokenStateManager = tokenStateManager;
    }

    /** Test-only base URL override (e.g. local mock HttpServer); empty in production. */
    public GitHubClient withApiBaseUrlForTest(String baseUrl) {
        this.apiBaseUrlOverride = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        return this;
    }

    private String apiBase() {
        return apiBaseUrlOverride.isEmpty() ? "https://api.github.com" : apiBaseUrlOverride;
    }

    /** Strips any accidental occurrence of {@code secret} from error/log strings. */
    public static String sanitizeSecret(String text, String secret) {
        if (text == null) return "";
        String out = text;
        if (secret != null && !secret.isBlank()) {
            out = out.replace(secret.trim(), "***");
        }
        out = out.replaceAll("github_pat_[A-Za-z0-9_]+", "***");
        out = out.replaceAll("gh[pousr]_[A-Za-z0-9_]+", "***");
        return out;
    }

    /** Detects human-readable GitHub PAT type from its official prefix. */
    public static String detectTokenType(String token) {
        String t = token == null ? "" : token.trim();
        if (t.startsWith("github_pat_")) return "Fine-grained Token";
        if (t.startsWith("ghp_") || t.startsWith("gho_")) return "Classic Token";
        return "GitHub Token";
    }

    /**
     * Classifies HTTP / I/O failures from {@code GET /user} into clear, user-friendly
     * Chinese error messages without ever leaking the candidate token.
     */
    public static TokenVerificationResult classifyVerificationError(
            int status,
            String body,
            String rateRemainingHeader,
            String tokenType,
            Throwable ioError,
            String candidateToken) {
        if (ioError != null) {
            String safeDetail = sanitizeSecret(ioError.getMessage(), candidateToken);
            String hint = (settingsHint(ioError));
            return new TokenVerificationResult(
                    false, "", tokenType, 0, 0,
                    "NETWORK_ERROR",
                    "网络连接失败" + (safeDetail.isBlank() ? "" : "：" + safeDetail),
                    hint
            );
        }
        String lowerBody = body == null ? "" : body.toLowerCase(Locale.ROOT);
        if (status == 401) {
            return new TokenVerificationResult(
                    false, "", tokenType, 0, 0,
                    "INVALID_OR_EXPIRED",
                    "Token 无效或已经过期",
                    "请检查是否完整复制了 Token，或回到 GitHub 重新生成新的 Token。"
            );
        }
        if ((status == 403 || status == 429) && "0".equals(rateRemainingHeader)) {
            return new TokenVerificationResult(
                    false, "", tokenType, 0, 0,
                    "RATE_LIMITED",
                    "GitHub API 请求受到限制（配额已用完）",
                    "请稍后等待限额重置后再重试验证。"
            );
        }
        if (status == 403 && (lowerBody.contains("organization")
                || lowerBody.contains("saml")
                || lowerBody.contains("sso")
                || lowerBody.contains("approval"))) {
            return new TokenVerificationResult(
                    false, "", tokenType, 0, 0,
                    "ORG_APPROVAL_REQUIRED",
                    "Token 尚未获得组织批准或需要完成 SSO 授权",
                    "请在 GitHub 对应组织页面批准该 Fine-grained Token 或完成 SAML SSO 授权。"
            );
        }
        if (status == 403) {
            return new TokenVerificationResult(
                    false, "", tokenType, 0, 0,
                    "INSUFFICIENT_PERMISSION",
                    "Token 权限不足，无法完成认证校验",
                    "请确认 Token 未被禁用，访问私有仓库时需勾选 Contents: Read-only。"
            );
        }
        return new TokenVerificationResult(
                false, "", tokenType, 0, 0,
                "HTTP_" + status,
                "GitHub 返回异常状态（HTTP " + status + "）",
                "请稍后重试，或检查网络代理设置。"
        );
    }

    private static String settingsHint(Throwable ioError) {
        if (ioError instanceof UnknownHostException) {
            return "无法解析 api.github.com，请检查网络或代理设置。";
        }
        if (ioError instanceof SocketTimeoutException) {
            return "连接 GitHub 超时，请检查网络或代理是否可用。";
        }
        if (ioError instanceof SSLException) {
            return "HTTPS 安全连接失败，请检查系统时间或代理证书配置。";
        }
        return "请检查网络连接，或确认设置中的代理地址是否正确。";
    }

    /**
     * Verifies {@code candidateToken} directly against {@code GET https://api.github.com/user}
     * without mutating {@link #settings} and without ever logging the token.
     */
    public TokenVerificationResult verifyToken(String candidateToken) {
        String trimmed = candidateToken == null ? "" : candidateToken.trim();
        if (trimmed.isEmpty()) {
            return new TokenVerificationResult(
                    false, "", "", 0, 0,
                    "EMPTY",
                    "请先粘贴 GitHub Token",
                    "按照上方步骤生成并复制 Token 后，粘贴到输入框再点击保存并验证。"
            );
        }
        String tokenType = detectTokenType(trimmed);
        long deadlineNanos = System.nanoTime() + TOTAL_REQUEST_TIMEOUT_MS * 1_000_000L;
        HttpURLConnection connection = null;
        try {
            connection = open(apiBase() + "/user", deadlineNanos);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Authorization", "Bearer " + trimmed);

            int status = connection.getResponseCode();
            String body = readBody(connection, status, null, deadlineNanos);
            String limitHeader = connection.getHeaderField("X-RateLimit-Limit");
            String remHeader = connection.getHeaderField("X-RateLimit-Remaining");
            int rateLimit = parseIntSafe(limitHeader, 0);
            int rateRemaining = parseIntSafe(remHeader, 0);

            if (status >= 200 && status < 300) {
                String login = "";
                try {
                    Map<String, Object> root = Json.parseObject(body);
                    login = Json.string(root.get("login"), "");
                } catch (RuntimeException ignored) {
                }
                return new TokenVerificationResult(
                        true,
                        login,
                        tokenType,
                        rateLimit,
                        rateRemaining,
                        "",
                        "GitHub 认证成功",
                        rateLimit > 0
                                ? "当前 API 限额：" + rateRemaining + " / " + rateLimit + " 次/小时"
                                : "Token 已验证并保存"
                );
            }
            return classifyVerificationError(status, body, remHeader, tokenType, null, trimmed);
        } catch (IOException | UpdateError failure) {
            return classifyVerificationError(0, "", null, tokenType, failure, trimmed);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public List<GitHubRepoItem> searchTopic(String query, int page) throws UpdateError {
        // The public topic page includes forked repositories; the search API
        // excludes forks unless fork:true is explicit.
        StringBuilder q = new StringBuilder("topic:salt-player-plugins fork:true");
        if (query != null && !query.isBlank()) {
            q.append(' ').append(query.trim());
        }
        String url = apiBase() + "/search/repositories?q="
                + URLEncoder.encode(q.toString(), StandardCharsets.UTF_8)
                + "&sort=updated&order=desc&per_page=100&page=" + Math.max(1, page);
        String body = get(url, true);
        try {
            Map<String, Object> root = Json.parseObject(body);
            List<GitHubRepoItem> result = new ArrayList<>();
            for (Object entry : Json.list(root.get("items"))) {
                Map<String, Object> map = Json.map(entry);
                String fullName = Json.string(map.get("full_name"), "");
                if (fullName.isBlank() || !fullName.contains("/")) {
                    continue;
                }
                String owner = fullName.substring(0, fullName.indexOf('/'));
                String name = fullName.substring(fullName.indexOf('/') + 1);
                String htmlUrl = Json.string(map.get("html_url"),
                        "https://github.com/" + fullName);
                result.add(new GitHubRepoItem(
                        owner,
                        name,
                        fullName,
                        Json.string(map.get("description"), ""),
                        Json.integer(map.get("stargazers_count"), 0),
                        Json.string(map.get("updated_at"), ""),
                        htmlUrl,
                        Json.string(Json.get(map, "owner", "avatar_url"), ""),
                        new RepoStore.GitHubRepo(owner, name)
                ));
            }
            return result;
        } catch (RuntimeException failure) {
            throw UpdateError.http("GH-SEARCH", "GitHub 仓库搜索结果无法解析",
                    "稍后重试，或直接打开 GitHub topic 页面。", 200, failure.toString());
        }
    }

    public List<ReleaseInfo> releases(RepoStore.GitHubRepo repo, int limit) throws UpdateError {
        return releases(repo, limit, null);
    }

    public List<ReleaseInfo> releases(RepoStore.GitHubRepo repo, int limit, RequestCancelToken cancelToken) throws UpdateError {
        int pageSize = Math.max(1, Math.min(100, limit));
        String url = apiBase() + "/repos/" + encode(repo.owner()) + "/" + encode(repo.name()) + "/releases?per_page=" + pageSize;
        String body = get(url, true, cancelToken);
        Object parsed;
        try {
            parsed = Json.parse(body);
        } catch (RuntimeException failure) {
            throw UpdateError.http("GH-JSON", "GitHub 返回的数据无法解析", "稍后重试，或打开发布页手动检查。",
                    200, failure.toString());
        }
        if (!(parsed instanceof List<?> list)) {
            throw UpdateError.http("GH-JSON", "GitHub 返回的数据格式异常", "稍后重试，或打开发布页手动检查。",
                    200, body);
        }
        List<ReleaseInfo> releases = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> releaseMap = (Map<String, Object>) map;
            if (Json.bool(releaseMap.get("draft"), false)) {
                continue;
            }
            boolean prerelease = Json.bool(releaseMap.get("prerelease"), false);
            if (prerelease && !settings.includePrerelease) {
                continue;
            }
            ReleaseInfo release = parseRelease(releaseMap);
            if (release.version() == null) {
                String tag = Json.string(releaseMap.get("tag_name"), "?");
                if (skipped.size() < 5) {
                    skipped.add(tag);
                }
                continue;
            }
            releases.add(release);
        }
        if (releases.isEmpty()) {
            String extra = skipped.isEmpty() ? "" : "（无法识别的标签: " + String.join(", ", skipped) + "）";
            throw UpdateError.of("GH-NO-RELEASE",
                    "仓库没有可用于比较的 Release" + extra,
                    "确认仓库已发布 Release，标签支持 v1.2.3、名称-v1.2.3 这类格式；"
                            + "也可以打开发布页手动下载。");
        }
        releases.sort((left, right) -> {
            String l = left.publishedAt() == null ? "" : left.publishedAt();
            String r = right.publishedAt() == null ? "" : right.publishedAt();
            return r.compareTo(l);
        });
        return List.copyOf(releases);
    }

    public ReleaseInfo latestRelease(ModInfo mod, RepoStore.GitHubRepo repo) throws UpdateError {
        return latestRelease(mod, repo, null);
    }

    public ReleaseInfo latestRelease(ModInfo mod, RepoStore.GitHubRepo repo, RequestCancelToken cancelToken) throws UpdateError {
        return newestByPublished(releases(repo, 100, cancelToken));
    }

    public AssetInfo selectAsset(ReleaseInfo release, ModInfo mod) throws UpdateError {
        List<AssetInfo> candidates = release.assets().stream()
                .filter(asset -> {
                    String name = asset.name().toLowerCase(Locale.ROOT);
                    return name.endsWith(".spmod") || name.endsWith(".zip");
                })
                .toList();
        if (candidates.isEmpty()) {
            throw UpdateError.of("GH-ASSET-MISSING",
                    "Release（" + release.displayVersion() + "）没有 .spmod 或可安装的 .zip 安装包",
                    "如果只有源码压缩包，它不能直接安装；请打开发布页查看，或让作者补充插件包资产。");
        }
        String id = mod.id.toLowerCase(Locale.ROOT);
        String version = release.displayVersion().toLowerCase(Locale.ROOT);
        String name = mod.displayName().toLowerCase(Locale.ROOT).replace(' ', '-');
        return candidates.stream()
                .max(Comparator.comparingInt(asset -> {
                    String lower = asset.name().toLowerCase(Locale.ROOT);
                    int packageBonus = lower.endsWith(".spmod") ? 500 : 0;
                    return packageBonus + score(lower, id, version, name);
                }))
                .orElse(candidates.get(0));
    }

    public static boolean isPackageAsset(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".spmod") || lower.endsWith(".zip");
    }

    private static int score(String asset, String id, String version, String modName) {
        int score = 0;
        if (asset.contains(id)) {
            score += 120;
        }
        if (asset.contains(version)) {
            score += 80;
        }
        if (!modName.isBlank() && asset.contains(modName)) {
            score += 40;
        }
        if (asset.contains("win") || asset.contains("windows")) {
            score += 10;
        }
        if (asset.contains("source") || asset.contains("src")) {
            score -= 200;
        }
        if (asset.contains("debug") || asset.contains("javadoc") || asset.contains("sources")) {
            score -= 100;
        }
        return score;
    }

    /** Picks the release published most recently; tag numbers can be non-monotonic. */
    public static ReleaseInfo newestByPublished(List<ReleaseInfo> releases) {
        ReleaseInfo best = null;
        for (ReleaseInfo candidate : releases) {
            if (best == null || isPublishedAfter(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean isPublishedAfter(ReleaseInfo candidate, ReleaseInfo current) {
        String left = candidate.publishedAt();
        String right = current.publishedAt();
        if (left == null || left.isBlank()) {
            return false;
        }
        if (right == null || right.isBlank()) {
            return true;
        }
        return left.compareTo(right) > 0;
    }

    private ReleaseInfo parseRelease(Map<String, Object> map) {
        String tag = Json.string(map.get("tag_name"), "");
        Version version = Version.parseTag(tag);
        List<AssetInfo> assets = new ArrayList<>();
        Object assetsValue = map.get("assets");
        if (assetsValue instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> assetMap)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> asset = (Map<String, Object>) assetMap;
                String name = Json.string(asset.get("name"), "");
                String url = Json.string(asset.get("browser_download_url"), "");
                if (name.isBlank() || url.isBlank()) {
                    continue;
                }
                assets.add(new AssetInfo(
                        name,
                        url,
                        Json.number(asset.get("size"), -1),
                        Json.string(asset.get("content_type"), ""),
                        Json.string(asset.get("digest"), "")
                ));
            }
        }
        return new ReleaseInfo(
                tag,
                Json.string(map.get("name"), ""),
                Json.string(map.get("body"), ""),
                Json.string(map.get("html_url"), ""),
                Json.bool(map.get("prerelease"), false),
                Json.string(map.get("published_at"), ""),
                version,
                List.copyOf(assets)
        );
    }

    /**
     * Reads the repository README as plain text.  GitHub returns the content
     * base64 encoded for small files; oversized/unavailable READMEs simply
     * surface as an {@link UpdateError} so callers can hide the block.
     */
    public String readme(String owner, String name, int maxChars) throws UpdateError {
        String url = apiBase() + "/repos/" + encode(owner) + "/" + encode(name) + "/readme";
        String body = get(url, true);
        Map<String, Object> map;
        try {
            map = Json.parseObject(body);
        } catch (Exception failure) {
            throw UpdateError.http("GH-JSON", "README 无法解析", "稍后重试，或打开仓库主页查看。", 200, body);
        }
        String content = Json.string(map.get("content"), "");
        String encoding = Json.string(map.get("encoding"), "");
        String text;
        if (!content.isBlank() && "base64".equalsIgnoreCase(encoding)) {
            try {
                String normalized = content.replaceAll("\\s", "");
                text = new String(java.util.Base64.getDecoder().decode(normalized),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException failure) {
                throw UpdateError.http("GH-README", "README 内容解码失败", "稍后重试，或打开仓库主页查看。", 200, "");
            }
        } else {
            text = Json.string(map.get("content"), "");
        }
        text = text == null ? "" : text.replace("\r\n", "\n").trim();
        if (maxChars > 0 && text.length() > maxChars) {
            text = text.substring(0, maxChars) + "\n…（已截断）";
        }
        return text;
    }

    private String get(String url, boolean api) throws UpdateError {
        return get(url, api, null);
    }

    private String get(String url, boolean api, RequestCancelToken cancelToken) throws UpdateError {
        String current = url;
        long deadlineNanos = System.nanoTime() + TOTAL_REQUEST_TIMEOUT_MS * 1_000_000L;
        long reqGen = tokenStateManager != null ? tokenStateManager.generation() : 0L;
        for (int redirect = 0; redirect < 6; redirect++) {
            checkCancelledOrExpired(cancelToken, deadlineNanos);
            HttpURLConnection connection = null;
            boolean sentToken = false;
            try {
                connection = open(current, deadlineNanos);
                if (cancelToken != null) {
                    cancelToken.register(connection);
                }
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept-Encoding", "identity");
                String tokenVal = settings != null && settings.githubToken != null ? settings.githubToken.trim() : "";
                if (api && !tokenVal.isEmpty() && (isGitHubHost(current) || !apiBaseUrlOverride.isEmpty())) {
                    connection.setRequestProperty("Authorization", "Bearer " + tokenVal);
                    sentToken = true;
                }
                int status = connection.getResponseCode();
                checkCancelledOrExpired(cancelToken, deadlineNanos);
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        throw UpdateError.http("GH-REDIRECT", "GitHub 返回了缺少地址的跳转", "稍后重试。", status, "");
                    }
                    current = URI.create(current).resolve(location).toString();
                    continue;
                }
                String body = readBody(connection, status, cancelToken, deadlineNanos);
                if (status >= 200 && status < 300) {
                    if (tokenStateManager != null && sentToken) {
                        tokenStateManager.reportAuthenticatedSuccess(
                                reqGen, true,
                                parseIntSafe(connection.getHeaderField("X-RateLimit-Limit"), 0),
                                parseIntSafe(connection.getHeaderField("X-RateLimit-Remaining"), -1),
                                parseLongSafe(connection.getHeaderField("X-RateLimit-Reset"), 0L));
                    }
                    return body;
                }
                throw mapHttpError(status, body, connection, sentToken, reqGen, current);
            } catch (UpdateError error) {
                throw error;
            } catch (IOException failure) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw UpdateError.of("CHECK-CANCELLED", "检查已取消", "可以随时重新点击检查更新。", failure);
                }
                if (System.nanoTime() > deadlineNanos) {
                    throw UpdateError.of("NET-TIMEOUT", "请求 GitHub 超过总时限", "检查网络连接或代理后重试。", failure);
                }
                throw mapIoError(failure);
            } finally {
                if (cancelToken != null && connection != null) {
                    cancelToken.unregister(connection);
                }
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw UpdateError.of("GH-REDIRECT", "GitHub 跳转次数过多", "检查网络代理设置，或打开发布页手动下载。");
    }

    private static void checkCancelledOrExpired(RequestCancelToken cancelToken, long deadlineNanos) throws UpdateError {
        if ((cancelToken != null && cancelToken.isCancelled()) || Thread.currentThread().isInterrupted()) {
            throw UpdateError.of("CHECK-CANCELLED", "检查已取消", "可以随时重新点击检查更新。");
        }
        if (System.nanoTime() > deadlineNanos) {
            throw UpdateError.of("NET-TIMEOUT", "请求 GitHub 超过总时限", "检查网络连接或代理后重试。");
        }
    }

    private HttpURLConnection open(String url, long deadlineNanos) throws IOException, UpdateError {
        URL target = URI.create(url).toURL();
        Proxy proxy = proxy();
        URLConnection connection = proxy == null ? target.openConnection() : target.openConnection(proxy);
        if (!(connection instanceof HttpURLConnection http)) {
            throw new IOException("Unsupported URL: " + url);
        }
        long remainingMs = Math.max(1_000L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
        http.setConnectTimeout((int) Math.min(CONNECT_TIMEOUT_MS, remainingMs));
        http.setReadTimeout((int) Math.min(READ_TIMEOUT_MS, remainingMs));
        http.setInstanceFollowRedirects(false);
        http.setUseCaches(false);
        return http;
    }

    private Proxy proxy() throws UpdateError {
        return ProxySupport.resolve(settings.proxy);
    }

    private String readBody(HttpURLConnection connection, int status,
                            RequestCancelToken cancelToken, long deadlineNanos) throws IOException, UpdateError {
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (input == null) {
            return "";
        }
        try (InputStream stream = input) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) >= 0) {
                checkCancelledOrExpired(cancelToken, deadlineNanos);
                if (output.size() + count > MAX_BODY) {
                    throw new IOException("response larger than " + MAX_BODY + " bytes");
                }
                output.write(buffer, 0, count);
            }
            return output.toString(StandardCharsets.UTF_8);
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

    private UpdateError mapHttpError(int status, String body, HttpURLConnection connection,
                                     boolean sentToken, long reqGen, String url) {
        GitHubApiErrorClassifier.Classification c = GitHubApiErrorClassifier.classify(
                status,
                body,
                connection.getHeaderField("X-RateLimit-Limit"),
                connection.getHeaderField("X-RateLimit-Remaining"),
                connection.getHeaderField("X-RateLimit-Reset"),
                connection.getHeaderField("Retry-After"),
                sentToken,
                null);
        if (tokenStateManager != null) {
            if (c.isAuthFailure()) {
                tokenStateManager.reportAuthFailure(reqGen, sentToken, "GitHubClient:" + sanitizeUrlPath(url));
            } else if (c.isRateLimit()) {
                tokenStateManager.reportRateLimited(reqGen, sentToken, c.rateLimit(), c.rateRemaining(),
                        c.rateResetEpochSec(), c.retryAfterSec(), "GitHubClient:" + sanitizeUrlPath(url));
            }
        }
        return c.toUpdateError(body, null);
    }

    private static String sanitizeUrlPath(String url) {
        if (url == null) return "";
        try {
            URI u = URI.create(url);
            return (u.getPath() == null ? "" : u.getPath());
        } catch (Exception ignored) {
            return "";
        }
    }

    private UpdateError mapIoError(IOException failure) {
        ProxySupport.clearCache();
        String proxyHint = settings.proxy == null || settings.proxy.isBlank()
                ? "检查系统网络/DNS；如果 GitHub 被屏蔽，可在设置里填写代理。"
                : "检查代理 " + settings.proxy + " 是否正在运行、端口是否正确。";
        if (failure instanceof UnknownHostException) {
            return UpdateError.of("NET-DNS", "无法解析 GitHub 域名", proxyHint, failure);
        }
        if (failure instanceof ConnectException) {
            return UpdateError.of("NET-CONNECT", "无法连接 GitHub", proxyHint, failure);
        }
        if (failure instanceof SocketTimeoutException) {
            return UpdateError.of("NET-TIMEOUT", "连接 GitHub 超时", proxyHint, failure);
        }
        if (failure instanceof SSLException) {
            return UpdateError.of("NET-TLS", "与 GitHub 建立安全连接失败",
                    "检查系统时间是否正确、代理是否支持 HTTPS；关闭抓包/证书替换软件后重试。", failure);
        }
        return UpdateError.of("NET-IO", "网络请求失败: " + failure.getMessage(), proxyHint, failure);
    }

    private static boolean isGitHubHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null && (host.equals("api.github.com") || host.endsWith(".github.com"));
        } catch (Exception ignored) {
            return false;
        }
    }

    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
