package dev.saltupdater.ui;

import dev.saltupdater.core.Host;
import dev.saltupdater.core.Log;
import dev.saltupdater.core.ReleaseInfo;
import dev.saltupdater.core.UpdateError;
import dev.saltupdater.core.WindowBoundsStore;

import javax.swing.SwingUtilities;
import java.awt.Window;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * UI-agnostic asynchronous user confirmation, info, error, and host-exit contract.
 *
 * <p>Decouples 1.8.1 business workflows (install confirmation, download confirmation,
 * restart choice, file-lock deferred exit, error details) from Swing/Compose dialogs so
 * every workflow is 100% deterministic in automated tests and renders in native Compose
 * dialogs at runtime without blocking the EDT.</p>
 */
public interface UserActionPrompter {
    CompletableFuture<Boolean> confirm(
            Window owner,
            String title,
            String heading,
            String subtitle,
            String details,
            String confirmLabel,
            String cancelLabel
    );

    /**
     * Confirmation dialog dedicated to plugin version downloads, rendering the selected
     * GitHub Release's Markdown {@code body} (or loading the latest Release asynchronously
     * when {@code releaseLoader} is supplied) instead of generic plugin description.
     */
    default CompletableFuture<Boolean> confirmWithReleaseNotes(
            Window owner,
            String title,
            String heading,
            String subtitle,
            String metaSummary,
            String releaseNotesMarkdown,
            String repoHtmlUrl,
            Supplier<CompletableFuture<ReleaseInfo>> releaseLoader,
            String confirmLabel,
            String cancelLabel
    ) {
        String notes = (releaseNotesMarkdown == null || releaseNotesMarkdown.isBlank())
                ? ReleaseHistoryFormatter.EMPTY_RELEASE_NOTES_PLACEHOLDER
                : releaseNotesMarkdown.trim();
        String combined = (metaSummary == null || metaSummary.isBlank())
                ? notes
                : metaSummary.trim() + "\n\n" + notes;
        return confirm(owner, title, heading, subtitle, combined, confirmLabel, cancelLabel);
    }

    CompletableFuture<Void> info(
            Window owner,
            String title,
            String message
    );

    CompletableFuture<Void> showError(
            Window owner,
            String title,
            UpdateError error
    );

    default CompletableFuture<String> promptInput(
            Window owner,
            String title,
            String heading,
            String subtitle,
            String initialValue,
            String placeholder,
            String confirmLabel,
            String cancelLabel
    ) {
        return CompletableFuture.completedFuture(null);
    }

    void exitHostForRestart(String toastMessage);

    /** Default production prompter backed by ComposeConfirmDialog with clean Swing fallback. */
    static UserActionPrompter createDefault(Theme theme) {
        return new UserActionPrompter() {
            @Override
            public CompletableFuture<Boolean> confirm(
                    Window owner,
                    String title,
                    String heading,
                    String subtitle,
                    String details,
                    String confirmLabel,
                    String cancelLabel
            ) {
                try {
                    Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeConfirmDialog");
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Boolean> f = (CompletableFuture<Boolean>) cls.getMethod(
                            "confirm",
                            Window.class, Theme.class, String.class, String.class,
                            String.class, String.class, String.class, String.class
                    ).invoke(null, owner, theme, title, heading, subtitle, details, confirmLabel, cancelLabel);
                    return f;
                } catch (Throwable ex) {
                    Log.warn("ComposeConfirmDialog.confirm 不可用，回退 JOptionPane: " + ex.getMessage());
                    CompletableFuture<Boolean> fut = new CompletableFuture<>();
                    SwingUtilities.invokeLater(() -> {
                        String body = (heading == null ? "" : heading + "\n")
                                + (subtitle == null ? "" : subtitle + "\n")
                                + (details == null ? "" : "\n" + details);
                        Object[] opts = {
                                confirmLabel == null ? "确定" : confirmLabel,
                                cancelLabel == null ? "取消" : cancelLabel
                        };
                        int res = javax.swing.JOptionPane.showOptionDialog(
                                owner, body, title,
                                javax.swing.JOptionPane.YES_NO_OPTION,
                                javax.swing.JOptionPane.QUESTION_MESSAGE,
                                null, opts, opts[0]
                        );
                        fut.complete(res == 0);
                    });
                    return fut;
                }
            }

            @Override
            public CompletableFuture<Boolean> confirmWithReleaseNotes(
                    Window owner,
                    String title,
                    String heading,
                    String subtitle,
                    String metaSummary,
                    String releaseNotesMarkdown,
                    String repoHtmlUrl,
                    Supplier<CompletableFuture<ReleaseInfo>> releaseLoader,
                    String confirmLabel,
                    String cancelLabel
            ) {
                try {
                    Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeConfirmDialog");
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Boolean> f = (CompletableFuture<Boolean>) cls.getMethod(
                            "confirmWithReleaseNotes",
                            Window.class, Theme.class, String.class, String.class,
                            String.class, String.class, String.class, String.class,
                            Supplier.class, String.class, String.class
                    ).invoke(null, owner, theme, title, heading, subtitle, metaSummary,
                            releaseNotesMarkdown, repoHtmlUrl, releaseLoader, confirmLabel, cancelLabel);
                    return f;
                } catch (Throwable ex) {
                    Log.warn("ComposeConfirmDialog.confirmWithReleaseNotes 不可用，回退普通确认窗: " + ex.getMessage());
                    String notes = (releaseNotesMarkdown == null || releaseNotesMarkdown.isBlank())
                            ? ReleaseHistoryFormatter.EMPTY_RELEASE_NOTES_PLACEHOLDER
                            : releaseNotesMarkdown.trim();
                    String combined = (metaSummary == null || metaSummary.isBlank())
                            ? notes
                            : metaSummary.trim() + "\n\n" + notes;
                    return confirm(owner, title, heading, subtitle, combined, confirmLabel, cancelLabel);
                }
            }

            @Override
            public CompletableFuture<Void> info(Window owner, String title, String message) {
                try {
                    Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeConfirmDialog");
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Void> f = (CompletableFuture<Void>) cls.getMethod(
                            "info", Window.class, Theme.class, String.class, String.class
                    ).invoke(null, owner, theme, title, message);
                    return f;
                } catch (Throwable ex) {
                    Log.warn("ComposeConfirmDialog.info 不可用，回退 JOptionPane: " + ex.getMessage());
                    CompletableFuture<Void> fut = new CompletableFuture<>();
                    SwingUtilities.invokeLater(() -> {
                        javax.swing.JOptionPane.showMessageDialog(owner, message, title,
                                javax.swing.JOptionPane.INFORMATION_MESSAGE);
                        fut.complete(null);
                    });
                    return fut;
                }
            }

            @Override
            public CompletableFuture<Void> showError(Window owner, String title, UpdateError error) {
                String safeTitle = (title == null || title.isBlank()) ? "操作失败" : title;
                String code = (error != null && error.code() != null) ? error.code() : "ERR";
                String msg = (error != null && error.userMessage() != null) ? error.userMessage() : "发生未知错误";
                String hint = (error != null && error.suggestion() != null) ? error.suggestion() : "";
                String copyText = (error != null) ? error.copyText() : (safeTitle + ": " + msg);
                try {
                    Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeConfirmDialog");
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Void> f = (CompletableFuture<Void>) cls.getMethod(
                            "error", Window.class, Theme.class, String.class,
                            String.class, String.class, String.class, String.class
                    ).invoke(null, owner, theme, safeTitle, code, msg, hint, copyText);
                    return f;
                } catch (Throwable ex) {
                    Log.warn("ComposeConfirmDialog.error 不可用，回退 JOptionPane: " + ex.getMessage());
                    CompletableFuture<Void> fut = new CompletableFuture<>();
                    SwingUtilities.invokeLater(() -> {
                        javax.swing.JOptionPane.showMessageDialog(owner, copyText, safeTitle,
                                javax.swing.JOptionPane.ERROR_MESSAGE);
                        fut.complete(null);
                    });
                    return fut;
                }
            }

            @Override
            public CompletableFuture<String> promptInput(
                    Window owner,
                    String title,
                    String heading,
                    String subtitle,
                    String initialValue,
                    String placeholder,
                    String confirmLabel,
                    String cancelLabel
            ) {
                try {
                    Class<?> cls = Class.forName("dev.saltupdater.ui.compose.ComposeConfirmDialog");
                    @SuppressWarnings("unchecked")
                    CompletableFuture<String> f = (CompletableFuture<String>) cls.getMethod(
                            "promptInput",
                            Window.class, Theme.class, String.class, String.class,
                            String.class, String.class, String.class, String.class, String.class
                    ).invoke(null, owner, theme, title, heading, subtitle,
                            initialValue == null ? "" : initialValue,
                            placeholder == null ? "" : placeholder,
                            confirmLabel == null ? "保存" : confirmLabel,
                            cancelLabel == null ? "取消" : cancelLabel);
                    return f;
                } catch (Throwable ex) {
                    Log.warn("ComposeConfirmDialog.promptInput 不可用，回退 JOptionPane: " + ex.getMessage());
                    CompletableFuture<String> fut = new CompletableFuture<>();
                    SwingUtilities.invokeLater(() -> {
                        String body = (heading == null ? "" : heading + "\n")
                                + (subtitle == null ? "" : subtitle);
                        Object res = javax.swing.JOptionPane.showInputDialog(
                                owner, body, title, javax.swing.JOptionPane.PLAIN_MESSAGE,
                                null, null, initialValue == null ? "" : initialValue
                        );
                        fut.complete(res == null ? null : res.toString());
                    });
                    return fut;
                }
            }

            @Override
            public void exitHostForRestart(String toastMessage) {
                if (toastMessage != null && !toastMessage.isBlank()) {
                    Host.toast(toastMessage, Host.ToastType.SUCCESS);
                }
                try {
                    WindowBoundsStore.get().flushNow();
                } catch (Throwable ignored) {
                }
                SwingUtilities.invokeLater(() -> {
                    try {
                        Class<?> reg = Class.forName("dev.saltupdater.ui.compose.ComposeWindowRegistry");
                        reg.getMethod("closeAll").invoke(null);
                    } catch (Throwable ignored) {
                    }
                    System.exit(0);
                });
            }
        };
    }
}
