package dev.saltupdater.core;

/**
 * UI-agnostic data source for fetching raw Markdown repository documents.
 * Implementations must not touch Swing, AWT, or EDT state.
 */
public interface ReadmeRepository {

    enum Outcome {
        OK,
        EMPTY,
        HTTP_ERROR,
        NETWORK_ERROR,
        INVALID_URL,
        TOO_LARGE,
        DECODE_ERROR
    }

    record FetchResult(
            Outcome outcome,
            String rawMarkdown,
            int httpStatus,
            String errorMessage,
            Throwable cause) {

        public boolean isSuccess() {
            return outcome == Outcome.OK && rawMarkdown != null && !rawMarkdown.isBlank();
        }

        public static FetchResult ok(String rawMarkdown, int httpStatus) {
            if (rawMarkdown == null || rawMarkdown.isBlank()) {
                return empty(httpStatus);
            }
            return new FetchResult(Outcome.OK, rawMarkdown, httpStatus, "", null);
        }

        public static FetchResult empty(int httpStatus) {
            return new FetchResult(Outcome.EMPTY, "", httpStatus, "文档内容为空", null);
        }

        public static FetchResult httpError(int httpStatus, String message) {
            return new FetchResult(Outcome.HTTP_ERROR, "", httpStatus,
                    message == null ? ("HTTP " + httpStatus) : message, null);
        }

        public static FetchResult networkError(String message, Throwable cause) {
            return new FetchResult(Outcome.NETWORK_ERROR, "", -1,
                    message == null ? "网络请求失败" : message, cause);
        }

        public static FetchResult invalidUrl(String message) {
            return new FetchResult(Outcome.INVALID_URL, "", -1,
                    message == null ? "无效的文档地址" : message, null);
        }

        public static FetchResult tooLarge(int httpStatus, String message) {
            return new FetchResult(Outcome.TOO_LARGE, "", httpStatus,
                    message == null ? "README 文件过大" : message, null);
        }

        public static FetchResult decodeError(int httpStatus, String message, Throwable cause) {
            return new FetchResult(Outcome.DECODE_ERROR, "", httpStatus,
                    message == null ? "README 内容解码失败" : message, cause);
        }
    }

    FetchResult fetchRawMarkdown(String rawUrl);

    /**
     * Drops in-flight request-dedup indexes during a user-requested cache clear
     * so new preview/reader requests do not join a pre-clear fetch.
     * Implementations with no such index may keep this no-op.
     */
    default void clearCache() {
    }

    /**
     * Unified repository root README fetcher (default delegates to raw candidates;
     * {@link HttpReadmeRepository} overrides with GitHub README API + safe fallback).
     */
    default FetchResult fetchRepoReadme(String repoSlug, String source) {
        if (repoSlug == null || repoSlug.isBlank()) {
            return FetchResult.invalidUrl("缺少 GitHub 仓库地址");
        }
        String slug = repoSlug.trim();
        String[] candidates = {
                "https://raw.githubusercontent.com/" + slug + "/HEAD/README.md",
                "https://raw.githubusercontent.com/" + slug + "/main/README.md",
                "https://raw.githubusercontent.com/" + slug + "/master/README.md",
                "https://raw.githubusercontent.com/" + slug + "/HEAD/readme.md",
                "https://raw.githubusercontent.com/" + slug + "/main/README.zh-CN.md"
        };
        FetchResult last = null;
        for (String url : candidates) {
            FetchResult res = fetchRawMarkdown(url);
            if (res != null && res.isSuccess()) {
                return res;
            }
            last = res;
            if (res != null && res.outcome() == Outcome.NETWORK_ERROR) {
                break;
            }
        }
        return last != null ? last : FetchResult.httpError(404, "未找到仓库 README.md");
    }
}
