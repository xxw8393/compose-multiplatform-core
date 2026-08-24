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

#include "arkui_utils_export.h"
#include "arkui_view_controller_wrapper.h"
#include "napi/native_api.h"
#include "xcomponent_common.h"
#include "xcomponent_holder.h"
#include "xcomponent_log.h"
#include "xcomponent_render.h"
#include "deviceinfo.h"
#include <ace/xcomponent/native_interface_xcomponent.h>
#include <arkui/native_type.h>
#include <rawfile/raw_file_manager.h>
#include <cstdint>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <unordered_map>

using ArkUiAccessibilityProvider = void;

#define ARKUI_UTILS_EXPORT(name) androidx_compose_ui_arkui_utils_##name

extern "C" __attribute__((weak)) ArkUI_NodeHandle org_jetbrains_skia_RenderNode__1nRenderNodeGetNodeHandle(
    void *ptr);

namespace {
std::mutex g_nodeHandlesMutex;

enum NodeHandleSource {
    NODE_HANDLE_SOURCE_ARKTS_FRAME_NODE = 1,
    NODE_HANDLE_SOURCE_FUSION_RENDER_NODE = 2,
};

struct NodeHandleEntry {
    void *handle = nullptr;
    int source = 0;
};

std::unordered_map<std::string, NodeHandleEntry> g_nodeHandles;
std::unordered_map<std::string, ArkUiAccessibilityProvider *> g_fallbackProviders;

using GetNativeAccessibilityProviderFn = int32_t (*)(ArkUI_NodeHandle *, ArkUiAccessibilityProvider **);
using CreateAccessibilityProviderFn = ArkUiAccessibilityProvider *(*)(ArkUI_NodeHandle);
using DisposeAccessibilityProviderFn = void (*)(ArkUiAccessibilityProvider *);
using GetRenderNodeHandleFn = ArkUI_NodeHandle (*)(void *);

void *ResolveAceLibHandle() {
    static void *handle = []() -> void* {
        void *resolved = dlopen("libace_" "n" "dk.z.so", RTLD_LAZY);
        if (resolved == nullptr) {
            LOGW("ResolveAceLibHandle dlopen failed");
        }
        return resolved;
    }();
    return handle;
}

template <typename T>
T ResolveAceLibSymbol(const char *symbolName) {
    void *handle = ResolveAceLibHandle();
    if (handle == nullptr) {
        return nullptr;
    }
    auto symbol = dlsym(handle, symbolName);
    if (symbol == nullptr) {
        LOGD("ResolveAceLibSymbol dlsym failed symbol=%{public}s", symbolName);
        return nullptr;
    }
    return reinterpret_cast<T>(symbol);
}

GetNativeAccessibilityProviderFn ResolveGetNativeAccessibilityProvider() {
    static GetNativeAccessibilityProviderFn fn = []() -> GetNativeAccessibilityProviderFn {
        return ResolveAceLibSymbol<GetNativeAccessibilityProviderFn>(
            "OH_ArkUI_NativeModule_GetNativeAccessibilityProvider");
    }();
    return fn;
}

CreateAccessibilityProviderFn ResolveCreateAccessibilityProvider() {
    static CreateAccessibilityProviderFn fn = []() -> CreateAccessibilityProviderFn {
        return ResolveAceLibSymbol<CreateAccessibilityProviderFn>("OH_ArkUI_AccessibilityProvider_Create");
    }();
    return fn;
}

DisposeAccessibilityProviderFn ResolveDisposeAccessibilityProvider() {
    static DisposeAccessibilityProviderFn fn = []() -> DisposeAccessibilityProviderFn {
        return ResolveAceLibSymbol<DisposeAccessibilityProviderFn>("OH_ArkUI_AccessibilityProvider_Dispose");
    }();
    return fn;
}

GetRenderNodeHandleFn ResolveGetRenderNodeHandle() {
    return org_jetbrains_skia_RenderNode__1nRenderNodeGetNodeHandle;
}

const char *NodeHandleSourceName(int source) {
    switch (source) {
        case NODE_HANDLE_SOURCE_ARKTS_FRAME_NODE:
            return "ArkTSFrameNode";
        case NODE_HANDLE_SOURCE_FUSION_RENDER_NODE:
            return "FusionRenderNode";
        default:
            return "Unknown";
    }
}

bool ShouldReuseNodeHandle(const char *composeId, void *nodeHandle, const NodeHandleEntry &entry, int source) {
    if (entry.handle != nodeHandle || entry.source != source) {
        return false;
    }
    LOGD(
        "registerNodeHandle reuse composeId=%{public}s nodeHandle=%{public}p source=%{public}s",
        composeId,
        nodeHandle,
        NodeHandleSourceName(source));
    return true;
}

bool ShouldKeepHigherPriorityNodeHandle(
    const char *composeId,
    void *nodeHandle,
    const NodeHandleEntry &entry,
    int source) {
    if (entry.source <= source) {
        return false;
    }
    LOGW(
        "registerNodeHandle skip low priority composeId=%{public}s old=%{public}p oldSource=%{public}s",
        composeId,
        entry.handle,
        NodeHandleSourceName(entry.source));
    LOGW(
        "registerNodeHandle skip low priority new=%{public}p newSource=%{public}s",
        nodeHandle,
        NodeHandleSourceName(source));
    return true;
}

void TakeFallbackProviderLocked(const char *composeId, ArkUiAccessibilityProvider **provider) {
    auto providerIterator = g_fallbackProviders.find(composeId);
    if (providerIterator == g_fallbackProviders.end()) {
        return;
    }
    *provider = providerIterator->second;
    g_fallbackProviders.erase(providerIterator);
}

void DisposeFallbackProvider(const char *composeId, ArkUiAccessibilityProvider *provider) {
    if (provider == nullptr) {
        return;
    }
    auto disposeFn = ResolveDisposeAccessibilityProvider();
    if (disposeFn != nullptr) {
        disposeFn(provider);
        return;
    }
    LOGW(
        "registerNodeHandle fallback dispose missing composeId=%{public}s provider=%{public}p",
        composeId,
        provider);
}

void LogNodeHandleOverwrite(const char *composeId, const NodeHandleEntry &entry, void *nodeHandle, int source) {
    LOGD(
        "registerNodeHandle overwrite composeId=%{public}s old=%{public}p oldSource=%{public}s",
        composeId,
        entry.handle,
        NodeHandleSourceName(entry.source));
    LOGD(
        "registerNodeHandle overwrite new=%{public}p newSource=%{public}s",
        nodeHandle,
        NodeHandleSourceName(source));
}

bool TryUpdateNodeHandleLocked(
    const char *composeId,
    void *nodeHandle,
    int source,
    ArkUiAccessibilityProvider **staleProvider) {
    auto oldEntry = g_nodeHandles.find(composeId);
    if (oldEntry != g_nodeHandles.end()) {
        const auto &entry = oldEntry->second;
        if (ShouldReuseNodeHandle(composeId, nodeHandle, entry, source)) {
            return false;
        }
        if (ShouldKeepHigherPriorityNodeHandle(composeId, nodeHandle, entry, source)) {
            return false;
        }
        TakeFallbackProviderLocked(composeId, staleProvider);
        LogNodeHandleOverwrite(composeId, entry, nodeHandle, source);
    }
    g_nodeHandles[composeId] = {nodeHandle, source};
    return true;
}

void RegisterNodeHandleWithSource(const char *composeId, void *nodeHandle, int source) {
    if (composeId == nullptr || nodeHandle == nullptr) {
        LOGE("registerNodeHandle invalid composeId=%{public}p nodeHandle=%{public}p", composeId, nodeHandle);
        return;
    }
    ArkUiAccessibilityProvider *staleProvider = nullptr;
    bool updated = false;
    {
        std::lock_guard<std::mutex> lock(g_nodeHandlesMutex);
        updated = TryUpdateNodeHandleLocked(composeId, nodeHandle, source, &staleProvider);
    }
    DisposeFallbackProvider(composeId, staleProvider);
    if (!updated) {
        return;
    }
    LOGD(
        "registerNodeHandle composeId=%{public}s nodeHandle=%{public}p source=%{public}s",
        composeId,
        nodeHandle,
        NodeHandleSourceName(source));
}

void *FindNodeHandle(const char *composeId) {
    std::lock_guard<std::mutex> lock(g_nodeHandlesMutex);
    auto iterator = g_nodeHandles.find(composeId);
    if (iterator == g_nodeHandles.end()) {
        return nullptr;
    }
    return iterator->second.handle;
}

ArkUiAccessibilityProvider *FindFallbackProvider(const char *composeId) {
    std::lock_guard<std::mutex> lock(g_nodeHandlesMutex);
    auto providerIterator = g_fallbackProviders.find(composeId);
    if (providerIterator == g_fallbackProviders.end()) {
        return nullptr;
    }
    LOGD(
        "providerFromComposeId reuse fallback composeId=%{public}s provider=%{public}p",
        composeId,
        providerIterator->second);
    return providerIterator->second;
}

ArkUiAccessibilityProvider *GetNativeProvider(const char *composeId, ArkUI_NodeHandle handle) {
    auto fn = ResolveGetNativeAccessibilityProvider();
    if (fn == nullptr) {
        LOGD("providerFromComposeId native provider unavailable composeId=%{public}s", composeId);
        return nullptr;
    }
    ArkUiAccessibilityProvider *provider = nullptr;
    int32_t result = fn(&handle, &provider);
    LOGD(
        "providerFromComposeId composeId=%{public}s result=%{public}d provider=%{public}p",
        composeId,
        result,
        provider);
    return provider;
}

ArkUiAccessibilityProvider *CreateFallbackProvider(const char *composeId, ArkUI_NodeHandle handle) {
    auto createFn = ResolveCreateAccessibilityProvider();
    if (createFn == nullptr) {
        LOGW("providerFromComposeId create function unavailable composeId=%{public}s", composeId);
        return nullptr;
    }
    auto provider = createFn(handle);
    LOGD(
        "providerFromComposeId create fallback composeId=%{public}s provider=%{public}p",
        composeId,
        provider);
    if (provider != nullptr) {
        std::lock_guard<std::mutex> lock(g_nodeHandlesMutex);
        g_fallbackProviders[composeId] = provider;
    }
    return provider;
}
}

#include <multimedia/image_framework/image/image_source_native.h>
#include <multimedia/image_framework/image/pixelmap_native.h>
#include <multimedia/image_framework/image_mdk_common.h>
#include <native_buffer/native_buffer.h>
#include <hiappevent/hiappevent.h>

#include <cstring>
#include <mutex>
#include <new>
#include <unistd.h>
#include <vector>

namespace {

struct DecodeBufferHandle {
    OH_PixelmapNative *pixelmap = nullptr;
    OH_NativeBuffer *nativeBuffer = nullptr;
};

struct DecodedPixelmapResult {
    OH_PixelmapNative *pixelmap = nullptr;
    OH_NativeBuffer *nativeBuffer = nullptr;
};

// Some OHOS image decode paths are not stable under high parallelism in native layer.
// Serialize decode-to-pixelmap to avoid native crashes (SIGSEGV) when DMA decode is enabled.
std::mutex gDecodeBufferHandleMutex;

bool PeekImageSizeFromImageSource(
    OH_ImageSourceNative *imageSource,
    uint32_t *outWidth,
    uint32_t *outHeight
) {
    if (imageSource == nullptr || outWidth == nullptr || outHeight == nullptr) {
        return false;
    }
    OH_ImageSource_Info *info = nullptr;
    Image_ErrorCode err = OH_ImageSourceInfo_Create(&info);
    if (err != IMAGE_SUCCESS || info == nullptr) {
        return false;
    }
    err = OH_ImageSourceNative_GetImageInfo(imageSource, 0, info);
    uint32_t width = 0U;
    uint32_t height = 0U;
    if (err == IMAGE_SUCCESS) {
        err = OH_ImageSourceInfo_GetWidth(info, &width);
    }
    if (err == IMAGE_SUCCESS) {
        err = OH_ImageSourceInfo_GetHeight(info, &height);
    }
    OH_ImageSourceInfo_Release(info);
    if (err != IMAGE_SUCCESS || width == 0U || height == 0U) {
        return false;
    }
    *outWidth = width;
    *outHeight = height;
    return true;
}

const char *NormalizeRawFilePath(const char *path) {
    if (path == nullptr) {
        return nullptr;
    }
    static constexpr const char kPrefix[] = "rawfile/";
    return strncmp(path, kPrefix, sizeof(kPrefix) - 1U) == 0
        ? path + sizeof(kPrefix) - 1U
        : path;
}

bool CreateImageSourceFromRawFilePath(
    NativeResourceManager *manager,
    const char *path,
    OH_ImageSourceNative **outSource
) {
    if (manager == nullptr || path == nullptr || outSource == nullptr) {
        return false;
    }
    *outSource = nullptr;
    const char *normalizedPath = NormalizeRawFilePath(path);
    if (normalizedPath == nullptr || normalizedPath[0] == '\0') {
        return false;
    }
    RawFile *rawFile = OH_ResourceManager_OpenRawFile(manager, normalizedPath);
    if (rawFile == nullptr) {
        return false;
    }
    RawFileDescriptor descriptor{};
    const bool gotDescriptor = OH_ResourceManager_GetRawFileDescriptorData(rawFile, &descriptor);
    OH_ResourceManager_CloseRawFile(rawFile);
    if (!gotDescriptor) {
        return false;
    }
    const Image_ErrorCode err = OH_ImageSourceNative_CreateFromRawFile(&descriptor, outSource);
    OH_ResourceManager_ReleaseRawFileDescriptorData(&descriptor);
    return err == IMAGE_SUCCESS && *outSource != nullptr;
}

bool DecodeToPixelmapNative(const uint8_t *data, size_t size, DecodedPixelmapResult *outResult) {
    if (outResult == nullptr) return false;
    outResult->pixelmap = nullptr;
    outResult->nativeBuffer = nullptr;
    if (data == nullptr || size == 0U) return false;

    std::vector<uint8_t> dataCopy(size);
    memcpy(dataCopy.data(), data, size);

    OH_ImageSourceNative *imageSource = nullptr;
    Image_ErrorCode err = OH_ImageSourceNative_CreateFromData(dataCopy.data(), size, &imageSource);
    if (err != IMAGE_SUCCESS || imageSource == nullptr) {
        LOGE("DecodeToPixelmapNative: CreateFromData err=%{public}d source=%{public}p", err, imageSource);
        if (imageSource != nullptr) {
            OH_ImageSourceNative_Release(imageSource);
        }
        return false;
    }

    OH_DecodingOptions *opts = nullptr;
    err = OH_DecodingOptions_Create(&opts);
    if (err != IMAGE_SUCCESS || opts == nullptr) {
        LOGE("DecodeToPixelmapNative: DecodingOptions_Create err=%{public}d opts=%{public}p", err, opts);
        OH_ImageSourceNative_Release(imageSource);
        return false;
    }

    // DMA-only decode (patch contract): NV21 + SDR + IMAGE_ALLOCATOR_TYPE_DMA. No non-DMA branches
    // in native; Kotlin / demo turns off DMA or uses Skia when this path is unsuitable.
    err = OH_DecodingOptions_SetPixelFormat(opts, PIXEL_FORMAT_NV21);
    if (err != IMAGE_SUCCESS) {
        LOGE("DecodeToPixelmapNative: SetPixelFormat(NV21) err=%{public}d", err);
        OH_DecodingOptions_Release(opts);
        OH_ImageSourceNative_Release(imageSource);
        return false;
    }
    (void)OH_DecodingOptions_SetDesiredDynamicRange(opts, IMAGE_DYNAMIC_RANGE_SDR);

    OH_PixelmapNative *pixelmap = nullptr;
    err = OH_ImageSourceNative_CreatePixelmapUsingAllocator(imageSource, opts, IMAGE_ALLOCATOR_TYPE_DMA, &pixelmap);
    OH_DecodingOptions_Release(opts);
    OH_ImageSourceNative_Release(imageSource);
    if (err != IMAGE_SUCCESS || pixelmap == nullptr) {
        LOGE("%{public}s err=%{public}d pixelmap=%{public}p",
             "DecodeToPixelmapNative: CreatePixelmapUsingAllocator(DMA)",
             err,
             pixelmap);
        if (pixelmap != nullptr) {
            OH_PixelmapNative_Release(pixelmap);
        }
        return false;
    }

    OH_NativeBuffer *nativeBuffer = nullptr;
    err = OH_PixelmapNative_GetNativeBuffer(pixelmap, &nativeBuffer);
    if (err != IMAGE_SUCCESS || nativeBuffer == nullptr) {
        LOGE("DecodeToPixelmapNative: GetNativeBuffer err=%{public}d nativeBuffer=%{public}p", err, nativeBuffer);
        OH_PixelmapNative_Release(pixelmap);
        return false;
    }

    outResult->pixelmap = pixelmap;
    outResult->nativeBuffer = nativeBuffer;
    return true;
}

} // namespace

EXTERN_C_START
void *ARKUI_UTILS_EXPORT(decodeToSurfaceBuffer)(const uint8_t *data, size_t size) {
    std::lock_guard<std::mutex> lock(gDecodeBufferHandleMutex);
    DecodedPixelmapResult result;
    if (!DecodeToPixelmapNative(data, size, &result)) {
        LOGE("decodeToSurfaceBuffer: decode failed");
        return nullptr;
    }
    auto refResult = OH_NativeBuffer_Reference(result.nativeBuffer);
    if (refResult != 0) {
        LOGE("decodeToSurfaceBuffer: native buffer reference failed ret=%{public}d", refResult);
        OH_PixelmapNative_Release(result.pixelmap);
        return nullptr;
    }
    OH_PixelmapNative_Release(result.pixelmap);
    return reinterpret_cast<void *>(result.nativeBuffer);
}

void androidx_compose_ui_arkui_utils_releaseSurfaceBuffer(void *surfaceBuffer) {
    if (surfaceBuffer == nullptr) {
        return;
    }
    auto *nativeBuffer = reinterpret_cast<OH_NativeBuffer *>(surfaceBuffer);
    auto unrefResult = OH_NativeBuffer_Unreference(nativeBuffer);
    if (unrefResult != 0) {
        LOGE("releaseSurfaceBuffer: native buffer unreference failed ret=%{public}d", unrefResult);
    }
}

int ARKUI_UTILS_EXPORT(peekImageSizeFromRawFile)(
    void *nativeResourceManager,
    const char *path,
    uint32_t *outWidth,
    uint32_t *outHeight
) {
    OH_ImageSourceNative *imageSource = nullptr;
    if (!CreateImageSourceFromRawFilePath(
            reinterpret_cast<NativeResourceManager *>(nativeResourceManager),
            path,
            &imageSource)) {
        OH_LOG_Print(
            LOG_APP,
            LOG_WARN,
            1000,
            "ComposeImageDecode",
            "resource image size peek failed path=%{public}s",
            path == nullptr ? "null" : path);
        return 0;
    }
    const bool ok = PeekImageSizeFromImageSource(imageSource, outWidth, outHeight);
    OH_ImageSourceNative_Release(imageSource);
    return ok ? 1 : 0;
}

void androidx_compose_ui_arkui_utils_init(napi_env env, napi_value exports) {
    LOGD("androidx_compose_ui_arkui_utils_init: start");
    auto holder = androidx::compose::ui::arkui::utils::XComponentHolder::GetInstance();
    holder->InitXComponent(env, exports);
}
napi_value androidx_compose_ui_arkui_utils_wrapped(napi_env env, void *nativeController) {
    LOGD("androidx_compose_ui_arkui_utils_wrapped: start");
    return androidx::compose::ui::arkui::utils::ArkUIViewControllerWrapper::Wrapped(reinterpret_cast<napi_env>(env),
                                                                                    nativeController);
}

int androidx_compose_ui_arkui_utils_unwrapController(
    napi_env env,
    napi_value value,
    void **nativeController) {
    return androidx::compose::ui::arkui::utils::ArkUIViewControllerWrapper::Unwrap(
        env,
        value,
        nativeController);
}

Boolean androidx_compose_ui_arkui_utils_xcomponent_prepareDraw(void *render) {
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    return xComponentRender->EglPrepareDraw();
}

Boolean androidx_compose_ui_arkui_utils_xcomponent_finishDraw(void *render) {
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    return xComponentRender->EglFinishDraw();
}

Boolean androidx_compose_ui_arkui_utils_xcomponent_isEglReady(void *render) {
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    return xComponentRender->IsEglReady();
}

void androidx_compose_ui_arkui_utils_xcomponent_releaseEGL(void *render) {
    LOGD("androidx_compose_ui_arkui_utils_xcomponent_releaseEGL render(%{public}p)", render);
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    xComponentRender->ReleaseEGL();
}

void androidx_compose_ui_arkui_utils_xcomponent_registerFrameCallback(void *render) {
    LOGD("androidx_compose_ui_arkui_utils_xcomponent_registerFrameCallback render(%{public}p)", render);
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    xComponentRender->RegisterFrameCallback();
}

void androidx_compose_ui_arkui_utils_xcomponent_unregisterFrameCallback(void *render) {
    LOGD("androidx_compose_ui_arkui_xcomponent_c_unregisterFrameCallback render(%{public}p)", render);
    auto xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    xComponentRender->UnregisterFrameCallback();
}

void androidx_compose_ui_arkui_utils_native_dvsync_set_enabled(void *render, int enable) {
    LOGI("androidx_compose_ui_arkui_utils_native_dvsync_set_enabled: render=%{public}p enable=%{public}d",
         render, enable);
    if (render == nullptr) {
        LOGI("androidx_compose_ui_arkui_utils_native_dvsync_set_enabled: render=null (no-op)");
        return;
    }
    auto *xComponentRender = reinterpret_cast<androidx::compose::ui::arkui::utils::XComponentRender *>(render);
    xComponentRender->SetNativeDvsyncEnabled(enable != 0);
}

int androidx_compose_ui_arkui_utils_getHarmonyApiVersion(void) {
    return OH_GetSdkApiVersion();
}

int androidx_compose_ui_arkui_utils_setUiDvsyncSwitch(ArkUI_ContextHandle context, Boolean enable) {
    using SetUiDvsyncSwitchFn = int32_t (*)(ArkUI_ContextHandle, bool);
    static auto function = ResolveAceLibSymbol<SetUiDvsyncSwitchFn>("OH_ArkUI_NodeUtils_SetUiDvsyncSwitch");
    if (function == nullptr) {
        LOGW("OH_ArkUI_NodeUtils_SetUiDvsyncSwitch is unavailable");
        return -1;
    }
    return function(context, enable);
}

void *ARKUI_UTILS_EXPORT(decodeToDecodeBufferHandle)(const uint8_t *data, size_t size) {
    std::lock_guard<std::mutex> lock(gDecodeBufferHandleMutex);
    if (data == nullptr || size == 0U) {
        LOGE("decodeToDecodeBufferHandle: invalid input data=%{public}p size=%{public}zu", data, size);
        return nullptr;
    }
    DecodedPixelmapResult result;
    if (!DecodeToPixelmapNative(data, size, &result)) {
        LOGE("decodeToDecodeBufferHandle: decode failed");
        return nullptr;
    }

    auto *handle = new (std::nothrow) DecodeBufferHandle();
    if (handle == nullptr) {
        LOGE("decodeToDecodeBufferHandle: OOM allocating handle");
        OH_PixelmapNative_Release(result.pixelmap);
        return nullptr;
    }
    handle->pixelmap = result.pixelmap;
    handle->nativeBuffer = result.nativeBuffer;
    return handle;
}

void *androidx_compose_ui_arkui_utils_decodeBufferHandleGetNativeBuffer(void *handle) {
    if (handle == nullptr) {
        return nullptr;
    }
    return reinterpret_cast<DecodeBufferHandle *>(handle)->nativeBuffer;
}

void androidx_compose_ui_arkui_utils_releaseDecodeBufferHandle(void *handle) {
    if (handle == nullptr) {
        return;
    }
    auto *h = reinterpret_cast<DecodeBufferHandle *>(handle);
    if (h->pixelmap != nullptr) {
        OH_PixelmapNative_Release(h->pixelmap);
        h->pixelmap = nullptr;
    }
    h->nativeBuffer = nullptr;
    delete h;
}

int androidx_compose_ui_arkui_utils_hiAppEventReportFrameDrop(
    const char *domain,
    const char *eventName,
    const char *traceName,
    const char *controllerId,
    int droppedFrameCount,
    int longFrameCount,
    long long durationMs,
    double avgFps
) {
    const char *safeDomain = (domain != nullptr && domain[0] != '\0') ? domain : "CMP_COMPOSE";
    const char *safeEvent = (eventName != nullptr && eventName[0] != '\0') ? eventName : "FRAME_DROP";
    const char *safeTraceName = (traceName != nullptr) ? traceName : "";
    const char *safeControllerId = (controllerId != nullptr) ? controllerId : "";

    ParamList list = OH_HiAppEvent_CreateParamList();
    if (list == nullptr) {
        LOGE("HiAppEvent report failed: CreateParamList returned null.");
        return static_cast<int>(HIAPPEVENT_INVALID_PARAM_VALUE);
    }

    OH_HiAppEvent_AddStringParam(list, "trace_name", safeTraceName);
    OH_HiAppEvent_AddStringParam(list, "controller_id", safeControllerId);
    OH_HiAppEvent_AddInt32Param(list, "dropped_frame_count", droppedFrameCount);
    OH_HiAppEvent_AddInt32Param(list, "long_frame_count", longFrameCount);
    OH_HiAppEvent_AddInt64Param(list, "duration_ms", static_cast<int64_t>(durationMs));
    OH_HiAppEvent_AddDoubleParam(list, "avg_callback_fps", avgFps);

    int writeResult = OH_HiAppEvent_Write(safeDomain, safeEvent, BEHAVIOR, list);
    OH_HiAppEvent_DestroyParamList(list);

    if (writeResult != HIAPPEVENT_SUCCESS) {
        LOGE("HiAppEvent write failed. domain=%{public}s event=%{public}s code=%{public}d",
             safeDomain, safeEvent, writeResult);
    } else {
        LOGD("HiAppEvent write success. domain=%{public}s event=%{public}s dropped=%{public}d long=%{public}d",
             safeDomain, safeEvent, droppedFrameCount, longFrameCount);
    }
    return writeResult;
}

int androidx_compose_ui_arkui_utils_hiAppEventReportScrollJank(
    const char *frameworkName,
    int versionCode,
    long long startTimeMicros,
    long long endTimeMicros,
    long long maxFrameTimeMicros,
    int maxMissedFrameRate,
    int totalMissedFrames,
    int totalFrames,
    const char *pageName,
    int recentScrollCount,
    int pid
) {
    const char *safeFramework = (frameworkName != nullptr && frameworkName[0] != '\0') ? frameworkName : "CMP";
    const char *safePage = (pageName != nullptr) ? pageName : "";

    ParamList list = OH_HiAppEvent_CreateParamList();
    if (list == nullptr) {
        LOGE("HiAppEvent scroll jank: CreateParamList returned null.");
        return static_cast<int>(HIAPPEVENT_INVALID_PARAM_VALUE);
    }

    OH_HiAppEvent_AddStringParam(list, "frameworkName", safeFramework);
    OH_HiAppEvent_AddInt32Param(list, "versionCode", versionCode);
    OH_HiAppEvent_AddInt64Param(list, "startTime", startTimeMicros);
    OH_HiAppEvent_AddInt64Param(list, "endTime", endTimeMicros);
    OH_HiAppEvent_AddInt64Param(list, "maxFrameTime", maxFrameTimeMicros);
    OH_HiAppEvent_AddInt32Param(list, "maxMissedFrameRate", maxMissedFrameRate);
    OH_HiAppEvent_AddInt32Param(list, "totalMissedFrames", totalMissedFrames);
    OH_HiAppEvent_AddInt32Param(list, "totalFrames", totalFrames);
    OH_HiAppEvent_AddStringParam(list, "pageName", safePage);
    OH_HiAppEvent_AddInt32Param(list, "recentScrollCount", recentScrollCount);
    const int effectivePid = pid != 0 ? pid : static_cast<int>(getpid());
    OH_HiAppEvent_AddInt32Param(list, "pid", effectivePid);

    constexpr const char *kDomain = "PERFORMANCE";
    constexpr const char *kEvent = "OTHER_SCROLL_JANK";
    int writeResult = OH_HiAppEvent_Write(kDomain, kEvent, BEHAVIOR, list);
    OH_HiAppEvent_DestroyParamList(list);

    if (writeResult != HIAPPEVENT_SUCCESS) {
        LOGE("HiAppEvent scroll jank write failed. code=%{public}d", writeResult);
    } else {
        LOGD("HiAppEvent scroll jank ok. missed=%{public}d frames=%{public}d", totalMissedFrames, totalFrames);
    }
    return writeResult;
}

void ARKUI_UTILS_EXPORT(registerAccessibilityNodeHandle)(const char *composeId, void *nodeHandle) {
    RegisterNodeHandleWithSource(
        composeId,
        nodeHandle,
        NODE_HANDLE_SOURCE_ARKTS_FRAME_NODE);
}

void ARKUI_UTILS_EXPORT(registerFusionAccessibilityNodeHandle)(const char *composeId, void *nodeHandle) {
    RegisterNodeHandleWithSource(
        composeId,
        nodeHandle,
        NODE_HANDLE_SOURCE_FUSION_RENDER_NODE);
}

void ARKUI_UTILS_EXPORT(registerFusionAccessibilityRenderNode)(
    const char *composeId,
    long long renderNodePtr) {
    if (composeId == nullptr) {
        LOGE("registerFusionRenderNode invalid composeId=%{public}p", composeId);
        return;
    }
    if (renderNodePtr == 0) {
        LOGE("registerFusionRenderNode invalid composeId=%{public}p renderNodePtr=0", composeId);
        return;
    }
    auto fn = ResolveGetRenderNodeHandle();
    if (fn == nullptr) {
        LOGW("registerFusionRenderNode node handle function unavailable composeId=%{public}s", composeId);
        return;
    }
    auto renderNode = reinterpret_cast<void *>(static_cast<intptr_t>(renderNodePtr));
    auto nodeHandle = fn(renderNode);
    RegisterNodeHandleWithSource(
        composeId,
        nodeHandle,
        NODE_HANDLE_SOURCE_FUSION_RENDER_NODE);
}

void ARKUI_UTILS_EXPORT(unregisterAccessibilityNodeHandle)(const char *composeId) {
    if (composeId == nullptr) {
        return;
    }
    ArkUiAccessibilityProvider *ownedProvider = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_nodeHandlesMutex);
        g_nodeHandles.erase(composeId);
        TakeFallbackProviderLocked(composeId, &ownedProvider);
    }
    DisposeFallbackProvider(composeId, ownedProvider);
    LOGD("unregisterAccessibilityNodeHandle composeId=%{public}s", composeId);
}

void *ARKUI_UTILS_EXPORT(accessibilityProviderFromComposeId)(const char *composeId) {
    if (composeId == nullptr) {
        LOGE("accessibilityProviderFromComposeId composeId is null");
        return nullptr;
    }
    void *nodeHandle = FindNodeHandle(composeId);
    if (nodeHandle == nullptr) {
        LOGW("accessibilityProviderFromComposeId missing composeId=%{public}s", composeId);
        return nullptr;
    }

    auto fallbackProvider = FindFallbackProvider(composeId);
    if (fallbackProvider != nullptr) {
        return fallbackProvider;
    }

    auto handle = reinterpret_cast<ArkUI_NodeHandle>(nodeHandle);
    ArkUiAccessibilityProvider *provider = GetNativeProvider(composeId, handle);
    if (provider == nullptr) {
        provider = CreateFallbackProvider(composeId, handle);
    }
    return provider;
}
EXTERN_C_END

#undef ARKUI_UTILS_EXPORT
