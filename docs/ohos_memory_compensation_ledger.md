# OHOS Memory Compensation Layer & Shared Source Ledger

This ledger tracks:
1. **Kotlin-side compensation layers (#33)** required because the current OHOS Skia/Skiko version (`0.150.2-0.2.0-08`) cannot safely and promptly release underlying GPU textures and text caches on its own. **Do NOT delete any entry below before its Exit Criteria are verified on device.**
2. **Existing `commonMain` / `skikoMain` modifications (#2)** on `feature/mem_leak_fix` that need upstream alignment or isolation review.

---

## 1. Kotlin-Side Compensation Layers (#33)

| Module / File | Compensated Skia / OHOS Gap | Isolation Target | Exit Criteria (When Safe to Remove) |
| --- | --- | --- | --- |
| `OhosSkiaMemoryTrim.kt` / `OhosSkiaDirectContextRegistry.kt` | Skia GPU resource cache & strike cache not safely/promptly reclaimed on hide/dispose | `OhosDisposableScope` (Phase 2) + `OhosMemoryPolicyEngine` | Upgraded Skiko/Graphite safely releases GPU/strike caches on hide/dispose without RSS spike |
| `OhosImageMemoryPolicy.kt` / `OhosNoCopyImageBitmapPins.kt` / `OhosSessionBoundImageBitmap.kt` | Underlying pixel buffers / Purgeable textures require explicit visibility pinning & post-close CPU release | Single image decode/cache pipeline (#3) + `OhosMemoryPolicyEngine` | Unified Skiko/OHOS image pipeline provides safe automatic pixel reclamation |
| `OhosParagraphStyleCache.kt` / `PlatformFont.skiko.kt` / `Cache.native.kt` | Private `FontCollection` / text caches retain high native heap if not explicitly trimmed on hide | `OhosMemoryPolicyEngine` (`SOFT_RECLAIM_REBUILDABLE` / `AGGRESSIVE_RECLAIM`) | Upstream Skia/Skiko exposes safe bounded text/font cache clearing with verified RSS ceiling |
| `ComposeArkUIViewContainer.kt` (`disposeKotlinResourcesOnly`) | `mediator.closeRender()` must run before `Unregister` while native `XComponentRender` & EGL context are still alive | `OhosDisposableCoordinator` (`CLOSE_RENDER_AND_GPU` → `UNREGISTER_REGISTRIES`) | Verified via `OhosDisposableScope` across all host teardown paths |
| `JsEnv.kt` (`IdempotentStableRef`) | Deferred JS GC finalizer and Kotlin `dispose()` can race and double-free `StableRef` | `IdempotentStableRef.releaseOnce()` | Always keep (fundamental N-API safety primitive) |

---

## 2. Shared Source Set (`commonMain` / `skikoMain`) Change Ledger (#2)

| Commit | Files | Action Plan |
| --- | --- | --- |
| `7f7895f70` | `compose/runtime/runtime-saveable/src/commonMain/.../SaveableStateHolder.kt`, `compose/ui/ui/src/commonMain/.../SubcomposeLayout.kt` | Add targeted unit tests; evaluate upstreaming to `jb-main` / AOSP |
| `0f8f22d8b` | `compose/ui/ui-text/src/skikoMain/.../PlatformFont.skiko.kt`, `SkiaFontLoader.skiko.kt`, `ParagraphBuilder.skiko.kt`, `Cache.*.kt` | Verify JVM/Web/Desktop build parity; track Skiko upstream font cache clear APIs |
