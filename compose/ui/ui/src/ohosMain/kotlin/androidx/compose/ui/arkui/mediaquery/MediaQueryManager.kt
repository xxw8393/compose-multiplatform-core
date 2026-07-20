/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.mediaquery

import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.messenger.Messenger
import kotlinx.atomicfu.atomic

/**
 * Internal media query listener interface for HarmonyOS platform.
 * Defined here (in compose/ui/ui) to avoid a circular dependency on ui-adaptive.
 * ui-adaptive wraps this into its own [MediaQueryListener] via OhosMediaQueryListenerWrapper.
 */
interface OhosMediaQueryListener {
    val matches: State<Boolean>
    val media: String
    fun on(type: String = "change", callback: (Boolean) -> Unit)
    fun off(type: String = "change", callback: ((Boolean) -> Unit)? = null)
    fun destroy()
}

/**
 * Manages media query listeners for HarmonyOS, communicating with the ETS-side
 * MediaQueryProxy via [Messenger].
 *
 * Lifecycle: created as a lazy member of ComposeArkUIViewContainer and provided
 * via [LocalMediaQueryManager]. Shares the same lifetime as the view container.
 *
 * [platformMediaQueryHolder] is an opaque slot used by ui-adaptive to store its
 * PlatformMediaQuery singleton. Keeping it here avoids a circular dependency
 * (ui-adaptive → ui) while still ensuring one PlatformMediaQuery per manager.
 */
@Stable
class MediaQueryManager internal constructor(
    private val messenger: Messenger
) {
    /**
     * Opaque holder for ui-adaptive's PlatformMediaQuery singleton.
     * Set by ui-adaptive on first use; never read by this module.
     */
    var platformMediaQueryHolder: Any? = null

    private val listenersByCondition = mutableMapOf<String, SharedMediaQueryListener>()

    init {
        messenger.onReceive("compose.mediaquery:onChange") { message ->
            handleMediaQueryChange(message)
            ""
        }
    }

    fun matchMediaSync(condition: String): OhosMediaQueryListener {
        listenersByCondition[condition]?.let { shared ->
            shared.addReference()
            return shared.createProxy()
        }

        val response = messenger.send("compose.mediaquery:matchMediaSync", condition)
        if (response.isNullOrEmpty()) return createDummyListener(condition)
        parseJsonString(response, "error")?.let { return createDummyListener(condition) }

        val listenerId = parseJsonString(response, "id") ?: return createDummyListener(condition)
        val initialMatches = parseJsonBoolean(response, "matches") ?: false
        val media = parseJsonString(response, "media") ?: condition

        val sharedListener = SharedMediaQueryListener(
            condition = condition,
            listenerId = listenerId,
            initialMatches = initialMatches,
            media = media,
            messenger = messenger,
            onDestroy = { listenersByCondition.remove(condition) }
        )
        listenersByCondition[condition] = sharedListener
        return sharedListener.createProxy()
    }

    fun getListenerCount(): Int = listenersByCondition.size

    fun destroy() {
        listenersByCondition.values.toList().forEach { it.forceDestroy() }
        listenersByCondition.clear()
    }

    private fun handleMediaQueryChange(message: String) {
        val condition = parseJsonString(message, "condition") ?: return
        val matches = parseJsonBoolean(message, "matches") ?: return
        listenersByCondition[condition]?.updateMatches(matches)
    }

    // Returns a no-op listener when ETS communication fails, so callers always get a valid object.
    private fun createDummyListener(condition: String): OhosMediaQueryListener =
        DummyOhosMediaQueryListener(condition)
}

// Internal listener implementations

/**
 * Shared listener for a single condition. Multiple callers sharing the same condition
 * each get a [ProxyOhosMediaQueryListener] backed by this instance. Reference counting
 * ensures the native listener is destroyed only when the last proxy is released.
 *
 * Sends "compose.mediaquery:on" to ETS in init to register the native change callback.
 */
private class SharedMediaQueryListener(
    val condition: String,
    private val listenerId: String,
    initialMatches: Boolean,
    override val media: String,
    private val messenger: Messenger,
    private val onDestroy: () -> Unit
) : OhosMediaQueryListener {
    private val refCount = atomic(1)
    private val _matches = mutableStateOf(initialMatches)
    override val matches: State<Boolean> = _matches
    private val callbacks = mutableListOf<(Boolean) -> Unit>()

    init {
        val onMessage = """{"condition":"$condition","listenerId":"$listenerId"}"""
        messenger.send("compose.mediaquery:on", onMessage)
    }

    fun addReference() { refCount.incrementAndGet() }

    fun removeReference() {
        if (refCount.decrementAndGet() <= 0) forceDestroy()
    }

    // Each caller gets its own proxy so it can manage its own callback set independently.
    fun createProxy(): OhosMediaQueryListener = ProxyOhosMediaQueryListener(this)

    fun addCallback(callback: (Boolean) -> Unit) { callbacks.add(callback) }
    fun removeCallback(callback: (Boolean) -> Unit) { callbacks.remove(callback) }

    fun updateMatches(newMatches: Boolean) {
        if (_matches.value != newMatches) {
            _matches.value = newMatches
            callbacks.forEach { it(newMatches) }
        }
    }

    fun forceDestroy() {
        callbacks.clear()
        messenger.send("compose.mediaquery:destroy", """{"condition":"$condition"}""")
        onDestroy()
    }

    override fun on(type: String, callback: (Boolean) -> Unit) {
        if (type == "change") addCallback(callback)
    }
    override fun off(type: String, callback: ((Boolean) -> Unit)?) {
        if (type == "change") { if (callback == null) callbacks.clear() else removeCallback(callback) }
    }
    override fun destroy() { removeReference() }
}

/**
 * Per-caller view of a [SharedMediaQueryListener]. Tracks only the callbacks registered
 * by this proxy so they can be removed cleanly on destroy without affecting other proxies.
 */
private class ProxyOhosMediaQueryListener(
    private val shared: SharedMediaQueryListener
) : OhosMediaQueryListener {
    override val matches: State<Boolean> = shared.matches
    override val media: String = shared.media
    private val myCallbacks = mutableListOf<(Boolean) -> Unit>()

    override fun on(type: String, callback: (Boolean) -> Unit) {
        if (type == "change") { myCallbacks.add(callback); shared.addCallback(callback) }
    }
    override fun off(type: String, callback: ((Boolean) -> Unit)?) {
        if (type == "change") {
            if (callback == null) {
                myCallbacks.forEach { shared.removeCallback(it) }
                myCallbacks.clear()
            } else {
                myCallbacks.remove(callback)
                shared.removeCallback(callback)
            }
        }
    }
    override fun destroy() {
        myCallbacks.forEach { shared.removeCallback(it) }
        myCallbacks.clear()
        shared.removeReference()
    }
}

/** No-op listener returned when ETS communication fails. Always reports matches = false. */
private class DummyOhosMediaQueryListener(override val media: String) : OhosMediaQueryListener {
    private val _matches = mutableStateOf(false)
    override val matches: State<Boolean> = _matches
    override fun on(type: String, callback: (Boolean) -> Unit) {}
    override fun off(type: String, callback: ((Boolean) -> Unit)?) {}
    override fun destroy() {}
}

/**
 * Provides the [MediaQueryManager] for the current composition.
 * Injected by ProvideContainerCompositionLocals in ComposeArkUIViewContainer.
 */
val LocalMediaQueryManager = staticCompositionLocalOf<MediaQueryManager> {
    error("CompositionLocal LocalMediaQueryManager not present")
}

private fun parseJsonString(json: String, key: String): String? =
    """"$key"\s*:\s*"([^"]*)"""".toRegex().find(json)?.groupValues?.get(1)

private fun parseJsonBoolean(json: String, key: String): Boolean? =
    """"$key"\s*:\s*(true|false)""".toRegex().find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull()
