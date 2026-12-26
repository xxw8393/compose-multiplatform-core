# OHOS Skiko, Image Pipeline & Cross-Platform Alignment Guide (#1, #3, #5, #20)

## #1 Unified Skiko Memory & Texture Abstraction
- **Idea**: Converge `OhosSkiaMemoryTrim`, `SkiaMemoryCompat`, and `OhosSkiaDirectContextRegistry` behind a single `SkiaMemoryController` interface in `skikoMain` once cross-repo Skiko changes are coordinated.
- **Exit Path**: Remove OHOS-only wrappers as soon as `actual` implementations live in Skiko.

## #3 Single Default Image Decode Path
- **Idea**: Standardize on `OhosImageDecodeMode.NAPI_ASYNC_WITH_PIN` as the sole default path. Treat Purgeable / FFRT / Fusion pixel protection switches as explicit compatibility fallbacks with removal dates.

## #5 `ComposeScene` Multi-Platform Behavior Alignment
- **Idea**: Maintain shared assertion coverage in `skikoTest` / `ohosTest` for:
  - Focus recovery when tapping a previously focused text field (`c5186054f`).
  - Cutout / system avoidance insets (`8b0404267`).
  - IME terminal actions and dismissal sync.

## #20 Dependency Baseline Convergence
- **Idea**: Track gap between `feature/mem_leak_fix` Skiko (`0.150.2-0.2.0-08`) and upstream `jb-main` (`0.159.0-alpha01`). Sync in small isolated PRs gated by `scripts/run_ohos_memory_regression.sh`.
