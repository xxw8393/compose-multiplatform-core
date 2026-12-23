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

#ifndef ANDROIDX_COMPOSE_UI_ARKUI_UTILS_XCOMPONENTRENDER_H
#define ANDROIDX_COMPOSE_UI_ARKUI_UTILS_XCOMPONENTRENDER_H

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <ace/xcomponent/native_interface_xcomponent.h>
#include <atomic>
#include <string>

typedef void (*OH_NativeXComponent_OnFrameCallback)(OH_NativeXComponent *component, uint64_t timestamp,
                                                    uint64_t targetTimestamp);

namespace androidx::compose::ui::arkui::utils {
typedef struct ArkUIViewController ArkUIViewController;
class XComponentRender {
public:
    explicit XComponentRender(OH_NativeXComponent *nativeXComponent);
    ~XComponentRender();

    bool EglInit(void *window);
    bool EglPrepareDraw() const;
    /**
     * Bind EGL for hide/teardown GPU unlock purge+DMA drain only.
     * Unlike [EglPrepareDraw], ignores teardownPending_ and never recreates a surface via EglInit.
     * Prefer window surface when still alive; else surfaceless makeCurrent(context).
     * Must not be used for normal frames (would race InvalidateEglSurface).
     */
    bool EglBindForGpuTeardown() const;
    bool EglFinishDraw() const;
    /**
     * If this render's EGL context is current on the calling thread, unbind it
     * (NO_SURFACE / NO_CONTEXT). Required before another thread can eglMakeCurrent
     * the same context (EGL_BAD_ACCESS otherwise) — e.g. serial→parallel resume.
     */
    void EglReleaseCurrentIfBound() const;
    /** True when this render's EGL context is current on the calling thread. */
    bool EglIsContextCurrent() const;

    bool IsEglReady() const;
    /** Light hide: drain GPU work and destroy EGLSurface; context/display unchanged. */
    void InvalidateEglSurface();
    /** @return true when the shared EGL display was terminated (no renders remain). */
    bool ReleaseEGL();
    void TerminateEGL();

    void RegisterFrameCallback();
    void UnregisterFrameCallback();

    /** Native DVSync (OH_NativeVSync_DVSyncSwitch); [enable] false releases resources.
     * API < 14 no-op (CAPI starting revision). */
    void SetNativeDvsyncEnabled(bool enable);
    void ReleaseNativeDvsync();

    std::string const id;
    OH_NativeXComponent *const component;
    ArkUIViewController *controller = nullptr;
    /** OHNativeWindow* from OnSurfaceCreated. Not the EGLSurface. */
    void *nativeWindow = nullptr;

    /**
     * @return true when this render still holds an EGL context (not yet released).
     *
     * Mirrors (eglContext != EGL_NO_CONTEXT) but through an atomic flag: the census in
     * XComponentHolder::GetActiveRenderCount() reads this under renderMapMutex_, while eglContext
     * is written under gEglDisplayMutex (EglInit/releaseEGL/terminateEGL), so reading eglContext
     * across that boundary would be a data race.
     */
    bool HasActiveContext() const { return contextActive_.load(std::memory_order_relaxed); }

private:
    EGLNativeWindowType eglWindow;
    EGLSurface eglSurface = EGL_NO_SURFACE;
    EGLContext eglContext = EGL_NO_CONTEXT;
    static EGLDisplay eglDisplay;
    static EGLConfig eglConfig;
    // The XComponent callback structs live as process-wide statics in the .cpp: OH_NativeXComponent
    // retains the registered pointer past this object's lifetime.
    /** OH_NativeVSync* for DVSync; opaque to header consumers. */
    void *dvsyncNative_ = nullptr;
    /**
     * Set to true before any EGL teardown (InvalidateEglSurface / releaseEGL / terminateEGL);
     * cleared only on successful EglInit. Draw hot-path checks this without holding the mutex
     * so it can skip one frame rather than contend on the lock.
     */
    std::atomic<bool> teardownPending_{false};
    /** Tracks (eglContext != EGL_NO_CONTEXT) for the cross-thread census; see HasActiveContext(). */
    std::atomic<bool> contextActive_{false};

    bool releaseEGL();
    void terminateEGL();
    /** Binds this render's surface/context, drains GPU work, then unbinds. */
    void DrainEglGpuWorkBeforeSurfaceTeardown();
    /** Destroys a stale EGLSurface after GPU work has drained (show rebind / heavy cleanup). */
    void DestroyStaleEglSurface();
};
} // namespace androidx::compose::ui::arkui::utils

#endif