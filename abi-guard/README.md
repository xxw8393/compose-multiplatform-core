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

1. **Catalog drift.** Same idea as compose_multiplatform: `artifacts.txt` must
   list the same OHOS modules as the settings-derived set (currently the published
   46). Each line is `shortName<TAB>gradlePath` (`shortName` = last path segment).
   File order does not need to match `settings.gradle` include order. Deleting or
   adding a row without matching settings makes `dump` / `check` / `update` fail
   with exit `1`, e.g. `drifted from settings.gradle OHOS modules (45 vs 46)`.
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
| 1 | Catalog entry drifted (missing from settings / no OHOS / bad shortName), at least one `DIFF` or `FORK`, or `update` refused to copy because of a fork. Banner `result=FAILED` on `check`. |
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

1. Add `includeProject` + `JetBrainsAndroidXPlugin` + `ohos()` / `ohosArm64` / `ohosX64`
   (or remove them). Drift is computed from that set.
2. Update `baselines/published/artifacts.txt` to match (`shortName` = last path segment).
   `dump` fails until the file is aligned.
3. Run `./scripts/ohos-klib-abi.sh update`, review the `.klib.api` diff, then `check`.

An intentional public-ABI change uses the same `update` then `check` sequence.
`update` rewrites every catalog baseline, so review the diff before committing it.

## Catalog

`artifacts.txt` must stay identical to `expected_catalog()` in `scripts/ohos_klib_abi.py`
(currently 46 modules). Dump targets:

- Modules that declare `ohos()` / both `ohosArm64` and `ohosX64`: `ohosArm64`, `ohosX64`
- Plus `iosArm64`, `iosSimulatorArm64` when the module also declares `ios()`
- `ui-arkui` declares `ohosArm64 { }` / `ohosX64 { }` only, so its dump stays OHOS-only
