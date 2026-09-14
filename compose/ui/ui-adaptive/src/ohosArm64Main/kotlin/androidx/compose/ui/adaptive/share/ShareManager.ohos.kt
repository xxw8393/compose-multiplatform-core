/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.ui.adaptive.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.messenger.MessengerImpl
import androidx.compose.ui.platform.LocalArkUIViewController
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val TAG = "ShareManager"

/**
 * HarmonyOS actual implementation of [ShareManager].
 *
 * Uses MessengerImpl to communicate with SystemShareProxy.ets which calls @kit.ShareKit.
 */
actual class ShareManager internal constructor(
    private val messenger: MessengerImpl
) {
    private val pendingCallbacks = mutableMapOf<String, kotlinx.coroutines.CancellableContinuation<ShareResult>>()
    private var callbackCounter = 0

    init {
        registerHandlers()
    }

    private fun registerHandlers() {
        messenger.onReceive("compose.share:completed") { msg ->
            val id = parseJsonString(msg, "callbackId")
            val app = parseJsonString(msg, "targetApp")
            if (id != null) {
                pendingCallbacks.remove(id)?.resume(ShareResult.Completed(app))
            }
            ""
        }
        messenger.onReceive("compose.share:cancelled") { msg ->
            val id = parseJsonString(msg, "callbackId")
            if (id != null) {
                pendingCallbacks.remove(id)?.resume(ShareResult.Cancelled)
            }
            ""
        }
        messenger.onReceive("compose.share:failed") { msg ->
            val id = parseJsonString(msg, "callbackId")
            val err = parseJsonString(msg, "error") ?: "unknown"
            if (id != null) {
                pendingCallbacks.remove(id)?.resume(ShareResult.Failed(err))
            }
            ""
        }
    }

    actual suspend fun share(item: ShareItem, config: ShareConfig): ShareResult =
        shareMultiple(listOf(item), config)

    actual suspend fun shareMultiple(
        items: List<ShareItem>, config: ShareConfig
    ): ShareResult {
        if (items.isEmpty()) return ShareResult.Failed("items is empty")
        return suspendCancellableCoroutine { cont ->
            val id = "share_${callbackCounter++}"
            pendingCallbacks[id] = cont
            val requestJson = buildRequestJson(id, items, config)
            messenger.send("compose.share:show", requestJson)
            cont.invokeOnCancellation { pendingCallbacks.remove(id) }
        }
    }

    actual fun isShareAvailable(): Boolean = true

    private fun buildRequestJson(
        callbackId: String,
        items: List<ShareItem>,
        config: ShareConfig
    ): String = buildString {
        append("{")
        append("\"callbackId\":\"$callbackId\"")
        append(",\"items\":")
        append(items.joinToString(",", "[", "]") { buildItemJson(it) })
        append(",\"config\":")
        append(buildConfigJson(config))
        append("}")
    }

    private fun buildItemJson(item: ShareItem): String = buildString {
        append("{")
        append("\"type\":\"${item.type.value}\"")
        item.content?.let { append(",\"content\":\"${escapeJson(it)}\"") }
        item.uri?.let { append(",\"uri\":\"${escapeJson(it)}\"") }
        item.title?.let { append(",\"title\":\"${escapeJson(it)}\"") }
        item.description?.let { append(",\"description\":\"${escapeJson(it)}\"") }
        item.label?.let { append(",\"label\":\"${escapeJson(it)}\"") }
        item.thumbnail?.let { append(",\"thumbnail\":\"${encodeBase64(it)}\"") }
        item.thumbnailUri?.let { append(",\"thumbnailUri\":\"${escapeJson(it)}\"") }
        item.extraData?.let { data ->
            val json = data.entries.joinToString(",") { (k, v) ->
                "\"${escapeJson(k)}\":\"${escapeJson(v)}\""
            }
            append(",\"extraData\":{$json}")
        }
        append("}")
    }

    private fun buildConfigJson(config: ShareConfig): String = buildString {
        append("{")
        append("\"previewMode\":\"${config.previewMode.value}\"")
        append(",\"selectionMode\":\"${config.selectionMode.value}\"")
        config.anchor?.let { anchor ->
            append(",\"anchor\":{")
            append("\"x\":${anchor.x},\"y\":${anchor.y}")
            append(",\"width\":${anchor.width},\"height\":${anchor.height}")
            append("}")
        }
        if (config.excludedAbilities.isNotEmpty()) {
            val abilities = config.excludedAbilities.joinToString(",") { "${it.ordinal}" }
            append(",\"excludedAbilities\":[$abilities]")
        }
        append("}")
    }

    private fun escapeJson(str: String): String = str
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")

    private fun encodeBase64(bytes: ByteArray): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val output = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b1 = bytes[i].toInt() and 0xFF
            val b2 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b3 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            output.append(chars[b1 shr 2])
            output.append(chars[((b1 and 0x03) shl 4) or (b2 shr 4)])
            output.append(if (i + 1 < bytes.size) chars[((b2 and 0x0F) shl 2) or (b3 shr 6)] else '=')
            output.append(if (i + 2 < bytes.size) chars[b3 and 0x3F] else '=')
            i += 3
        }
        return output.toString()
    }

    private fun parseJsonString(json: String, key: String): String? = try {
        val pattern = """"$key"\s*:\s*"([^"]*)"""".toRegex()
        pattern.find(json)?.groupValues?.get(1)
    } catch (_: Exception) { null }

    fun destroy() {
        pendingCallbacks.clear()
    }
}

/**
 * Obtain [ShareManager] via [LocalArkUIViewController].
 * BasicArkUIViewController exposes public messenger property (MessengerImpl).
 */
@Composable
actual fun rememberShareManager(): ShareManager {
    val controller = LocalArkUIViewController.current
    return remember(controller) {
        ShareManager((controller as BasicArkUIViewController).messenger)
    }
}
