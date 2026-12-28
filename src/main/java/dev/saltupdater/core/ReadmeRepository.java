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
        INVALID_URL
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
    }

    FetchResult fetchRawMarkdown(String rawUrl);
}
