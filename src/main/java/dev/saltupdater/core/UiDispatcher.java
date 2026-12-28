package dev.saltupdater.core;

/**
 * UI-framework-agnostic dispatcher for marshaling controller state updates
 * onto the presentation thread (e.g. Swing EDT, Compose Main dispatcher, or
 * direct synchronous execution in unit tests).
 */
@FunctionalInterface
public interface UiDispatcher {
    void dispatch(Runnable action);

    static UiDispatcher direct() {
        return Runnable::run;
    }
}
