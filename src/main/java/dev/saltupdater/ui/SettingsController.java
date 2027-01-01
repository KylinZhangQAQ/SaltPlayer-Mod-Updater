package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubClient;
import dev.saltupdater.core.GitHubTokenStateManager;
import dev.saltupdater.core.CacheClearResult;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.Settings;
import dev.saltupdater.core.UiDispatcher;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * UI-agnostic, thread-safe coordinator for the Settings window.
 *
 * <p>Serializes persistence under {@code saveLock}, preserves full validation
 * & clamping rules from {@link Settings}, reports clear persistence errors
 * without losing in-memory edits, and notifies live listeners (theme/scroll/service)
 * immediately upon save.</p>
 */
public final class SettingsController {
    /** One consistent backup catalog snapshot: entry count, actual bytes and scan error. */
    public record BackupSummary(int entries, long bytes, String error) {
        public BackupSummary {
            entries = Math.max(0, entries);
            bytes = Math.max(0L, bytes);
            error = error == null ? "" : error;
        }
    }

    public interface Subscription {
        void cancel();

        boolean isCancelled();
    }

    public interface Persistence {
        /** Persists the validated snapshot; returns true if durable write succeeded. */
        boolean persist(SettingsSnapshot snapshot) throws Exception;

        default int backupCount() {
            return 0;
        }

        default long backupBytes() {
            return 0L;
        }

        default String backupError() {
            return "";
        }

        /**
         * Prefer this single-call snapshot over separate backupCount/backupBytes calls so
         * the displayed count and size come from one scan. Legacy test doubles that only
         * override backupCount/backupBytes keep working through this default.
         */
        default BackupSummary backupSummary() {
            return new BackupSummary(backupCount(), backupBytes(), backupError());
        }

        default int clearBackups() {
            return 0;
        }

        default void onRestoreBackups() {
        }

        default void onOpenBackupsFolder() {
        }

        default void onOpenTokenGuide() {
        }

        default void onReturnToSettings() {
        }

        default CompletableFuture<GitHubClient.TokenVerificationResult> verifyGitHubToken(String candidateToken) {
            return CompletableFuture.completedFuture(new GitHubClient.TokenVerificationResult(
                    false, "", "", 0, 0, "UNSUPPORTED", "当前环境未接入验证服务", ""
            ));
        }

        default void onResetMainWindowSize() {
        }

        default void onOpenEasterEggSettings() {
        }

        default void onOpenFestivalCatalog() {
        }

        default void onOpenSolarTermCatalog() {
        }

        default CompletableFuture<CacheClearResult> clearAllCaches() {
            return CompletableFuture.completedFuture(
                    CacheClearResult.failure("当前环境未接入缓存清理服务"));
        }

        default void onApplied(SettingsSnapshot snapshot) {
        }
    }

    private final Settings liveSettings;
    private final Persistence persistence;
    private final UiDispatcher uiDispatcher;
    private final GitHubTokenStateManager tokenStateManager;
    private final Consumer<GitHubTokenStateManager.Snapshot> tokenStatusListener;

    private final Object stateLock = new Object();
    private final Object saveLock = new Object();
    private final CopyOnWriteArrayList<Consumer<SettingsState>> observers = new CopyOnWriteArrayList<>();

    private SettingsSnapshot savedSnapshot;
    private SettingsSnapshot draftSnapshot;
    private boolean saving = false;
    private int backupEntries;
    private long backupBytes;
    private String backupError = "";
    private String saveNotice = "";
    private String saveError = "";
    private boolean cacheClearing = false;
    private String cacheNotice = "";
    private String cacheError = "";
    private GitHubTokenStateManager.Snapshot tokenStatus;

    private volatile SettingsState currentState;
    private final AtomicLong publishedCount = new AtomicLong();

    public SettingsController(Settings liveSettings, Persistence persistence, UiDispatcher uiDispatcher) {
        this(liveSettings, persistence, uiDispatcher, null);
    }

    public SettingsController(
            Settings liveSettings,
            Persistence persistence,
            UiDispatcher uiDispatcher,
            GitHubTokenStateManager tokenStateManager) {
        this.liveSettings = liveSettings != null ? liveSettings : new Settings();
        this.persistence = persistence != null ? persistence : s -> true;
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.tokenStateManager = tokenStateManager;
        this.savedSnapshot = SettingsSnapshot.fromSettings(this.liveSettings);
        this.draftSnapshot = this.savedSnapshot;
        BackupSummary initialBackup = readBackupSummary();
        this.backupEntries = initialBackup.entries();
        this.backupBytes = initialBackup.bytes();
        this.backupError = initialBackup.error();
        this.tokenStatus = tokenStateManager != null
                ? tokenStateManager.snapshot()
                : GitHubTokenStateManager.Snapshot.unconfigured();
        this.currentState = buildStateLocked();
        if (this.tokenStateManager != null) {
            this.tokenStatusListener = snap -> {
                if (snap == null) return;
                SettingsState next;
                boolean changed;
                synchronized (stateLock) {
                    this.tokenStatus = snap;
                    next = buildStateLocked();
                    changed = !next.sameVisualState(currentState);
                    if (changed) currentState = next;
                }
                if (changed) publish(next);
            };
            this.tokenStateManager.addStatusListener(this.tokenStatusListener);
        } else {
            this.tokenStatusListener = null;
        }
    }

    public SettingsState state() {
        return currentState;
    }

    public int observerCount() {
        return observers.size();
    }

    public long publishedCount() {
        return publishedCount.get();
    }

    public Subscription subscribe(Consumer<SettingsState> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        SettingsState latest = currentState;
        uiDispatcher.dispatch(() -> {
            if (observers.contains(observer)) observer.accept(latest);
        });
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return new Subscription() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    observers.remove(observer);
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    /** Updates draft settings atomically without persisting until {@link #save()}. */
    public void updateDraft(UnaryOperator<SettingsSnapshot> updater) {
        Objects.requireNonNull(updater, "updater");
        SettingsState next;
        boolean changed;
        synchronized (stateLock) {
            SettingsSnapshot updated = updater.apply(draftSnapshot);
            if (updated == null) return;
            this.draftSnapshot = updated;
            this.saveNotice = "";
            this.saveError = "";
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) currentState = next;
        }
        if (changed) publish(next);
    }

    /** Resets draft to canonical defaults (does not persist until saved). */
    public void resetDraftToDefaults() {
        updateDraft(prev -> SettingsSnapshot.defaults());
    }

    /** Reloads draft from live settings (discards unsaved changes). */
    public void reloadFromLive() {
        SettingsState next;
        synchronized (stateLock) {
            this.savedSnapshot = SettingsSnapshot.fromSettings(liveSettings);
            this.draftSnapshot = this.savedSnapshot;
            BackupSummary summary = readBackupSummary();
            this.backupEntries = summary.entries();
            this.backupBytes = summary.bytes();
            this.backupError = summary.error();
            this.saveNotice = "";
            this.saveError = "";
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
    }

    /**
     * Re-reads only the backup catalog statistics. The uncommitted settings draft, saved
     * snapshot, dirty state, save notices and token/cache status are deliberately untouched,
     * so opening or refreshing the settings window never discards user edits.
     */
    public SettingsState refreshBackupStats() {
        BackupSummary summary = readBackupSummary();
        SettingsState next;
        boolean changed;
        synchronized (stateLock) {
            this.backupEntries = summary.entries();
            this.backupBytes = summary.bytes();
            this.backupError = summary.error();
            next = buildStateLocked();
            changed = !next.sameVisualState(currentState);
            if (changed) {
                currentState = next;
            }
        }
        if (changed) {
            publish(next);
        }
        return next;
    }

    private BackupSummary readBackupSummary() {
        try {
            BackupSummary summary = persistence.backupSummary();
            return summary != null ? summary : new BackupSummary(0, 0L, "备份目录扫描未返回结果");
        } catch (RuntimeException failure) {
            String message = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null || failure.getMessage().isBlank()
                    ? "" : ": " + failure.getMessage());
            Log.warn("读取备份统计失败: " + message);
            return new BackupSummary(0, 0L, "读取备份统计失败：" + message);
        }
    }

    /**
     * Immediately toggles and persists the master switch {@code easterEggsMasterEnabled}
     * without committing unrelated unsaved draft edits, and notifies live listeners
     * (both {@code FestivalManager} and {@code SolarTermManager}) right away.
     */
    public boolean setEasterEggsMasterEnabledImmediate(boolean enabled) {
        SettingsSnapshot toPersist;
        synchronized (stateLock) {
            this.draftSnapshot = this.draftSnapshot.withEasterEggsMasterEnabled(enabled);
            this.savedSnapshot = this.savedSnapshot.withEasterEggsMasterEnabled(enabled);
            toPersist = this.savedSnapshot;
            this.saveNotice = "";
            this.saveError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            liveSettings.easterEggsMasterEnabled = enabled;
            try {
                ok = persistence.persist(toPersist);
                if (!ok) {
                    errMsg = "彩蛋总开关已在本次运行生效，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }
            try {
                persistence.onApplied(toPersist);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            if (ok) {
                saveNotice = enabled ? "已启用节日与节气彩蛋" : "已关闭节日与节气彩蛋";
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    /**
     * Immediately toggles and persists {@code festivalEasterEggsEnabled} without
     * committing unrelated unsaved draft edits, and notifies live listeners
     * (including {@code FestivalManager.onSettingsChanged()}) right away.
     */
    public boolean setFestivalEasterEggsEnabledImmediate(boolean enabled) {
        SettingsSnapshot toPersist;
        synchronized (stateLock) {
            this.draftSnapshot = this.draftSnapshot.withFestivalEasterEggsEnabled(enabled);
            this.savedSnapshot = this.savedSnapshot.withFestivalEasterEggsEnabled(enabled);
            toPersist = this.savedSnapshot;
            this.saveNotice = "";
            this.saveError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            liveSettings.festivalEasterEggsEnabled = enabled;
            try {
                ok = persistence.persist(toPersist);
                if (!ok) {
                    errMsg = "节日彩蛋开关已在本次运行生效，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }
            try {
                persistence.onApplied(toPersist);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            if (ok) {
                saveNotice = enabled ? "已启用节日自动祝福" : "已关闭节日自动祝福";
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    /**
     * Immediately toggles and persists {@code solarTermsEnabled} without
     * committing unrelated unsaved draft edits, and notifies live listeners
     * (including {@code SolarTermManager.onSettingsChanged()}) right away.
     */
    public boolean setSolarTermsEnabledImmediate(boolean enabled) {
        SettingsSnapshot toPersist;
        synchronized (stateLock) {
            this.draftSnapshot = this.draftSnapshot.withSolarTermsEnabled(enabled);
            this.savedSnapshot = this.savedSnapshot.withSolarTermsEnabled(enabled);
            toPersist = this.savedSnapshot;
            this.saveNotice = "";
            this.saveError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            liveSettings.solarTermsEnabled = enabled;
            try {
                ok = persistence.persist(toPersist);
                if (!ok) {
                    errMsg = "节气彩蛋开关已在本次运行生效，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }
            try {
                persistence.onApplied(toPersist);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            if (ok) {
                saveNotice = enabled ? "已启用节气自动祝福" : "已关闭节气自动祝福";
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    /**
     * Verifies a candidate GitHub Token asynchronously without modifying any saved
     * configuration or overwriting an existing valid token.
     */
    public CompletableFuture<GitHubClient.TokenVerificationResult> verifyGitHubToken(String candidateToken) {
        return persistence.verifyGitHubToken(candidateToken);
    }

    /**
     * Immediately persists a verified GitHub Token to live settings and {@code config.json}
     * without committing unrelated unsaved draft edits. Only called AFTER live verification passes.
     */
    public boolean saveVerifiedGitHubTokenImmediate(String verifiedToken) {
        return saveVerifiedGitHubTokenImmediate(verifiedToken, null);
    }

    /**
     * Immediately persists a verified GitHub Token to live settings and {@code config.json}
     * without committing unrelated unsaved draft edits, and updates {@link GitHubTokenStateManager}
     * so expired prompts clear and failed README/Market views recover automatically.
     */
    public boolean saveVerifiedGitHubTokenImmediate(
            String verifiedToken,
            GitHubClient.TokenVerificationResult verifyResult) {
        String clean = verifiedToken == null ? "" : verifiedToken.trim();
        SettingsSnapshot toPersist;
        synchronized (stateLock) {
            this.draftSnapshot = withGitHubToken(this.draftSnapshot, clean);
            this.savedSnapshot = withGitHubToken(this.savedSnapshot, clean);
            toPersist = this.savedSnapshot;
            this.saveNotice = "";
            this.saveError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            liveSettings.githubToken = clean;
            try {
                ok = persistence.persist(toPersist);
                if (!ok) {
                    errMsg = "Token 已验证通过，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + GitHubClient.sanitizeSecret(
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(), clean);
            }
            if (tokenStateManager != null) {
                GitHubClient.TokenVerificationResult effectiveResult = verifyResult;
                if (effectiveResult == null && !clean.isEmpty()) {
                    effectiveResult = new GitHubClient.TokenVerificationResult(
                            true, "", GitHubClient.detectTokenType(clean), 0, 0, "VALID", "Token 已验证并保存", "");
                }
                tokenStateManager.onTokenUpdated(clean, effectiveResult);
            }
            try {
                persistence.onApplied(toPersist);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            if (ok) {
                saveNotice = clean.isEmpty() ? "已清除 GitHub Token" : "GitHub Token 已验证并保存";
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    private static SettingsSnapshot withGitHubToken(SettingsSnapshot s, String token) {
        return new SettingsSnapshot(
                s.autoCheckMode, s.includePrerelease, s.autoRestart, s.openOnStart,
                s.titlebarButton, s.backupEnabled, s.maxBackups,
                token, s.proxy, s.fontFamily, s.fontScale, s.scrollSpeed,
                s.themeMode, s.maxConcurrentDownloads, s.festivalEasterEggsEnabled,
                s.solarTermsEnabled, s.easterEggsMasterEnabled, s.smallYearRegion
        );
    }

    public void triggerReturnToSettings() {
        persistence.onReturnToSettings();
    }

    /**
     * Immediately updates and persists {@code smallYearRegion} (SOUTHERN / NORTHERN)
     * without committing unrelated unsaved draft edits, and notifies {@code FestivalManager}
     * immediately so Small Year date matching updates without restart.
     */
    public boolean setSmallYearRegionImmediate(Settings.SmallYearRegion region) {
        Settings.SmallYearRegion target = region != null ? region : Settings.SmallYearRegion.SOUTHERN;
        SettingsSnapshot toPersist;
        synchronized (stateLock) {
            this.draftSnapshot = this.draftSnapshot.withSmallYearRegion(target);
            this.savedSnapshot = this.savedSnapshot.withSmallYearRegion(target);
            toPersist = this.savedSnapshot;
            this.saveNotice = "";
            this.saveError = "";
            this.currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            liveSettings.smallYearRegion = target;
            try {
                ok = persistence.persist(toPersist);
                if (!ok) {
                    errMsg = "小年日期设置已在本次运行生效，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }
            try {
                persistence.onApplied(toPersist);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            if (ok) {
                saveNotice = "已切换为" + target.label;
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    /**
     * Serialized save: applies draft to {@code liveSettings}, invokes {@link Persistence#persist},
     * notifies {@link Persistence#onApplied}, and publishes exact success or failure feedback.
     */
    public boolean save() {
        SettingsSnapshot toSave;
        String previousToken;
        synchronized (stateLock) {
            toSave = draftSnapshot;
            previousToken = savedSnapshot != null && savedSnapshot.githubToken != null
                    ? savedSnapshot.githubToken.trim() : "";
            saving = true;
            saveNotice = "";
            saveError = "";
            currentState = buildStateLocked();
        }
        publish(currentState);

        boolean ok = false;
        String errMsg = "";
        synchronized (saveLock) {
            toSave.applyTo(liveSettings);
            try {
                ok = persistence.persist(toSave);
                if (!ok) {
                    errMsg = "设置已在本次运行生效，但写入配置文件失败";
                }
            } catch (Exception ex) {
                ok = false;
                errMsg = "写入配置文件异常：" + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }
            String nextToken = toSave.githubToken == null ? "" : toSave.githubToken.trim();
            if (tokenStateManager != null && !Objects.equals(previousToken, nextToken)) {
                tokenStateManager.onTokenUpdated(nextToken, null);
            }
            try {
                persistence.onApplied(toSave);
            } catch (RuntimeException ignored) {
            }
        }

        SettingsState next;
        synchronized (stateLock) {
            saving = false;
            if (ok) {
                savedSnapshot = toSave;
                saveNotice = "设置已保存";
                saveError = "";
            } else {
                saveNotice = "";
                saveError = errMsg;
            }
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return ok;
    }

    public int clearBackups() {
        int removed = persistence.clearBackups();
        SettingsState next;
        synchronized (stateLock) {
            BackupSummary summary = readBackupSummary();
            backupEntries = summary.entries();
            backupBytes = summary.bytes();
            backupError = summary.error();
            saveNotice = "已清理 " + removed + " 个备份";
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return removed;
    }

    /**
     * Starts a single-flight asynchronous full cache clear and publishes
     * clearing / success / partial-failure feedback through {@link SettingsState}.
     */
    public CompletableFuture<CacheClearResult> clearCaches() {
        SettingsState started;
        synchronized (stateLock) {
            if (cacheClearing) {
                return CompletableFuture.completedFuture(CacheClearResult.inProgress());
            }
            cacheClearing = true;
            cacheNotice = "";
            cacheError = "";
            started = buildStateLocked();
            currentState = started;
        }
        publish(started);

        CompletableFuture<CacheClearResult> future;
        try {
            future = persistence.clearAllCaches();
            if (future == null) {
                future = CompletableFuture.failedFuture(new IllegalStateException("缓存清理入口未返回结果"));
            }
        } catch (Throwable error) {
            future = CompletableFuture.failedFuture(error);
        }

        return future.handle((result, error) -> {
            CacheClearResult finalResult;
            if (error != null) {
                Throwable cause = error instanceof java.util.concurrent.CompletionException
                        && error.getCause() != null ? error.getCause() : error;
                Log.warn("缓存清理异常: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
                finalResult = CacheClearResult.failure("缓存清理异常: " + cause.getMessage());
            } else if (result == null) {
                Log.warn("缓存清理未返回结果");
                finalResult = CacheClearResult.failure("缓存清理未返回结果");
            } else if (result.success() && result.diskFilesFailed() == 0) {
                finalResult = result;
            } else {
                finalResult = result.success()
                        ? CacheClearResult.failed(result.detail(), result.diskFilesDeleted(), result.diskFilesFailed(),
                        result.memoryEntries(), result.decodedEntries(), result.contentEntries())
                        : result;
            }

            SettingsState finished;
            synchronized (stateLock) {
                cacheClearing = false;
                if (finalResult.success()) {
                    cacheNotice = "缓存已清除，下次访问时将重新加载最新内容。";
                    cacheError = "";
                } else {
                    cacheNotice = "";
                    cacheError = "缓存清理未完全完成，请查看日志。";
                }
                finished = buildStateLocked();
                currentState = finished;
            }
            publish(finished);
            return finalResult;
        });
    }

    public void triggerRestoreBackups() {
        persistence.onRestoreBackups();
    }

    public void triggerOpenBackupsFolder() {
        persistence.onOpenBackupsFolder();
    }

    public void triggerOpenTokenGuide() {
        persistence.onOpenTokenGuide();
    }

    public void triggerOpenEasterEggSettings() {
        persistence.onOpenEasterEggSettings();
    }

    public void triggerOpenFestivalCatalog() {
        persistence.onOpenFestivalCatalog();
    }

    public void triggerOpenSolarTermCatalog() {
        persistence.onOpenSolarTermCatalog();
    }

    public void triggerResetMainWindowSize() {
        persistence.onResetMainWindowSize();
        SettingsState next;
        synchronized (stateLock) {
            saveNotice = "已恢复主窗口默认大小 (1200 × 780)";
            saveError = "";
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
    }

    public void dispose() {
        if (tokenStateManager != null && tokenStatusListener != null) {
            tokenStateManager.removeStatusListener(tokenStatusListener);
        }
        observers.clear();
    }

    private SettingsState buildStateLocked() {
        return new SettingsState(
                draftSnapshot, savedSnapshot, saving,
                backupEntries, backupBytes, saveNotice, saveError,
                System.currentTimeMillis(),
                tokenStatus,
                cacheClearing,
                cacheNotice,
                cacheError,
                backupError
        );
    }

    private void publish(SettingsState state) {
        if (observers.isEmpty()) return;
        publishedCount.incrementAndGet();
        uiDispatcher.dispatch(() -> {
            for (Consumer<SettingsState> obs : observers) {
                try {
                    obs.accept(state);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }
}
