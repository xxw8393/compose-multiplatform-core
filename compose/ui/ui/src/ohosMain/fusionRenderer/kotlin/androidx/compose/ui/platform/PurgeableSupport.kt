/*
 * Copyright 2026 Huawei Device Co., Ltd.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.layer.PurgeableRenderNodeHooks
import androidx.compose.ui.node.purgeableVisibilityEnabled
import androidx.compose.ui.node.tracePurgeableVisibilityPass
import org.jetbrains.skiko.beginPurgeablePagePinPass
import org.jetbrains.skiko.endPurgeablePagePinPass
import org.jetbrains.skiko.flushPurgeablePagePinPass
import org.jetbrains.skiko.node.notifyAppBackground

private var pinFlushObserver: ((Long) -> Unit)? = null

/**
 * Installed with the fusion backend. One visibility cascade pins each image layer on its own; the
 * hook merges that cascade into a single `page_pin_done` log, flushed on the next vsync before
 * layout so a later cascade is not mixed in.
 */
@OptIn(InternalComposeUiApi::class)
internal fun installPurgeableSupport() {
    PurgeableRenderNodeHooks.updateDebugInfo = { node, visible, componentType ->
        node.visible = visible
        if (componentType >= 0) {
            node.componentType = componentType
        }
    }
    notifyPurgeableAppBackground = ::notifyAppBackground
    purgeableVisibilityEnabled = true
    tracePurgeableVisibilityPass = { block ->
        beginPurgeablePagePinPass()
        try {
            block()
        } finally {
            if (endPurgeablePagePinPass()) {
                schedulePurgeablePagePinFlush()
            }
        }
    }
}

private fun schedulePurgeablePagePinFlush() {
    if (pinFlushObserver != null) {
        return
    }
    val observer: (Long) -> Unit = { _ ->
        val current = pinFlushObserver
        if (current != null) {
            ChoreographerManager.removeVsyncObserver(current)
        }
        pinFlushObserver = null
        if (!flushPurgeablePagePinPass()) {
            schedulePurgeablePagePinFlush()
        }
    }
    pinFlushObserver = observer
    ChoreographerManager.addVsyncObserver(observer)
}
