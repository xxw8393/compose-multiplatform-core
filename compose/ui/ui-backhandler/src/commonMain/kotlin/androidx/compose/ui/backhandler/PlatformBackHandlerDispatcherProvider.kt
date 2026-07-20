package androidx.compose.ui.backhandler

/**
 * Pluggable provider for platform back key dispatch. Injected via
 * [PlatformBackHandlerDispatcherProviderRegistry] so that ui-backhandler stays decoupled from
 * platform ui. A platform (e.g. the ui module for a given target) may register an implementation
 * when the Compose root is composed.
 */
public interface PlatformBackHandlerDispatcherProvider {
    /**
     * Registers a callback for the system back key. Returns a function to cancel the registration.
     * @param callback Return `true` if the event was consumed, `false` to let it propagate.
     */
    fun addOnBackPressedCallback(callback: () -> Boolean): PlatformBackHandlerCancel
}

/** Handle to cancel a previously registered callback. */
public typealias PlatformBackHandlerCancel = () -> Unit

/**
 * Registry for the platform back dispatcher provider. The platform ui module registers the current
 * controller's provider when the Compose root is composed.
 */
public object PlatformBackHandlerDispatcherProviderRegistry {
    private var provider: PlatformBackHandlerDispatcherProvider? = null

    public fun register(provider: PlatformBackHandlerDispatcherProvider) {
        this.provider = provider
    }

    public fun unregister() {
        this.provider = null
    }

    public fun getProvider(): PlatformBackHandlerDispatcherProvider? = provider
}
