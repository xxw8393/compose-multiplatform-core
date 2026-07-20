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
#include "xcomponent_constant.h"
#include "xcomponent_holder.h"
#include "xcomponent_log.h"
#include "xcomponent_utils.h"
#include "deviceinfo.h"
#include <GLES3/gl3.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <native_vsync/native_vsync.h>
#include <cstdlib>
#include <cstring>

using namespace androidx::compose::ui::arkui::utils::XComponentUtils;

namespace androidx::compose::ui::arkui::utils {

EGLDisplay XComponentRender::eglDisplay = EGL_NO_DISPLAY;
EGLConfig XComponentRender::eglConfig = EGL_NO_CONFIG_KHR;

#define NEW_RENDERER_PREFIX "Maleoon "
#define NEW_RENDERER_MIN_VERSION "Maleoon 920"
#define OHOS_SUPPORT_ABI_MIN 14

static int isNewRenderer = -1;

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
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller == nullptr) {
        LOGE("XComponentRender: OnFrameCallbackCB: controller is null for component %{public}p", component);
        return;
    }
    ArkUIViewController_onFrame(controller, timestamp, targetTimestamp);
}

static void OnSurfaceCreatedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceCreatedCB, component=%{public}p, window=%{public}p", component, window);
    OH_NativeXComponent_RegisterOnFrameCallback(component, OnFrameCallbackCB);

    if (component == nullptr || window == nullptr) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: component or window is null");
        return;
    }

    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    if (render == nullptr) {
        LOGE("XComponentRender: OnSurfaceCreatedCB: render is null");
        return;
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
}
static void OnSurfaceChangedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceChangedCB");
    if (component == nullptr || window == nullptr) {
        LOGE("XComponentRender: OnSurfaceChangedCB: component or window is null");
        return;
    }

    uint64_t width;
    uint64_t height;
    int32_t result = OH_NativeXComponent_GetXComponentSize(component, window, &width, &height);
    if (result != OH_NATIVEXCOMPONENT_RESULT_SUCCESS) {
        LOGE("XComponentRender: OnSurfaceChangedCB: unable to get component size");
        return;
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
    if (render != nullptr && window != nullptr) {
        if (!render->IsEglReady()) {
            if (!render->EglInit(window)) {
                LOGE("XComponentRender: OnSurfaceShowCB: EglInit failed");
            }
        }
    }
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onSurfaceShow(controller);
}

static void OnSurfaceHideCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceHideCB, component=%{public}p", component);
    // Do not ReleaseEGL directly here; let ArkUIViewController handle it with a delay.
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    if (controller != nullptr) {
        ArkUIViewController_onSurfaceHide(controller);
    } else {
        LOGE("XComponentRender: OnSurfaceHideCB: controller is null");
        // If the controller is gone, release immediately for safety.
        auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
        if (render != nullptr) {
            render->ReleaseEGL();
        }
    }
}

static void OnSurfaceDestroyedCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnSurfaceDestroyedCB");
    OH_NativeXComponent_UnregisterOnFrameCallback(component);

    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onSurfaceDestroyed(controller);

    auto render = XComponentHolder::GetInstance()->GetXComponentRender(component);
    // render is nullable, but it has no effect to delete a nullptr.
    delete render;
}

// Events are currently dispatched from the ArkView layer.
static void DispatchTouchEventCB(OH_NativeXComponent *component, void *window) {}

static void OnFocusEventCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnFocusEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onFocusEvent(controller);
}

static void OnKeyEventCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: OnKeyEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_onKeyEvent(controller);
}

static void DispatchMouseEventCB(OH_NativeXComponent *component, void *window) {
    LOGI("XComponentRender: DispatchMouseEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_dispatchMouseEvent(controller);
}
static void DispatchHoverEventCB(OH_NativeXComponent *component, bool isHover) {
    LOGI("XComponentRender: DispatchHoverEventCB");
    auto controller = XComponentHolder::GetInstance()->GetArkUIViewController(component);
    ArkUIViewController_dispatchHoverEvent(controller);
}

XComponentRender::XComponentRender(OH_NativeXComponent *nativeXComponent)
    : id(XComponentUtils::GetXComponentId(nativeXComponent)), component(nativeXComponent),
      callback{.OnSurfaceCreated = OnSurfaceCreatedCB,
               .OnSurfaceChanged = OnSurfaceChangedCB,
               .OnSurfaceDestroyed = OnSurfaceDestroyedCB,
               .DispatchTouchEvent = DispatchTouchEventCB},
      mouseCallback{.DispatchMouseEvent = DispatchMouseEventCB, .DispatchHoverEvent = DispatchHoverEventCB} {

    OH_NativeXComponent_RegisterCallback(this->component, &callback);
    OH_NativeXComponent_RegisterSurfaceShowCallback(this->component, OnSurfaceShowCB);
    OH_NativeXComponent_RegisterSurfaceHideCallback(this->component, OnSurfaceHideCB);
    OH_NativeXComponent_RegisterFocusEventCallback(this->component, OnFocusEventCB);
    OH_NativeXComponent_RegisterKeyEventCallback(this->component, OnKeyEventCB);
    OH_NativeXComponent_RegisterMouseEventCallback(this->component, &mouseCallback);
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
    XComponentHolder::GetInstance()->RemoveXComponentRender(this->id);
    terminateEGL();
};

void XComponentRender::terminateEGL() {
    LOGI("XComponentRender: terminateEGL, display=%{public}p, surface=%{public}p, context=%{public}p",
         eglDisplay,
         eglSurface,
         eglContext);
    if (eglDisplay != EGL_NO_DISPLAY) {
        if (eglGetCurrentContext() == eglContext) {
            LOGI("XComponentRender: terminateEGL: unbinding current context");
            eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }

        if (eglSurface != EGL_NO_SURFACE) {
            eglDestroySurface(eglDisplay, eglSurface);
            eglSurface = EGL_NO_SURFACE;
        }
        if (eglContext != EGL_NO_CONTEXT) {
            eglDestroyContext(eglDisplay, eglContext);
            eglContext = EGL_NO_CONTEXT;
        }
    }
}

bool XComponentRender::EglInit(void *window) {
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
        if (eglSurface != EGL_NO_SURFACE) {
            eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            eglDestroySurface(eglDisplay, eglSurface);
            eglSurface = EGL_NO_SURFACE;
        }
        eglSurface = eglCreateWindowSurface(eglDisplay, eglConfig, eglWindow, NULL);
        if (eglSurface == EGL_NO_SURFACE) {
            EGLint error = eglGetError();
            LOGW("%{public}s: unable to recreate EGL surface, error=0x%{public}x. Will terminate EGL and retry full init.",
                 "XComponentRender: EglInit",
                 error);
            // 这里不调用 terminateEGL，因为可能还有其他实例在用 eglDisplay
            if (eglGetCurrentContext() == eglContext) {
                eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            if (eglContext != EGL_NO_CONTEXT) {
                eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL_NO_CONTEXT;
            }
        } else {
            LOGI("XComponentRender: EglInit: reused Context and recreated Surface successfully, surface=%{public}p", eglSurface);
            return true;
        }
    }

    LOGI("XComponentRender: EglInit: starting full EGL initialization");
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

    LOGI("%{public}s: full initialization successful, display=%{public}p, surface=%{public}p, context=%{public}p",
         "XComponentRender: EglInit",
         eglDisplay,
         eglSurface,
         eglContext);
    return true;
}

bool XComponentRender::EglPrepareDraw() const {
    if (eglDisplay == EGL_NO_DISPLAY || eglSurface == EGL_NO_SURFACE || eglContext == EGL_NO_CONTEXT) {
        // Try to re-init EGL using the last known native window.
        if (eglWindow != 0) {
            auto self = const_cast<XComponentRender *>(this);
            const bool ok = self->EglInit(reinterpret_cast<void *>(eglWindow));
            if (!ok) {
                LOGE("XComponentRender: EglPrepareDraw: EnsureEglInit failed, eglWindow=%{public}p",
                        reinterpret_cast<void *>(eglWindow));
                return false;
            }
        } else {
            LOGE("XComponentRender: EglPrepareDraw: EGL not ready and eglWindow is null");
            return false;
        }
    }

    if (!eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
        LOGE("XComponentRender: EglPrepareDraw: unable to make current");
        return false;
    }

    if (newRenderer()) {
        // 华为在 Maleoon 920 之后使用了不同的渲染方式，对此增加 glClear 解决此型号屏闪渲染问题。
        glClear(GL_COLOR_BUFFER_BIT);
    }
    return true;
}

bool XComponentRender::EglFinishDraw() const {
    if (eglDisplay == EGL_NO_DISPLAY || eglSurface == EGL_NO_SURFACE) {
        LOGE("XComponentRender: EglFinishDraw: eglDisplay or eglSurface is null");
        return false;
    }
    eglSwapBuffers(eglDisplay, eglSurface);
    return true;
}

void XComponentRender::ReleaseEGL() { releaseEGL(); }

void XComponentRender::TerminateEGL() { terminateEGL(); }

bool XComponentRender::IsEglReady() const {
    return eglDisplay != EGL_NO_DISPLAY && eglSurface != EGL_NO_SURFACE && eglContext != EGL_NO_CONTEXT;
}

void XComponentRender::releaseEGL() {
    ReleaseNativeDvsync();
    if (eglDisplay != EGL_NO_DISPLAY) {
        if (eglGetCurrentContext() == eglContext && eglContext != EGL_NO_CONTEXT) {
            LOGI("XComponentRender: releaseEGL: unbinding current context");
            eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
        if (eglSurface != EGL_NO_SURFACE) {
            eglDestroySurface(eglDisplay, eglSurface);
            eglSurface = EGL_NO_SURFACE;
        }
        if (eglContext != EGL_NO_CONTEXT) {
            eglDestroyContext(eglDisplay, eglContext);
            eglContext = EGL_NO_CONTEXT;
        }

        // Patch behavior: In the patch, eglTerminate(eglDisplay) is called unconditionally.
        // But for multi-instance support, we only terminate if no more renders are active.
        if (XComponentHolder::GetInstance()->GetRenderCount() == 0) {
            LOGI("XComponentRender: releaseEGL: No more active renders, terminating EGL display");
            eglTerminate(eglDisplay);
            eglDisplay = EGL_NO_DISPLAY;
            eglConfig = EGL_NO_CONFIG_KHR;
        } else {
            LOGI("XComponentRender: releaseEGL: %{public}zu renders still active, keeping EGL display",
                 XComponentHolder::GetInstance()->GetRenderCount());
        }
        LOGI("XComponentRender: DMA Surface released, Context cleaned.");
    }
}

void XComponentRender::RegisterFrameCallback() {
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
