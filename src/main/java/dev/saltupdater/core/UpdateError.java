package dev.saltupdater.core;

/**
 * Human-facing update failure with a stable code, a plain-language reason and
 * an actionable suggestion.  The UI shows all of them and lets the user copy
 * the technical detail.
 */
public final class UpdateError extends Exception {
    private final String code;
    private final String userMessage;
    private final String suggestion;
    private final String detail;
    private final int httpStatus;

    public UpdateError(String code, String userMessage, String suggestion, String detail,
                       int httpStatus, Throwable cause) {
        super(userMessage, cause);
        this.code = code;
        this.userMessage = userMessage;
        this.suggestion = suggestion == null ? "" : suggestion;
        this.detail = detail == null ? "" : detail;
        this.httpStatus = httpStatus;
    }

    public static UpdateError of(String code, String message, String suggestion, Throwable cause) {
        return new UpdateError(code, message, suggestion, cause == null ? "" : cause.toString(), 0, cause);
    }

    public static UpdateError of(String code, String message, String suggestion) {
        return new UpdateError(code, message, suggestion, "", 0, null);
    }

    public static UpdateError http(String code, String message, String suggestion, int status, String body) {
        String detail = body == null ? "" : body;
        if (detail.length() > 1200) {
            detail = detail.substring(0, 1200) + "...";
        }
        return new UpdateError(code, message, suggestion, detail, status, null);
    }

    public String code() {
        return code;
    }

    public String userMessage() {
        return userMessage;
    }

    public String suggestion() {
        return suggestion;
    }

    public String detail() {
        return detail;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return code.startsWith("NET-") || code.startsWith("DL-") || code.equals("GH-5XX") || code.equals("GH-429");
    }

    public String copyText() {
        StringBuilder text = new StringBuilder();
        text.append("错误代码: ").append(code).append('\n');
        text.append("原因: ").append(userMessage).append('\n');
        if (!suggestion.isBlank()) {
            text.append("建议: ").append(suggestion).append('\n');
        }
        if (httpStatus > 0) {
            text.append("HTTP: ").append(httpStatus).append('\n');
        }
        if (!detail.isBlank()) {
            text.append("详情: ").append(detail).append('\n');
        }
        return text.toString();
    }
}
