/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.napi

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.staticCFunction
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_callback_info
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

private class JsFunctionTarget<Receiver : Any, R>(
    val receiver: Receiver?,
    val block: Receiver?.(JsCallContext) -> R,
)

private class JsFunctionCall<Receiver : Any, R>(
    receiver: Receiver? = null,
    block: Receiver?.(JsCallContext) -> R,
    private val name: String?,
) {
    private val target = atomic<JsFunctionTarget<Receiver, R>?>(JsFunctionTarget(receiver, block))
    private val lateCallLogged = atomic(false)

    operator fun invoke(context: JsCallContext): napi_value? {
        val current = target.value
        if (current == null) {
            if (lateCallLogged.compareAndSet(expect = false, update = true)) {
                println(
                    "ComposeOHOS JsFunction ignored callback after dispose name=${name ?: "<anonymous>"}"
                )
            }
            return JsEnv.getUndefined()
        }
        return current.block.invoke(current.receiver, context).nApiValue()
    }

    fun clearTarget() {
        target.value = null
    }
}

/**
 * Owns the [StableRef] root for a [JsFunctionCall]. Kotlin [JsFunction.dispose] and the JS napi
 * finalizer both go through [releaseJsFunctionCallHandle] so the root is dropped **idempotently**
 * without UAF. Previously dispose() only deleted the napi reference and left StableRef to the JS
 * finalizer — delayed/missed JS GC left kn_root_s climbing.
 */
@OptIn(ExperimentalForeignApi::class)
private class JsFunctionCallHandle<Receiver : Any, R>(val call: JsFunctionCall<Receiver, R>) {
    fun invoke(context: JsCallContext): napi_value? = call(context)

    fun clearCall() {
        call.clearTarget()
    }
}

@OptIn(ExperimentalForeignApi::class)
private object JsFunctionCallHandleRegistry {
    private val lock = platformLockObject()
    private val live = HashMap<COpaquePointer, StableRef<JsFunctionCallHandle<*, *>>>()

    fun register(handle: JsFunctionCallHandle<*, *>): COpaquePointer {
        val stableRef = StableRef.create(handle)
        val ptr = stableRef.asCPointer()
        synchronized(lock) { live[ptr] = stableRef }
        return ptr
    }

    fun get(ptr: COpaquePointer?): JsFunctionCallHandle<*, *>? {
        ptr ?: return null
        return synchronized(lock) { live[ptr]?.get() }
    }

    fun release(ptr: COpaquePointer?) {
        ptr ?: return
        val stableRef = synchronized(lock) { live.remove(ptr) } ?: return
        stableRef.get().clearCall()
        stableRef.dispose()
    }
}

/** Idempotent StableRef drop for [JsEnv.addCallHandleFinalizer] and [JsFunction.dispose]. */
@OptIn(ExperimentalForeignApi::class)
internal fun releaseJsFunctionCallHandle(ptr: COpaquePointer?) {
    JsFunctionCallHandleRegistry.release(ptr)
}

@OptIn(ExperimentalForeignApi::class)
class JsFunction<Receiver : Any, R>(
    receiver: Receiver? = null,
    name: String? = null,
    block: Receiver?.(JsCallContext) -> R,
) {
    private val disposed = atomic(false)
    private val call = JsFunctionCall(receiver, block, name)
    private val handlePtr = JsFunctionCallHandleRegistry.register(JsFunctionCallHandle(call))

    private val jsValueRef =
        JsEnv.createFunction(
                name,
                staticCFunction { _: napi_env?, callbackInfo: napi_callback_info? ->
                    val context = JsCallContext(callbackInfo)
                    JsFunctionCallHandleRegistry.get(context.data)?.invoke(context)
                        ?: JsEnv.getUndefined()
                },
                handlePtr,
            )
            .also { fn ->
                if (!JsEnv.addCallHandleFinalizer(fn, handlePtr)) {
                    println(
                        "ComposeOHOS JsFunction failed to attach finalizer name=${name ?: "<anonymous>"}"
                    )
                }
            }
            .let(JsEnv::createReference)

    val jsValue
        get() = if (disposed.value) null else JsEnv.getReferenceValue(jsValueRef)

    fun dispose() {
        if (!disposed.compareAndSet(expect = false, update = true)) return
        // Drop StableRef now (kn_root_s); JS finalizer is idempotent if it runs later.
        releaseJsFunctionCallHandle(handlePtr)
        JsEnv.deleteReference(jsValueRef)
    }
}

inline fun <Receiver : Any, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.() -> R,
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) { block() }
}

inline fun <Receiver : Any, reified P, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P?) -> R,
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) { block(it.arguments[0].asTypeOf<P>()) }
}

inline fun <Receiver : Any, reified P0, reified P1, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?) -> R,
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(it.arguments[0].asTypeOf<P0>(), it.arguments[1].asTypeOf<P1>())
    }
}

inline fun <Receiver : Any, reified P0, reified P1, reified P2, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?, P2?) -> R,
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(
            it.arguments[0].asTypeOf<P0>(),
            it.arguments[1].asTypeOf<P1>(),
            it.arguments[2].asTypeOf<P2>(),
        )
    }
}

inline fun <Receiver : Any, reified P0, reified P1, reified P2, reified P3, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?, P2?, P3?) -> R,
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(
            it.arguments[0].asTypeOf<P0>(),
            it.arguments[1].asTypeOf<P1>(),
            it.arguments[2].asTypeOf<P2>(),
            it.arguments[3].asTypeOf<P3>(),
        )
    }
}
