# OHOS Recomposition, N-API Bridge, A11y & Interop Checklist (#11, #15, #16, #17)

## #11 Recomposition Hotspot Governance
- Enable Compose compiler metrics/reports on release-like builds to list unstable classes and non-skippable composables.
- Prioritize top 10 hot list/page components: add `key` / `contentType` to `Lazy*`, move derived calculations into `derivedStateOf`, and avoid overusing `@Immutable` on mutable data.

## #15 ArkUI / N-API Batching & Zero-Copy Protocol
- Profile top N-API call sites by invocation count per frame.
- Batch property updates into a single struct call per frame; prefer path-based or shared-buffer loading for binary font/image assets.

## #16 Lazy A11y Semantics & Incremental Sync
- Gate all semantics tree construction and cache writes on `isAccessibilityEnabled`.
- Immediately clear semantic caches and native query arenas when accessibility is disabled or the host enters `DISPOSING`.

## #17 Interop Embedded Compose Registry & Composition Boundary
- Register `InteropEmbeddedComposeRegistry` teardown in `OhosDisposableScope` Phase 3 (`UNREGISTER_REGISTRIES`).
- Avoid redundant clipping layers and offscreen buffers around nested ArkUI/Compose interop views.
