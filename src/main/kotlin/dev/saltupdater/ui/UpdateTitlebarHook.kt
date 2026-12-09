@file:OptIn(
    androidx.compose.runtime.InternalComposeApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.saltupdater.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.saltupdater.MainPlugin
import dev.saltupdater.core.Log
import java.lang.reflect.Method
import kotlin.jvm.functions.Function0
import kotlin.jvm.functions.Function3

/**
 * Appends a native SPW caption entry into the host titlebar row.
 * Target class and method names are discovered dynamically at runtime by
 * [dev.saltupdater.NativeTitlebar] so obfuscation changes between Salt Player
 * versions (e.g. 1.19.3 -> 1.20.x) do not break registration.
 */
class UpdateTitlebarHook(
    private val captionClassName: String,
    private val captionMethodName: String
) : ComposableHook() {
    private val captionMethod: Method? = runCatching {
        Class.forName(captionClassName).getDeclaredMethod(
            captionMethodName,
            Function0::class.java,
            String::class.java,
            Modifier::class.java,
            Boolean::class.javaPrimitiveType,
            String::class.java,
            Float::class.javaPrimitiveType,
            Function3::class.java,
            Composer::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
    }.onFailure { failure ->
        Log.warn("无法反射解析标题栏按钮方法 $captionClassName#$captionMethodName: $failure")
    }.getOrNull()

    @Composable
    override fun Content(call: UiHookCall) {
        val method = captionMethod ?: return
        val image = remember {
            loadImageBitmap(
                UpdateTitlebarHook::class.java.getResourceAsStream(
                    "/dev/saltupdater/titlebar-icon.png"
                )!!
            )
        }
        val painter = remember(image) { BitmapPainter(image) }
        val icon: @Composable BoxScope.() -> Unit = {
            Box(Modifier.align(Alignment.Center).size(20.dp).paint(painter))
        }
        method.invoke(
            null,
            { MainPlugin.get()?.openWindow(true) },
            "模组更新",
            Modifier,
            true,
            "检查模组更新",
            0f,
            icon,
            currentComposer,
            0,
            32
        )
    }
}
