package dev.saltupdater.ui;

import dev.saltupdater.core.GitHubClient;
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

        default void onApplied(SettingsSnapshot snapshot) {
        }
    }

    private final Settings liveSettings;
    private final Persistence persistence;
    private final UiDispatcher uiDispatcher;

    private final Object stateLock = new Object();
    private final Object saveLock = new Object();
    private final CopyOnWriteArrayList<Consumer<SettingsState>> observers = new CopyOnWriteArrayList<>();

    private SettingsSnapshot savedSnapshot;
    private SettingsSnapshot draftSnapshot;
    private boolean saving = false;
    private int backupEntries;
    private long backupBytes;
    private String saveNotice = "";
    private String saveError = "";

    private volatile SettingsState currentState;
    private final AtomicLong publishedCount = new AtomicLong();

    public SettingsController(Settings liveSettings, Persistence persistence, UiDispatcher uiDispatcher) {
        this.liveSettings = liveSettings != null ? liveSettings : new Settings();
        this.persistence = persistence != null ? persistence : s -> true;
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.savedSnapshot = SettingsSnapshot.fromSettings(this.liveSettings);
        this.draftSnapshot = this.savedSnapshot;
        this.backupEntries = Math.max(0, this.persistence.backupCount());
        this.backupBytes = Math.max(0L, this.persistence.backupBytes());
        this.currentState = buildStateLocked();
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
            this.backupEntries = Math.max(0, persistence.backupCount());
            this.backupBytes = Math.max(0L, persistence.backupBytes());
            this.saveNotice = "";
            this.saveError = "";
            next = buildStateLocked();
            this.currentState = next;
        }
        publish(next);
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
        synchronized (stateLock) {
            toSave = draftSnapshot;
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
            backupEntries = Math.max(0, persistence.backupCount());
            backupBytes = Math.max(0L, persistence.backupBytes());
            saveNotice = "已清理 " + removed + " 个备份";
            next = buildStateLocked();
            currentState = next;
        }
        publish(next);
        return removed;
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
        observers.clear();
    }

    private SettingsState buildStateLocked() {
        return new SettingsState(
                draftSnapshot, savedSnapshot, saving,
                backupEntries, backupBytes, saveNotice, saveError,
                System.currentTimeMillis()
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
