/*
 * Copyright 2026 Eazytec Co., Ltd.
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
#ifndef ANDROIDX_COMPOSE_UI_ARKUI_UTILS_KOTLIN_OHOS_APP_STATE_H
#define ANDROIDX_COMPOSE_UI_ARKUI_UTILS_KOTLIN_OHOS_APP_STATE_H

// ABI declarations from Kotlin/Native runtime/src/dfx/debug_agent/cpp/OhosAppState.h.

#include <cstdint>
#include <napi/native_api.h>

extern "C" {
// Both symbols belong to the OHOS Debug runtime. Hosts may use the weak declarations
// in shared Debug/Release source and check the symbol before calling.
#ifdef KOTLIN_OHOS_APP_STATE_IMPLEMENTATION
#define KOTLIN_OHOS_APP_STATE_OPTIONAL
#else
#define KOTLIN_OHOS_APP_STATE_OPTIONAL __attribute__((weak))
#endif

// Call with the current main-thread N-API environment. All entry points share one observer.
// True means it is registered or registration is in progress, including a scheduled retry.
KOTLIN_OHOS_APP_STATE_OPTIONAL bool Kotlin_OHOS_EnsureAppStateObserver(napi_env env);
// Pass 0 to report foreground or 1 to report background. Pass -1 or -2 to query the state.
// The asm label preserves the Kotlin/Native ABI.
KOTLIN_OHOS_APP_STATE_OPTIONAL std::int32_t KotlinOhosProcessStateV1(std::int32_t state)
    __asm__("Kotlin_OHOS_ProcessStateV1");

#undef KOTLIN_OHOS_APP_STATE_OPTIONAL
}

#endif // ANDROIDX_COMPOSE_UI_ARKUI_UTILS_KOTLIN_OHOS_APP_STATE_H
