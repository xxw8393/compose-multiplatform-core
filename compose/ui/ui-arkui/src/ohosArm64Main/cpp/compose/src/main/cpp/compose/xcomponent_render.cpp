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

#include "xcomponent_render.h"
#include "arkui_view_controller.h"
#include "ohos_hiappevent_xperf_bridge.h"
#include "xcomponent_constant.h"
#include "xcomponent_holder.h"
#include "xcomponent_log.h"
#include "xcomponent_utils.h"
#include "deviceinfo.h"
#include <chrono>
#include <GLES3/gl3.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <native_vsync/native_vsync.h>
#include <native_window/external_window.h>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>

using namespace androidx::compose::ui::arkui::utils::XComponentUtils;

namespace androidx::compose::ui::arkui::utils {

// Weak ref to Skiko's exported drain (OHImageSurfaceBuffer.cc). Resolves at link time when
// Skia is present; null-checked before use. Draining here — while the EGL context is still
// current — is the last window to run OhosTextureReleaseProc (eglDestroyImage + DestroyNWB +
// OH_NativeBuffer_Unreference); skipping it leaves the DMA buffer stuck on the display layer.
extern "C" __attribute__((weak)) void org_jetbrains_skia_Image__1nDrainOhosSurfaceBufferReleases(void);

namespace {

static void DrainSkikoReleaseQueue() {
    if (org_jetbrains_skia_Image__1nDrainOhosSurfaceBufferReleases != nullptr) {
        org_jetbrains_skia_Image__1nDrainOhosSurfaceBufferReleases();
    } else {
        LOGW("XComponentRender: DrainEglGpuWork: skiko drain unresolved, DMA release queue may stay stuck");
    }
}

std::recursive_mutex gEglDisplayMutex;

/** OH_NativeWindow_CleanCache — public ABI from API 19. Never strong-link it (composeApp min is API 12). */
constexpr int kNativeWindowCleanCacheApiMin = 19;
using NativeWindowCleanCacheFn = int32_t (*)(OHNativeWindow *);

NativeWindowCleanCacheFn ResolveNativeWindowCleanCache() {
    static NativeWindowCleanCacheFn fn = []() -> NativeWindowCleanCacheFn {
        const int api = OH_GetSdkApiVersion();
        if (api < kNativeWindowCleanCacheApiMin) {
            LOGI("XComponentRender: CleanCache skipped (api=%{public}d < %{public}d)", api,
                 kNativeWindowCleanCacheApiMin);
            return nullptr;
        }
        // Prefer already-mapped native_window; fall back to explicit dlopen for cold paths.
        void *sym = dlsym(RTLD_DEFAULT, "OH_NativeWindow_CleanCache");
        if (sym == nullptr) {
            void *handle = dlopen("libnative_window.so", RTLD_LAZY);
            if (handle != nullptr) {
                sym = dlsym(handle, "OH_NativeWindow_CleanCache");
            }
        }
        if (sym == nullptr) {
            LOGW("XComponentRender: OH_NativeWindow_CleanCache unresolved (api=%{public}d)", api);
            return nullptr;
        }
        return reinterpret_cast<NativeWindowCleanCacheFn>(sym);
    }();
    return fn;
}

void ReleaseNativeWindow(void **slot) {
    void *window = *slot;
    if (window == nullptr) {
        return;
    }
    *slot = nullptr;
    LOGI("XComponentRender: ReleaseNativeWindow: unreference nativeWindow=%{public}p", window);
    OH_NativeWindow_NativeObjectUnreference(window);
}

/**
 * Drop producer-side queued buffers before DestroyNativeWindow.
 * Uses documented OH_NativeWindow_CleanCache (API 19+) via dlsym so API 12–18
 * still load this .so. Do not invent undocumented AbortBufferQueue symbols.
 */
void DrainNativeWindowQueue(void **slot) {
    void *window = *slot;
    if (window == nullptr) {
        return;
    }
    auto *nativeWindow = reinterpret_cast<OHNativeWindow *>(window);
    auto cleanCache = ResolveNativeWindowCleanCache();
    if (cleanCache == nullptr) {
        return;
    }
    const int32_t cacheRc = cleanCache(nativeWindow);
    LOGI("XComponentRender: DrainNativeWindowQueue: CleanCache window=%{public}p rc=%{public}d", window, cacheRc);
}
} // namespace

EGLDisplay XComponentRender::eglDisplay = EGL_NO_DISPLAY;
EGLConfig XComponentRender::eglConfig = EGL_NO_CONFIG_KHR;

#define NEW_RENDERER_PREFIX "Maleoon "
#define NEW_RENDERER_MIN_VERSION "Maleoon 920"
#define OHOS_SUPPORT_ABI_MIN 14
// OH_NativeXComponent_GetKeyEventModifierKeyStates — API 20+ only; absent on API 17 (SIGSEGV if called).
#define OHOS_KEY_EVENT_MODIFIER_KEY_STATES_API_MIN 20

static int isNewRenderer = -1;

// SR003 / Mac ARM log tests: stable substrings for cold-start first VSync (see sr003_vsync_utils.py).
static std::atomic<bool> gFirstVsyncRequestedLogged{false};
std::atomic<int> gLiveEglContexts{0};

static std::atomic<bool> gFirstVsyncCallbackLogged{false};

static bool newRenderer() {
    if (isNewRenderer < 0) {
        auto renderer = (const char *)glGetString(GL_RENDERER);
        // start with `NEW_RENDERER_PREFIX` and more than `NEW_RENDERER_MIN_VERSION`.
        isNewRenderer = renderer != nullptr &&
                        strncmp(renderer, NEW_RENDERER_PREFIX, strlen(NEW_RENDERER_PREFIX)) == 0 &&
                        strcmp(renderer, NEW_RENDERER_MIN_VERSION) >= 0;
    }
    return isNewRenderer;
}

static void OnFrameCallbackCB(OH_NativeXComponent *component, uint64_t timestamp, uint64_t targetTimestamp) {
    if (!gFirstVsyncCallbackLogged.exchange(true)) {
        LOGI("VsyncCallbackInner: First vsync has come back");
    }
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller == nullptr) {
        LOGE("XComponentRender: OnFrameCallbackCB: controller is null for component %{public}p", component);
        OH_NativeXComponent_UnregisterOnFrameCallback(component);
        return;
    }
    ArkUIViewController_onFrame(controller, timestamp, targetTimestamp);
}

/** When false, only register create/changed/destroy (no frame / show-hide / focus callbacks). */
constexpr bool kRegisterExtendedXComponentCallbacks = true;

static void OnSurfaceCreatedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceCreatedCB, component=%{public}p, window=%{public}p", component, window);
    if (kRegisterExtendedXComponentCallbacks) {
        OH_NativeXComponent_RegisterOnFrameCallback(component, OnFrameCallbackCB);
    }

    if (component == nullptr || window == nullptr) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: component or window is null");
        return;
    }

    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    if (render == nullptr) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: render is null");
        return;
    }
    if (render->nativeWindow != window) {
        // A new window without an intervening destroy. Drop the surface bound to the old window
        // before EglInit reuses a live EGLSurface, then release that window's swapchain buffer.
        render->InvalidateEglSurface();
        DrainNativeWindowQueue(&render->nativeWindow);
        ReleaseNativeWindow(&render->nativeWindow);
        // Take own reference for async nativeWindow lifetime paired with ReleaseNativeWindow.
        OH_NativeWindow_NativeObjectReference(window);
        render->nativeWindow = window;
    }
    if (!render->EglInit(window)) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: EglInit failed");
    }

    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller == nullptr) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: controller is null");
        return;
    }
    uint64_t width;
    uint64_t height;
    int32_t result = OH_NativeXComponent_GetXComponentSize(component, window, &width, &height);

    if (result != OH_NATIVEXCOMPONENT_RESULT_SUCCESS) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: unable to get component size");
        return;
    }
    ArkUIViewController_onSurfaceCreated(controller, component, width, height);
    ::compose::hiappevent::InitXperfBridge();
}
static void OnSurfaceChangedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceChangedCB");
    if (component == nullptr || window == nullptr) {
        LOGE("XComponentRender: OnSurfaceChangedCB: component or window is null");
        return;
    }

    // Initialized: GetXComponentSize may bail out on a dying component and leave them untouched,
    // which previously surfaced as Compose Size(1232 x 2147483647).
    uint64_t width = 0;
    uint64_t height = 0;
    int32_t result = OH_NativeXComponent_GetXComponentSize(component, window, &width, &height);
    if (result != OH_NATIVEXCOMPONENT_RESULT_SUCCESS) {
        LOGE("XComponentRender: OnSurfaceChangedCB: unable to get component size");
        return;
    }

    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    if (render != nullptr && window != nullptr) {
        if (!render->EglInit(window)) {
            LOGE("XComponentRender: OnSurfaceChangedCB: EglInit failed");
        }
    }

    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller == nullptr) {
        LOGE("XComponentRender: OnSurfaceChangedCB: controller is null");
        return;
    }
    ArkUIViewController_onSurfaceChanged(controller, width, height);
}

static void OnSurfaceShowCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceShowCB, component=%{public}p, window=%{public}p", component, window);
    if (component == nullptr || window == nullptr) {
        LOGE("XComponentRender: OnSurfaceShowCB: component or window is null");
        return;
    }
    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    if (render == nullptr) {
        LOGE("XComponentRender: OnSurfaceShowCB: render is null");
        return;
    }
    if (render != nullptr && window != nullptr && !render->IsEglReady()) {
        // Light hide (InvalidateEglSurface) clears the window surface; bind the new native window here.
        // Context/display are reused — EglInit only recreates EGLSurface when needed.
        if (!render->EglInit(window)) {
            LOGE("XComponentRender: OnSurfaceShowCB: EglInit failed");
        }
    }
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onSurfaceShow(controller);
}

static void OnSurfaceHideCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceHideCB, component=%{public}p", component);
    // Stop native frame delivery immediately; Kotlin suspend is not enough for in-flight callbacks.
    OH_NativeXComponent_UnregisterOnFrameCallback(component);
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller != nullptr) {
        ArkUIViewController_onSurfaceHide(controller);
    } else {
        LOGE("XComponentRender: OnSurfaceHideCB: controller is null");
    }
    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    if (render == nullptr) {
        return;
    }
    if (controller != nullptr) {
        render->InvalidateEglSurface();
    } else {
        render->ReleaseEGL();
    }
}

static void OnSurfaceDestroyedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceDestroyedCB");
    OH_NativeXComponent_UnregisterOnFrameCallback(component);

    auto *holder = XComponentHolder::GetInstance();
    auto *render = holder->GetXComponentRender(component);
    auto *controller = holder->GetArkUIViewController(component);
    if (controller != nullptr) {
        ArkUIViewController_onSurfaceDestroyed(controller);
    }
    if (render == nullptr) {
        return;
    }
    // Claim waits out UseIfLive bodies, drops renderMap, marks destroyed — then delete is safe.
    std::string idCopy;
    if (!holder->ClaimRenderForDestroy(render, &idCopy)) {
        LOGW("XComponentRender: OnSurfaceDestroyedCB skip already claimed/stale render=%{public}p",
             static_cast<void *>(render));
        return;
    }
    if (controller != nullptr) {
        ArkUIViewController_setXComponentRender(controller, nullptr);
    }
    render->controller = nullptr;
    LOGI("XComponentRender: OnSurfaceDestroyedCB destroy render id=%{public}s render=%{public}p",
         idCopy.c_str(), static_cast<void *>(render));
    delete render;
}

// Events are currently dispatched from the ArkView layer.
static void DispatchTouchEventCB(OH_NativeXComponent *component, void *window) {}

static void OnFocusEventCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnFocusEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onFocusEvent(controller);
}

static void OnKeyEventCB(OH_NativeXComponent *component, void * /* window */) {
    OH_NativeXComponent_KeyEvent *keyEvent = nullptr;
    const int32_t getKeyRc = OH_NativeXComponent_GetKeyEvent(component, &keyEvent);
    if (getKeyRc != OH_NATIVEXCOMPONENT_RESULT_SUCCESS || keyEvent == nullptr) {
        LOGW("XComponentRender: OnKeyEventCB: GetKeyEvent failed, falling back to legacy onKeyEvent");
        auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
        ArkUIViewController_onKeyEvent(controller);
        return;
    }

    OH_NativeXComponent_KeyAction keyAction{};
    OH_NativeXComponent_KeyCode keyCode{};
    uint64_t mod = 0;
    OH_NativeXComponent_GetKeyEventAction(keyEvent, &keyAction);
    OH_NativeXComponent_GetKeyEventCode(keyEvent, &keyCode);
    if (OH_GetSdkApiVersion() >= OHOS_KEY_EVENT_MODIFIER_KEY_STATES_API_MIN) {
        if (OH_NativeXComponent_GetKeyEventModifierKeyStates(keyEvent, &mod) != 0) {
            mod = 0;
        }
    }

    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller == nullptr) {
        LOGE("XComponentRender: OnKeyEventCB: controller is null");
        return;
    }
    ArkUIViewController_dispatchComposeKeyEvent(controller, static_cast<int64_t>(keyCode),
                                                static_cast<int32_t>(keyAction), mod);
}

static void DispatchMouseEventCB(OH_NativeXComponent *component, void *window) {
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_dispatchMouseEvent(controller);
}
static void DispatchHoverEventCB(OH_NativeXComponent *component, bool isHover) {
    LOGI("XComponentRender: DispatchHoverEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_dispatchHoverEvent(controller);
}

namespace {
// Lifetime must be process-wide. OH_NativeXComponent retains this pointer, so storing the structs
// on the heap (as XComponentRender members) means ArkUI FrameNode::~FrameNode() firing
// OnSurfaceDestroyed reaches freed memory → UAF / SIGBUS.
static OH_NativeXComponent_Callback g_xcomponentCallback = {
    .OnSurfaceCreated = OnSurfaceCreatedCB,
    .OnSurfaceChanged = OnSurfaceChangedCB,
    .OnSurfaceDestroyed = OnSurfaceDestroyedCB,
    .DispatchTouchEvent = DispatchTouchEventCB,
};

static OH_NativeXComponent_MouseEvent_Callback g_mouseCallback = {
    .DispatchMouseEvent = DispatchMouseEventCB,
    .DispatchHoverEvent = DispatchHoverEventCB,
};
} // namespace

XComponentRender::XComponentRender(OH_NativeXComponent *nativeXComponent)
    : id(XComponentUtils::GetXComponentId(nativeXComponent)), component(nativeXComponent) {

    OH_NativeXComponent_RegisterCallback(this->component, &g_xcomponentCallback);
    if (kRegisterExtendedXComponentCallbacks) {
        OH_NativeXComponent_RegisterSurfaceShowCallback(this->component, OnSurfaceShowCB);
        OH_NativeXComponent_RegisterSurfaceHideCallback(this->component, OnSurfaceHideCB);
        OH_NativeXComponent_RegisterFocusEventCallback(this->component, OnFocusEventCB);
    }
    // API < 20: OH_NativeXComponent_GetKeyEventModifierKeyStates is absent (SIGSEGV if called).
    // Keys on low API Skia are dispatched from ArkTS onKeyEvent instead.
    if (OH_GetSdkApiVersion() >= OHOS_KEY_EVENT_MODIFIER_KEY_STATES_API_MIN) {
        OH_NativeXComponent_RegisterKeyEventCallback(this->component, OnKeyEventCB);
    } else {
        LOGI("XComponentRender: skip RegisterKeyEventCallback (api=%{public}d < %{public}d), keys via ArkTS",
             OH_GetSdkApiVersion(), OHOS_KEY_EVENT_MODIFIER_KEY_STATES_API_MIN);
    }
    OH_NativeXComponent_RegisterMouseEventCallback(this->component, &g_mouseCallback);
}

// OH_NativeXComponent is managed by js engine, should be destroyed by js gc.
// ArkUIViewController is managed by js engine, should be destroyed by js gc.
XComponentRender::~XComponentRender() {
    ReleaseNativeDvsync();
    auto controller_ = this->controller;
    auto renderer = ArkUIViewController_getXComponentRender(controller_);
    if (controller_ != nullptr && renderer != nullptr && renderer == this) {
        // Reset controller render to nullptr
        ArkUIViewController_setXComponentRender(controller_, nullptr);
    }
    XComponentHolder::GetInstance()->RemoveXComponentRender(this->id, this);
    terminateEGL();
    // EGLSurface is already unbound. Drain the queued buffer before dropping the window handle,
    // otherwise that buffer stays in the kernel with no consumer left.
    DrainNativeWindowQueue(&nativeWindow);
    ReleaseNativeWindow(&nativeWindow);
};

void XComponentRender::terminateEGL() {
    teardownPending_.store(true, std::memory_order_release);
    std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
    LOGI("XComponentRender: terminateEGL, display=%{public}p, surface=%{public}p, context=%{public}p",
         eglDisplay,
         eglSurface,
         eglContext);
    if (eglDisplay != EGL_NO_DISPLAY) {
        eglWindow = 0;
        DestroyStaleEglSurface();
        if (eglContext != EGL_NO_CONTEXT) {
            if (eglGetCurrentContext() != eglContext) {
                if (eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, eglContext)) {
                    glFinish();
                    eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                } else {
                    LOGW("XComponentRender: terminateEGL: eglMakeCurrent (NO_SURFACE) failed. Surfaceless context may not be supported by driver.");
                }
            } else {
                glFinish();
                eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            eglDestroyContext(eglDisplay, eglContext);
            gLiveEglContexts.fetch_sub(1, std::memory_order_relaxed);
            eglContext = EGL_NO_CONTEXT;
            contextActive_.store(false, std::memory_order_relaxed);
        }
    }
}

bool XComponentRender::EglInit(void *window) {
    std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
    LOGI("XComponentRender: EglInit, window=%{public}p, current_display=%{public}p, current_context=%{public}p",
         window,
         eglDisplay,
         eglContext);
    eglWindow = reinterpret_cast<EGLNativeWindowType>(window);
    if (eglWindow == 0) {
        LOGE("XComponentRender: EglInit: eglWindow is null");
        return false;
    }

    if (eglDisplay != EGL_NO_DISPLAY && eglContext != EGL_NO_CONTEXT) {
        DestroyStaleEglSurface();
        eglSurface = eglCreateWindowSurface(eglDisplay, eglConfig, eglWindow, NULL);
        if (eglSurface == EGL_NO_SURFACE) {
            EGLint error = eglGetError();
            LOGW("%{public}s: unable to recreate EGL surface, error=0x%{public}x. Will terminate EGL and retry full init.",
                 "XComponentRender: EglInit",
                 error);
            // terminateEGL is not called here because there may be other instances in use eglDisplay
            if (eglGetCurrentContext() == eglContext) {
                eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            if (eglContext != EGL_NO_CONTEXT) {
                eglDestroyContext(eglDisplay, eglContext);
                gLiveEglContexts.fetch_sub(1, std::memory_order_relaxed);
                eglContext = EGL_NO_CONTEXT;
                contextActive_.store(false, std::memory_order_relaxed);
            }
        } else {
            LOGI("XComponentRender: EglInit: reused Context and recreated Surface successfully, surface=%{public}p", eglSurface);
            // Surface rebind succeeded; clear teardown flag so draw can resume.
            teardownPending_ = false;
            return true;
        }
    }

    LOGI("XComponentRender: EglInit: starting full EGL initialization");
    const auto fullInitStart = std::chrono::steady_clock::now();
    eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (eglDisplay == EGL_NO_DISPLAY) {
        LOGE("XComponentRender: EglInit: unable to get EGL display");
        return false;
    }

    EGLint majorVersion;
    EGLint minorVersion;
    if (!eglInitialize(eglDisplay, &majorVersion, &minorVersion)) {
        LOGE("XComponentRender: EglInit: eglInitialize failed, error=0x%{public}x", eglGetError());
        return false;
    }

    const EGLint configSize = 1;
    EGLint numConfig;
    if (!eglChooseConfig(eglDisplay, ATTRIB_LIST, &eglConfig, configSize, &numConfig)) {
        LOGE("XComponentRender: EglInit: eglChooseConfig failed");
        return false;
    }

    eglSurface = eglCreateWindowSurface(eglDisplay, eglConfig, eglWindow, NULL);
    if (eglSurface == EGL_NO_SURFACE) {
        LOGE("XComponentRender: EglInit: eglCreateWindowSurface failed, error=0x%{public}x", eglGetError());
        return false;
    }

    eglContext = eglCreateContext(eglDisplay, eglConfig, EGL_NO_CONTEXT, CONTEXT_ATTRIBS);
    if (eglContext == EGL_NO_CONTEXT) {
        LOGE("XComponentRender: EglInit: eglCreateContext failed, error=0x%{public}x", eglGetError());
        return false;
    }
    gLiveEglContexts.fetch_add(1, std::memory_order_relaxed);

    // Fast-path: EglInit succeeded; surface is live — clear teardown flag.
    teardownPending_ = false;
    contextActive_.store(true, std::memory_order_relaxed);
    const auto fullInitUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - fullInitStart).count();
    LOGI("%{public}s: full initialization successful, display=%{public}p, surface=%{public}p, context=%{public}p",
         "XComponentRender: EglInit",
         eglDisplay,
         eglSurface,
         eglContext);
    LOGD("%{public}s: full initialization took %{public}lld us",
         "XComponentRender: EglInit",
         static_cast<long long>(fullInitUs));
    return true;
}

bool XComponentRender::EglBindForGpuTeardown() const {
    // Teardown-only: MarkTeardownPendingForHide already set before Kotlin onSurfaceHide, so
    // EglPrepareDraw always returns false and closeRender abandoned without purgeUnlocked —
    // Graph PrivateDirty stuck (~240MB). Bind GL once for purge+DMA drain; never EglInit.
    EGLDisplay display;
    EGLSurface surface;
    EGLContext context;
    {
        std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
        display = eglDisplay;
        surface = eglSurface;
        context = eglContext;
    }
    if (display == EGL_NO_DISPLAY || context == EGL_NO_CONTEXT) {
        LOGW("XComponentRender: EglBindForGpuTeardown: no display/context");
        return false;
    }
    if (surface != EGL_NO_SURFACE) {
        if (!eglMakeCurrent(display, surface, surface, context)) {
            const EGLint err = eglGetError();
            LOGW("XComponentRender: EglBindForGpuTeardown: makeCurrent(surface) err=0x%{public}x, "
                 "try surfaceless",
                 err);
        } else {
            LOGI("XComponentRender: EglBindForGpuTeardown: bound with window surface");
            return true;
        }
    }
    if (eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context)) {
        LOGI("XComponentRender: EglBindForGpuTeardown: bound surfaceless");
        return true;
    }
    LOGW("XComponentRender: EglBindForGpuTeardown: surfaceless makeCurrent failed err=0x%{public}x",
         eglGetError());
    return false;
}

bool XComponentRender::EglPrepareDraw() const {
    // Fast check without the mutex: if a teardown is in flight, skip this frame.
    // GPU unlock during hide uses EglBindForGpuTeardown instead.
    if (teardownPending_.load(std::memory_order_acquire)) {
        if (IsEglReady() || eglWindow == 0) {
            LOGI("XComponentRender: EglPrepareDraw: teardown pending, skipping frame");
            return false;
        }
    }

    // Read EGL handles under a brief lock window; we only hold the lock while copying pointers.
    EGLDisplay display;
    EGLSurface surface;
    EGLContext context;
    EGLNativeWindowType window;
    {
        std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
        display = eglDisplay;
        surface = eglSurface;
        context = eglContext;
        window  = eglWindow;
    }

    if (window == 0) {
        LOGE("XComponentRender: EglPrepareDraw: eglWindow invalidated");
        return false;
    }
    if (display == EGL_NO_DISPLAY || surface == EGL_NO_SURFACE || context == EGL_NO_CONTEXT) {
        // Try to re-init EGL using the last known native window.
        if (window != 0) {
            auto self = const_cast<XComponentRender *>(this);
            const bool ok = self->EglInit(reinterpret_cast<void *>(window));
            if (!ok) {
                LOGE("XComponentRender: EglPrepareDraw: EnsureEglInit failed, eglWindow=%{public}p",
                        reinterpret_cast<void *>(window));
                return false;
            }
            // Refresh snapshot after re-init.
            {
                std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
                display = eglDisplay;
                surface = eglSurface;
                context = eglContext;
            }
        } else {
            LOGE("XComponentRender: EglPrepareDraw: EGL not ready and eglWindow is null");
            return false;
        }
    }

    // eglMakeCurrent is called outside the mutex; EGL spec guarantees it is thread-safe
    // provided no other thread destroys the same context concurrently. After makeCurrent
    // we do a second teardownPending_ check: if InvalidateEglSurface raced and destroyed the
    // surface between our snapshot and here, abandon this frame rather than drawing on a
    // stale surface.
    if (!eglMakeCurrent(display, surface, surface, context)) {
        LOGE("XComponentRender: EglPrepareDraw: unable to make current");
        return false;
    }
    if (teardownPending_.load(std::memory_order_acquire)) {
        LOGI("XComponentRender: EglPrepareDraw: teardown raced with makeCurrent, unbinding and skipping frame");
        eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        return false;
    }

    if (newRenderer()) {
        // GPUs after Maleoon 920 use a different rendering method; an extra glClear fixes the
        // flash rendering problem of this model.
        glClear(GL_COLOR_BUFFER_BIT);
    }
    return true;
}

void XComponentRender::EglReleaseCurrentIfBound() const {
    EGLDisplay display;
    EGLContext context;
    {
        std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
        display = eglDisplay;
        context = eglContext;
    }
    if (display == EGL_NO_DISPLAY || context == EGL_NO_CONTEXT) {
        return;
    }
    if (eglGetCurrentContext() != context) {
        LOGI("XComponentRender: EglReleaseCurrentIfBound skip (not current on this thread)");
        return;
    }
    if (!eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)) {
        const EGLint err = eglGetError();
        LOGE("XComponentRender: EglReleaseCurrentIfBound failed err=0x%{public}x", err);
        return;
    }
    LOGI("XComponentRender: EglReleaseCurrentIfBound unbound");
}

bool XComponentRender::EglIsContextCurrent() const {
    EGLContext context;
    {
        std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
        context = eglContext;
    }
    return context != EGL_NO_CONTEXT && eglGetCurrentContext() == context;
}

bool XComponentRender::EglFinishDraw() const {
    // Fast check: skip swap if a teardown started between prepareDraw and now.
    if (teardownPending_.load(std::memory_order_acquire)) {
        LOGI("XComponentRender: EglFinishDraw: teardown pending, skipping swap");
        return false;
    }

    EGLDisplay display;
    EGLSurface surface;
    EGLNativeWindowType window;
    {
        std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
        display = eglDisplay;
        surface = eglSurface;
        window  = eglWindow;
    }

    if (window == 0 || display == EGL_NO_DISPLAY || surface == EGL_NO_SURFACE) {
        LOGE("XComponentRender: EglFinishDraw: eglDisplay or eglSurface is null");
        return false;
    }
    // eglSwapBuffers is called outside the mutex.
    if (!eglSwapBuffers(display, surface)) {
        const EGLint error = eglGetError();
        LOGE("XComponentRender: EglFinishDraw: eglSwapBuffers failed, error=0x%{public}x", error);
        auto self = const_cast<XComponentRender *>(this);
        self->InvalidateEglSurface();
        return false;
    }
    return true;
}

void XComponentRender::DrainEglGpuWorkBeforeSurfaceTeardown() {
    if (eglDisplay == EGL_NO_DISPLAY || eglSurface == EGL_NO_SURFACE || eglContext == EGL_NO_CONTEXT) {
        return;
    }

    // Tiered drain:
    //
    // Case A — context is already current on this thread (hide fires after last eglSwapBuffers
    //          without an intervening unbind): GPU commands were just submitted; glFinish is
    //          sufficient to drain. glFenceSync / eglWaitGL / eglWaitClient are all redundant
    //          after glFinish and add up to 500 ms of unnecessary blocking.
    //
    // Case B — context is NOT current (EglInit show-rebind, heavy cleanup, or first-ever call
    //          before any draw): the context was never made current on this thread since the last
    //          explicit unbind, so there are no pending GPU commands. eglDestroySurface handles
    //          any driver-side resource cleanup. Avoid the expensive makeCurrent + glFinish round-trip.
    if (eglGetCurrentContext() == eglContext) {
        // Case A: drain in-flight GPU work, then unbind.
        glFinish();
        // Drain Skiko's pending OhosTextureReleaseProc queue while EGL is still current;
        // otherwise the NWB/SurfaceBuffer refs are never Unreferenced (DMA sticky).
        DrainSkikoReleaseQueue();
        eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        LOGI("XComponentRender: DrainEglGpuWork: context-current path, glFinish done");
    } else {
        // Case B: context is NOT current on this thread.
        // Temporarily make it current, call glFinish to drain in-flight GPU work, and restore previous context.
        EGLContext prevContext = eglGetCurrentContext();
        EGLDisplay prevDisplay = eglGetCurrentDisplay();
        EGLSurface prevDraw = eglGetCurrentSurface(EGL_DRAW);
        EGLSurface prevRead = eglGetCurrentSurface(EGL_READ);

        if (eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            glFinish();
            DrainSkikoReleaseQueue();
            if (prevContext != EGL_NO_CONTEXT && prevContext != eglContext && prevDisplay != EGL_NO_DISPLAY) {
                eglMakeCurrent(prevDisplay, prevDraw, prevRead, prevContext);
            } else {
                eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            LOGI("XComponentRender: DrainEglGpuWork: context-not-current path, temporarily made current and glFinish done");
        } else {
            LOGE("XComponentRender: DrainEglGpuWork: context-not-current path, eglMakeCurrent failed");
        }
    }
}

void XComponentRender::DestroyStaleEglSurface() {
    if (eglDisplay == EGL_NO_DISPLAY || eglSurface == EGL_NO_SURFACE) {
        return;
    }
    DrainEglGpuWorkBeforeSurfaceTeardown();
    const EGLSurface surfaceToDestroy = eglSurface;
    eglSurface = EGL_NO_SURFACE;
    const bool destroyed = eglDestroySurface(eglDisplay, surfaceToDestroy);
    if (!destroyed) {
        LOGW("XComponentRender: DestroyStaleEglSurface: destroy failed, error=0x%{public}x", eglGetError());
    } else {
        LOGI("XComponentRender: DestroyStaleEglSurface: surface destroyed");
    }
}

void XComponentRender::InvalidateEglSurface() {
    // Signal draw hot-path to skip the current/next frame before acquiring the lock.
    teardownPending_.store(true, std::memory_order_release);
    std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
    DestroyStaleEglSurface();
    if (eglDisplay != EGL_NO_DISPLAY && eglGetCurrentContext() == eglContext && eglContext != EGL_NO_CONTEXT) {
        eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    LOGI("XComponentRender: InvalidateEglSurface: drained and destroyed surface on hide");
}

bool XComponentRender::ReleaseEGL() { return releaseEGL(); }

void XComponentRender::TerminateEGL() { terminateEGL(); }

bool XComponentRender::IsEglReady() const {
    return eglWindow != 0 && eglDisplay != EGL_NO_DISPLAY && eglSurface != EGL_NO_SURFACE &&
           eglContext != EGL_NO_CONTEXT;
}

bool XComponentRender::releaseEGL() {
    teardownPending_.store(true, std::memory_order_release);
    std::lock_guard<std::recursive_mutex> lock(gEglDisplayMutex);
    ReleaseNativeDvsync();
    bool displayTerminated = false;
    if (eglDisplay != EGL_NO_DISPLAY) {
        DestroyStaleEglSurface();
        if (eglContext != EGL_NO_CONTEXT) {
            if (eglGetCurrentContext() != eglContext) {
                if (eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, eglContext)) {
                    glFinish();
                    eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                } else {
                    LOGW("XComponentRender: releaseEGL: eglMakeCurrent (NO_SURFACE) failed. Surfaceless context may not be supported by driver.");
                }
            } else {
                glFinish();
                eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            eglDestroyContext(eglDisplay, eglContext);
            gLiveEglContexts.fetch_sub(1, std::memory_order_relaxed);
            eglContext = EGL_NO_CONTEXT;
            contextActive_.store(false, std::memory_order_relaxed);
        }

        // Patch behavior: In the patch, eglTerminate(eglDisplay) is called unconditionally.
        // But for multi-instance support, we only terminate if no more renders are active.
        //
        // The peer count comes from gLiveEglContexts, not from GetActiveRenderCount(): this
        // instance has already dropped its own entry above, so a zero here means "nobody else
        // holds a context". Querying the render map instead would take renderMapMutex_ while
        // gEglDisplayMutex is held, which is the opposite order from UseIfLive (map -> EGL) and
        // deadlocks against a concurrent EglInit.
        const int peerContexts = gLiveEglContexts.load(std::memory_order_relaxed);
        if (peerContexts <= 0) {
            LOGI("XComponentRender: releaseEGL: No more active renders, terminating EGL display");
            eglTerminate(eglDisplay);
            eglDisplay = EGL_NO_DISPLAY;
            eglConfig = EGL_NO_CONFIG_KHR;
            displayTerminated = true;
        } else {
            LOGI("XComponentRender: releaseEGL: %{public}d renders still active, keeping EGL display",
                 peerContexts);
        }
        LOGI("XComponentRender: DMA Surface released, Context cleaned.");
    }
    return displayTerminated;
}

void XComponentRender::RegisterFrameCallback() {
    if (!gFirstVsyncRequestedLogged.exchange(true)) {
        LOGI("RequestVsync: First vsync has requested");
    }
    OH_NativeXComponent_RegisterOnFrameCallback(component, OnFrameCallbackCB);
}

void XComponentRender::UnregisterFrameCallback() { OH_NativeXComponent_UnregisterOnFrameCallback(component); }

void XComponentRender::ReleaseNativeDvsync() {
    auto *vs = reinterpret_cast<OH_NativeVSync *>(dvsyncNative_);
    if (vs == nullptr) {
        LOGD("XComponentRender::ReleaseNativeDvsync: already null (render=%{public}p)", this);
        return;
    }
    LOGI("XComponentRender::ReleaseNativeDvsync: DVSyncSwitch(false)+Destroy (render=%{public}p vsync=%{public}p)",
         this, vs);
    (void)OH_NativeVSync_DVSyncSwitch(vs, false);
    OH_NativeVSync_Destroy(vs);
    dvsyncNative_ = nullptr;
}

void XComponentRender::SetNativeDvsyncEnabled(bool enable) {
    LOGI("XComponentRender::SetNativeDvsyncEnabled: enter enable=%{public}d render=%{public}p api=%{public}d",
         enable ? 1 : 0, this, OH_GetSdkApiVersion());
    if (OH_GetSdkApiVersion() < OHOS_SUPPORT_ABI_MIN) {
        LOGI("XComponentRender::SetNativeDvsyncEnabled: skip (api < %{public}d)", OHOS_SUPPORT_ABI_MIN);
        return;
    }
    if (!enable) {
        ReleaseNativeDvsync();
        LOGI("XComponentRender::SetNativeDvsyncEnabled: disabled (render=%{public}p)", this);
        return;
    }

    // Do NOT cast [eglWindow] to OHNativeWindow* and call OH_NativeWindow_GetSurfaceId: XComponent passes
    // a native object suitable for eglCreateWindowSurface(EGLNativeWindowType), which is not guaranteed to
    // be the same type / layout as OHNativeWindow — that mismatch caused SIGSEGV (SEGV_ACCERR) in the field.
    // Window-bound OH_NativeVSync_Create_ForAssociatedWindow requires a real surface id from OH_NativeWindow;
    // reintroduce that path only when the platform exposes a documented OHNativeWindow from this pipeline.
    auto *existing = reinterpret_cast<OH_NativeVSync *>(dvsyncNative_);
    if (existing != nullptr) {
        const int sw = OH_NativeVSync_DVSyncSwitch(existing, true);
        LOGI("%{public}s: reuse OH_NativeVSync_Create handle, DVSyncSwitch ret=%{public}d render=%{public}p",
             "XComponentRender::SetNativeDvsyncEnabled", sw, this);
        return;
    }

    static const char kTag[] = "cmp_dvsync";
    const unsigned int kTagLen = static_cast<unsigned int>(sizeof(kTag) - 1U);
    OH_NativeVSync *vsync = OH_NativeVSync_Create(kTag, kTagLen);
    if (vsync == nullptr) {
        LOGE("XComponentRender::SetNativeDvsyncEnabled: OH_NativeVSync_Create failed");
        return;
    }
    dvsyncNative_ = vsync;
    const int sw = OH_NativeVSync_DVSyncSwitch(vsync, true);
    LOGI("%{public}s: OH_NativeVSync_Create + DVSyncSwitch ret=%{public}d render=%{public}p",
         "XComponentRender::SetNativeDvsyncEnabled", sw, this);
}

} // namespace androidx::compose::ui::arkui::utils
