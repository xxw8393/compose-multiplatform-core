package androidx.compose.ui.graphics.layer

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import kotlin.math.max
import org.jetbrains.skia.Image

/**
 * SR002-AR002 (OHOS): Offscreen snapshot budget / LRU for render-result reuse.
 *
 * Important:
 * - This is NOT SR004 image resource cache (decoded ImageBitmap).
 * - This does NOT manage GPU texture/FBO ids.
 * - It only holds strong references to Skia [Image] snapshots and enforces a budget via LRU.
 *
 * This implementation lives in OHOS source-set only, so it never participates in non-OHOS builds.
 */
@InternalComposeApi
internal object OhosOffscreenSnapshotBudget {
    private val lock = platformLockObject()

    /** Max total estimated bytes. `0` disables and clears all entries. */
    var maxSizeBytes: Long = 0
        set(value) {
            val toClose = mutableListOf<Image>()
            synchronized(lock) {
                field = max(0, value)
                if (field == 0L) {
                    collectAllImagesLocked(toClose)
                    clearLocked()
                } else {
                    evictLocked(toClose)
                }
            }
            toClose.forEach { it.close() }
        }

    val currentSizeBytes: Long
        get() = synchronized(lock) { _currentSizeBytes }

    val entryCount: Int
        get() = synchronized(lock) { _entryCount }

    private var head: Entry? = null // MRU
    private var tail: Entry? = null // LRU
    private var _currentSizeBytes: Long = 0
    private var _entryCount: Int = 0

    internal class Entry internal constructor(
        internal var image: Image?,
        internal val estimatedBytes: Long,
    ) {
        internal var prev: Entry? = null
        internal var next: Entry? = null
        internal var pinCount: Int = 0

        val imageOrNull: Image?
            get() = image
    }

    fun register(image: Image, widthPx: Int, heightPx: Int): Entry {
        // SR002-AR002: use a simple estimate; do not attempt to infer VRAM usage.
        val bytes = max(0, widthPx) * max(0, heightPx) * 4L
        val entry = Entry(image, estimatedBytes = bytes)
        val toClose = mutableListOf<Image>()
        synchronized(lock) {
            insertAtHeadLocked(entry)
            _currentSizeBytes += bytes
            _entryCount++
            evictLocked(toClose)
        }
        toClose.forEach { it.close() }
        return entry
    }

    fun touch(entry: Entry) {
        val toClose = mutableListOf<Image>()
        synchronized(lock) {
            if (entry.image == null) return
            moveToHeadLocked(entry)
            evictLocked(toClose)
        }
        toClose.forEach { it.close() }
    }

    inline fun <R> use(entry: Entry, block: (Image) -> R): R? {
        val img: Image = synchronized(lock) {
            val current = entry.image ?: return@synchronized null
            entry.pinCount++
            current
        } ?: return null

        return try {
            block(img)
        } finally {
            val toClose = mutableListOf<Image>()
            synchronized(lock) {
                entry.pinCount--
                evictLocked(toClose)
            }
            toClose.forEach { it.close() }
        }
    }

    fun release(entry: Entry) {
        val toClose = mutableListOf<Image>()
        synchronized(lock) {
            val img = entry.image ?: return
            entry.image = null
            removeLocked(entry)
            _currentSizeBytes -= entry.estimatedBytes
            _entryCount--
            toClose.add(img)
            evictLocked(toClose)
        }
        toClose.forEach { it.close() }
    }

    fun clear() {
        val toClose = mutableListOf<Image>()
        synchronized(lock) {
            collectAllImagesLocked(toClose)
            clearLocked()
        }
        toClose.forEach { it.close() }
    }

    private fun clearLocked() {
        head = null
        tail = null
        _currentSizeBytes = 0
        _entryCount = 0
    }

    private fun collectAllImagesLocked(out: MutableList<Image>) {
        var cur = head
        while (cur != null) {
            cur.image?.let(out::add)
            cur.image = null
            cur = cur.next
        }
    }

    private fun evictLocked(toClose: MutableList<Image>) {
        val budget = maxSizeBytes
        if (budget <= 0) return
        while (_currentSizeBytes > budget) {
            val candidate = findEvictCandidateLocked() ?: break
            val img = candidate.image
            if (img == null) {
                // Already released.
                removeLocked(candidate)
                continue
            }
            candidate.image = null
            removeLocked(candidate)
            _currentSizeBytes -= candidate.estimatedBytes
            _entryCount--
            toClose.add(img)
        }
    }

    private fun findEvictCandidateLocked(): Entry? {
        var cur = tail
        while (cur != null) {
            if (cur.image != null && cur.pinCount == 0) return cur
            cur = cur.prev
        }
        return null
    }

    private fun insertAtHeadLocked(entry: Entry) {
        entry.prev = null
        entry.next = head
        head?.prev = entry
        head = entry
        if (tail == null) tail = entry
    }

    private fun moveToHeadLocked(entry: Entry) {
        if (head === entry) return
        removeLocked(entry)
        insertAtHeadLocked(entry)
    }

    private fun removeLocked(entry: Entry) {
        val p = entry.prev
        val n = entry.next
        if (p != null) p.next = n else head = n
        if (n != null) n.prev = p else tail = p
        entry.prev = null
        entry.next = null
    }
}
