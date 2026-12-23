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

    /** Unmaps [id] only if it still points at [expected]; a newer render registered under the
     *  same id (remount before the old one finished its dtor) must not be dropped. */
    void RemoveXComponentRender(const std::string &id, const XComponentRender *expected);
    void RemoveArkUIViewController(const std::string &id);
    /** True only while [render] is still a mapped (live) instance. Pointer compare only, so it
     *  is safe after the render has been deleted. */
    bool IsRenderDestroyed(const XComponentRender *render) const;

    /**
     * If [render] is still the mapped instance for its id, remove it from
     * [renderMap] and return true with [outId] set. After a true return no
     * [UseIfLive] body can be mid-flight on [render] and new ones skip — caller
     * may ReleaseEGL / delete without holding the map lock any more (avoids
     * blocking peer queries on glFinish).
     */
    bool ClaimRenderForDestroy(XComponentRender *render, std::string *outId);

    /**
     * Runs [fn] only while [render] is still a live (mapped) instance, holding
     * [renderMapMutex_] for the whole call so Claim/delete cannot free [render]
     * mid-body. Returns false if null or already un-mapped (destroyed).
     *
     * Liveness used to be an unbounded "destroyed" address tombstone set, which grew by one
     * entry per render the allocator did not recycle (a native-heap drip across MI rounds).
     * It is now the inverse: a *live* set that is bounded by the render count (1–4 in
     * practice), so it cannot accumulate. Both are pointer-compare only, which is what makes
     * them safe to query with a pointer that may already be freed.
     */
    template <typename Fn>
    bool UseIfLive(XComponentRender *render, Fn &&fn) {
        std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
        if (render == nullptr || liveRenders_.find(render) == liveRenders_.end()) {
            return false;
        }
        std::forward<Fn>(fn)(render);
        return true;
    }

    XComponentRender *GetXComponentRender(const std::string &id) const;
    XComponentRender *GetXComponentRender(OH_NativeXComponent *component) const;
    ArkUIViewController *GetArkUIViewController(const std::string &id) const;
    ArkUIViewController *GetArkUIViewController(OH_NativeXComponent *component) const;
    size_t GetRenderCount() const {
        std::lock_guard<std::recursive_mutex> lock(renderMapMutex_);
        return renderMap.size();
    }

    /** Renders still holding an EGL context (not yet released). A released render
     * (eglContext == EGL_NO_CONTEXT) must not block display termination: a background ability
     * releases its context while keeping the renderMap entry for reuse. */
    size_t GetActiveRenderCount() const;

private:
    static XComponentHolder instance;

    /** Bounded (live-only) liveness set; see [UseIfLive] for why it is not a tombstone. */
    std::unordered_set<XComponentRender *> liveRenders_;
    std::unordered_map<std::string, XComponentRender *> renderMap;
    /** Serializes renderMap / controllerMap / liveRenders_ and UseIfLive bodies vs Claim+delete. */
    mutable std::recursive_mutex renderMapMutex_;
    std::unordered_map<std::string, ArkUIViewController *> controllerMap;
};
} // namespace androidx::compose::ui::arkui::utils

#endif
