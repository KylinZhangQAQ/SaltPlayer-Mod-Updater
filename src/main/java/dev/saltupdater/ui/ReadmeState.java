package dev.saltupdater.ui;

/**
 * Immutable UI-agnostic state snapshot for the README reader.
 * Contains zero Swing or AWT references so both Swing and future Compose UIs
 * can render directly from the same state model.
 */
public record ReadmeState(
        Status status,
        long requestId,
        String repoHtmlUrl,
        String docPath,
        String webUrl,
        String rawMarkdown,
        MarkdownDocument document,
        String targetAnchor,
        String errorMessage,
        boolean canGoBack,
        int restoredScrollY,
        boolean fromHistory) {

    public enum Status {
        IDLE,
        LOADING,
        READY,
        ERROR
    }

    public boolean isRootReadme() {
        return "README.md".equalsIgnoreCase(docPath);
    }

    public static ReadmeState idle(String repoHtmlUrl, String initialWebUrl) {
        return new ReadmeState(
                Status.IDLE,
                0L,
                repoHtmlUrl == null ? "" : repoHtmlUrl,
                "README.md",
                initialWebUrl == null ? "" : initialWebUrl,
                "",
                null,
                "",
                "",
                false,
                0,
                false);
    }
}
