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

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.internal.getCurrentThreadId
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKStringFromUtf8
import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.NAPI_AUTO_LENGTH
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_acquire_threadsafe_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_add_finalizer
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_threadsafe_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_callback
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_callback_info
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_array_with_length
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_double
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_int32
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_int64
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_object
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_reference
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_string_utf8
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_create_threadsafe_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_delete_reference
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_array_length
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_arraybuffer_info
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_boolean
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_cb_info
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_element
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_global
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_named_property
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_null
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_property
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_property_names
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_reference_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_typedarray_info
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_undefined
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_value_bool
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_value_double
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_value_int32
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_value_int64
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_value_string_utf8
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_is_array
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_is_arraybuffer
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_is_typedarray
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_new_instance
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_refVar
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_set_element
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_set_property
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_status
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_strict_equals
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_functionVar
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_function_call_js
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_function_call_mode
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_typeof
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valueVar
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_wrap
import platform.posix.int32_tVar
import platform.posix.int64_tVar
import platform.posix.size_tVar
import platform.posix.u_int32_tVar

object JsEnv {

    private var globalNApiEnv: napi_env? = null

    private var localeProviderRef: napi_ref? = null

    /** Thread that first called [init]; NAPI locale/string calls must run here or use fallbacks. */
    @Volatile private var napiOwnerThreadId: Long = -1L

    internal fun getEnv(): napi_env? = globalNApiEnv

    fun init(env: napi_env) {
        val currentThreadId = getCurrentThreadId()
        if (globalNApiEnv != env) {
            kLog.d("JsEnv::init updated env: $env")
            localeProviderRef?.let { deleteReference(it) }
            localeProviderRef = null
            globalNApiEnv = env
            napiOwnerThreadId = currentThreadId
        } else if (napiOwnerThreadId == -1L) {
            napiOwnerThreadId = currentThreadId
        }
    }

    internal fun isOnNapiOwnerThread(): Boolean =
        napiOwnerThreadId != -1L && getCurrentThreadId() == napiOwnerThreadId

    private fun allowNapiCall(): Boolean = isOnNapiOwnerThread()

    /**
     * Register the Locale and string provider object from ETS (ArkTS). Called by ETS after init()
     * so that OhosNapiTextPlatformProvider can call provider functions without using globalThis.
     */
    fun registerLocaleAndStringProvider(provider: napi_value?) {
        localeProviderRef?.let { deleteReference(it) }
        localeProviderRef = null
        provider ?: return
        localeProviderRef = createReference(provider)
    }

    /** Get the registered locale/string provider object, or null if not yet registered. */
    fun getLocaleProvider(): napi_value? {
        if (!isOnNapiOwnerThread()) return null
        return localeProviderRef?.let { getReferenceValue(it) }
    }

    fun env(): napi_env =
        globalNApiEnv ?: error("napi_env is not initialized. Call JsEnv.init(env) first.")

    private fun checkStatus(status: napi_status, context: String = ""): Boolean {
        if (status != napi_ok) {
            kLog.d("napi failed: $status" + (if (context.isNotEmpty()) " in $context" else ""))
            return false
        }
        return true
    }

    fun getElement(`object`: napi_value?, index: Int): napi_value? {
        `object` ?: return null

        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_element(env(), `object`, index.toUInt(), result.ptr), "getElement")
            result.value
        }
    }

    fun setElement(`object`: napi_value?, index: Int, value: napi_value?) {
        `object` ?: return

        checkStatus(napi_set_element(env(), `object`, index.toUInt(), value), "setElement")
    }

    fun getArrayLength(array: napi_value?): Int {
        array ?: return 0

        return memScoped {
            val result = alloc<u_int32_tVar>()
            checkStatus(napi_get_array_length(env(), array, result.ptr), "getArrayLength")
            result.value.toInt()
        }
    }

    fun getAllPropertyNames(`object`: napi_value?): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_property_names(env(), `object`, result.ptr), "getAllPropertyNames")
            result.value
        }
    }

    fun strictEquals(trgObject: napi_value?, srcObject: napi_value?): Boolean {
        return memScoped {
            val result = alloc<BooleanVar>()
            checkStatus(napi_strict_equals(env(), trgObject, srcObject, result.ptr), "strictEquals")
            result.value
        }
    }

    fun getProperty(`object`: napi_value?, key: napi_value?): napi_value? {
        `object` ?: return null
        key ?: return null

        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_property(env(), `object`, key, result.ptr), "getProperty")
            result.value
        }
    }

    fun setProperty(`object`: napi_value?, key: napi_value?, value: napi_value?) {
        `object` ?: return
        key ?: return
        checkStatus(napi_set_property(env(), `object`, key, value ?: getNull()), "setProperty")
    }

    fun getNamedProperty(`object`: napi_value?, str: String): napi_value? {
        `object` ?: return null
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(
                napi_get_named_property(env(), `object`, str, result.ptr),
                "getNamedProperty($str)",
            )
            result.value
        }
    }

    fun createObject(): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_create_object(env(), result.ptr), "createObject")
            result.value
        }
    }

    fun getReferenceValue(ref: napi_ref?): napi_value? {
        ref ?: return null
        if (!isOnNapiOwnerThread()) {
            kLog.d("JsEnv::getReferenceValue: skipped on non-NAPI-owner thread")
            return null
        }

        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_reference_value(env(), ref, result.ptr), "getReferenceValue")
            result.value
        }
    }

    fun createReference(value: napi_value?): napi_ref? {
        return memScoped {
            val ref = alloc<napi_refVar>()
            checkStatus(napi_create_reference(env(), value, 1U, ref.ptr), "createReference")
            ref.value
        }
    }

    fun deleteReference(ref: napi_ref?) {
        ref ?: return

        checkStatus(napi_delete_reference(env(), ref), "deleteReference")
    }

    fun createFunction(name: String?, cb: napi_callback?, data: COpaquePointer?): napi_value? {
        memScoped {
            val func = alloc<napi_valueVar>()
            checkStatus(
                napi_create_function(env(), name, NAPI_AUTO_LENGTH, cb, data, func.ptr),
                "createFunction($name)",
            )
            return func.value
        }
    }

    /** Keeps callback data alive until the JavaScript function itself becomes unreachable. */
    fun addStableRefFinalizer(value: napi_value?, valueRef: StableRef<*>): Boolean {
        value ?: return false
        return checkStatus(
            napi_add_finalizer(
                env(),
                value,
                valueRef.asCPointer(),
                staticCFunction { _: napi_env?, data: COpaquePointer?, _: COpaquePointer? ->
                    data?.asStableRef<Any>()?.dispose()
                    Unit
                },
                null,
                null,
            ),
            "addStableRefFinalizer",
        )
    }

    /**
     * Keeps an [IdempotentStableRef] alive until the JavaScript value becomes unreachable,
     * releasing it idempotently even if Kotlin already called [IdempotentStableRef.releaseOnce].
     */
    fun addIdempotentStableRefFinalizer(value: napi_value?, ref: IdempotentStableRef<*>): Boolean {
        value ?: return false
        val holderRef = StableRef.create(ref)
        val ok = checkStatus(
            napi_add_finalizer(
                env(),
                value,
                holderRef.asCPointer(),
                staticCFunction { _: napi_env?, data: COpaquePointer?, _: COpaquePointer? ->
                    if (data == null) return@staticCFunction
                    val stable = data.asStableRef<IdempotentStableRef<*>>()
                    try {
                        stable.get().releaseOnce()
                    } finally {
                        stable.dispose()
                    }
                },
                null,
                null,
            ),
            "addIdempotentStableRefFinalizer",
        )
        if (!ok) {
            holderRef.dispose()
        }
        return ok
    }

    /**
     * Finalizer for [JsFunction] call handles: idempotent [releaseJsFunctionCallHandle] so Kotlin
     * `dispose()` and deferred JS GC cannot double-free the StableRef.
     */
    fun addCallHandleFinalizer(value: napi_value?, handlePtr: COpaquePointer?): Boolean {
        value ?: return false
        handlePtr ?: return false
        return checkStatus(
            napi_add_finalizer(
                env(),
                value,
                handlePtr,
                staticCFunction { _: napi_env?, data: COpaquePointer?, _: COpaquePointer? ->
                    releaseJsFunctionCallHandle(data)
                    Unit
                },
                null,
                null,
            ),
            "addCallHandleFinalizer",
        )
    }

    fun newInstance(constructor: napi_value?, vararg args: napi_value?): napi_value? {
        constructor ?: return null
        return memScoped {
            val result = alloc<napi_valueVar>()
            val ok =
                checkStatus(
                    napi_new_instance(
                        env(),
                        constructor,
                        args.size.toULong(),
                        cValuesOf(*args),
                        result.ptr,
                    ),
                    "newInstance",
                )
            if (ok) result.value else null
        }
    }

    fun callFunction(
        receiver: napi_value?,
        func: napi_value?,
        vararg args: napi_value?,
    ): napi_value? {
        func ?: return null
        if (!allowNapiCall()) return null

        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(
                napi_call_function(
                    env(),
                    receiver,
                    func,
                    args.size.toULong(),
                    cValuesOf(*args),
                    result.ptr,
                ),
                "callFunction",
            )
            result.value
        }
    }

    fun createStringUtf8(str: String): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(
                napi_create_string_utf8(env(), str, NAPI_AUTO_LENGTH, result.ptr),
                "createStringUtf8",
            )
            result.value
        }
    }

    fun createDouble(value: Double): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_create_double(env(), value, result.ptr), "createDouble")
            result.value
        }
    }

    fun createFloat(value: Float): napi_value? = createDouble(value.toDouble())

    fun createObjectWithWrap(value: Any): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            val created =
                checkStatus(napi_create_object(env(), result.ptr), "createObjectWithWrap")
            if (!created) return@memScoped null
            val valueRef = StableRef.create(value)
            val wrapped = checkStatus(
                napi_wrap(
                    env(),
                    result.value,
                    valueRef.asCPointer(),
                    staticCFunction { _: napi_env?, data: COpaquePointer?, _: COpaquePointer? ->
                        if (data == null) return@staticCFunction
                        data.asStableRef<Any>().dispose()
                    },
                    null,
                    null,
                ),
                "napi_wrap",
            )
            if (!wrapped) {
                valueRef.dispose()
                return@memScoped null
            }
            result.value
        }
    }

    fun getBoolean(value: Boolean): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_boolean(env(), value, result.ptr), "getBoolean")
            result.value
        }
    }

    fun createInt32(value: Int): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_create_int32(env(), value, result.ptr), "createInt32")
            result.value
        }
    }

    fun createInt64(value: Long): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_create_int64(env(), value, result.ptr), "createInt64")
            result.value
        }
    }

    fun getValueInt32(value: napi_value?): Int? {
        value ?: return null

        return memScoped {
            val result = alloc<int32_tVar>()
            if (checkStatus(napi_get_value_int32(env(), value, result.ptr), "getValueInt32")) {
                result.value
            } else {
                null
            }
        }
    }

    fun getValueInt32(value: napi_value?, default: Int): Int {
        value ?: return default
        return memScoped {
            val result = alloc<int32_tVar>()
            if (checkStatus(napi_get_value_int32(env(), value, result.ptr), "getValueInt32")) {
                result.value
            } else {
                default
            }
        }
    }

    fun getValueInt64(value: napi_value?): Long? {
        value ?: return null

        return memScoped {
            val result = alloc<int64_tVar>()
            if (checkStatus(napi_get_value_int64(env(), value, result.ptr), "getValueInt64")) {
                result.value
            } else {
                null
            }
        }
    }

    fun getValueInt64(value: napi_value?, default: Long): Long {
        value ?: return default
        return memScoped {
            val result = alloc<int64_tVar>()
            if (checkStatus(napi_get_value_int64(env(), value, result.ptr), "getValueInt64")) {
                result.value
            } else {
                default
            }
        }
    }

    fun getValueDouble(value: napi_value?): Double? {
        value ?: return null

        return memScoped {
            val result = alloc<DoubleVar>()
            if (checkStatus(napi_get_value_double(env(), value, result.ptr), "getValueDouble")) {
                result.value
            } else {
                null
            }
        }
    }

    fun getValueFloat(value: napi_value?): Float? = getValueDouble(value)?.toFloat()

    fun getValueStringUtf8(value: napi_value?): String? {
        value ?: return null

        return memScoped {
            val size = alloc<size_tVar>()
            if (
                !checkStatus(
                    napi_get_value_string_utf8(env(), value, null, 0U, size.ptr),
                    "getValueStringUtf8(size)",
                )
            ) {
                return null
            }

            val buf = allocArray<ByteVar>(size.value.toInt() + 1)
            if (
                checkStatus(
                    napi_get_value_string_utf8(
                        env(),
                        value,
                        buf.getPointer(this),
                        size.value + 1u,
                        size.ptr,
                    ),
                    "getValueStringUtf8(content)",
                )
            ) {
                buf.toKStringFromUtf8()
            } else {
                null
            }
        }
    }

    fun getValueBool(value: napi_value?): Boolean? {
        value ?: return null

        return memScoped {
            val result = alloc<BooleanVar>()
            if (checkStatus(napi_get_value_bool(env(), value, result.ptr), "getValueBool")) {
                result.value
            } else {
                null
            }
        }
    }

    fun getUndefined(): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_undefined(env(), result.ptr), "getUndefined")
            result.value
        }
    }

    fun isUndefined(value: napi_value?): Boolean = getType(value) == napi_valuetype.napi_undefined

    fun isArray(value: napi_value?): Boolean {
        value ?: return false
        return memScoped {
            val result = alloc<BooleanVar>()
            if (checkStatus(napi_is_array(env(), value, result.ptr), "isArray")) {
                result.value
            } else {
                false
            }
        }
    }

    fun isArrayBuffer(value: napi_value?): Boolean {
        value ?: return false
        return memScoped {
            val result = alloc<BooleanVar>()
            if (checkStatus(napi_is_arraybuffer(env(), value, result.ptr), "isArrayBuffer")) {
                result.value
            } else {
                false
            }
        }
    }

    fun isTypedArray(value: napi_value?): Boolean {
        value ?: return false
        return memScoped {
            val result = alloc<BooleanVar>()
            if (checkStatus(napi_is_typedarray(env(), value, result.ptr), "isTypedArray")) {
                result.value
            } else {
                false
            }
        }
    }

    fun getArrayBufferData(value: napi_value?): ByteArray? {
        value ?: return null
        return memScoped {
            if (isArrayBuffer(value)) {
                val data = alloc<COpaquePointerVar>()
                val length = alloc<size_tVar>()
                if (
                    checkStatus(
                        napi_get_arraybuffer_info(env(), value, data.ptr, length.ptr),
                        "getArrayBufferData",
                    )
                ) {
                    val len = length.value.toInt()
                    val bytes = ByteArray(len)
                    if (len > 0) {
                        val ptr = data.value?.reinterpret<ByteVar>()
                        for (i in 0 until len) {
                            bytes[i] = ptr!![i]
                        }
                    }
                    bytes
                } else {
                    null
                }
            } else if (isTypedArray(value)) {
                val data = alloc<COpaquePointerVar>()
                val length = alloc<size_tVar>()
                // napi_get_typedarray_info(env, value, type, length, data, arraybuffer,
                // byte_offset)
                if (
                    checkStatus(
                        napi_get_typedarray_info(
                            env(),
                            value,
                            null,
                            length.ptr,
                            data.ptr,
                            null,
                            null,
                        ),
                        "getTypedArrayData",
                    )
                ) {
                    // For image data, we expect Uint8Array where length == byte length
                    val len = length.value.toInt()
                    val bytes = ByteArray(len)
                    if (len > 0) {
                        val ptr = data.value?.reinterpret<ByteVar>()
                        for (i in 0 until len) {
                            bytes[i] = ptr!![i]
                        }
                    }
                    bytes
                } else {
                    null
                }
            } else {
                null
            }
        }
    }

    fun isNumber(value: napi_value?): Boolean = getType(value) == napi_valuetype.napi_number

    private fun getNull(): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_null(env(), result.ptr), "getNull")
            result.value
        }
    }

    fun getType(value: napi_value?): napi_valuetype? {
        value ?: return null
        return memScoped {
            val result = alloc<napi_valuetype.Var>()
            if (checkStatus(napi_typeof(env(), value, result.ptr), "getType")) {
                result.value
            } else {
                null
            }
        }
    }

    fun getCbInfo(callbackInfo: napi_callback_info?): JsCallContext {
        return memScoped {
            val argc = alloc<size_tVar>()
            checkStatus(
                napi_get_cb_info(env(), callbackInfo, argc.ptr, null, null, null),
                "getCbInfo(argc)",
            )

            val length = argc.value.toInt()
            val args = allocArray<napi_valueVar>(length)
            val jsThis = alloc<napi_valueVar>()
            val data = alloc<COpaquePointerVar>()

            checkStatus(
                napi_get_cb_info(
                    env(),
                    callbackInfo,
                    argc.ptr,
                    args.getPointer(this),
                    jsThis.ptr,
                    data.ptr,
                ),
                "getCbInfo(full)",
            )

            val arguments = ArrayList<napi_value?>()
            for (i in 0..<length) {
                arguments.add(args[i])
            }
            JsCallContext(jsThis.value, arguments, data.value)
        }
    }

    fun getGlobal(): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(napi_get_global(env(), result.ptr), "getGlobal")
            result.value
        }
    }

    fun createThreadsafeFunction(
        workName: String,
        callback: napi_threadsafe_function_call_js?,
    ): napi_threadsafe_function? {
        return memScoped {
            val jsWorkName = createStringUtf8(workName)
            val result = alloc<napi_threadsafe_functionVar>()
            napi_create_threadsafe_function(
                env(),
                0.nApiValue(),
                null,
                jsWorkName?.getPointer(this),
                0UL,
                1UL,
                null,
                null,
                null,
                callback,
                result.ptr,
            )
            result.value
        }
    }

    fun callThreadsafeFunction(function: napi_threadsafe_function?, data: COpaquePointer?) {
        napi_acquire_threadsafe_function(function)
        napi_call_threadsafe_function(
            function,
            data,
            napi_threadsafe_function_call_mode.napi_tsfn_nonblocking,
        )
    }

    fun stringify(value: napi_value?): String? {
        val global = JsEnv.getGlobal()
        val json = JsEnv.getProperty(global, JsEnv.createStringUtf8("JSON"))
        val stringifyFunc = JsEnv.getProperty(json, JsEnv.createStringUtf8("stringify"))
        val result = JsEnv.callFunction(json, stringifyFunc, value)
        return JsEnv.getValueStringUtf8(result)
    }

    fun printValue(value: napi_value?, key: String? = "") {
        val type = getType(value)
        when (type) {
            napi_valuetype.napi_undefined -> kLog.d("JsEnv::printValue: $key is undefined")
            napi_valuetype.napi_null -> kLog.d("JsEnv::printValue: $key is null")
            napi_valuetype.napi_symbol -> kLog.d("JsEnv::printValue: $key is symbol")
            napi_valuetype.napi_object -> kLog.d("JsEnv::printValue: $key is object")
            napi_valuetype.napi_function -> kLog.d("JsEnv::printValue: $key is function")
            napi_valuetype.napi_number -> kLog.d("JsEnv::printValue: $key is number")
            napi_valuetype.napi_string -> kLog.d("JsEnv::printValue: $key is string")
            napi_valuetype.napi_boolean -> kLog.d("JsEnv::printValue: $key is boolean")
            napi_valuetype.napi_bigint -> kLog.d("JsEnv::printValue: $key is bigint")
            napi_valuetype.napi_external -> kLog.d("JsEnv::printValue: $key is external")
            null -> kLog.d("JsEnv::printValue: $key is null")
            else -> {}
        }
    }

    fun createArray(length: Int): napi_value? {
        return memScoped {
            val result = alloc<napi_valueVar>()
            checkStatus(
                napi_create_array_with_length(env(), length.toULong(), result.ptr),
                "createArray",
            )
            result.value
        }
    }
}
