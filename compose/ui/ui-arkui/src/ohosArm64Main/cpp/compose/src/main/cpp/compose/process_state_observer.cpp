/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "process_state_observer.h"

#include <cstddef>
#include <cstdint>
#include <dlfcn.h>
#include <mutex>

#include "arkui_utils_export.h"
#include "kotlin_ohos_app_state.h"
#include "xcomponent_log.h"

namespace androidx::compose::ui::arkui::utils {
namespace {

enum class ProcessState : int32_t {
    FOREGROUND = 0,
    BACKGROUND = 1,
};

struct RuntimeCallbacks {
    decltype(&Kotlin_OHOS_EnsureAppStateObserver) ensureObserver;
    decltype(&KotlinOhosProcessStateV1) reportState;
};

std::mutex g_runtimeMutex;
RuntimeCallbacks g_boundRuntime{};

RuntimeCallbacks ResolveRuntimeCallbacks(void* handle)
{
    const auto observer = dlsym(handle, "Kotlin_OHOS_EnsureAppStateObserver");
    const auto report = dlsym(handle, "Kotlin_OHOS_ProcessStateV1");
    Dl_info observerInfo{};
    Dl_info reportInfo{};
    if (observer == nullptr || report == nullptr || dladdr(observer, &observerInfo) == 0 ||
        dladdr(report, &reportInfo) == 0 || observerInfo.dli_fbase != reportInfo.dli_fbase) {
        return {};
    }
    return {
        reinterpret_cast<decltype(RuntimeCallbacks::ensureObserver)>(observer),
        reinterpret_cast<decltype(RuntimeCallbacks::reportState)>(report),
    };
}

RuntimeCallbacks GetRuntimeCallbacks()
{
    std::lock_guard lock(g_runtimeMutex);
    if (g_boundRuntime.ensureObserver != nullptr) {
        return g_boundRuntime;
    }
    if (Kotlin_OHOS_EnsureAppStateObserver != nullptr && KotlinOhosProcessStateV1 != nullptr) {
        return {Kotlin_OHOS_EnsureAppStateObserver, KotlinOhosProcessStateV1};
    }
    // A globally visible runtime can arrive after this module's weak relocation.
    return ResolveRuntimeCallbacks(RTLD_DEFAULT);
}

bool EnsureRuntimeObserver(napi_env env)
{
    const auto runtime = GetRuntimeCallbacks();
    return runtime.ensureObserver != nullptr && runtime.ensureObserver(env);
}

napi_value EnsureProcessStateObserver(napi_env env, napi_callback_info)
{
    napi_value result = nullptr;
    const bool accepted = EnsureRuntimeObserver(env);
    return napi_get_boolean(env, accepted, &result) == napi_ok ? result : nullptr;
}

template <ProcessState state>
napi_value NotifyApplicationState(napi_env env, napi_callback_info)
{
    napi_value result = nullptr;
    const auto runtime = GetRuntimeCallbacks();
    const bool accepted = runtime.reportState != nullptr && runtime.reportState(static_cast<int32_t>(state)) >= 0;
    return napi_get_boolean(env, accepted, &result) == napi_ok ? result : nullptr;
}

void DefineProcessStateCallbacks(napi_env env, napi_value exports)
{
    const napi_property_descriptor properties[] = {
        {"ensureProcessStateObserver", nullptr, EnsureProcessStateObserver,
            nullptr, nullptr, nullptr, napi_configurable, nullptr},
        {"notifyApplicationForeground", nullptr, NotifyApplicationState<ProcessState::FOREGROUND>,
            nullptr, nullptr, nullptr, napi_configurable, nullptr},
        {"notifyApplicationBackground", nullptr, NotifyApplicationState<ProcessState::BACKGROUND>,
            nullptr, nullptr, nullptr, napi_configurable, nullptr},
    };
    for (const auto& property : properties) {
        bool alreadyDefined = false;
        auto status = napi_has_named_property(env, exports, property.utf8name, &alreadyDefined);
        if (status == napi_ok && !alreadyDefined) {
            status = napi_define_properties(env, exports, 1, &property);
        }
        if (status != napi_ok) {
            LOGW("Failed to export process state callback: %{public}d", status);
            return;
        }
    }
}

} // namespace

void RegisterProcessStateObserver(napi_env env, napi_value exports)
{
    bool pendingException = false;
    if (env == nullptr || exports == nullptr ||
        napi_is_exception_pending(env, &pendingException) != napi_ok || pendingException) {
        return;
    }

    DefineProcessStateCallbacks(env, exports);
    if (napi_is_exception_pending(env, &pendingException) == napi_ok && !pendingException) {
        EnsureRuntimeObserver(env);
    }
    // Keep exceptions from this optional setup out of the host module initialization.
    if (napi_is_exception_pending(env, &pendingException) == napi_ok && pendingException) {
        napi_value exception = nullptr;
        napi_get_and_clear_last_exception(env, &exception);
        LOGW("Process state observer setup failed");
    }
}

} // namespace androidx::compose::ui::arkui::utils

#define PROCESS_STATE_RUNTIME_EXPORT __attribute__((visibility("default"), retain))
PROCESS_STATE_RUNTIME_EXPORT bool androidx_compose_ui_arkui_utils_bindProcessStateRuntime(
    napi_env env, void* runtimeHandle)
{
    if (env == nullptr || runtimeHandle == nullptr) {
        return false;
    }
    using namespace androidx::compose::ui::arkui::utils;
    const auto runtime = ResolveRuntimeCallbacks(runtimeHandle);
    if (runtime.ensureObserver == nullptr || runtime.reportState == nullptr) {
        return false;
    }
    {
        std::lock_guard lock(g_runtimeMutex);
        if (g_boundRuntime.ensureObserver != nullptr &&
            (g_boundRuntime.ensureObserver != runtime.ensureObserver ||
             g_boundRuntime.reportState != runtime.reportState)) {
            return false;
        }
        g_boundRuntime = runtime;
    }
    return runtime.ensureObserver(env);
}

#undef PROCESS_STATE_RUNTIME_EXPORT
