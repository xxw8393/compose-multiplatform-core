package androidx.compose.ui.arkui.backhandler

import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.backhandler.PlatformBackHandlerCancel
import androidx.compose.ui.backhandler.PlatformBackHandlerDispatcherProvider

internal class OhosBackHandlerDispatcherProviderImpl(
    private val controller: ArkUIViewController
) : PlatformBackHandlerDispatcherProvider {
    override fun addOnBackPressedCallback(callback: () -> Boolean): PlatformBackHandlerCancel =
        controller.onBackPressedDispatcher.addOnBackPressedCallback(callback)
}
