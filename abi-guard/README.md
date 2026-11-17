<!--
  Copyright (c) 2026 Huawei Device Co., Ltd.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
-->

# OHOS published ABI guard

Standalone Gradle project for the **published OHOS klib ABI gate** on Compose Multiplatform Core (46 modules). It is **not** in root `settings.gradle` and does not run on normal `./gradlew` / `:mpp:publish*`.

## How it is wired

1. `./scripts/ohos-klib-abi.sh` runs `./gradlew -p abi-guard jar` → `abi-guard/build/libs/compose-multiplatform-abi-guard.jar`.
2. Main build runs with `--init-script abi-guard/init.gradle`.
3. Init script puts the JAR on the root buildscript classpath and applies `jetbrains.androidx.ohos-published-abi` on `compose-multiplatform-core` only.
4. The plugin enables KGP `abiValidation()` for catalog modules (`baselines/published/artifacts.txt`). Library `build.gradle` files are unchanged.

Without the init script, tasks like `:checkOhosPublishedAbi` are not registered.

## Layout

| Path | Role |
| --- | --- |
| `build.gradle.kts` / `settings.gradle.kts` | Guard JAR + tests. |
| `init.gradle` | Plugin injection (akinterop pattern). |
| `src/main/kotlin/` | Plugin, catalog, fork check, summary. |
| `baselines/published/` | Committed `*.klib.api` + `artifacts.txt`. |

---

## Baselines in `baselines/published/`

Public API snapshots for libraries that ship an OHOS klib. Uses KGP `abiValidation()` / `abi-tools`. With both `ohosArm64` and `ohosX64`, the gate also checks that public surfaces do not **fork**.

| File | Purpose |
| --- | --- |
| `artifacts.txt` | `shortName` + Gradle path; must match `OhosPublishedAbiModules.kt`. |
| `<shortName>/<project.name>.klib.api` | Merged OHOS baseline; **commit to git**. KGP dump text is prefixed with an Apache `//` license block after `internalDumpKotlinAbi` so `check` matches committed baselines. |

Example: `:compose:runtime:runtime` → `runtime/runtime.klib.api`.

`dump` / `check` / `update` compile **only** `ohosArm64` and `ohosX64` for catalog modules.

---

## Kotlin version

**Change `gradle/libs.versions.toml`** (`kotlin`, `kotlinCoroutines`, `atomicFu`, …) when you want a new compiler train for OHOS builds and ABI dumps. Then run `./scripts/ohos-klib-abi.sh`; Gradle resolves dependencies on the first run (optional `--refresh-dependencies` if caches are stale).

The script copies the `kotlin` version from the toml into `-PktVersion` for `./gradlew -p abi-guard jar` so the guard plugin matches the same KGP. Module compilation always uses the version catalog, not an environment override.

Advanced (uncommon): `-PktVersion=…` or the legacy env name `INTEROP_KT_VERSION` only affect how the guard JAR is built when you have not passed `-PktVersion`; they must stay aligned with toml `kotlin`. Compose does not use akinterop coroutines/atomicfu env vars.

---

## Commands (repository root)

```bash
./scripts/ohos-klib-abi.sh check     # default: diff vs baselines + summary
./scripts/ohos-klib-abi.sh dump      # snapshots under module build/ only
./scripts/ohos-klib-abi.sh update    # refresh baselines/published/ after review
```

### First-time baseline

1. `./scripts/ohos-klib-abi.sh update`
2. Review; commit `abi-guard/baselines/published/**`
3. `./scripts/ohos-klib-abi.sh check` → exit `0`

Without baselines, `check` → `MISSING`, exit `2`.

### After an API change

1. `./scripts/ohos-klib-abi.sh check` → `DIFF` / KGP `<<<ABI has changed>>>`
2. Review; `./scripts/ohos-klib-abi.sh update`
3. `check` → `0`; commit baselines with code

### Compiler upgrade

If `abi-tools` output changes, some modules may `DIFF` even when source API is unchanged. Review, then `update` when the new dump is the intended contract.

### Build JAR / tests manually

```bash
./gradlew -p abi-guard jar --no-configuration-cache
./gradlew -p abi-guard test --no-configuration-cache
```

Use `-PktVersion=…` only for ad-hoc JAR builds without editing the toml; normal workflow needs no extra flags.

---

## `ohos-klib-abi.sh` arguments

First argument = action; rest forwarded to `./gradlew` with `--init-script abi-guard/init.gradle`.

| Argument | Meaning |
| --- | --- |
| *(omitted)* | Same as `check`. |
| `dump` | `:dumpOhosPublishedAbi` — writes `build/kotlin/abi/*.klib.api`; does not touch baselines. |
| `check` | `:checkOhosPublishedAbi` — diff, fork check, summary. |
| `update` | `:updateOhosPublishedAbi` — copies snapshots into `baselines/published/`. |
| other | Usage error, exit `2`. |

Script-added flags:

| Flag | When | Why |
| --- | --- | --- |
| `--no-configuration-cache` | always | Gate incompatible with configuration cache. |
| `--no-configure-on-demand` | always | Init script + buildscript JAR classloader. |
| `--continue` | `check` | List all modules before failing. |

`check` deletes stale root `exit-code` before running.

### Script exit (`check`)

Reads `build/ohos-published-abi/exit-code` or `out/compose-multiplatform-core/build/ohos-published-abi/exit-code`. Non-zero in file → script exits with that value (overrides Gradle when using `--continue`).

## Gradle properties

| Property | Meaning |
| --- | --- |
| `-PktVersion` | Optional KGP for `abi-guard jar`; default = `kotlin` from `libs.versions.toml`. |
| `-Pohos.published.abi.skip=true` | Skip gate for all catalog modules (local only). |

---

## Gradle tasks (with init script)

| Task | Description |
| --- | --- |
| `:verifyOhosPublishedAbiCatalog` | `artifacts.txt` vs `OhosPublishedAbiModules`. |
| `:dumpOhosPublishedAbi` | All 46 modules. |
| `:checkOhosPublishedAbi` | Check + summary. |
| `:updateOhosPublishedAbi` | Refresh baselines. |
| `:ohosPublishedAbiSummary` | `check-report.txt` + `exit-code`. |
| `:<module>:dumpOhosPublishedAbi` / `check…` / `update…` | Single module (`abi` group). |
| `:<module>:checkOhosPublishedFork` | arm64/x64 fork check. |

Single module:

```bash
./gradlew -p abi-guard jar --no-configuration-cache

./gradlew --init-script abi-guard/init.gradle \
  :compose:runtime:runtime:checkOhosPublishedAbi \
  --no-configuration-cache --no-configure-on-demand
```

---

## `check` output

| Marker | Meaning |
| --- | --- |
| `OK` | Matches baseline (`arm64/x64=consistent` when applicable). |
| `DIFF` | Differs from baseline file. |
| `MISSING` | Dump or baseline missing. |
| `FORK` | Symbol only on one OHOS target. |

Banner: `modules`, `matched`, `diffs`, `forks`, `missing`, `result`, `exit`, `report`.

| File | Path |
| --- | --- |
| `check-report.txt` | `build/ohos-published-abi/` or `out/compose-multiplatform-core/build/ohos-published-abi/` |
| `exit-code` | Same directory; `0` / `1` / `2` |

| Exit | Meaning |
| --- | --- |
| `0` | All match, no fork. |
| `1` | Diff or fork. |
| `2` | Missing dump/baseline. |

Ephemeral dumps: `<module>/build/kotlin/abi/<project.name>.klib.api` (or under `out/…`).

## Tips

- Script builds the JAR every run; long OH compile for 46 modules.
- Skip: `./scripts/ohos-klib-abi.sh check -Pohos.published.abi.skip=true`
