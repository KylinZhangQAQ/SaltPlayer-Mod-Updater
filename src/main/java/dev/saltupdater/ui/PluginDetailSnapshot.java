package dev.saltupdater.ui;

import dev.saltupdater.core.ModRow;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.UpdateError;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable, UI-agnostic snapshot of a single installed plugin's detail view.
 *
 * <p>Holds no Swing or Compose components and never exposes the mutable
 * {@link ModRow}. Derived atomically from {@link ModRow#liveSnapshot()} so
 * UI readers always observe cross-field consistent metadata, status, error,
 * and changelog state.</p>
 */
public final class PluginDetailSnapshot {
    public final String pluginId;
    public final String displayName;
    public final String provider;
    public final String description;
    public final boolean enabled;
    public final boolean packageOnly;
    public final boolean hasInstallDir;

    public final String installedVersion;
    public final String latestVersion;
    public final String checkedAtText;
    public final String sourceLabel;
    public final String repoUrl;
    public final String releaseUrl;
    public final String avatarUrl;
    public final String avatarInitial;

    public final ModRow.Status status;
    public final boolean ignored;
    public final boolean hasUpdate;
    public final int percent;
    public final String message;

    public final String bannerHeading;
    public final String bannerDetail;
    public final boolean bannerPositive;

    public final String errorCode;
    public final int errorHttpStatus;
    public final String errorMessage;
    public final String errorSuggestion;
    public final String errorCopyText;

    public final String changelogVersion;
    public final String changelogMarkdown;

    public final boolean canOpen;
    public final boolean canUninstall;
    public final boolean canCheck;
    public final boolean canUpdate;
    public final String updateButtonLabel;
    public final boolean canOpenRelease;
    public final boolean canEditRepo;
    public final boolean canOpenReadme;
    public final long revision;

    public PluginDetailSnapshot(
            String pluginId,
            String displayName,
            String provider,
            String description,
            boolean enabled,
            boolean packageOnly,
            boolean hasInstallDir,
            String installedVersion,
            String latestVersion,
            String checkedAtText,
            String sourceLabel,
            String repoUrl,
            String releaseUrl,
            String avatarUrl,
            String avatarInitial,
            ModRow.Status status,
            boolean ignored,
            boolean hasUpdate,
            int percent,
            String message,
            String bannerHeading,
            String bannerDetail,
            boolean bannerPositive,
            String errorCode,
            int errorHttpStatus,
            String errorMessage,
            String errorSuggestion,
            String errorCopyText,
            String changelogVersion,
            String changelogMarkdown,
            boolean canOpen,
            boolean canUninstall,
            boolean canCheck,
            boolean canUpdate,
            String updateButtonLabel,
            boolean canOpenRelease,
            boolean canEditRepo,
            boolean canOpenReadme,
            long revision) {
        this.pluginId = safe(pluginId);
        this.displayName = safe(displayName);
        this.provider = safe(provider);
        this.description = safe(description);
        this.enabled = enabled;
        this.packageOnly = packageOnly;
        this.hasInstallDir = hasInstallDir;
        this.installedVersion = safe(installedVersion);
        this.latestVersion = safe(latestVersion);
        this.checkedAtText = safe(checkedAtText);
        this.sourceLabel = safe(sourceLabel);
        this.repoUrl = safe(repoUrl);
        this.releaseUrl = safe(releaseUrl);
        this.avatarUrl = safe(avatarUrl);
        this.avatarInitial = safe(avatarInitial);
        this.status = status != null ? status : ModRow.Status.UNKNOWN;
        this.ignored = ignored;
        this.hasUpdate = hasUpdate;
        this.percent = percent;
        this.message = safe(message);
        this.bannerHeading = safe(bannerHeading);
        this.bannerDetail = safe(bannerDetail);
        this.bannerPositive = bannerPositive;
        this.errorCode = safe(errorCode);
        this.errorHttpStatus = errorHttpStatus;
        this.errorMessage = safe(errorMessage);
        this.errorSuggestion = safe(errorSuggestion);
        this.errorCopyText = safe(errorCopyText);
        this.changelogVersion = safe(changelogVersion);
        this.changelogMarkdown = safe(changelogMarkdown);
        this.canOpen = canOpen;
        this.canUninstall = canUninstall;
        this.canCheck = canCheck;
        this.canUpdate = canUpdate;
        this.updateButtonLabel = safe(updateButtonLabel);
        this.canOpenRelease = canOpenRelease;
        this.canEditRepo = canEditRepo;
        this.canOpenReadme = canOpenReadme;
        this.revision = revision;
    }

    public boolean hasError() {
        return !errorCode.isEmpty() || !errorMessage.isEmpty() || !errorCopyText.isEmpty();
    }

    public String idLineText() {
        String idPart = pluginId + "  |  " + (provider.isEmpty() ? "未知作者" : provider);
        String statePart = (enabled ? "已启用" : "未启用") + (packageOnly ? "  |  仅安装包" : "");
        return idPart + "  |  " + statePart;
    }

    /** Creates an immutable snapshot directly from an atomic {@link ModRow#liveSnapshot()}. */
    public static PluginDetailSnapshot fromModRow(ModRow row) {
        if (row == null || row.mod == null) {
            return null;
        }
        ModRow.StateSnapshot snap = row.liveSnapshot();
        String id = safe(row.mod.id);
        String display = safe(row.mod.displayName());
        if (display.isEmpty()) {
            display = id;
        }
        String provider = safe(row.mod.provider);
        if (provider.isEmpty()) {
            provider = "未知作者";
        }
        String desc = safe(row.mod.description);
        String version = safe(row.mod.version);
        String latest = snap.latestVersion();
        String checkedAt = snap.checkedAtText();
        String effectiveRepo = snap.repoUrl().isBlank() ? safe(row.mod.repoCandidate()) : snap.repoUrl();
        String source = computeSourceLabel(row, snap.repoUrl());
        ReleaseInfo release = snap.release();
        String releaseUrl = release != null && release.htmlUrl() != null && !release.htmlUrl().isBlank()
                ? release.htmlUrl() : effectiveRepo;
        String owner = githubOwner(effectiveRepo);
        String avatarUrl = owner != null ? "https://avatars.githubusercontent.com/" + owner : "";
        String initial = display.isEmpty() ? "?" : display.substring(0, 1).toUpperCase(Locale.ROOT);

        ModRow.Status st = snap.status();
        boolean ignored = snap.ignored();
        boolean hasUpdate = snap.hasUpdate();
        String heading;
        String detail;
        if (ignored && hasUpdate) {
            heading = "已忽略更新";
            detail = "新版本 v" + latest + " 仍可手动更新";
        } else {
            switch (st) {
                case UP_TO_DATE, INSTALLED -> {
                    heading = "已是最新版本";
                    detail = "当前已是最新版本，无需更新";
                }
                case UPDATE_AVAILABLE -> {
                    heading = "可更新到 v" + latest;
                    detail = "当前 v" + version + "  ->  最新 v" + latest;
                }
                case DOWNLOADING -> {
                    heading = "正在下载" + (snap.percent() >= 0 ? " " + snap.percent() + "%" : "");
                    detail = snap.message();
                }
                case DOWNLOADED -> {
                    heading = "更新包已下载";
                    detail = "可以安装 v" + latest + "，安装前会自动备份";
                }
                case INSTALLING -> {
                    heading = "正在安装";
                    detail = snap.message();
                }
                case CHECKING -> {
                    heading = "正在检查更新";
                    detail = "从 GitHub Releases 读取最新版本";
                }
                case NO_REPO -> {
                    heading = "未设置仓库";
                    detail = "设置 GitHub 仓库后才能检查更新";
                }
                case ERROR -> {
                    heading = "检查失败";
                    detail = snap.message();
                }
                case DEFERRED -> {
                    heading = "已加入安装队列";
                    detail = snap.message();
                }
                case CANCELLED -> {
                    heading = "已取消下载";
                    detail = snap.message();
                }
                default -> {
                    heading = "尚未检查";
                    detail = snap.message();
                }
            }
        }
        boolean positive = st == ModRow.Status.UP_TO_DATE || st == ModRow.Status.INSTALLED;

        UpdateError err = snap.error();
        String errCode = err == null ? "" : safe(err.code());
        int errHttp = err == null ? 0 : err.httpStatus();
        String errMsg = err == null ? "" : safe(err.userMessage());
        String errSugg = err == null ? "" : safe(err.suggestion());
        String errCopy = err == null ? "" : safe(err.copyText());

        String chVersion = release == null ? "-" : "v" + safe(release.displayVersion());
        String chMd = release == null ? "尚未检查更新。" : safe(release.body());

        boolean available = st == ModRow.Status.UPDATE_AVAILABLE
                || st == ModRow.Status.DOWNLOADED
                || st == ModRow.Status.CANCELLED;
        boolean canUpdate = available || st == ModRow.Status.NO_REPO || st == ModRow.Status.ERROR;
        String updateLabel = st == ModRow.Status.DOWNLOADED ? "安装更新"
                : st == ModRow.Status.DEFERRED ? "已排队" : "更新";
        boolean canCheck = st != ModRow.Status.DOWNLOADING && st != ModRow.Status.INSTALLING;
        boolean canOpen = row.mod.installDir != null;
        boolean canOpenReadme = owner != null && !effectiveRepo.isBlank();

        return new PluginDetailSnapshot(
                id, display, provider, desc,
                row.mod.enabled, row.mod.packageOnly, canOpen,
                version, latest, checkedAt, source, effectiveRepo, releaseUrl,
                avatarUrl, initial,
                st, ignored, hasUpdate, snap.percent(), snap.message(),
                heading, detail, positive,
                errCode, errHttp, errMsg, errSugg, errCopy,
                chVersion, chMd,
                canOpen, true, canCheck, canUpdate, updateLabel,
                true, true, canOpenReadme,
                snap.revision()
        );
    }

    public boolean sameContent(PluginDetailSnapshot other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        return enabled == other.enabled
                && packageOnly == other.packageOnly
                && hasInstallDir == other.hasInstallDir
                && ignored == other.ignored
                && hasUpdate == other.hasUpdate
                && percent == other.percent
                && bannerPositive == other.bannerPositive
                && errorHttpStatus == other.errorHttpStatus
                && canOpen == other.canOpen
                && canUninstall == other.canUninstall
                && canCheck == other.canCheck
                && canUpdate == other.canUpdate
                && canOpenRelease == other.canOpenRelease
                && canEditRepo == other.canEditRepo
                && canOpenReadme == other.canOpenReadme
                && status == other.status
                && Objects.equals(pluginId, other.pluginId)
                && Objects.equals(displayName, other.displayName)
                && Objects.equals(provider, other.provider)
                && Objects.equals(description, other.description)
                && Objects.equals(installedVersion, other.installedVersion)
                && Objects.equals(latestVersion, other.latestVersion)
                && Objects.equals(checkedAtText, other.checkedAtText)
                && Objects.equals(sourceLabel, other.sourceLabel)
                && Objects.equals(repoUrl, other.repoUrl)
                && Objects.equals(releaseUrl, other.releaseUrl)
                && Objects.equals(avatarUrl, other.avatarUrl)
                && Objects.equals(message, other.message)
                && Objects.equals(bannerHeading, other.bannerHeading)
                && Objects.equals(bannerDetail, other.bannerDetail)
                && Objects.equals(errorCode, other.errorCode)
                && Objects.equals(errorMessage, other.errorMessage)
                && Objects.equals(errorSuggestion, other.errorSuggestion)
                && Objects.equals(errorCopyText, other.errorCopyText)
                && Objects.equals(changelogVersion, other.changelogVersion)
                && Objects.equals(changelogMarkdown, other.changelogMarkdown)
                && Objects.equals(updateButtonLabel, other.updateButtonLabel);
    }

    public static String githubOwner(String url) {
        if (url == null) {
            return null;
        }
        int index = url.indexOf("github.com/");
        if (index < 0) {
            return null;
        }
        String rest = url.substring(index + "github.com/".length());
        int slash = rest.indexOf('/');
        return slash > 0 ? rest.substring(0, slash) : null;
    }

    private static String computeSourceLabel(ModRow row, String repoUrl) {
        String path = row.mod.installDir == null ? ""
                : row.mod.installDir.toString().toLowerCase(Locale.ROOT);
        if (path.contains("steamapps") || path.contains("workshop\\content\\3009140")
                || path.contains("workshop/content/3009140")) {
            return "Steam";
        }
        String repo = safe(row.mod.repoCandidate()).toLowerCase(Locale.ROOT);
        if (repo.contains("github.com") || (repoUrl != null && !repoUrl.isBlank())) {
            return "GitHub";
        }
        return "本地";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
