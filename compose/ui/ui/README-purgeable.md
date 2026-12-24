# OHOS purgeable image memory

Applications can use `Image`, `painterResource` and `Canvas.drawImage` as usual.
The Fusion renderer tracks direct draws of native `Image` objects decoded by Skiko.
Unpinning lets the system reclaim the pixels while the image object stays alive.
OHRender and the operating system determine whether and when reclamation occurs.

图片像素回收默认开启。如需关闭，在创建第一个 Compose 控制器之前设置
`androidx.compose.ui.platform.OhosImageMemoryPolicy.purgeableEnabled = false`。
Fusion 后端激活时，Core 在每个进程中只读取一次该配置，之后赋值无效。关闭后，OHRender 解码时不申请
Purgeable 模式，Core 也不注册图片像素保护和绘制观察器。该设置独立于框架的自动内存清理开关。

## From decoding to replay

1. Decoded images start pinned. When Core creates an `OhosPurgeableImageUsage`, it
   tries to unpin the pixels so that even a prefetched image that never appears
   on screen can release its memory.
2. Before drawing an unpinned image, Core tries to pin its pixels. If pinning
   fails, Core skips that draw and can retry on a later frame.
3. Core records each layer's image draws, bounds and drawing order. Before replay,
   it checks which images the drawing root still needs. An image can disappear
   when it moves out of view, a parent becomes transparent, the user switches
   tabs or opaque rectangles cover the entire image. When a list item leaves
   the layout, its unplaced layers stop contributing visible draws. A deactivated
   list can retain placed layers, so the same visibility checks still apply.
4. Core updates retained layers to remove draws of hidden images before replay.
   After replay, the root releases images it no longer needs. When an image
   becomes visible again, Core pins its pixels before restoring the draw.

## When pixels stay pinned

- `displayRootCount` counts drawing roots holding the image. Drawing it several
  times in one root counts once. If two windows share an image, hiding one
  leaves the other root's pin in place.
- Core keeps pixels pinned when the app moves to the background, an image is
  partly covered or a complex clip or transform makes visibility uncertain.
  Only opaque rectangles count toward full coverage. A circle covering the
  entire image does not by itself release the pixels.
- Core can unpin pixels only when the last root has released the image, Core
  holds the only native reference and there has been no external pixel access.
  A shader, filter or pixel view may outlive a frame. Once external access
  succeeds, Core keeps the pixels pinned for the rest of the image's lifetime.

## Compatibility

The drawing root now manages pixel protection. This removes
`OhosImageCache.putManaged`, `OhosImageCache.acquire` and `OhosCachedImageLease`.
Callers that used leases must migrate and recompile. Use `OhosImageCache.put`
and `OhosImageCache.get` for caching, draw the bitmap directly and remove the
lease's `close()` call. Existing callers of the standard drawing APIs need no changes.

## Validation

Build Core with matching Skiko API and Fusion renderer artifacts. On a device,
check prefetch without display, tab switches, list reuse, backgrounding,
partial and full occlusion, and images shared across windows. Under memory
pressure, verify that a reclaimed image draws correctly when it returns to view.
