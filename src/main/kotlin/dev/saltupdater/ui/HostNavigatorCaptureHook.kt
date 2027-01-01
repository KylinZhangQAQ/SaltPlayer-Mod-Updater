@file:OptIn(
    androidx.compose.runtime.InternalComposeApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.saltupdater.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.mutableIntStateOf
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.saltupdater.host.HostNavigatorCapture
import java.awt.EventQueue

/**
 * Zero-UI observation hook registered on the host titlebar row (priority=60, independent of
 * [UpdateTitlebarHook] at priority=50).
 *
 * Reads {@code AppNavigationKt.getLocalNavigator()} from the active Composer inside
 * {@code MainWindowStateProvider}'s subtree and preserves the {@code recaptureEpoch} state
 * validated in SPW 1.21.0.0 so invalidated weak references can be re-captured on demand
 * without adding extra recompositions during normal operation.
 */
class HostNavigatorCaptureHook(
    private val capture: HostNavigatorCapture
) : ComposableHook() {

    private val recaptureEpoch = mutableIntStateOf(0)

    init {
        capture.setRecaptureTrigger {
            if (EventQueue.isDispatchThread()) {
                recaptureEpoch.intValue = recaptureEpoch.intValue + 1
            } else {
                EventQueue.invokeLater {
                    recaptureEpoch.intValue = recaptureEpoch.intValue + 1
                }
            }
        }
    }

    private val localNavigator: CompositionLocal<Any?>? = runCatching {
        val hostCl = WorkshopApi::class.java.classLoader
        val appNavClass = Class.forName(
            "com.xuncorp.voxzen.ui.navigation.AppNavigationKt",
            false,
            hostCl
        )
        val getter = appNavClass.getMethod("getLocalNavigator")
        @Suppress("UNCHECKED_CAST")
        getter.invoke(null) as? CompositionLocal<Any?>
    }.onFailure { err ->
        capture.onCaptureFailure("resolve_LocalNavigator_failed", err)
    }.getOrNull()

    @Composable
    override fun Content(call: UiHookCall) {
        @Suppress("UNUSED_VARIABLE")
        val epoch = recaptureEpoch.intValue
        val local = localNavigator ?: return
        val composer = currentComposer
        runCatching {
            val nav = composer.consume(local)
            capture.onObserved(nav, Thread.currentThread())
        }.onFailure { err ->
            capture.onCaptureFailure("consume_LocalNavigator_failed", err)
        }
    }
}
