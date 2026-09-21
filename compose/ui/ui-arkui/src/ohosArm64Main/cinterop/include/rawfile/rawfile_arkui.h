/* Merged rawfile API for ui-arkui cinterop only. No napi types here to avoid
 * duplicate with native_node_napi.h; Init uses void* (ABI = napi_env/napi_value). */
#ifndef ARKUI_RAWFILE_H
#define ARKUI_RAWFILE_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

struct RawFile;
typedef struct RawFile RawFile;

struct NativeResourceManager;
typedef struct NativeResourceManager NativeResourceManager;

/** OHOS RawFileDescriptor (apis-localization-kit); used by ImageSource CreateFromRawFile. */
typedef struct {
    int fd;
    long offset;
    long length;
} RawFileDescriptor;

NativeResourceManager *OH_ResourceManager_InitNativeResourceManager(void *env, void *jsResMgr);
void OH_ResourceManager_ReleaseNativeResourceManager(NativeResourceManager *resMgr);
RawFile *OH_ResourceManager_OpenRawFile(const NativeResourceManager *mgr, const char *fileName);

int OH_ResourceManager_ReadRawFile(const RawFile *rawFile, void *buf, size_t length);
int OH_ResourceManager_SeekRawFile(const RawFile *rawFile, long offset, int whence);
long OH_ResourceManager_GetRawFileSize(RawFile *rawFile);
void OH_ResourceManager_CloseRawFile(RawFile *rawFile);

#ifdef __cplusplus
}
#endif

#endif /* ARKUI_RAWFILE_H */
