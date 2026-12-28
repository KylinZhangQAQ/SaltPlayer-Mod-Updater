package dev.saltupdater.core;

/**
 * UI-agnostic data source for fetching raw remote media bytes (PNG, JPEG, GIF,
 * SVG, WebP, etc.). Implementations must not depend on Swing, AWT, or EDT.
 */
public interface MediaRepository {

    enum Outcome {
        OK,
        EMPTY,
        TOO_LARGE,
        HTTP_ERROR,
        NETWORK_ERROR,
        INVALID_URL
    }

    record FetchResult(
            Outcome outcome,
            byte[] bytes,
            String contentType,
            int httpStatus,
            String errorMessage,
            Throwable cause) {

        public boolean isSuccess() {
            return outcome == Outcome.OK && bytes != null && bytes.length > 0;
        }

        public static FetchResult ok(byte[] bytes, String contentType, int httpStatus) {
            if (bytes == null || bytes.length == 0) {
                return empty(httpStatus);
            }
            return new FetchResult(Outcome.OK, bytes, contentType == null ? "" : contentType, httpStatus, "", null);
        }

        public static FetchResult empty(int httpStatus) {
            return new FetchResult(Outcome.EMPTY, null, "", httpStatus, "空响应", null);
        }

        public static FetchResult tooLarge(int maxBytes) {
            return new FetchResult(Outcome.TOO_LARGE, null, "", -1, "媒体文件超过上限 (" + maxBytes + " bytes)", null);
        }

        public static FetchResult httpError(int httpStatus, String message) {
            return new FetchResult(Outcome.HTTP_ERROR, null, "", httpStatus,
                    message == null ? ("HTTP " + httpStatus) : message, null);
        }

        public static FetchResult networkError(String message, Throwable cause) {
            return new FetchResult(Outcome.NETWORK_ERROR, null, "", -1,
                    message == null ? "网络请求失败" : message, cause);
        }

        public static FetchResult invalidUrl(String message) {
            return new FetchResult(Outcome.INVALID_URL, null, "", -1,
                    message == null ? "无效的媒体地址" : message, null);
        }
    }

    FetchResult fetch(String url);
}
