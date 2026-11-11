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

#ifndef ANDROIDX_COMPOSE_UI_ARKUI_UTILS_XCOMPONENTHOLDER_H
#define ANDROIDX_COMPOSE_UI_ARKUI_UTILS_XCOMPONENTHOLDER_H

#include "napi/native_api.h"
#include <ace/xcomponent/native_interface_xcomponent.h>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>

namespace androidx::compose::ui::arkui::utils {
typedef struct ArkUIViewController ArkUIViewController;
class XComponentRender;
class XComponentHolder {
public:
    ~XComponentHolder();

    static XComponentHolder *GetInstance();

    void InitXComponent(napi_env env, napi_value exports);
    void InitArkViewController(napi_env env, const std::string &id, ArkUIViewController *controller);

    void RemoveXComponentRender(const std::string &id);
    void RemoveArkUIViewController(const std::string &id);
    /** Pointer compare only. Safe after the render has been deleted. */
    void MarkRenderDestroyed(XComponentRender *render);
    bool IsRenderDestroyed(const XComponentRender *render) const;
    void ClearRenderDestroyed(const XComponentRender *render);

    /**
     * If [render] is still the mapped instance for its id, remove it from
     * [renderMap], mark destroyed, and return true with [outId] set.
     * After a true return, no [UseIfLive] body can be mid-flight on [render]
     * and new ones skip — caller may ReleaseEGL / delete without holding the
     * destroyed-set lock (avoids blocking peer queries on glFinish).
     */
    bool ClaimRenderForDestroy(XComponentRender *render, std::string *outId);

    /**
     * Runs [fn] only while [render] is not in [destroyedRenders], holding
     * [destroyedRendersMutex_] for the whole call so Mark/Claim/delete cannot
     * free [render] mid-body. Returns false if null or already destroyed.
     */
    template <typename Fn>
    bool UseIfLive(XComponentRender *render, Fn &&fn) {
        std::lock_guard<std::recursive_mutex> lock(destroyedRendersMutex_);
        if (render == nullptr ||
            destroyedRenders.find(render) != destroyedRenders.end()) {
            return false;
        }
        std::forward<Fn>(fn)(render);
        return true;
    }

    XComponentRender *GetXComponentRender(const std::string &id) const;
    XComponentRender *GetXComponentRender(OH_NativeXComponent *component) const;
    ArkUIViewController *GetArkUIViewController(const std::string &id) const;
    ArkUIViewController *GetArkUIViewController(OH_NativeXComponent *component) const;
    size_t GetRenderCount() const { return renderMap.size(); }

private:
    static XComponentHolder instance;

    std::unordered_map<std::string, XComponentRender *> renderMap;
    /**
     * Addresses already deleted. Never dereference these pointers.
     * All access must hold [destroyedRendersMutex_] (see UseIfLive / Mark / Is / Clear).
     */
    std::unordered_set<XComponentRender *> destroyedRenders;
    /** Serializes destroyedRenders and UseIfLive bodies vs Mark+delete. */
    mutable std::recursive_mutex destroyedRendersMutex_;
    std::unordered_map<std::string, ArkUIViewController *> controllerMap;
};
} // namespace androidx::compose::ui::arkui::utils

#endif
