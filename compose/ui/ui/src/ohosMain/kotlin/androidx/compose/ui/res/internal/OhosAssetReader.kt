package androidx.compose.ui.res.internal

import androidx.annotation.RestrictTo
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.Context
import androidx.compose.ui.res.OhosImageCache
import cnames.structs.NativeResourceManager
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
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import kotlin.native.concurrent.ThreadLocal

/** Per-thread controller id for asset reads without explicit [controllerId] (frame draw / composition). */
@ThreadLocal
private var ohosAssetReaderThreadControllerId: String? = null

/** Nesting depth for [withControllerIdOnThread]; only clear thread binding when depth returns to 0. */
@ThreadLocal
private var ohosAssetReaderThreadControllerIdDepth: Int = 0

/** Log once when implicit multi-instance reads fall back to the first active entry. */
private var loggedImplicitMultiInstanceFallback = false

/**
 * OHOS asset reader for rawfile/resourceManager. Used by the resources library (ResourceReader).
 * Not part of the stable public API; use via [ResourceReader] from compose resources.
 *
 * All rawfile reads by path (image, font, text, other binary)
 * should use [read] or [readPart]; do not call NAPI getRawFileContentSync(path).
 *
 * [$r] media bytes use [readMediaContent]; do not duplicate `getMediaContentSync` at call sites.
 *
 * **Multi-instance**: one [NativeResourceManager] per [controllerId] ([setContext] / [removeContext]).
 * [read] / [readPart] lock per instance so parallel decode across XComponents does not serialize.
 * Prefer passing [controllerId] from [androidx.compose.ui.platform.LocalOhosComposeControllerId].
 * When omitted, resolves via [withControllerIdOnThread] (frame draw) or composition [bindControllerIdForCurrentThread].
 * Legacy no-arg overload still works for a single registered instance.
 *
 * NAPI is used only in [setContext] (main thread). [read] and [readPart] use C API only (any thread).
 * [readMediaContent] uses NAPI and should run on the composition / main thread.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@OptIn(ExperimentalForeignApi::class)
object OhosAssetReader {
    internal data class NativeResourceManagerLease(
        val manager: CPointer<NativeResourceManager>,
        val generation: Long,
    )

    private class Entry(
        val controllerId: String,
        val context: Context,
        val nativeMgr: CPointer<NativeResourceManager>,
        val jsResourceManager: JsObject,
        val generation: Long,
        val observableManagerGeneration: MutableState<Long> = mutableStateOf(0L),
    ) {
        /** Per-controller lock: rawfile I/O for different instances may run in parallel. */
        val ioLock = platformLockObject()
        /** In-flight reads; [removeContext] waits until zero before releasing [nativeMgr]. */
        var activeReads: Int = 0
        var pendingRemoval: Boolean = false
        /** Applied when [activeReads] reaches zero after [setContext] while reads were in flight. */
        var pendingReplacement: PendingReplacement? = null
    }

    private class PendingReplacement(
        val context: Context,
        val nativeMgr: CPointer<NativeResourceManager>,
        val jsResourceManager: JsObject,
    )

    private val entries = mutableMapOf<String, Entry>()
    private val registryLock = platformLockObject()
    /** Globally unique resource identity, allocated only when an Entry becomes active. */
    private var resourceManagerGeneration = 0L
    /** Serializes cache invalidation and observable updates without holding [registryLock]. */
    private val managerActivationLock = platformLockObject()

    @androidx.compose.runtime.Composable
    internal fun generationForComposition(controllerId: String? = null): Long =
        lookupEntry(controllerId).observableManagerGeneration.value

    /**
     * Binds [controllerId] for the current thread (e.g. composition [SideEffect]).
     * Cleared by [clearControllerIdForCurrentThread] or [withControllerIdOnThread].
     */
    internal fun bindControllerIdForCurrentThread(controllerId: String) {
        ohosAssetReaderThreadControllerId = controllerId
    }

    internal fun clearControllerIdForCurrentThread() {
        ohosAssetReaderThreadControllerId = null
    }

    /** Scopes asset reads on the current thread to one Compose controller (frame draw path). */
    internal inline fun <T> withControllerIdOnThread(controllerId: String, block: () -> T): T {
        bindControllerIdForCurrentThread(controllerId)
        ohosAssetReaderThreadControllerIdDepth++
        return try {
            block()
        } finally {
            ohosAssetReaderThreadControllerIdDepth--
            if (ohosAssetReaderThreadControllerIdDepth == 0) {
                clearControllerIdForCurrentThread()
            }
        }
    }

    /**
     * Register [context] for [controllerId]. Must run on the main/JS thread (composition root).
     * Re-registering the same [context] reference is a no-op when the entry is active.
     */
    fun setContext(context: Context, controllerId: String) {
        synchronized(registryLock) {
            entries[controllerId]?.let { existing ->
                if (existing.context === context && !existing.pendingRemoval) return
            }
        }
        val env = JsEnv.getEnv()
        if (env == null) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("OhosAssetReader: setContext skipped, JsEnv not ready controllerId=$controllerId")
            }
            return
        }
        val jsContext = JsObject(context.rawValue)
        val resourceManager = JsObject(jsContext["resourceManager"])
        val jsResMgr = resourceManager.jsValue
        if (jsResMgr == null) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("OhosAssetReader: setContext skipped, resourceManager null controllerId=$controllerId")
            }
            return
        }
        val newMgr = OH_ResourceManager_InitNativeResourceManager(env, jsResMgr)
        if (newMgr == null) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("OhosAssetReader: setContext failed InitNativeResourceManager controllerId=$controllerId")
            }
            return
        }
        synchronized(registryLock) {
            var observableGeneration: MutableState<Long>? = null
            entries[controllerId]?.let { old ->
                if (old.activeReads > 0) {
                    if (old.pendingRemoval) {
                        old.pendingRemoval = false
                    }
                    if (old.context === context) {
                        OH_ResourceManager_ReleaseNativeResourceManager(newMgr)
                        return
                    }
                    old.pendingReplacement?.let { releasePendingReplacement(it) }
                    old.pendingReplacement = PendingReplacement(
                        context = context,
                        nativeMgr = newMgr,
                        jsResourceManager = resourceManager,
                    )
                    return
                }
                observableGeneration = old.observableManagerGeneration
                releaseEntryNative(old)
                entries.remove(controllerId)
            }
            entries[controllerId] = Entry(
                controllerId = controllerId,
                context = context,
                nativeMgr = newMgr,
                jsResourceManager = resourceManager,
                generation = ++resourceManagerGeneration,
                observableManagerGeneration = observableGeneration ?: mutableStateOf(0L),
            )
        }
        onResourceManagerActivated(controllerId)
    }

    private fun releasePendingReplacement(replacement: PendingReplacement) {
        OH_ResourceManager_ReleaseNativeResourceManager(replacement.nativeMgr)
    }

    /** @deprecated Use [setContext] with [controllerId]. Kept for single-instance callers. */
    fun setContext(context: Context) {
        setContext(context, controllerId = DEFAULT_CONTROLLER_ID)
    }

    /**
     * Marks [controllerId] for release. Native manager is freed once in-flight reads finish.
     * Call after [androidx.compose.ui.scene.ComposeSceneMediator.dispose] (scene closed).
     */
    fun removeContext(controllerId: String) {
        synchronized(registryLock) {
            val entry = entries[controllerId] ?: return
            entry.pendingRemoval = true
            if (entry.activeReads == 0) {
                entries.remove(controllerId)
                releaseEntryNative(entry)
            }
        }
    }

    private fun releaseEntryNative(entry: Entry) {
        OH_ResourceManager_ReleaseNativeResourceManager(entry.nativeMgr)
    }

    private fun releaseEntryNative(replacement: PendingReplacement) {
        OH_ResourceManager_ReleaseNativeResourceManager(replacement.nativeMgr)
    }

    private fun applyPendingReplacement(entry: Entry) {
        val replacement = entry.pendingReplacement ?: return
        entry.pendingReplacement = null
        releaseEntryNative(entry)
        entries[entry.controllerId] = Entry(
            controllerId = entry.controllerId,
            context = replacement.context,
            nativeMgr = replacement.nativeMgr,
            jsResourceManager = replacement.jsResourceManager,
            generation = ++resourceManagerGeneration,
            observableManagerGeneration = entry.observableManagerGeneration,
        )
    }

    private fun finishRead(entry: Entry) {
        var managerActivated = false
        synchronized(registryLock) {
            entry.activeReads--
            if (entry.activeReads > 0) return
            if (entry.pendingReplacement != null) {
                applyPendingReplacement(entry)
                managerActivated = true
            } else if (entry.pendingRemoval) {
                entries.remove(entry.controllerId)
                releaseEntryNative(entry)
            }
        }
        if (managerActivated) onResourceManagerActivated(entry.controllerId)
    }

    private fun onResourceManagerActivated(controllerId: String) {
        synchronized(managerActivationLock) {
            OhosImageCache.clearForController(controllerId)
            // Read the latest activated Entry so delayed notifications cannot restore an old
            // generation. Replacements share this observable state with their previous Entry.
            val entry = synchronized(registryLock) { entries[controllerId] } ?: return
            entry.observableManagerGeneration.value = entry.generation
        }
    }

    private inline fun <T> withAcquiredEntry(controllerId: String?, block: (Entry) -> T): T {
        val entry = acquireEntry(controllerId)
        try {
            return block(entry)
        } finally {
            finishRead(entry)
        }
    }

    private fun acquireEntry(controllerId: String?): Entry {
        synchronized(registryLock) {
            val entry = lookupEntryUnlocked(controllerId)
            if (entry.pendingRemoval) {
                throw IllegalStateException(
                    "OhosAssetReader: context is closing for controllerId=${entry.controllerId}"
                )
            }
            entry.activeReads++
            return entry
        }
    }

    private fun lookupEntryUnlocked(controllerId: String?): Entry {
        val resolvedId = controllerId ?: ohosAssetReaderThreadControllerId
        val entry = when {
            resolvedId != null -> entries[resolvedId]
            entries.size == 1 -> entries.values.first()
            entries.isEmpty() -> null
            else -> {
                // compose-resources OhosResourceReader calls read(path) without controllerId.
                val fallback = entries.values.firstOrNull { !it.pendingRemoval }
                if (fallback != null && !loggedImplicitMultiInstanceFallback) {
                    loggedImplicitMultiInstanceFallback = true
                    if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                        kLog.w(
                            "OhosAssetReader: implicit read with ${entries.size} instances; using " +
                                "controllerId=${fallback.controllerId} (same HAP rawfile bundle)",
                        )
                    }
                }
                fallback
            }
        }
        if (entry == null) {
            throw IllegalStateException(
                if (resolvedId != null) {
                    "OhosAssetReader: no context registered for controllerId=$resolvedId"
                } else {
                    "OhosAssetReader: context not initialized"
                }
            )
        }
        return entry
    }

    private fun normalizePath(path: String): String =
        if (path.startsWith("rawfile/")) path.substring("rawfile/".length) else path

    internal fun normalizeRawFilePath(path: String): String = normalizePath(path)

    /** Reads from any active instance; for app-global packaged assets (e.g. split-mode config). */
    fun readFromAnyRegistered(path: String): ByteArray {
        val controllerId = firstRegisteredControllerId()
            ?: throw IllegalStateException("OhosAssetReader: no active context for readFromAnyRegistered")
        return read(path, controllerId)
    }

    /** Returns the first active controller id, or null when none registered. */
    internal fun firstRegisteredControllerId(): String? {
        synchronized(registryLock) {
            return entries.entries.firstOrNull { !it.value.pendingRemoval }?.key
        }
    }

    /** Reads the full file when exactly one instance is registered, or via thread-local controller id. */
    fun read(path: String): ByteArray = read(path, expectedGeneration = null)

    internal fun read(path: String, expectedGeneration: Long?): ByteArray =
        withAcquiredEntry(controllerId = null) { entry ->
            checkGeneration(entry, expectedGeneration)
            synchronized(entry.ioLock) {
                readWithManager(entry.nativeMgr, path)
            }
        }

    /**
     * Reads using [ohosAssetReaderThreadControllerId] when bound; otherwise implicit [read].
     * Used by compose-resources [org.jetbrains.compose.resources] OHOS [ResourceReader].
     */
    fun readWithImplicitController(path: String): ByteArray {
        val id = ohosAssetReaderThreadControllerId
        return if (id != null) read(path, id) else read(path)
    }

    /** [readPart] with the same implicit-controller resolution as [readWithImplicitController]. */
    fun readPartWithImplicitController(path: String, offset: Long, size: Long): ByteArray {
        val id = ohosAssetReaderThreadControllerId
        return if (id != null) readPart(path, offset, size, id) else readPart(path, offset, size)
    }

    /** Reads the full file for [controllerId]. Uses only C API; safe from any thread. */
    fun read(path: String, controllerId: String): ByteArray =
        read(path, controllerId, expectedGeneration = null)

    internal fun read(path: String, controllerId: String, expectedGeneration: Long?): ByteArray =
        withAcquiredEntry(controllerId) { entry ->
            checkGeneration(entry, expectedGeneration)
            synchronized(entry.ioLock) {
                readWithManager(entry.nativeMgr, path)
            }
        }

    fun readMediaContent(resId: Int): ByteArray =
        readMediaContent(resId, expectedGeneration = null)

    internal fun readMediaContent(resId: Int, expectedGeneration: Long?): ByteArray =
        withAcquiredEntry(controllerId = null) { entry ->
            checkGeneration(entry, expectedGeneration)
            readMediaContentFromEntry(entry, resId)
        }

    /**
     * Reads encoded bytes for `$r('app.media.icon').id` for [controllerId].
     * Call from composition / main thread (NAPI).
     */
    fun readMediaContent(resId: Int, controllerId: String): ByteArray =
        readMediaContent(resId, controllerId, expectedGeneration = null)

    internal fun readMediaContent(
        resId: Int,
        controllerId: String,
        expectedGeneration: Long?,
    ): ByteArray = withAcquiredEntry(controllerId) { entry ->
        checkGeneration(entry, expectedGeneration)
        readMediaContentFromEntry(entry, resId)
    }

    private fun readMediaContentFromEntry(entry: Entry, resId: Int): ByteArray =
        JsEnv.getArrayBufferData(
            entry.jsResourceManager.call("getMediaContentSync", JsEnv.createInt32(resId)),
        ) ?: throw IllegalArgumentException("Failed to load resource ID: $resId")

    /** Reads a byte range when exactly one instance is registered. */
    fun readPart(path: String, offset: Long, size: Long): ByteArray = withAcquiredEntry(controllerId = null) { entry ->
        synchronized(entry.ioLock) {
            readPartWithManager(entry.nativeMgr, path, offset, size)
        }
    }

    /** Reads a byte range for [controllerId]. Uses only C API; safe from any thread. */
    fun readPart(path: String, offset: Long, size: Long, controllerId: String): ByteArray =
        withAcquiredEntry(controllerId) { entry ->
            synchronized(entry.ioLock) {
                readPartWithManager(entry.nativeMgr, path, offset, size)
            }
        }

    private fun readWithManager(mgr: CPointer<NativeResourceManager>, path: String): ByteArray {
        val normalizedPath = normalizePath(path)
        val rawFile = OH_ResourceManager_OpenRawFile(mgr, normalizedPath)
            ?: throw IllegalArgumentException("Failed to open raw file: $normalizedPath")
        try {
            val size = OH_ResourceManager_GetRawFileSize(rawFile)
            if (size <= 0L) {
                return ByteArray(0)
            }
            val buffer = ByteArray(size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            val readSize = buffer.usePinned { pinned ->
                OH_ResourceManager_ReadRawFile(rawFile, pinned.addressOf(0), size.toULong())
            }
            if (readSize < 0) throw IllegalStateException("Failed to read raw file: $normalizedPath")
            return if (readSize.toLong() == size) buffer else buffer.copyOf(readSize)
        } finally {
            OH_ResourceManager_CloseRawFile(rawFile)
        }
    }

    private fun readPartWithManager(
        mgr: CPointer<NativeResourceManager>,
        path: String,
        offset: Long,
        size: Long,
    ): ByteArray {
        val normalizedPath = normalizePath(path)
        val rawFile = OH_ResourceManager_OpenRawFile(mgr, normalizedPath)
            ?: throw IllegalArgumentException("Failed to open raw file: $normalizedPath")
        try {
            val seekResult = OH_ResourceManager_SeekRawFile(rawFile, offset, 0)
            if (seekResult != 0) throw IllegalStateException("Failed to seek raw file: $normalizedPath")
            val buffer = ByteArray(size.toInt())
            val readSize = buffer.usePinned { pinned ->
                OH_ResourceManager_ReadRawFile(rawFile, pinned.addressOf(0), size.toULong())
            }
            if (readSize < 0) throw IllegalStateException("Failed to read raw file: $normalizedPath")
            return if (readSize.toLong() == size) buffer else buffer.copyOf(readSize)
        } finally {
            OH_ResourceManager_CloseRawFile(rawFile)
        }
    }

    /** Legacy single-instance id for [setContext] without controllerId. */
    private const val DEFAULT_CONTROLLER_ID = "Compose_Default"

    /**
     * Returns the [NativeResourceManager] pointer for [controllerId] **without** ref-count
     * protection. Safe only when the caller's lifetime is trivially bounded to the current frame
     * (e.g. same-thread peek of encoded dimensions before decode starts).
     *
     * For async or multi-step decode use [withAcquiredNativeResourceManager] instead.
     */
    fun nativeResourceManager(controllerId: String): CPointer<NativeResourceManager> =
        lookupEntry(controllerId).nativeMgr

    /**
     * Acquires the [NativeResourceManager] for [controllerId] with ref-count protection and
     * executes [block] with it. The entry's [activeReads] counter is bumped before [block] runs
     * and decremented in the finally clause, so a concurrent [removeContext] waits until [block]
     * returns before releasing the native manager.
     *
     * **Async safety**: acquire happens on the caller thread *before* any suspension point, so
     * passing the returned pointer into a `withContext(Dispatchers.Default) { ... }` block is
     * safe as long as [block] itself does not suspend before the work finishes.
     */
    internal fun <T> withAcquiredNativeResourceManager(
        controllerId: String,
        block: (CPointer<NativeResourceManager>) -> T,
    ): T = withAcquiredNativeResourceManagerLease(controllerId) { lease ->
        block(lease.manager)
    }

    /** Captures a native manager and its generation under the same ref-counted Entry lease. */
    internal fun <T> withAcquiredNativeResourceManagerLease(
        controllerId: String? = null,
        block: (NativeResourceManagerLease) -> T,
    ): T {
        val entry = acquireEntry(controllerId)
        return try {
            block(NativeResourceManagerLease(entry.nativeMgr, entry.generation))
        } finally {
            finishRead(entry)
        }
    }

    /**
     * Suspend variant: ref-count is held for the entire [block], including across [block]'s
     * suspension points (e.g. [kotlinx.coroutines.withContext] on [Dispatchers.Default]).
     */
    internal suspend fun <T> withAcquiredNativeResourceManagerSuspend(
        controllerId: String,
        block: suspend (CPointer<NativeResourceManager>) -> T,
    ): T = withAcquiredNativeResourceManagerLeaseSuspend(controllerId) { lease ->
        block(lease.manager)
    }

    /** Keeps both the manager and its generation alive throughout a suspending decode. */
    internal suspend fun <T> withAcquiredNativeResourceManagerLeaseSuspend(
        controllerId: String? = null,
        block: suspend (NativeResourceManagerLease) -> T,
    ): T {
        val entry = acquireEntry(controllerId)
        return try {
            block(NativeResourceManagerLease(entry.nativeMgr, entry.generation))
        } finally {
            finishRead(entry)
        }
    }

    internal fun checkGeneration(lease: NativeResourceManagerLease, expectedGeneration: Long?) {
        if (expectedGeneration != null && lease.generation != expectedGeneration) {
            throw kotlinx.coroutines.CancellationException(
                "ResourceManager changed during image load"
            )
        }
    }

    private fun checkGeneration(entry: Entry, expectedGeneration: Long?) {
        if (expectedGeneration != null && entry.generation != expectedGeneration) {
            throw kotlinx.coroutines.CancellationException(
                "ResourceManager changed during image load"
            )
        }
    }

    /**
     * One in-flight native read. [finish] runs after that read returns.
     * Cancelling the caller must not finish the permit while C still uses [nativeMgr].
     * The constructor does not take [Entry]: that type is private, and an internal signature cannot expose it.
     */
    internal class ReadPermit internal constructor(
        val nativeMgr: CPointer<NativeResourceManager>,
        private val release: () -> Unit,
    ) {
        fun finish() {
            release()
        }
    }

    internal fun acquireReadPermit(controllerId: String, expectedGeneration: Long?): ReadPermit {
        val entry = acquireEntry(controllerId)
        try {
            checkGeneration(entry, expectedGeneration)
        } catch (error: Throwable) {
            finishRead(entry)
            throw error
        }
        return ReadPermit(entry.nativeMgr) { finishRead(entry) }
    }

    private fun lookupEntry(controllerId: String?): Entry {
        synchronized(registryLock) {
            val entry = lookupEntryUnlocked(controllerId)
            if (entry.pendingRemoval) {
                throw IllegalStateException(
                    "OhosAssetReader: context is closing for controllerId=${entry.controllerId}"
                )
            }
            return entry
        }
    }


    /**
     * Normalizes local `file:///` and `file://localhost/` URIs to POSIX absolute paths so native
     * file-descriptor and `fopen` decoders can read them. Non-local URIs (e.g. `file://media/...`)
     * and relative rawfile paths are returned unchanged.
     */
    internal fun normalizeLocalFilePath(filePath: String): String =
        when {
            filePath.startsWith("file:///", ignoreCase = true) ->
                filePath.substring("file://".length)
            filePath.startsWith("file://localhost/", ignoreCase = true) ->
                filePath.substring("file://localhost".length)
            else -> filePath
        }

    /** Read full encoded bytes from an absolute sandbox/disk path (Skia fallback for [CreateFromFd] paths). */
    fun readSandboxFile(filePath: String): ByteArray {
        val resolvedPath = normalizeLocalFilePath(filePath)
        if (resolvedPath.isEmpty()) return ByteArray(0)
        val file = fopen(resolvedPath, "rb") ?: throw IllegalArgumentException("Failed to open sandbox file: $resolvedPath")
        try {
            fseek(file, 0, SEEK_END)
            val size = ftell(file).toInt()
            fseek(file, 0, SEEK_SET)
            if (size <= 0) return ByteArray(0)
            val buffer = ByteArray(size)
            val readSize = buffer.usePinned { pinned ->
                fread(pinned.addressOf(0), 1u, size.toULong(), file).toInt()
            }
            if (readSize < 0) throw IllegalStateException("Failed to read sandbox file: $resolvedPath")
            return if (readSize == size) buffer else buffer.copyOf(readSize)
        } finally {
            fclose(file)
        }
    }
}
