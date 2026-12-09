# OHOS purgeable image memory

Fusion Renderer provides `SkImage::pinPurgeableMemory()` and
`SkImage::unpinPurgeableMemory()`. Skiko exposes the matching `Image` extension
functions in its Fusion overlay. Ordinary images and systems without purgeable
support keep ordinary pixel access. A failed transition preserves the last
successful state. Decoded images start pinned.

## Cache ownership and active uses

`OhosImageCache.putManaged(key, bitmap)` transfers an unused image to the cache.
After a successful transfer, obtain an `OhosImageCache.acquire(key)` lease for
every use. Acquisition pins the pixels before returning. Acquisition failure
returns null; callers must reload or use their normal unavailable-image behavior.

Keep each lease until all uses created from its bitmap have ended, including
shaders, filters, paints and retained pictures. A copied Kotlin reference does not
acquire a use. `close()` is idempotent. Multiple leases and cache keys for the same
native Image share one protection state. Cache eviction preserves active leases.
The final use releases pixel protection only while the image remains cached and
there are no additional native Image references. Cache ownership keeps the image
object alive while its pixels can be reclaimed.

```kotlin
val lease = OhosImageCache.acquire(key) ?: return
try {
    consumeImageSynchronously(lease.bitmap)
} finally {
    lease.close()
}
```

For retained rendering objects, keep the lease with their owner and close it only
when those uses end. No frame-number delay or page-visibility inference is used.
A native reference that prevents reclamation keeps the image pinned; dropping
that reference alone does not trigger an automatic retry.

## Compatibility and scope

The existing `put`, `get` and resource-loader APIs preserve their ownership
behavior. They do not opt images into automatic pixel reclamation. Calling raw
`get` for a managed entry pins it and disables reclamation for that entry because
its future uses are no longer counted. `putManaged` does not upgrade an existing
raw entry. Fusion must be active and the image cache must be enabled; otherwise
managed insertion is unavailable.

The explicit-use API is intended for cache owners that can balance all image
uses. Existing composables and external loaders need such an ownership adapter
before enabling reclamation. Lazy slot retention, component classification,
viewport intersection and app background state do not authorize unpin.

Build Core with the matching Skiko Fusion overlay and OHRender implementation.
Keep the existing publication versions. `ohosSkikoVersion` selects the coordinated
Skiko dependency and takes precedence over `SKIKO_OHOS_VERSION`.

## Validation

The image-use state tests cover shared users, idle reuse, transition failures,
indirect native references, raw escapes, eviction and cache-key aliases. Device
validation must additionally exercise actual purge/rebuild, image shaders,
retained pictures and ordinary PixelMaps. Native reference counts are a
conservative guard, not a replacement for the explicit-use lifetime contract.
