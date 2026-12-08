/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

#include <dlfcn.h>
#include <hilog/log.h>

#include "libkn_api.h"
#include "napi/native_api.h"

// ---- Compose UI ArkUI init ----
extern "C" void androidx_compose_ui_arkui_utils_init(napi_env env, napi_value exports);

// ---- All test functions declared in libkn_api.h ----
// InAppTestArkUIViewController, OHOS_ComputationTest_*, OHOS_InAppTestResult_*,
// OHOS_RenderingVisualTest_*

static napi_value InAppTestWrapper(napi_env env, napi_callback_info info) {
    void* result = InAppTestArkUIViewController(reinterpret_cast<void*>(env));
    if (result == nullptr) {
        napi_value undefined;
        napi_get_undefined(env, &undefined);
        return undefined;
    }
    return reinterpret_cast<napi_value>(result);
}

static napi_value LtpoDemoWrapper(napi_env env, napi_callback_info info) {
    return reinterpret_cast<napi_value>(LtpoDemoArkUIViewController(reinterpret_cast<void*>(env)));
}

static napi_value GetComputationTestCount(napi_env env, napi_callback_info info) {
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(OHOS_ComputationTest_getCount()), &result);
    return result;
}

static napi_value GetComputationTestName(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* namePtr = OHOS_ComputationTest_getName(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(namePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetComputationTestSuite(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* suitePtr = OHOS_ComputationTest_getSuite(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(suitePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value RunComputationTest(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    libkn_KInt passed = OHOS_ComputationTest_run(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(passed), &result);
    return result;
}

static napi_value GetComputationTestError(napi_env env, napi_callback_info info) {
    void* errorPtr = OHOS_ComputationTest_getError();
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(errorPtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

// ---- In-app test result exports ----

static napi_value GetInAppTestResultCount(napi_env env, napi_callback_info info) {
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(OHOS_InAppTestResult_getCount()), &result);
    return result;
}

static napi_value GetInAppTestResultName(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* namePtr = OHOS_InAppTestResult_getName(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(namePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetInAppTestResultPassed(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    libkn_KInt passed = OHOS_InAppTestResult_getPassed(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(passed), &result);
    return result;
}

static napi_value RecordInAppTestResult(napi_env env, napi_callback_info info) {
    size_t argc = 2;
    napi_value args[2];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    size_t nameLength = 0;
    napi_get_value_string_utf8(env, args[0], nullptr, 0, &nameLength);
    char* nameBuffer = new char[nameLength + 1];
    napi_get_value_string_utf8(env, args[0], nameBuffer, nameLength + 1, &nameLength);

    bool passed = false;
    napi_get_value_bool(env, args[1], &passed);

    OHOS_InAppTestResult_record(nameBuffer, passed ? 1 : 0);
    delete[] nameBuffer;

    napi_value undefined;
    napi_get_undefined(env, &undefined);
    return undefined;
}

static napi_value GetRenderBackendId(napi_env env, napi_callback_info info) {
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(OHOS_RenderBackend_getId()), &result);
    return result;
}

static napi_value GetRenderBackendName(napi_env env, napi_callback_info info) {
    void* namePtr = OHOS_RenderBackend_getName();
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(namePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

// ---- Rendering visual test descriptor exports ----

static napi_value GetRenderingVisualTestCount(napi_env env, napi_callback_info info) {
    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_getCount()), &result);
    return result;
}

static napi_value GetRenderingVisualTestId(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* valuePtr = OHOS_RenderingVisualTest_getId(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(valuePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetRenderingVisualTestSuite(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* valuePtr = OHOS_RenderingVisualTest_getSuite(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(valuePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetRenderingVisualTestTitle(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* valuePtr = OHOS_RenderingVisualTest_getTitle(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(valuePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetRenderingVisualTestProfile(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* valuePtr = OHOS_RenderingVisualTest_getProfile(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(valuePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static napi_value GetRenderingVisualTestKind(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    void* valuePtr = OHOS_RenderingVisualTest_getKind(static_cast<libkn_KInt>(index));
    napi_value result;
    napi_create_string_utf8(env, static_cast<const char*>(valuePtr), NAPI_AUTO_LENGTH, &result);
    return result;
}

static int GetRenderingVisualTestIndex(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);
    return index;
}

static napi_value MakeInt32(napi_env env, int32_t value) {
    napi_value result;
    napi_create_int32(env, value, &result);
    return result;
}

static napi_value GetRenderingVisualTestViewportWidthPercent(napi_env env, napi_callback_info info) {
    const int index = GetRenderingVisualTestIndex(env, info);
    return MakeInt32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_getViewportWidthPercent(static_cast<libkn_KInt>(index))));
}

static napi_value GetRenderingVisualTestViewportHeightPercent(napi_env env, napi_callback_info info) {
    const int index = GetRenderingVisualTestIndex(env, info);
    return MakeInt32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_getViewportHeightPercent(static_cast<libkn_KInt>(index))));
}

static napi_value GetRenderingVisualTestViewportMinWidth(napi_env env, napi_callback_info info) {
    const int index = GetRenderingVisualTestIndex(env, info);
    return MakeInt32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_getViewportMinWidth(static_cast<libkn_KInt>(index))));
}

static napi_value GetRenderingVisualTestViewportMinHeight(napi_env env, napi_callback_info info) {
    const int index = GetRenderingVisualTestIndex(env, info);
    return MakeInt32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_getViewportMinHeight(static_cast<libkn_KInt>(index))));
}

static napi_value GetRenderingVisualTestRequiresInput(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    napi_value result;
    napi_create_int32(env, static_cast<int32_t>(OHOS_RenderingVisualTest_requiresInput(static_cast<libkn_KInt>(index))), &result);
    return result;
}

static napi_value SetRenderingVisualTestActive(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int index = 0;
    napi_get_value_int32(env, args[0], &index);

    OHOS_RenderingVisualTest_setActive(static_cast<libkn_KInt>(index));
    napi_value undefined;
    napi_get_undefined(env, &undefined);
    return undefined;
}

static napi_value SetRenderingVisualTestExternalImageBytes(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    napi_typedarray_type type;
    size_t length = 0;
    void* data = nullptr;
    napi_value arrayBuffer;
    size_t byteOffset = 0;
    napi_status status = napi_get_typedarray_info(
        env,
        args[0],
        &type,
        &length,
        &data,
        &arrayBuffer,
        &byteOffset
    );
    if (status == napi_ok && type == napi_uint8_array && data != nullptr) {
        OHOS_RenderingVisualTest_setExternalImageBytes(
            data,
            static_cast<libkn_KInt>(length)
        );
    } else {
        OHOS_RenderingVisualTest_setExternalImageBytes(nullptr, 0);
    }

    napi_value undefined;
    napi_get_undefined(env, &undefined);
    return undefined;
}

static napi_value SetRenderingVisualTestMediaResourceId(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1];
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int32_t resId = 0;
    napi_get_value_int32(env, args[0], &resId);
    OHOS_RenderingVisualTest_setMediaResourceId(static_cast<libkn_KInt>(resId));

    napi_value undefined;
    napi_get_undefined(env, &undefined);
    return undefined;
}

static void BindComposeProcessState(napi_env env) {
    Dl_info runtimeInfo{};
    if (dladdr(reinterpret_cast<void*>(InAppTestArkUIViewController), &runtimeInfo) == 0) {
        return;
    }
    // The linked Kotlin library stays loaded for the lifetime of this host.
    auto* runtime = dlopen(runtimeInfo.dli_fname, RTLD_NOW | RTLD_NOLOAD);
    if (runtime == nullptr) {
        return;
    }
    using Bind = bool (*)(napi_env, void*);
    auto bind = reinterpret_cast<Bind>(dlsym(runtime, "androidx_compose_ui_arkui_utils_bindProcessStateRuntime"));
    if (bind != nullptr) {
        const bool bound = bind(env, runtime);
        OH_LOG_Print(LOG_APP, bound ? LOG_INFO : LOG_WARN, 0x1001, "ComposeTest",
                     "Process-state observer binding accepted: %{public}d", static_cast<int>(bound));
    }
    dlclose(runtime);
}

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    BindComposeProcessState(env);
    androidx_compose_ui_arkui_utils_init(env, exports);

    // Initialize test registry (registers all test cases)
    OHOS_ComputationTest_init();

    napi_property_descriptor desc[] = {
        // In-app Compose controller entry point
        {"InAppTestArkUIViewController", nullptr, InAppTestWrapper, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"LtpoDemoArkUIViewController", nullptr, LtpoDemoWrapper, nullptr, nullptr, nullptr, napi_default, nullptr},
        // Hypium test registry bridge
        {"getComputationTestCount", nullptr, GetComputationTestCount, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getComputationTestName", nullptr, GetComputationTestName, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getComputationTestSuite", nullptr, GetComputationTestSuite, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"runComputationTest", nullptr, RunComputationTest, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getComputationTestError", nullptr, GetComputationTestError, nullptr, nullptr, nullptr, napi_default, nullptr},
        // In-app test results
        {"getInAppTestResultCount", nullptr, GetInAppTestResultCount, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getInAppTestResultName", nullptr, GetInAppTestResultName, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getInAppTestResultPassed", nullptr, GetInAppTestResultPassed, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"recordInAppTestResult", nullptr, RecordInAppTestResult, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderBackendId", nullptr, GetRenderBackendId, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderBackendName", nullptr, GetRenderBackendName, nullptr, nullptr, nullptr, napi_default, nullptr},
        // Rendering visual test descriptors
        {"getRenderingVisualTestCount", nullptr, GetRenderingVisualTestCount, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestId", nullptr, GetRenderingVisualTestId, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestSuite", nullptr, GetRenderingVisualTestSuite, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestTitle", nullptr, GetRenderingVisualTestTitle, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestProfile", nullptr, GetRenderingVisualTestProfile, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestKind", nullptr, GetRenderingVisualTestKind, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestViewportWidthPercent", nullptr, GetRenderingVisualTestViewportWidthPercent, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestViewportHeightPercent", nullptr, GetRenderingVisualTestViewportHeightPercent, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestViewportMinWidth", nullptr, GetRenderingVisualTestViewportMinWidth, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestViewportMinHeight", nullptr, GetRenderingVisualTestViewportMinHeight, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getRenderingVisualTestRequiresInput", nullptr, GetRenderingVisualTestRequiresInput, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"setRenderingVisualTestActive", nullptr, SetRenderingVisualTestActive, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"setRenderingVisualTestExternalImageBytes", nullptr, SetRenderingVisualTestExternalImageBytes, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"setRenderingVisualTestMediaResourceId", nullptr, SetRenderingVisualTestMediaResourceId, nullptr, nullptr, nullptr, napi_default, nullptr},
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module demoModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "entry",
    .nm_priv = ((void*)0),
    .reserved = { 0 },
};

extern "C" __attribute__((constructor)) void RegisterEntryModule(void)
{
    napi_module_register(&demoModule);
}
