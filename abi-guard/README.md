# Published klib ABI gate

Copyright (c) 2026 Huawei Device Co., Ltd.

Licensed under the Apache License, Version 2.0. See the repository `LICENSE` file.

This directory stores the checked-in public ABI of the published Kotlin/Native klibs.
The gate compares a fresh Kotlin Gradle Plugin (`abiValidation`) dump with these files
and rejects an `ohosArm64` / `ohosX64` split of the public API.

`abi-guard` is not a Gradle project. It contains only baselines. The driver is
`scripts/ohos-klib-abi.sh` (`scripts/ohos_klib_abi.py`). Gradle task registration
lives in `buildSrc/private/src/main/kotlin/org/jetbrains/androidx/build/OhosPublishedAbi.kt`,
applied from `JetBrainsAndroidXImplPlugin` when the Kotlin Multiplatform plugin is applied.

## Guarded targets

A dump keeps only these Kotlin/Native targets when the module actually has them:

| Target | When it is included |
| --- | --- |
| `ohosArm64` | The module declares `ohos()` or `ohosArm64` |
| `ohosX64` | The module declares `ohos()` or `ohosX64` |
| `iosArm64` | The module declares `ios()` (or `iosArm64`) and the Mac platform group is enabled |
| `iosSimulatorArm64` | The module declares `ios()` (or `iosSimulatorArm64`) and the Mac platform group is enabled |

`ios()` in this repository creates `iosArm64` and `iosSimulatorArm64` only.
`androidx.enabled.kmp.target.platforms` in `gradle.properties` is `-js,-wasm`, so the Mac
and OHOS platform groups stay enabled and those four targets can be created.
Passing `-mac` removes the iOS targets from the dump. Passing `-ohos` removes the OHOS targets
and the catalog check fails, because every catalog module must declare OHOS.

Targets that are configured on a module but are not part of this gate are dropped before the
dump is written. That includes JVM, Android, `macosArm64`, JS, Wasm, Linux, MinGW, tvOS, and
watchOS. Their compile tasks are also disabled when the Gradle invocation requests only
`internalDumpKotlinAbi`, `checkKotlinAbi`, or `updateKotlinAbi`.

`ui-arkui` (`:compose:ui:ui-arkui`) declares `ohosArm64` and `ohosX64` directly and does not
declare `ios()`. Its baseline stays OHOS-only. Every other catalog module that calls `ios()`
includes the two iOS targets in the same `.klib.api` file.

The public ABI covered here excludes declarations annotated with the experimental and internal
markers listed in `OhosPublishedAbi.kt` (`Experimental*`, `Internal*Compose*`,
`SavedStateHandleSaveableApi`, `ExperimentalWindowApi`, and the rest of that set).

## What is checked

1. **Catalog.** `baselines/published/artifacts.txt` lists the 46 published modules.
   Each non-comment line is `shortName<TAB>gradlePath`. The module's `build.gradle` or
   `build.gradle.kts` must declare `ohos()`, `ohosArm64`, or `ohosX64`
   (`ohos()` / `ohosArm64 { }` both match). A module that merely calls `ohos()` elsewhere in
   the tree is not gated until it is added to this file.
2. **Byte compare.** `check` runs `:checkKotlinAbi` once for every catalog module.
   Kotlin Gradle Plugin compares the raw dump with a license-stripped copy of the baseline.
   A mismatch is `DIFF`.
3. **OHOS fork.** For a module that declares both OHOS architectures (`ohos()`, or both
   `ohosArm64` and `ohosX64`), the dump header must list `ohosArm64` and `ohosX64`.
   A later `// Targets:` group that contains only one of those two architectures, after
   `// Alias:` expansion, is `FORK`. iOS-only declarations are allowed and are not forks.
   A single-architecture OHOS module is reported as `single-target`, not as a fork.
   The current catalog modules all declare both OHOS architectures.

## Layout

```
abi-guard/baselines/published/
  artifacts.txt
  <shortName>/<projectName>.klib.api
```

Example: `ui/ui.klib.api` is the baseline for `:compose:ui:ui`.

Committed `.klib.api` files start with the Apache 2.0 header
`// Copyright (c) 2026 Huawei Device Co., Ltd.`. Kotlin Gradle Plugin dumps do not emit that
header, so `check` writes a stripped copy to:

```
out/compose-multiplatform-core/build/ohos-published-abi/reference/<shortName>/
```

Fresh dumps are written to:

```
out/compose-multiplatform-core/<project/path>/build/kotlin/abi/<projectName>.klib.api
```

`OUT_DIR` overrides the `out` directory. The report of a `check` run is:

```
out/compose-multiplatform-core/build/ohos-published-abi/check-report.txt
out/compose-multiplatform-core/build/ohos-published-abi/exit-code
```

`update` copies every file under `build/kotlin/abi/` into the module's baseline directory and
prepends the license header.

## Commands

From the repository root:

```bash
./scripts/ohos-klib-abi.sh dump
./scripts/ohos-klib-abi.sh check
./scripts/ohos-klib-abi.sh update
```

Extra arguments after the action are passed to `./gradlew`. The script always adds
`--no-configuration-cache` and `--no-configure-on-demand`. `check` also adds `--continue`.

| Action | Gradle tasks | Result |
| --- | --- | --- |
| `dump` | `:internalDumpKotlinAbi` for each catalog module | Writes dumps and prepends the license header. Does not touch baselines. |
| `check` | `:checkKotlinAbi` for each catalog module, one invocation | Prints the summary banner and writes `check-report.txt`. |
| `update` | same dump tasks as `dump` | Replaces `baselines/published/<shortName>/` after the fork check passes. |

`check` is the default when no action is given.

### Exit codes

| Code | Meaning |
| --- | --- |
| 0 | Every module matches and no OHOS fork was found. Banner `result=OK`. |
| 1 | At least one `DIFF` or `FORK`, or `update` refused to copy because of a fork. Banner `result=FAILED` on `check`. |
| 2 | Usage error, missing dump, or missing baseline file. Banner `result=ENV` on `check`. |

The banner ends with `OHOS_PUBLISHED_ABI_EXIT=<code>` and a totals line:

```
modules=<n>  matched=<n>  diffs=<n>  forks=<n>  missing=<n>
```

Per-module lines are `OK`, `DIFF`, `MISSING`, and `FORK`.

### Gradle properties

| Property | Effect |
| --- | --- |
| `-Pohos.published.abi.skip=true` | `configurePublishedOhosAbi` returns immediately. Catalog modules do not register `abiValidation`. |
| `-Pohos.published.abi.referenceDir=<dir>` | That Gradle invocation compares every catalog module with this single directory. The script does not set it. `check` relies on the per-module directory under `build/ohos-published-abi/reference/`. |

## Adding or removing a module

1. Confirm the module publishes an OHOS klib and its build script declares `ohos()` or
   `ohosArm64` / `ohosX64`.
2. Add or remove one tab-separated line in `baselines/published/artifacts.txt`.
   `shortName` is the baseline directory name. `gradlePath` is the Gradle project path.
3. Run `./scripts/ohos-klib-abi.sh update` for a new module, review the `.klib.api` diff,
   then run `./scripts/ohos-klib-abi.sh check`.

An intentional public-ABI change uses the same `update` then `check` sequence.
`update` rewrites every catalog baseline, so review the diff before committing it.

## Catalog

`artifacts.txt` is the list the script and `OhosPublishedAbi.kt` both read.
Every module below declares `ohos()`, so the dump contains `ohosArm64` and `ohosX64`.
Every module except `ui-arkui` also declares `ios()`, so the dump also contains
`iosArm64` and `iosSimulatorArm64`. `ui-arkui` declares `ohosArm64 { }` and `ohosX64 { }`
and has no iOS target.

| shortName | Gradle path | Dump targets |
| --- | --- | --- |
| `adaptive` | `:compose:material3:adaptive:adaptive` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `adaptive-layout` | `:compose:material3:adaptive:adaptive-layout` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `adaptive-navigation` | `:compose:material3:adaptive:adaptive-navigation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `animation` | `:compose:animation:animation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `animation-core` | `:compose:animation:animation-core` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `animation-graphics` | `:compose:animation:animation-graphics` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `annotation` | `:annotation:annotation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `collection` | `:collection:collection` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `export` | `:compose:export:export` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `foundation` | `:compose:foundation:foundation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `foundation-layout` | `:compose:foundation:foundation-layout` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-common` | `:lifecycle:lifecycle-common` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-runtime` | `:lifecycle:lifecycle-runtime` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-runtime-compose` | `:lifecycle:lifecycle-runtime-compose` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-viewmodel` | `:lifecycle:lifecycle-viewmodel` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-viewmodel-compose` | `:lifecycle:lifecycle-viewmodel-compose` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-viewmodel-navigation3` | `:lifecycle:lifecycle-viewmodel-navigation3` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `lifecycle-viewmodel-savedstate` | `:lifecycle:lifecycle-viewmodel-savedstate` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material` | `:compose:material:material` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material-navigation` | `:compose:material:material-navigation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material-ripple` | `:compose:material:material-ripple` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material3` | `:compose:material3:material3` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material3-adaptive-navigation-suite` | `:compose:material3:material3-adaptive-navigation-suite` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `material3-window-size-class` | `:compose:material3:material3-window-size-class` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigation-common` | `:navigation:navigation-common` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigation-compose` | `:navigation:navigation-compose` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigation-runtime` | `:navigation:navigation-runtime` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigation3-runtime` | `:navigation3:navigation3-runtime` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigation3-ui` | `:navigation3:navigation3-ui` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigationevent` | `:navigationevent:navigationevent` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `navigationevent-compose` | `:navigationevent:navigationevent-compose` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `runtime` | `:compose:runtime:runtime` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `runtime-annotation` | `:compose:runtime:runtime-annotation` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `runtime-saveable` | `:compose:runtime:runtime-saveable` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `savedstate` | `:savedstate:savedstate` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `savedstate-compose` | `:savedstate:savedstate-compose` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui` | `:compose:ui:ui` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-adaptive` | `:compose:ui:ui-adaptive` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-arkui` | `:compose:ui:ui-arkui` | `ohosArm64`, `ohosX64` |
| `ui-backhandler` | `:compose:ui:ui-backhandler` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-geometry` | `:compose:ui:ui-geometry` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-graphics` | `:compose:ui:ui-graphics` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-text` | `:compose:ui:ui-text` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-unit` | `:compose:ui:ui-unit` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `ui-util` | `:compose:ui:ui-util` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
| `window-core` | `:window:window-core` | `ohosArm64`, `ohosX64`, `iosArm64`, `iosSimulatorArm64` |
