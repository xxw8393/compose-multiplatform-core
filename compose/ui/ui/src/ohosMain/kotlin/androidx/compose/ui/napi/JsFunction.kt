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

import kotlinx.atomicfu.atomic
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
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
                println("ComposeOHOS JsFunction ignored callback after dispose name=${name ?: "<anonymous>"}")
            }
            return JsEnv.getUndefined()
        }
        return current.block.invoke(current.receiver, context).nApiValue()
    }

    fun dispose() {
        target.value = null
    }
}

class JsFunction<Receiver : Any, R>(
    receiver: Receiver? = null,
    name: String? = null,
    block: Receiver?.(JsCallContext) -> R
) {
    private val disposed = atomic(false)
    private val call = JsFunctionCall(receiver, block, name)
    private val callRef = StableRef.create(call)

    private val jsValueRef = JsEnv.createFunction(
        name, staticCFunction { _: napi_env?, callbackInfo: napi_callback_info? ->
            val context = JsCallContext(callbackInfo)
            val call = context.data?.asStableRef<JsFunctionCall<*, *>>()
                ?.get() as JsFunctionCall<Receiver, R>
            call(context)
        }, callRef.asCPointer()
    ).also {
        if (!JsEnv.addStableRefFinalizer(it, callRef)) {
            println("ComposeOHOS JsFunction failed to attach finalizer name=${name ?: "<anonymous>"}")
        }
    }.let(JsEnv::createReference)

    val jsValue get() = if (disposed.value) null else JsEnv.getReferenceValue(jsValueRef)

    fun dispose() {
        if (!disposed.compareAndSet(expect = false, update = true)) return
        call.dispose()
        JsEnv.deleteReference(jsValueRef)
    }
}

inline fun <Receiver : Any, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.() -> R
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block()
    }
}

inline fun <Receiver : Any, reified P, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P?) -> R
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(it.arguments[0].asTypeOf<P>())
    }
}

inline fun <Receiver : Any, reified P0, reified P1, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?) -> R
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(
            it.arguments[0].asTypeOf<P0>(),
            it.arguments[1].asTypeOf<P1>()
        )
    }
}

inline fun <Receiver : Any, reified P0, reified P1, reified P2, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?, P2?) -> R
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(
            it.arguments[0].asTypeOf<P0>(),
            it.arguments[1].asTypeOf<P1>(),
            it.arguments[2].asTypeOf<P2>()
        )
    }
}

inline fun <Receiver : Any, reified P0, reified P1, reified P2, reified P3, R> jsFunction(
    receiver: Receiver? = null,
    name: String? = null,
    crossinline block: Receiver?.(P0?, P1?, P2?, P3?) -> R
): JsFunction<Receiver, R> {
    return JsFunction(receiver, name) {
        block(
            it.arguments[0].asTypeOf<P0>(),
            it.arguments[1].asTypeOf<P1>(),
            it.arguments[2].asTypeOf<P2>(),
            it.arguments[3].asTypeOf<P3>()
        )
    }
}
