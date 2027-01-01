package dev.saltupdater.core;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Unified GitHub API & raw content HTTP/network error classifier shared across
 * {@link GitHubClient}, {@link HttpReadmeRepository}, and {@link Downloader}.
 *
 * <p>Accurately distinguishes:</p>
 * <ul>
 *   <li>HTTP 401 with token vs anonymous</li>
 *   <li>HTTP 403 primary rate limit, secondary rate limit, org/SAML SSO, and permission denied</li>
 *   <li>HTTP 429 rate limit with {@code Retry-After} / {@code X-RateLimit-Reset}</li>
 *   <li>HTTP 404, 5xx, timeout, and network I/O errors</li>
 * </ul>
 */
public final class GitHubApiErrorClassifier {
    public enum ErrorCategory {
        TOKEN_INVALID_OR_EXPIRED,
        AUTH_REQUIRED_ANONYMOUS,
        RATE_LIMIT_PRIMARY,
        RATE_LIMIT_SECONDARY,
        ORG_SSO_REQUIRED,
        PERMISSION_DENIED,
        NOT_FOUND,
        SERVER_ERROR,
        NETWORK_TIMEOUT,
        NETWORK_ERROR,
        HTTP_OTHER
    }

    public record Classification(
            ErrorCategory category,
            int httpStatus,
            boolean hadToken,
            int rateLimit,
            int rateRemaining,
            long rateResetEpochSec,
            long retryAfterSec,
            String errorCode,
            String userMessage,
            String hint) {

        public boolean isAuthFailure() {
            return category == ErrorCategory.TOKEN_INVALID_OR_EXPIRED;
        }

        public boolean isRateLimit() {
            return category == ErrorCategory.RATE_LIMIT_PRIMARY
                    || category == ErrorCategory.RATE_LIMIT_SECONDARY;
        }

        public UpdateError toUpdateError(String rawBody, Throwable cause) {
            if (httpStatus > 0) {
                return UpdateError.http(errorCode, userMessage, hint, httpStatus,
                        GitHubClient.sanitizeSecret(rawBody == null ? "" : rawBody, null));
            }
            return UpdateError.of(errorCode, userMessage, hint, cause);
        }
    }

    private GitHubApiErrorClassifier() {
    }

    public static Classification classify(
            int status,
            String body,
            String rateLimitHeader,
            String rateRemainingHeader,
            String rateResetHeader,
            String retryAfterHeader,
            boolean hadToken,
            Throwable ioError) {
        if (ioError != null) {
            String detail = GitHubClient.sanitizeSecret(ioError.getMessage(), null);
            if (ioError instanceof SocketTimeoutException) {
                return new Classification(
                        ErrorCategory.NETWORK_TIMEOUT, 0, hadToken, 0, -1, 0L, 0L,
                        "NET-TIMEOUT",
                        "连接 GitHub 超时",
                        "请检查网络连接或代理配置后重试。");
            }
            if (ioError instanceof UnknownHostException) {
                return new Classification(
                        ErrorCategory.NETWORK_ERROR, 0, hadToken, 0, -1, 0L, 0L,
                        "NET-DNS",
                        "无法解析 GitHub 域名",
                        "请检查系统 DNS 或代理设置。");
            }
            if (ioError instanceof ConnectException) {
                return new Classification(
                        ErrorCategory.NETWORK_ERROR, 0, hadToken, 0, -1, 0L, 0L,
                        "NET-CONNECT",
                        "无法连接 GitHub",
                        "请检查网络连接或代理端口是否可用。");
            }
            if (ioError instanceof SSLException) {
                return new Classification(
                        ErrorCategory.NETWORK_ERROR, 0, hadToken, 0, -1, 0L, 0L,
                        "NET-TLS",
                        "与 GitHub 建立安全连接失败",
                        "请检查系统时间或代理 HTTPS 证书配置。");
            }
            return new Classification(
                    ErrorCategory.NETWORK_ERROR, 0, hadToken, 0, -1, 0L, 0L,
                    "NET-IO",
                    "网络请求失败" + (detail.isBlank() ? "" : ": " + detail),
                    "请检查网络连接或代理配置后重试。");
        }

        int rateLimit = parseIntSafe(rateLimitHeader, 0);
        int rateRemaining = parseIntSafe(rateRemainingHeader, -1);
        long rateReset = parseLongSafe(rateResetHeader, 0L);
        long retryAfter = parseLongSafe(retryAfterHeader, 0L);
        String lowerBody = body == null ? "" : body.toLowerCase(Locale.ROOT);

        if (status == 401) {
            if (hadToken) {
                return new Classification(
                        ErrorCategory.TOKEN_INVALID_OR_EXPIRED, 401, true, rateLimit, rateRemaining, rateReset, retryAfter,
                        "GH-401",
                        "GitHub Token 无效、已过期或已被撤销",
                        "请在「设置 → GitHub Token」重新配置新的 Token，或点击「如何获取 GitHub Token？」查看教程。");
            }
            return new Classification(
                    ErrorCategory.AUTH_REQUIRED_ANONYMOUS, 401, false, rateLimit, rateRemaining, rateReset, retryAfter,
                    "GH-401-ANON",
                    "GitHub 要求身份认证（HTTP 401）",
                    "该资源需要身份认证，请在设置中配置 GitHub Token 后重试。");
        }

        boolean isSecondaryRateLimit = (status == 403 || status == 429)
                && (retryAfter > 0L
                || lowerBody.contains("secondary rate limit")
                || lowerBody.contains("abuse detection")
                || lowerBody.contains("exceeded a secondary rate limit")
                || lowerBody.contains("wait a few minutes"));
        boolean isPrimaryRateLimit = (status == 403 || status == 429)
                && (rateRemaining == 0
                || lowerBody.contains("api rate limit exceeded"));

        if (status == 429 || isSecondaryRateLimit) {
            String waitHint = formatWaitHint(rateReset, retryAfter);
            return new Classification(
                    isSecondaryRateLimit ? ErrorCategory.RATE_LIMIT_SECONDARY : ErrorCategory.RATE_LIMIT_PRIMARY,
                    status, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                    status == 429 ? "GH-429-RATE" : "GH-403-RATE-SECONDARY",
                    "GitHub 请求频率受限" + (waitHint.isBlank() ? "" : "（" + waitHint + "）"),
                    hadToken
                            ? "已触发 GitHub 频率保护，请稍等片刻后重试（当前 Token 仍有效）。"
                            : "匿名请求频率受限，请在设置中配置 GitHub Token 或稍后重试。");
        }

        if (isPrimaryRateLimit) {
            String waitHint = formatWaitHint(rateReset, retryAfter);
            return new Classification(
                    ErrorCategory.RATE_LIMIT_PRIMARY,
                    status, hadToken, rateLimit, 0, rateReset, retryAfter,
                    "GH-403-RATE",
                    (hadToken ? "GitHub API 配额已用完" : "GitHub 匿名 API 请求次数已用完")
                            + (waitHint.isBlank() ? "" : "（" + waitHint + "）"),
                    hadToken
                            ? "当前认证配额已耗尽，请等待配额重置后再试（无需删除 Token）。"
                            : "在设置里填写 GitHub Token 可将配额提升至 5000 次/小时，或等待配额重置后重试。");
        }

        if (status == 403) {
            if (lowerBody.contains("organization")
                    || lowerBody.contains("saml")
                    || lowerBody.contains("sso")
                    || lowerBody.contains("approval")) {
                return new Classification(
                        ErrorCategory.ORG_SSO_REQUIRED, 403, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                        "GH-403-SSO",
                        "访问受组织 SAML/SSO 或审批策略限制（HTTP 403）",
                        "请在 GitHub 组织设置中批准该 Token 或完成 SSO 授权。");
            }
            return new Classification(
                    ErrorCategory.PERMISSION_DENIED, 403, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                    "GH-403",
                    "GitHub 拒绝访问（权限不足，HTTP 403）",
                    hadToken
                            ? "当前 Token 缺少访问该资源的权限；私有仓库需勾选 Contents: Read-only。"
                            : "如果是私有仓库，请在设置中配置有权限的 GitHub Token；也可能是代理 IP 被 GitHub 限制。");
        }

        if (status == 404) {
            return new Classification(
                    ErrorCategory.NOT_FOUND, 404, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                    "GH-404",
                    "目标仓库、Release 或 README 不存在（HTTP 404）",
                    "请检查仓库地址是否正确、仓库是否公开，或该仓库是否包含 README 文件。");
        }

        if (status >= 500 && status < 600) {
            return new Classification(
                    ErrorCategory.SERVER_ERROR, status, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                    "GH-5XX",
                    "GitHub 服务器暂时不可用（HTTP " + status + "）",
                    "这是 GitHub 服务端临时故障，请稍后重试。");
        }

        return new Classification(
                ErrorCategory.HTTP_OTHER, status, hadToken, rateLimit, rateRemaining, rateReset, retryAfter,
                "GH-HTTP",
                "GitHub 返回 HTTP " + status,
                "请稍后重试，或直接打开仓库页面查看。");
    }

    public static String formatWaitHint(long rateResetEpochSec, long retryAfterSec) {
        if (retryAfterSec > 0L) {
            return "建议约 " + retryAfterSec + " 秒后重试";
        }
        if (rateResetEpochSec > 0L) {
            try {
                String text = DateTimeFormatter.ofPattern("HH:mm")
                        .withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochSecond(rateResetEpochSec));
                return "约 " + text + " 恢复";
            } catch (Exception ignored) {
            }
        }
        return "";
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
