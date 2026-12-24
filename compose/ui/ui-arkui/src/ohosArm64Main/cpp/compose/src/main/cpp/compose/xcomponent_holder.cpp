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

#include "xcomponent_holder.h"
#include "arkui_view_controller.h"
#include "xcomponent_log.h"
#include "xcomponent_render.h"
#include "xcomponent_utils.h"

namespace androidx::compose::ui::arkui::utils {

XComponentHolder XComponentHolder::instance;

XComponentHolder *XComponentHolder::GetInstance() { return &instance; }

size_t XComponentHolder::GetActiveRenderCount() const {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    size_t count = 0;
    for (const auto &pair : renderMap) {
        XComponentRender *render = pair.second;
        const bool active = render != nullptr && render->HasActiveContext();
        if (active) {
            ++count;
        }
    }
    return count;
}

XComponentHolder::~XComponentHolder() {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    // XComponentRender should be destroyed by NativeXComponentFinalizer.
    renderMap.clear();
    liveRenders_.clear();

    // NativeArkViewController is managed by js engine, should be destroyed by gc.
    controllerMap.clear();
}

void XComponentHolder::InitXComponent(napi_env env, napi_value exports) {
    LOGI("XComponentHolder: InitXComponent: start");
    if (env == nullptr || exports == nullptr) {
        LOGE("XComponentHolder: InitXComponent: env or exports is null");
        return;
    }

    napi_value xComponent = nullptr;
    auto getPropertyStatus = napi_get_named_property(env, exports, OH_NATIVE_XCOMPONENT_OBJ, &xComponent);
    if (getPropertyStatus != napi_ok) {
        LOGD("XComponentHolder: InitXComponent: property %{public}s not found in exports, likely a regular module load", OH_NATIVE_XCOMPONENT_OBJ);
        return;
    }

    napi_valuetype type = napi_undefined;
    napi_typeof(env, xComponent, &type);
    if (type != napi_object) {
        LOGD("XComponentHolder: InitXComponent: %{public}s is not an object (type=%{public}d), likely a regular module load", OH_NATIVE_XCOMPONENT_OBJ, type);
        return;
    }

    OH_NativeXComponent *nativeXComponent = nullptr;
    auto unwrapStatus = napi_unwrap(env, xComponent, reinterpret_cast<void **>(&nativeXComponent));
    if (unwrapStatus != napi_ok) {
        LOGD("XComponentHolder: InitXComponent: napi_unwrap failed(%{public}d). This is expected if the module is loaded as a regular library instead of via XComponent.", unwrapStatus);
        return;
    }

    auto id = XComponentUtils::GetXComponentId(nativeXComponent);
    if (id.empty()) {
        LOGE("XComponentHolder: InitXComponent: invalid id");
        return;
    }

    LOGI("XComponentHolder: InitXComponent: success for id=%{public}s", id.c_str());
    XComponentRender *previous = nullptr;
    {
        // Short lock: only the map lookup. ReleaseEGL below must NOT run under it (glFinish).
        std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
        auto existing = renderMap.find(id);
        previous = existing == renderMap.end() ? nullptr : existing->second;
        if (previous != nullptr && previous->component == nativeXComponent) {
            LOGI("XComponentHolder: InitXComponent: reuse id=%{public}s render=%{public}p", id.c_str(),
                 static_cast<void *>(previous));
            return;
        }
    }
    if (previous != nullptr) {
        // Same id, new component. ArkUI does not deliver OnSurfaceDestroyed for the old node
        // on this path, so leaving it in the map leaks its NativeWindow (one dmabuf per remount).
        LOGW("XComponentHolder: InitXComponent: release displaced id=%{public}s old=%{public}p "
             "component=%{public}p",
             id.c_str(), static_cast<void *>(previous), static_cast<void *>(previous->component));
        // Release EGL while still "live" for UseIfLive; then claim+delete under the protocol.
        previous->ReleaseEGL();
        if (previous->controller != nullptr) {
            ArkUIViewController_setXComponentRender(previous->controller, nullptr);
            previous->controller = nullptr;
        }
        std::string displacedId;
        if (ClaimRenderForDestroy(previous, &displacedId)) {
            delete previous;
        } else {
            LOGW("XComponentHolder: InitXComponent: displaced already claimed id=%{public}s old=%{public}p",
                 id.c_str(), static_cast<void *>(previous));
        }
    }

    auto render = new XComponentRender(nativeXComponent);
    {
        std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
        renderMap[id] = render;
        liveRenders_.insert(render);
    }

    auto controller = GetArkUIViewController(id);
    if (controller != nullptr) {
        // mutual assignment
        render->controller = controller;
        ArkUIViewController_setXComponentRender(controller, render);
    }
}

void XComponentHolder::InitArkViewController(napi_env env, const std::string &id, ArkUIViewController *controller) {
    LOGI("XComponentHolder: InitArkViewController: id=%{public}s", id.c_str());
    XComponentRender *render = nullptr;
    {
        std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
        controllerMap[id] = controller;
        auto pair = renderMap.find(id);
        render = pair == renderMap.end() ? nullptr : pair->second;
    }

    if (render != nullptr) {
        LOGI("XComponentHolder: InitArkViewController: render found for id=%{public}s, linking", id.c_str());
        // mutual assignment
        render->controller = controller;
        ArkUIViewController_setXComponentRender(controller, render);
    } else {
        LOGW("XComponentHolder: InitArkViewController: render NOT found for id=%{public}s yet", id.c_str());
    }
}

void XComponentHolder::RemoveXComponentRender(const std::string &id, const XComponentRender *expected) {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    auto pair = renderMap.find(id);
    if (pair != renderMap.end() && pair->second == expected) {
        liveRenders_.erase(pair->second);
        renderMap.erase(pair);
    }
}

bool XComponentHolder::IsRenderDestroyed(const XComponentRender *render) const {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    return render == nullptr ||
        liveRenders_.find(const_cast<XComponentRender *>(render)) == liveRenders_.end();
}

bool XComponentHolder::ClaimRenderForDestroy(XComponentRender *render, std::string *outId) {
    if (render == nullptr) {
        return false;
    }
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    if (liveRenders_.find(render) == liveRenders_.end()) {
        return false;
    }
    if (outId != nullptr) {
        *outId = render->id;
    }
    // Dropping out of the live set is the liveness switch: after this, UseIfLive refuses the
    // pointer and no body can be mid-flight (it holds the same lock). The set only ever holds
    // currently-live renders, so it cannot grow with MI rounds.
    liveRenders_.erase(render);
    // Only drop the id mapping when it still points at this instance. If a remount already
    // registered a newer render under the same id, erasing by id would orphan that one.
    auto pair = renderMap.find(render->id);
    if (pair != renderMap.end() && pair->second == render) {
        renderMap.erase(pair);
    }
    LOGI("XComponentHolder: ClaimRenderForDestroy ptr=%{public}p id=%{public}s live=%{public}zu",
         static_cast<void *>(render), render->id.c_str(), liveRenders_.size());
    return true;
}

void XComponentHolder::RemoveArkUIViewController(const std::string &id) {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    controllerMap.erase(id);
}

XComponentRender *XComponentHolder::GetXComponentRender(const std::string &id) const {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    auto pair = renderMap.find(id);
    if (pair == renderMap.end()) {
        return nullptr;
    }
    return pair->second;
}

XComponentRender *XComponentHolder::GetXComponentRender(OH_NativeXComponent *component) const {
    auto id = XComponentUtils::GetXComponentId(component);
    return XComponentHolder::GetInstance()->GetXComponentRender(id);
}

ArkUIViewController *XComponentHolder::GetArkUIViewController(const std::string &id) const {
    std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
    auto pair = controllerMap.find(id);
    if (pair == controllerMap.end()) {
        return nullptr;
    }
    return pair->second;
}
ArkUIViewController *XComponentHolder::GetArkUIViewController(OH_NativeXComponent *component) const {
    auto id = XComponentUtils::GetXComponentId(component);
    return XComponentHolder::GetInstance()->GetArkUIViewController(id);
}
} // namespace androidx::compose::ui::arkui::utils