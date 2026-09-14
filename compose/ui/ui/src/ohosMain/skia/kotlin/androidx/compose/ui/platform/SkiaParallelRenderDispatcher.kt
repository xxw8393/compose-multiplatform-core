/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.platform

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.AtomicReference
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_setThreadQoS
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.ArkUIInteropTransaction
import androidx.compose.ui.interop.hasDelayedGeometry
import androidx.compose.ui.interop.isNotEmpty
import androidx.compose.ui.interop.performActions
import androidx.compose.ui.scene.ComposeSceneRender
import androidx.compose.ui.util.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.cinterop.toLong
import org.jetbrains.skia.Picture
import org.jetbrains.skiko.currentNanoTime
import platform.posix.pthread_self
import platform.posix.pthread_setname_np
import kotlin.concurrent.AtomicInt
import kotlin.coroutines.EmptyCoroutineContext

internal class SkiaParallelRenderDispatcher(
    private val controllerId: String,
    controllerIdentity: Int,
    private val prepareDraw: () -> Boolean,
    private val finishDraw: () -> Boolean,
    private val render: ComposeSceneRender,
) {
    private companion object {
        const val STATE_ACTIVE = 0
        const val STATE_CLOSING = 1
        const val STATE_FAILED = 2
        const val STATE_CLOSED = 3
        // These names are an external trace-analysis contract. Keep them stable.
        const val TRACE_RENDER = "Compose:parallel:render"
        const val TRACE_PREPARE_DRAW = "Compose:parallel:prepareDraw"
        const val TRACE_DRAW_PICTURE = "Compose:parallel:drawPicture"
        const val TRACE_FINISH_DRAW = "Compose:parallel:finishDraw"
        const val TRACE_DROP_PENDING = "Compose:parallel:dropPending"
        const val TRACE_ENQUEUE_FAILED = "Compose:parallel:enqueueFailed"
        const val TRACE_RENDER_FAILED = "Compose:parallel:renderFailed"
        const val TRACE_INTEROP_GATE_RELEASE = "Compose:parallel:interopGateRelease"
        const val TRACE_GATE_DEFERRED = "Compose:parallel:gateDeferred"
    }

    private inner class RenderFrame(
        val frameId: Long,
        val picture: Picture,
        val vsyncGate: CompletableDeferred<Unit>,
        interopTransaction: ArkUIInteropTransaction,
    ) {
        val gateInterop = mutableListOf<ArkUIInteropTransaction>()
        private val gateReady = AtomicInt(0)

        init {
            if (interopTransaction.isNotEmpty()) gateInterop += interopTransaction
        }

        fun markGateReady() {
            gateReady.value = 1
        }

        fun isGateReady(): Boolean = gateReady.value != 0

        fun close() {
            moveFrameInteropToFallback(this)
            cancelGate(vsyncGate, "frame_close")
            picture.close()
        }
    }

    private inner class PendingVsyncGate(
        val frame: RenderFrame,
    )

    private val ownerTag = "$controllerId@$controllerIdentity"
    private val renderThreadName =
        "CMPRender_${controllerId.removePrefix("Compose_").takeLast(5)}"
    private val inFlightFrames = AtomicInt(0)
    private val lifecycleState = AtomicInt(STATE_ACTIVE)
    private val bumpGenerationOnClose = AtomicInt(0)
    private val lifecycleLock = platformLockObject()
    private val interopLock = platformLockObject()
    private val fallbackInterop = mutableListOf<ArkUIInteropTransaction>()
    private var renderFrameId = 0L
    private var enqueueFailureActive = false
    private var renderDispatcher: kotlinx.coroutines.CloseableCoroutineDispatcher? = null
    private var renderScope: CoroutineScope? = null
    private var renderThreadJob: Job? = null
    private var renderChannel: Channel<RenderFrame>? = null
    private val pendingGate = AtomicReference<PendingVsyncGate?>(null)

    init {
        // Parallel mode requires the render thread to be the only owner of Skia GL resources.
        // Old serial drawing may have created DirectContext/Surface on the main thread.
        render.resetSurface()
    }

    fun draw(
        targetTimestamp: Long,
        retrieveInteropTransaction: () -> ArkUIInteropTransaction,
    ): Boolean {
        drainFallbackInterop()
        if (!ensureRenderScopeIfNeeded()) return false
        val frameId = currentTraceFrameId()
        val picture = render.recordPicture(targetTimestamp)
        val interopTransaction = retrieveInteropTransaction()
        val vsyncGate = CompletableDeferred<Unit>()
        val frame = RenderFrame(
            frameId = frameId,
            picture = picture,
            vsyncGate = vsyncGate,
            interopTransaction = interopTransaction,
        )

        var enqueued = false
        var droppedReason = "none"
        var droppedFrame: RenderFrame? = null
        synchronized(lifecycleLock) {
            val channel = renderChannel
            if (lifecycleState.value != STATE_ACTIVE || channel == null) {
                droppedReason = "dispatcher_closed"
                return@synchronized
            }
            registerGate(frame)
            inFlightFrames.addAndGet(1)
            var sent = channel.trySend(frame)
            if (sent.isFailure) {
                val old = channel.tryReceive()
                if (old.isSuccess) {
                    val oldFrame = old.getOrThrow()
                    droppedFrame = oldFrame
                    coalescePendingInterop(oldFrame, frame)
                    inFlightFrames.addAndGet(-1)
                }
                sent = channel.trySend(frame)
                if (sent.isFailure) {
                    val inFlight = inFlightFrames.addAndGet(-1)
                    droppedReason = "channel_full inFlight=$inFlight"
                    return@synchronized
                }
            }
            enqueued = true
        }
        droppedFrame?.let { oldFrame ->
            oldFrame.close()
            Trace.traceSync(TRACE_DROP_PENDING) {}
        }
        if (!enqueued) {
            frame.close()
            drainFallbackInterop()
            Trace.traceSync(TRACE_ENQUEUE_FAILED) {}
            if (!enqueueFailureActive) {
                enqueueFailureActive = true
                kLog.w(
                    "CMP.SkiaParallel.EnqueueFailed owner=$ownerTag " +
                        "frameId=$frameId reason=$droppedReason"
                )
            }
            return true
        }
        FrameRenderTimingHook.mainThreadRenderWorkFinished(frameId, currentNanoTime())
        if (enqueueFailureActive) {
            enqueueFailureActive = false
            kLog.d("CMP.SkiaParallel.EnqueueRecovered owner=$ownerTag frameId=$frameId")
        }
        return true
    }

    fun onVsync(): Boolean {
        drainFallbackInterop()
        val pending = pendingGate.get() ?: return true
        // Keep ArkUI geometry and the Compose buffer on the previous frame until replay finishes.
        if (!pending.frame.isGateReady()) {
            Trace.traceSync(TRACE_GATE_DEFERRED) {}
            return false
        }
        if (!pendingGate.compareAndSet(pending, null)) return false
        val gateInterop = takeFrameInterop(pending.frame)
        val releaseGate = {
            try {
                gateInterop.forEach { it.performActions() }
            } finally {
                pending.frame.vsyncGate.complete(Unit)
            }
        }
        if (gateInterop.any { it.hasDelayedGeometry() }) {
            Trace.traceSync(TRACE_INTEROP_GATE_RELEASE, releaseGate)
        } else {
            releaseGate()
        }
        return true
    }

    fun close(bumpGeneration: Boolean) {
        if (bumpGeneration) bumpGenerationOnClose.value = 1
        var channel: Channel<RenderFrame>? = null
        var job: Job? = null
        var scope: CoroutineScope? = null
        var dispatcher: kotlinx.coroutines.CloseableCoroutineDispatcher? = null
        synchronized(lifecycleLock) {
            lifecycleState.compareAndSet(STATE_ACTIVE, STATE_CLOSING)
            channel = renderChannel
            job = renderThreadJob
            scope = renderScope
            dispatcher = renderDispatcher
            renderChannel = null
            renderThreadJob = null
            renderScope = null
            renderDispatcher = null
        }
        cancelPendingGate("dispatcher_close")
        channel?.close()
        if (job != null) {
            runBlocking {
                job?.join()
            }
        }
        scope?.cancel()
        dispatcher?.close()
        drainFallbackInterop()
        inFlightFrames.value = 0
        enqueueFailureActive = false
        lifecycleState.value = STATE_CLOSED
    }

    private fun currentTraceFrameId(): Long {
        val vsyncId = Trace.globalVsyncId
        return if (vsyncId > 0L) vsyncId else ++renderFrameId
    }

    private fun registerGate(frame: RenderFrame) {
        val pending = PendingVsyncGate(frame)
        val previous = pendingGate.getAndSet(pending)
        if (previous != null &&
            previous.frame.vsyncGate !== frame.vsyncGate &&
            !previous.frame.vsyncGate.isCompleted
        ) {
            coalescePendingInterop(previous.frame, frame)
            previous.frame.vsyncGate.cancel(
                CancellationException("replaced_by_frame_${frame.frameId}")
            )
        }
    }

    private fun coalescePendingInterop(
        older: RenderFrame,
        newer: RenderFrame,
    ) {
        synchronized(interopLock) {
            if (older.gateInterop.isNotEmpty()) {
                newer.gateInterop.addAll(0, older.gateInterop)
                older.gateInterop.clear()
            }
        }
    }

    private fun takeFrameInterop(frame: RenderFrame): List<ArkUIInteropTransaction> =
        synchronized(interopLock) {
            frame.gateInterop.toList().also { frame.gateInterop.clear() }
        }

    private fun moveFrameInteropToFallback(frame: RenderFrame) {
        val moved = synchronized(interopLock) {
            if (frame.gateInterop.isEmpty()) {
                false
            } else {
                fallbackInterop.addAll(frame.gateInterop)
                frame.gateInterop.clear()
                true
            }
        }
        if (moved) {
            MainDispatcherFactory.getDispatcher().dispatch(
                EmptyCoroutineContext,
                Runnable(::drainFallbackInterop),
            )
        }
    }

    private fun drainFallbackInterop() {
        while (true) {
            val transactions = synchronized(interopLock) {
                if (fallbackInterop.isEmpty()) {
                    return
                }
                fallbackInterop.toList().also { fallbackInterop.clear() }
            }
            transactions.forEach { it.performActions() }
        }
    }

    private fun cancelGate(
        gate: CompletableDeferred<Unit>,
        reason: String,
    ) {
        val pending = pendingGate.get()
        if (pending?.frame?.vsyncGate === gate) {
            pendingGate.compareAndSet(pending, null)
        }
        if (!gate.isCompleted) {
            gate.cancel(CancellationException(reason))
        }
    }

    private fun cancelPendingGate(reason: String) {
        val pending = pendingGate.getAndSet(null) ?: return
        if (!pending.frame.vsyncGate.isCompleted) {
            pending.frame.vsyncGate.cancel(CancellationException(reason))
            kLog.d("CMP.SkiaParallel.Gate.CancelPending owner=$ownerTag reason=$reason")
        }
    }

    private suspend fun awaitVsyncGate(frame: RenderFrame): Boolean {
        return try {
            frame.vsyncGate.await()
            true
        } catch (_: CancellationException) {
            false
        }
    }

    private suspend fun renderFrameOnRenderThread(frame: RenderFrame) {
        var prepared = false
        var gateAcquired = false
        try {
            Trace.traceSync(TRACE_RENDER) {
                prepared = Trace.traceSync(TRACE_PREPARE_DRAW) {
                    prepareDraw()
                }
                if (prepared) {
                    // prepareDraw may recreate native EGL after a background/foreground cycle.
                    // Publish that recovery before renderPicture checks the Skia session gate.
                    OhosSkiaDirectContextRegistry.sessionFor(controllerId)
                        .markEglReadyFromParallelRenderThread()
                    Trace.traceSync(TRACE_DRAW_PICTURE) {
                        render.renderPicture(frame.picture)
                    }
                }
            }
            if (!prepared) return

            // Replay into the EGL back buffer first; the next VSync only gates property updates and swap.
            frame.markGateReady()
            gateAcquired = awaitVsyncGate(frame)
            if (gateAcquired) {
                Trace.traceSync(TRACE_FINISH_DRAW) {
                    if (finishDraw()) {
                        FrameRenderTimingHook.renderFinished(frame.frameId, currentNanoTime())
                    }
                }
            }
        } finally {
            inFlightFrames.addAndGet(-1)
            frame.close()
        }
    }

    private fun failDispatcher(
        channel: Channel<RenderFrame>,
        frameId: Long,
        throwable: Throwable,
    ) {
        bumpGenerationOnClose.value = 1
        while (true) {
            val current = lifecycleState.value
            if (current == STATE_FAILED || current == STATE_CLOSED) return
            if (lifecycleState.compareAndSet(current, STATE_FAILED)) break
        }
        cancelPendingGate("render_failure")
        channel.close(throwable)
        kLog.e(
            "CMP.SkiaParallel.RenderFailed owner=$ownerTag frameId=$frameId " +
                "error=${throwable.message ?: throwable::class.simpleName}"
        )
        Trace.traceSync(TRACE_RENDER_FAILED) {}
    }

    private fun drainQueuedFrames(channel: Channel<RenderFrame>) {
        while (true) {
            val frame = channel.tryReceive().getOrNull() ?: return
            inFlightFrames.addAndGet(-1)
            runCatching { frame.close() }.onFailure {
                kLog.e(
                    "CMP.SkiaParallel.DrainFrameFailed owner=$ownerTag frameId=${frame.frameId} " +
                        "error=${it.message ?: it::class.simpleName}"
                )
            }
        }
    }

    private fun scheduleFailedResourceCleanup() {
        var job: Job? = null
        var scope: CoroutineScope? = null
        var dispatcher: kotlinx.coroutines.CloseableCoroutineDispatcher? = null
        synchronized(lifecycleLock) {
            if (lifecycleState.value != STATE_FAILED) return
            job = renderThreadJob
            scope = renderScope
            dispatcher = renderDispatcher
            renderChannel = null
            renderThreadJob = null
            renderScope = null
            renderDispatcher = null
        }
        if (job == null && scope == null && dispatcher == null) return
        CoroutineScope(MainDispatcherFactory.getDispatcher() + SupervisorJob()).launch {
            job?.join()
            scope?.cancel()
            dispatcher?.close()
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun ensureRenderScopeIfNeeded(): Boolean = synchronized(lifecycleLock) {
        if (lifecycleState.value != STATE_ACTIVE) return@synchronized false
        if (renderScope != null) {
            return@synchronized true
        }
        val dispatcher = newSingleThreadContext(renderThreadName)
        renderDispatcher = dispatcher
        val scope = CoroutineScope(dispatcher)
        renderScope = scope
        val channel = Channel<RenderFrame>(capacity = 1)
        renderChannel = channel
        renderThreadJob = scope.launch {
            val threadId = pthread_self().toLong()
            val setNameResult = pthread_setname_np(pthread_self(), renderThreadName)
            val qosLevel = 5
            val qosResult = androidx_compose_ui_arkui_utils_setThreadQoS(qosLevel)
            val enterMessage =
                "CMP.SkiaParallel.RenderThread.Enter owner=$ownerTag " +
                    "threadId=$threadId threadName=$renderThreadName setNameResult=$setNameResult " +
                    "qosLevel=$qosLevel qosResult=$qosResult"
            if (setNameResult == 0 && qosResult == 0) {
                kLog.d(enterMessage)
            } else {
                kLog.w(enterMessage)
            }
            try {
                while (true) {
                    val frame = channel.receiveCatching().getOrNull() ?: break
                    try {
                        renderFrameOnRenderThread(frame)
                    } catch (cancellation: CancellationException) {
                        if (lifecycleState.value == STATE_ACTIVE) {
                            failDispatcher(channel, frame.frameId, cancellation)
                            break
                        }
                        throw cancellation
                    } catch (throwable: Throwable) {
                        failDispatcher(channel, frame.frameId, throwable)
                        break
                    }
                }
            } finally {
                drainQueuedFrames(channel)
                val failed = lifecycleState.value == STATE_FAILED
                val bumpGeneration = bumpGenerationOnClose.value != 0 || failed
                runCatching {
                    render.releaseGpuResourcesOnOwnerThread(bumpGeneration)
                }.onFailure {
                    kLog.e(
                        "CMP.SkiaParallel.GpuCleanupFailed owner=$ownerTag " +
                            "error=${it.message ?: it::class.simpleName}"
                    )
                }
                if (failed) scheduleFailedResourceCleanup()
                lifecycleState.value = STATE_CLOSED
                kLog.d("CMP.SkiaParallel.RenderThread.Exit owner=$ownerTag")
            }
        }
        true
    }
}
