package androidx.compose.ui.res.internal

import androidx.annotation.RestrictTo
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.Context
import androidx.compose.ui.res.OhosImageCache
import cnames.structs.NativeResourceManager
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.arkui.OH_ResourceManager_CloseRawFile
import platform.arkui.OH_ResourceManager_GetRawFileSize
import platform.arkui.OH_ResourceManager_InitNativeResourceManager
import platform.arkui.OH_ResourceManager_OpenRawFile
import platform.arkui.OH_ResourceManager_ReadRawFile
import platform.arkui.OH_ResourceManager_ReleaseNativeResourceManager
import platform.arkui.OH_ResourceManager_SeekRawFile

/**
 * OHOS asset reader for rawfile/resourceManager. Used by the resources library (ResourceReader).
 * Not part of the stable public API; use via [ResourceReader] from compose resources.
 *
 * All rawfile reads by path (image, font, text, other binary)
 * should use [read] or [readPart]; do not call NAPI getRawFileContentSync(path).
 *
 * NAPI is used only in [setContext] (always on main thread from composition). [read] and [readPart]
 * use only C API (OH_ResourceManager_*) with a cached NativeResourceManager, so they can run on any thread.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@OptIn(ExperimentalForeignApi::class)
object OhosAssetReader {
    internal data class NativeResourceManagerLease(
        val manager: CPointer<NativeResourceManager>,
        val generation: Long,
    )

    /** Single global context. Set by the container at composition root. */
    @Volatile private var context: Context? = null

    /**
     * Cached native resource manager; created in setContext (main thread), used by read/readPart
     * (any thread).
     */
    @Volatile
    private var cachedNativeMgr: CPointer<NativeResourceManager>? = null

    /** Generation of the manager currently stored in [cachedNativeMgr]. Guarded by [lock]. */
    private var resourceManagerGeneration = 0L
    private val observableManagerGeneration = androidx.compose.runtime.mutableStateOf(0L)

    @androidx.compose.runtime.Composable
    internal fun generationForComposition(): Long = observableManagerGeneration.value

    private val lock = platformLockObject()
    private val ioLock = platformLockObject()
    private var activeNativeManagerLeases = 0
    private var pendingNativeMgr: CPointer<NativeResourceManager>? = null

    /**
     * Must be called on the main/JS thread (e.g. from composition root). Uses NAPI to obtain
     * env and jsResMgr, then creates and caches NativeResourceManager via C API. Previous
     * cached manager is released.
     */
    fun setContext(context: Context) {
        var managerActivated = false
        synchronized(lock) {
            if (this.context === context && cachedNativeMgr != null) return
        }
        val env = JsEnv.getEnv() ?: return
        val jsContext = JsObject(context.rawValue)
        val resourceManager = JsObject(jsContext["resourceManager"])
        val jsResMgr = resourceManager.jsValue ?: return
        val newMgr = OH_ResourceManager_InitNativeResourceManager(env, jsResMgr) ?: return
        synchronized(lock) {
            if (this.context === context && cachedNativeMgr != null) {
                OH_ResourceManager_ReleaseNativeResourceManager(newMgr)
                return
            }
            this.context = context
            if (activeNativeManagerLeases > 0) {
                pendingNativeMgr?.let { OH_ResourceManager_ReleaseNativeResourceManager(it) }
                pendingNativeMgr = newMgr
            } else {
                cachedNativeMgr?.let { OH_ResourceManager_ReleaseNativeResourceManager(it) }
                cachedNativeMgr = newMgr
                resourceManagerGeneration++
                managerActivated = true
            }
        }
        if (managerActivated) onResourceManagerActivated()
    }

    private fun normalizePath(path: String): String =
        if (path.startsWith("rawfile/")) path.substring("rawfile/".length) else path

    internal fun normalizeRawFilePath(path: String): String = normalizePath(path)

    /**
     * Keeps the cached native manager alive and stable for the complete synchronous decode.
     * Re-registering the host context defers replacement until all active leases are returned.
     */
    internal fun <T> withAcquiredNativeResourceManager(
        block: (CPointer<NativeResourceManager>) -> T
    ): T = withAcquiredNativeResourceManagerLease { lease -> block(lease.manager) }

    /** Captures a native manager and its generation atomically under the same lease. */
    internal fun <T> withAcquiredNativeResourceManagerLease(
        block: (NativeResourceManagerLease) -> T
    ): T {
        val lease =
            synchronized(lock) {
                val current =
                    cachedNativeMgr ?: throw IllegalStateException("Context not initialized")
                activeNativeManagerLeases++
                NativeResourceManagerLease(current, resourceManagerGeneration)
            }
        return try {
            block(lease)
        } finally {
            releaseNativeManagerLease()
        }
    }

    private fun releaseNativeManagerLease() {
        var managerActivated = false
        synchronized(lock) {
            check(activeNativeManagerLeases > 0)
            activeNativeManagerLeases--
            if (activeNativeManagerLeases == 0) {
                pendingNativeMgr?.let { replacement ->
                    cachedNativeMgr?.let { OH_ResourceManager_ReleaseNativeResourceManager(it) }
                    cachedNativeMgr = replacement
                    pendingNativeMgr = null
                    resourceManagerGeneration++
                    managerActivated = true
                }
            }
        }
        if (managerActivated) onResourceManagerActivated()
    }

    private fun onResourceManagerActivated() {
        OhosImageCache.clear()
        synchronized(lock) { observableManagerGeneration.value = resourceManagerGeneration }
    }

    /** Reads the full file. Uses only C API; safe to call from any thread. */
    fun read(path: String): ByteArray = read(path, expectedGeneration = null)

    internal fun read(path: String, expectedGeneration: Long?): ByteArray =
        withAcquiredNativeResourceManagerLease { lease ->
            checkGeneration(lease, expectedGeneration)
            val mgr = lease.manager
            synchronized(ioLock) {
                val normalizedPath = normalizePath(path)
                val rawFile =
                    OH_ResourceManager_OpenRawFile(mgr, normalizedPath)
                        ?: throw IllegalArgumentException("Failed to open raw file: $normalizedPath")
                try {
                    val size = OH_ResourceManager_GetRawFileSize(rawFile)
                    if (size <= 0L) return@synchronized ByteArray(0)
                    val buffer = ByteArray(size.toInt().coerceAtMost(Int.MAX_VALUE))
                    val readSize =
                        buffer.usePinned { pinned ->
                            OH_ResourceManager_ReadRawFile(
                                rawFile,
                                pinned.addressOf(0),
                                size.toULong(),
                            )
                        }
                    if (readSize < 0)
                        throw IllegalStateException("Failed to read raw file: $normalizedPath")
                    if (readSize.toLong() == size) buffer else buffer.copyOf(readSize)
                } finally {
                    OH_ResourceManager_CloseRawFile(rawFile)
                }
            }
        }

    internal fun checkGeneration(lease: NativeResourceManagerLease, expectedGeneration: Long?) {
        if (expectedGeneration != null && lease.generation != expectedGeneration) {
            throw kotlinx.coroutines.CancellationException(
                "ResourceManager changed during image load"
            )
        }
        }

    /** Reads a range of the file. Uses only C API; safe to call from any thread. */
    fun readPart(path: String, offset: Long, size: Long): ByteArray =
        withAcquiredNativeResourceManager { mgr ->
            synchronized(ioLock) {
                val normalizedPath = normalizePath(path)
                val rawFile =
                    OH_ResourceManager_OpenRawFile(mgr, normalizedPath)
                        ?: throw IllegalArgumentException("Failed to open raw file: $normalizedPath")
                try {
                    val seekResult = OH_ResourceManager_SeekRawFile(rawFile, offset, 0) // SEEK_SET
                    if (seekResult != 0)
                        throw IllegalStateException("Failed to seek raw file: $normalizedPath")
                    val buffer = ByteArray(size.toInt())
                    val readSize =
                        buffer.usePinned { pinned ->
                            OH_ResourceManager_ReadRawFile(
                                rawFile,
                                pinned.addressOf(0),
                                size.toULong(),
                            )
                        }
                    if (readSize < 0)
                        throw IllegalStateException("Failed to read raw file: $normalizedPath")
                    if (readSize.toLong() == size) buffer else buffer.copyOf(readSize)
                } finally {
                    OH_ResourceManager_CloseRawFile(rawFile)
                }
            }
        }
}
