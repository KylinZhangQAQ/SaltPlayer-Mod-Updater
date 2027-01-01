package dev.saltupdater.core;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Thread-safe, generation-guarded global state manager for the configured GitHub Token.
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Monotonic {@code tokenGeneration} prevents stale late-arriving HTTP 401 responses from
 *       an older token from overwriting a newly configured/verified token.</li>
 *   <li>Deduplicates 401 user prompts so concurrent 401 failures on the same token generation
 *       trigger at most ONE user notification.</li>
 *   <li>NEVER deletes or mutates {@code Settings.githubToken} or {@code config.json} on 401.</li>
 *   <li>NEVER marks a token invalid on anonymous 401, rate limits (403/429), 5xx, or network timeouts.</li>
 *   <li>NEVER logs or exposes raw token strings.</li>
 * </ul>
 */
public final class GitHubTokenStateManager {
    public enum TokenStatus {
        UNCONFIGURED("未配置"),
        VALID("已验证"),
        EXPIRED_OR_INVALID("已失效"),
        RATE_LIMITED("请求受限"),
        VERIFY_UNAVAILABLE("暂时无法验证");

        public final String label;

        TokenStatus(String label) {
            this.label = label;
        }
    }

    public record Snapshot(
            TokenStatus status,
            long generation,
            String username,
            String tokenType,
            int rateLimit,
            int rateRemaining,
            long rateResetEpochSec,
            long retryAfterSec,
            long lastCheckedAtMs,
            String lastSource,
            String message,
            String hint,
            boolean expiredPromptPending) {

        public static Snapshot unconfigured() {
            return new Snapshot(
                    TokenStatus.UNCONFIGURED, 0L, "", "", 0, -1, 0L, 0L, 0L, "",
                    "未配置 GitHub Token", "", false);
        }

        public String statusBadgeText() {
            return switch (status) {
                case UNCONFIGURED -> "未配置（匿名 60 次/小时）";
                case VALID -> username != null && !username.isBlank()
                        ? "已验证 · @" + username
                        : "已验证正常";
                case EXPIRED_OR_INVALID -> "已失效，请重新配置";
                case RATE_LIMITED -> {
                    String wait = GitHubApiErrorClassifier.formatWaitHint(rateResetEpochSec, retryAfterSec);
                    yield wait.isBlank() ? "请求受限（配额暂满）" : "请求受限（" + wait + "）";
                }
                case VERIFY_UNAVAILABLE -> "已配置（验证暂不可用）";
            };
        }
    }

    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Consumer<Snapshot>> statusListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Long>> recoveryListeners = new CopyOnWriteArrayList<>();

    private long currentGeneration = 1L;
    private String currentTokenFingerprint = "";
    private boolean hasConfiguredToken = false;
    private TokenStatus status = TokenStatus.UNCONFIGURED;
    private String username = "";
    private String tokenType = "";
    private int rateLimit = 0;
    private int rateRemaining = -1;
    private long rateResetEpochSec = 0L;
    private long retryAfterSec = 0L;
    private long lastCheckedAtMs = 0L;
    private String lastSource = "";
    private String message = "";
    private String hint = "";
    private long promptedGeneration = -1L;
    private boolean expiredPromptPending = false;

    private volatile Snapshot currentSnapshot;

    public GitHubTokenStateManager(Settings initialSettings) {
        String initialToken = initialSettings != null && initialSettings.githubToken != null
                ? initialSettings.githubToken.trim() : "";
        this.hasConfiguredToken = !initialToken.isEmpty();
        this.currentTokenFingerprint = fingerprint(initialToken);
        this.tokenType = this.hasConfiguredToken ? GitHubClient.detectTokenType(initialToken) : "";
        this.status = this.hasConfiguredToken ? TokenStatus.VERIFY_UNAVAILABLE : TokenStatus.UNCONFIGURED;
        this.message = this.hasConfiguredToken ? "已配置 GitHub Token（尚未验证）" : "未配置 GitHub Token";
        this.currentSnapshot = buildSnapshotLocked();
    }

    public Snapshot snapshot() {
        return currentSnapshot;
    }

    public long generation() {
        synchronized (lock) {
            return currentGeneration;
        }
    }

    public void addStatusListener(Consumer<Snapshot> listener) {
        if (listener != null) {
            statusListeners.addIfAbsent(listener);
        }
    }

    public void removeStatusListener(Consumer<Snapshot> listener) {
        if (listener != null) {
            statusListeners.remove(listener);
        }
    }

    /** Registers a callback invoked whenever a new valid/updated token replaces a previous token. */
    public void addRecoveryListener(Consumer<Long> listener) {
        if (listener != null) {
            recoveryListeners.addIfAbsent(listener);
        }
    }

    public void removeRecoveryListener(Consumer<Long> listener) {
        if (listener != null) {
            recoveryListeners.remove(listener);
        }
    }

    /**
     * Records an explicit HTTP 401 authentication failure from an API/README/download request.
     *
     * @return {@code true} if this is the FIRST 401 for {@code currentGeneration} and UI should
     *         display the deduplicated re-authorization prompt; {@code false} if ignored (stale
     *         generation, anonymous request, or already prompted for this generation).
     */
    public boolean reportAuthFailure(long requestGeneration, boolean hadToken, String source) {
        if (!hadToken) {
            return false;
        }
        Snapshot next;
        boolean triggerPrompt;
        synchronized (lock) {
            if (!hasConfiguredToken || requestGeneration != currentGeneration) {
                return false;
            }
            this.status = TokenStatus.EXPIRED_OR_INVALID;
            this.lastCheckedAtMs = System.currentTimeMillis();
            this.lastSource = source == null ? "" : source;
            this.message = "当前配置的 GitHub Token 已过期、被撤销或无法通过 GitHub 认证。";
            this.hint = "请重新配置 Token，以恢复需要身份认证的 GitHub 功能。";
            triggerPrompt = (this.promptedGeneration != this.currentGeneration);
            if (triggerPrompt) {
                this.promptedGeneration = this.currentGeneration;
                this.expiredPromptPending = true;
            }
            next = buildSnapshotLocked();
            this.currentSnapshot = next;
        }
        Log.warn("[GitHubToken] 检测到 Token 认证失败 (401): gen=" + requestGeneration
                + " source=" + (source == null ? "" : source)
                + " promptOnce=" + triggerPrompt);
        notifyStatus(next);
        return triggerPrompt;
    }

    /** Records an authenticated rate limit (403/429); NEVER marks token invalid. */
    public void reportRateLimited(
            long requestGeneration,
            boolean hadToken,
            int limit,
            int remaining,
            long resetEpochSec,
            long retryAfterSec,
            String source) {
        if (!hadToken) {
            return;
        }
        Snapshot next;
        synchronized (lock) {
            if (!hasConfiguredToken || requestGeneration != currentGeneration) {
                return;
            }
            if (this.status == TokenStatus.EXPIRED_OR_INVALID) {
                return;
            }
            this.status = TokenStatus.RATE_LIMITED;
            this.rateLimit = Math.max(0, limit);
            this.rateRemaining = remaining;
            this.rateResetEpochSec = Math.max(0L, resetEpochSec);
            this.retryAfterSec = Math.max(0L, retryAfterSec);
            this.lastCheckedAtMs = System.currentTimeMillis();
            this.lastSource = source == null ? "" : source;
            this.message = "GitHub API 请求频率受限";
            this.hint = GitHubApiErrorClassifier.formatWaitHint(this.rateResetEpochSec, this.retryAfterSec);
            next = buildSnapshotLocked();
            this.currentSnapshot = next;
        }
        notifyStatus(next);
    }

    /** Records a successful authenticated API response (upgrades VERIFY_UNAVAILABLE/RATE_LIMITED to VALID). */
    public void reportAuthenticatedSuccess(long requestGeneration, boolean hadToken, int limit, int remaining, long resetEpochSec) {
        if (!hadToken) {
            return;
        }
        Snapshot next = null;
        synchronized (lock) {
            if (!hasConfiguredToken || requestGeneration != currentGeneration) {
                return;
            }
            boolean changed = (this.status != TokenStatus.VALID)
                    || (limit > 0 && this.rateLimit != limit)
                    || (remaining >= 0 && this.rateRemaining != remaining);
            this.status = TokenStatus.VALID;
            if (limit > 0) this.rateLimit = limit;
            if (remaining >= 0) this.rateRemaining = remaining;
            if (resetEpochSec > 0L) this.rateResetEpochSec = resetEpochSec;
            this.retryAfterSec = 0L;
            this.expiredPromptPending = false;
            this.lastCheckedAtMs = System.currentTimeMillis();
            if (changed) {
                next = buildSnapshotLocked();
                this.currentSnapshot = next;
            }
        }
        if (next != null) {
            notifyStatus(next);
        }
    }

    /**
     * Records a live {@link GitHubClient#verifyToken(String)} outcome for the current generation.
     * Network errors / 5xx transition to {@code VERIFY_UNAVAILABLE} (never {@code EXPIRED_OR_INVALID}).
     */
    public void reportVerificationResult(long requestGeneration, GitHubClient.TokenVerificationResult result) {
        if (result == null) {
            return;
        }
        Snapshot next;
        synchronized (lock) {
            if (requestGeneration != currentGeneration) {
                return;
            }
            this.lastCheckedAtMs = System.currentTimeMillis();
            this.lastSource = "verifyToken";
            if (result.valid()) {
                this.status = TokenStatus.VALID;
                this.username = result.username() == null ? "" : result.username();
                this.tokenType = result.tokenType() == null ? this.tokenType : result.tokenType();
                this.rateLimit = result.rateLimit();
                this.rateRemaining = result.rateRemaining();
                this.retryAfterSec = 0L;
                this.expiredPromptPending = false;
                this.message = result.message();
                this.hint = result.hint();
            } else if ("INVALID_OR_EXPIRED".equals(result.errorKind())) {
                this.status = TokenStatus.EXPIRED_OR_INVALID;
                this.message = result.message();
                this.hint = result.hint();
            } else if ("RATE_LIMITED".equals(result.errorKind())) {
                this.status = TokenStatus.RATE_LIMITED;
                this.message = result.message();
                this.hint = result.hint();
            } else if ("EMPTY".equals(result.errorKind())) {
                this.status = TokenStatus.UNCONFIGURED;
                this.message = result.message();
                this.hint = result.hint();
            } else {
                // Network error / 5xx / temporary unavailability: NEVER mark token invalid!
                if (this.status != TokenStatus.VALID) {
                    this.status = TokenStatus.VERIFY_UNAVAILABLE;
                }
                this.message = result.message();
                this.hint = result.hint();
            }
            next = buildSnapshotLocked();
            this.currentSnapshot = next;
        }
        notifyStatus(next);
    }

    /**
     * Called when the user saves a new (or cleared) GitHub Token via Settings or Token Guide.
     * Increments {@code tokenGeneration} whenever the token value actually changed, clears
     * stale {@code EXPIRED_OR_INVALID} state, and fires recovery listeners.
     */
    public long onTokenUpdated(String newToken, GitHubClient.TokenVerificationResult verifiedResult) {
        String trimmed = newToken == null ? "" : newToken.trim();
        String newFp = fingerprint(trimmed);
        Snapshot next;
        long newGen;
        boolean triggerRecovery;
        synchronized (lock) {
            boolean tokenChanged = !Objects.equals(this.currentTokenFingerprint, newFp);
            if (!tokenChanged && verifiedResult == null) {
                return this.currentGeneration;
            }
            if (tokenChanged || (verifiedResult != null && verifiedResult.valid() && this.status != TokenStatus.VALID)) {
                this.currentGeneration++;
                this.promptedGeneration = -1L;
            }
            newGen = this.currentGeneration;
            this.currentTokenFingerprint = newFp;
            this.hasConfiguredToken = !trimmed.isEmpty();
            this.tokenType = this.hasConfiguredToken ? GitHubClient.detectTokenType(trimmed) : "";
            this.expiredPromptPending = false;
            this.lastCheckedAtMs = System.currentTimeMillis();
            this.lastSource = "user-config";

            if (!this.hasConfiguredToken) {
                this.status = TokenStatus.UNCONFIGURED;
                this.username = "";
                this.rateLimit = 0;
                this.rateRemaining = -1;
                this.rateResetEpochSec = 0L;
                this.retryAfterSec = 0L;
                this.message = "已清除 GitHub Token（匿名访问）";
                this.hint = "";
                triggerRecovery = tokenChanged;
            } else if (verifiedResult != null && verifiedResult.valid()) {
                this.status = TokenStatus.VALID;
                this.username = verifiedResult.username() == null ? "" : verifiedResult.username();
                this.rateLimit = verifiedResult.rateLimit();
                this.rateRemaining = verifiedResult.rateRemaining();
                this.rateResetEpochSec = 0L;
                this.retryAfterSec = 0L;
                this.message = verifiedResult.message();
                this.hint = verifiedResult.hint();
                triggerRecovery = true;
            } else {
                this.status = TokenStatus.VERIFY_UNAVAILABLE;
                this.username = "";
                this.message = "已更新 GitHub Token（待验证）";
                this.hint = "";
                triggerRecovery = tokenChanged;
            }
            next = buildSnapshotLocked();
            this.currentSnapshot = next;
        }
        Log.info("[GitHubToken] Token 配置已更新: gen=" + newGen
                + " status=" + next.status()
                + " configured=" + hasConfiguredToken
                + " recovery=" + triggerRecovery);
        notifyStatus(next);
        if (triggerRecovery) {
            for (Consumer<Long> listener : recoveryListeners) {
                try {
                    listener.accept(newGen);
                } catch (Throwable ignored) {
                }
            }
        }
        return newGen;
    }

    /** Dismisses the one-shot expired banner/dialog while preserving EXPIRED_OR_INVALID in Settings. */
    public void dismissExpiredPrompt() {
        Snapshot next = null;
        synchronized (lock) {
            if (this.expiredPromptPending) {
                this.expiredPromptPending = false;
                next = buildSnapshotLocked();
                this.currentSnapshot = next;
            }
        }
        if (next != null) {
            notifyStatus(next);
        }
    }

    private Snapshot buildSnapshotLocked() {
        return new Snapshot(
                status, currentGeneration, username, tokenType,
                rateLimit, rateRemaining, rateResetEpochSec, retryAfterSec,
                lastCheckedAtMs, lastSource, message, hint, expiredPromptPending);
    }

    private void notifyStatus(Snapshot snap) {
        for (Consumer<Snapshot> listener : statusListeners) {
            try {
                listener.accept(snap);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String fingerprint(String token) {
        if (token == null || token.isEmpty()) return "";
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < h.length; i++) {
                sb.append(String.format(java.util.Locale.ROOT, "%02x", h[i]));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return Integer.toHexString(token.hashCode());
        }
    }
}
