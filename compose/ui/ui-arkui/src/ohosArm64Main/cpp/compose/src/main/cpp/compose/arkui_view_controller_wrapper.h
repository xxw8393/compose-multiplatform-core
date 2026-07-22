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

#ifndef ANDROIDX_COMPOSE_UI_ARKUI_UTILS_ARKUIVIEWCONTROLLERWRAPPER_H
#define ANDROIDX_COMPOSE_UI_ARKUI_UTILS_ARKUIVIEWCONTROLLERWRAPPER_H

#include "napi/native_api.h"

namespace androidx::compose::ui::arkui::utils::ArkUIViewControllerWrapper {
enum ControllerResolveStatus {
    CONTROLLER_RESOLVE_SUCCESS = 0,
    CONTROLLER_RESOLVE_INVALID_ARGUMENT = 1,
    CONTROLLER_RESOLVE_NOT_CONTROLLER = 2,
    CONTROLLER_RESOLVE_WRONG_ENV = 3,
    CONTROLLER_RESOLVE_WRONG_THREAD = 4,
    CONTROLLER_RESOLVE_NAPI_FAILURE = 5,
};

napi_value Wrapped(napi_env env, void *nativeController);
int Unwrap(napi_env env, napi_value value, void **nativeController);
} // namespace androidx::compose::ui::arkui::utils::ArkUIViewControllerWrapper
#endif
