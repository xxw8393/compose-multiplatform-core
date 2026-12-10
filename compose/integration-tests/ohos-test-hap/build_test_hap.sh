#!/bin/bash
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

# Build script for Compose OHOS Instrumented Test HAP
#
# Prerequisites:
#   - OHOS SDK installed (OHOS_SDK_HOME or DEVECO_STUDIO_HOME set)
#   - DevEco Studio or hvigor CLI available
#
# Optional environment:
#   COMPOSE_OHOS_CORE_RENDERER_BACKEND  Core source-set backend mode used while
#                                       compiling/linking core klibs. Defaults to
#                                       "both" so shared OHOS sources can see
#                                       both Skia and Fusion backend symbols.
#
# Usage:
#   ./build_test_hap.sh [--debug|--release] [--skip-core] [--skip-kn] [--skip-hap] [--arkts-tests-only] [--modules <list>] [--renderer-backend <backend>] [--gradle-arg <arg>]...
#
# Module selection:
#   --modules all         Include all test modules (default)
#   --modules ui          Only compose:ui:ui tests
#   --modules ui,runtime  UI + runtime tests
#   --modules ui,material UI + material tests
#   --modules geometry    Only compose:ui:ui-geometry tests
#   --modules unit        Only compose:ui:ui-unit tests
#   --modules graphics    Only compose:ui:ui-graphics tests
#   --modules animation-core Only compose:animation:animation-core tests
#   --modules geometry,unit,graphics,animation-core  Pure computation tests from low-risk upstream modules

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# ohos-test-hap/ is at: compose/integration-tests/ohos-test-hap/
# core root is:         compose_multiplatform_core/
CORE_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
ROOT_PROJECT_NAME="$(sed -nE "s/^[[:space:]]*rootProject[.]name[[:space:]]*=[[:space:]]*['\"]([^'\"]+)['\"].*/\1/p" "$CORE_DIR/settings.gradle")"
: "${ROOT_PROJECT_NAME:?Cannot read rootProject.name from settings.gradle}"

BUILD_TYPE="debug"
SKIP_CORE=false
SKIP_KN=false
SKIP_HAP=false
ARKTS_TESTS_ONLY=false
TEST_MODULES="all"
RENDERER_BACKEND="fusion-renderer"
CORE_RENDERER_BACKEND="${COMPOSE_OHOS_CORE_RENDERER_BACKEND:-both}"
GRADLE_ARGS=()

while [[ $# -gt 0 ]]; do
    case $1 in
        --release) BUILD_TYPE="release"; shift ;;
        --debug) BUILD_TYPE="debug"; shift ;;
        --skip-core) SKIP_CORE=true; shift ;;
        --skip-kn) SKIP_KN=true; shift ;;
        --skip-hap) SKIP_HAP=true; shift ;;
        --arkts-tests-only) ARKTS_TESTS_ONLY=true; shift ;;
        --modules) TEST_MODULES="$2"; shift 2 ;;
        --renderer-backend) RENDERER_BACKEND="$2"; shift 2 ;;
        --gradle-arg) GRADLE_ARGS+=("$2"); shift 2 ;;
        -h|--help)
            echo "Usage: $0 [--debug|--release] [--skip-core] [--skip-kn] [--skip-hap] [--arkts-tests-only] [--modules <list>] [--renderer-backend <backend>] [--gradle-arg <arg>]..."
            echo ""
            echo "Options:"
            echo "  --debug          Build debug HAP (default)"
            echo "  --release        Build release HAP"
            echo "  --skip-core      Skip core compilation (use cached klibs)"
            echo "  --skip-kn        Skip KN linking (use existing libkn.so)"
            echo "  --skip-hap       Skip HAP build (only produce libkn.so)"
            echo "  --arkts-tests-only   Run ArkUI host unit tests without building a HAP"
            echo "  --modules        Comma-separated list of test modules (default: all)"
            echo "                   Available: ui, geometry, unit, graphics, animation-core, runtime, material"
            echo "  --renderer-backend fusion-renderer|skia"
            echo "                   Runtime renderer backend this HAP is expected to verify (default: fusion-renderer)"
            echo "                   Core source-set mode is controlled separately by COMPOSE_OHOS_CORE_RENDERER_BACKEND (default: both)"
            echo "  --gradle-arg <arg>  Pass an extra Gradle argument to each ./gradlew invocation (repeatable)"
            exit 0 ;;
        *) echo "Unknown option: $1"; exit 1 ;;
    esac
done

case "$RENDERER_BACKEND" in
    fusion-renderer|skia) ;;
    *) echo "Invalid --renderer-backend: $RENDERER_BACKEND"; exit 1 ;;
esac

case "$CORE_RENDERER_BACKEND" in
    both|fusion-renderer|skia) ;;
    *) echo "Invalid COMPOSE_OHOS_CORE_RENDERER_BACKEND: $CORE_RENDERER_BACKEND"; exit 1 ;;
esac

IFS=',' read -r -a SELECTED_MODULES <<< "$TEST_MODULES"
if [ "${#SELECTED_MODULES[@]}" -eq 0 ]; then
    echo "Invalid --modules: empty. Available: all, ui, geometry, unit, graphics, animation-core, runtime, material"
    exit 1
fi

HAS_ALL=false
for module in "${SELECTED_MODULES[@]}"; do
    module="$(echo "$module" | xargs)"
    case "$module" in
        all) HAS_ALL=true ;;
        ui|geometry|unit|graphics|animation-core|runtime|material) ;;
        *)
            echo "Invalid --modules: $module"
            echo "Available modules: all, ui, geometry, unit, graphics, animation-core, runtime, material"
            echo "To onboard a new module, update ohos-test-launcher/build.gradle and this build_test_hap.sh."
            exit 1 ;;
    esac
done
if [ "$HAS_ALL" = true ] && [ "${#SELECTED_MODULES[@]}" -gt 1 ]; then
    echo "Invalid --modules: all cannot be combined with other modules"
    exit 1
fi

has_test_module() {
    local wanted="$1"
    if [ "$HAS_ALL" = true ]; then
        return 0
    fi
    for module in "${SELECTED_MODULES[@]}"; do
        module="$(echo "$module" | xargs)"
        if [ "$module" = "$wanted" ]; then
            return 0
        fi
    done
    return 1
}

resolve_ohpm() {
    local candidate
    local candidates=()
    if [ -n "${OHPM_HOME:-}" ]; then
        candidates+=("$OHPM_HOME/bin/ohpm")
    fi
    if [ -n "${DEVECO_ROOT:-}" ]; then
        candidates+=("$DEVECO_ROOT/tools/ohpm/bin/ohpm")
    fi
    if [ -n "${DEVECO_STUDIO_HOME:-}" ]; then
        candidates+=("$DEVECO_STUDIO_HOME/tools/ohpm/bin/ohpm")
    fi
    if [ -n "${OHOS_HOME:-}" ]; then
        candidates+=("$OHOS_HOME/tools/ohpm/bin/ohpm")
    fi
    candidates+=("/Applications/DevEco-Studio.app/Contents/tools/ohpm/bin/ohpm")

    for candidate in "${candidates[@]}"; do
        if [ -x "$candidate" ]; then
            echo "$candidate"
            return 0
        fi
    done
    if command -v ohpm &> /dev/null; then
        command -v ohpm
        return 0
    fi
    return 1
}

install_ohpm_dependencies() {
    local ohpm_bin
    if ! ohpm_bin="$(resolve_ohpm)"; then
        echo "[4/4] ERROR: ohpm not found."
        echo "  Ensure DevEco Studio is installed at /Applications/DevEco-Studio.app"
        echo "  Or set OHPM_HOME/DEVECO_ROOT/DEVECO_STUDIO_HOME so tools/ohpm/bin/ohpm is available."
        exit 1
    fi

    export PATH="$(dirname "$ohpm_bin"):$PATH"
    echo "[4/4] Installing OHPM dependencies with: $ohpm_bin"
    (
        cd "$SCRIPT_DIR"
        "$ohpm_bin" install
    )
    (
        cd "$SCRIPT_DIR/entry"
        "$ohpm_bin" install
    )
}

run_arkui_unit_tests() {
    local module_dir="$CORE_DIR/compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose"
    local report="$module_dir/.test/default/intermediates/test/coverage_data/test_result.txt"
    # The SDK can return success even when the previewer reports an assertion failure.
    rm -f "$report"
    local hvigorw=hvigorw
    if [ -x ./hvigorw ]; then hvigorw=./hvigorw; fi
    "$hvigorw" test --mode module -p module=compose@default -p product=default
    python3 "$CORE_DIR/busytown/ohos/ohos_arkui_unit_report.py" "$report"
}

if [ "$ARKTS_TESTS_ONLY" = true ]; then
    cd "$SCRIPT_DIR"
    install_ohpm_dependencies
    run_arkui_unit_tests
    exit 0
fi

RENDERER_ARGS=(
    -Pcompose.ohos.rendererbackend="$CORE_RENDERER_BACKEND"
    -Pcompose.ohos.test.rendererbackend="$RENDERER_BACKEND"
)

BUILD_TYPE_CAP="$(echo "$BUILD_TYPE" | sed 's/^./\U&/')"
ENTRY_LIBS_DIR="$SCRIPT_DIR/entry/libs/arm64-v8a"

LAUNCHER_PROJECT="compose:integration-tests:ohos-test-launcher"

if [ -z "${OHOS_SDK_HOME:-}" ]; then
    if [ -f "$HOME/Library/OpenHarmony/Sdk/20/native/oh-uni-package.json" ]; then
        export OHOS_SDK_HOME="$HOME/Library/OpenHarmony/Sdk/20"
    elif [ -f "/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony/native/oh-uni-package.json" ]; then
        export OHOS_SDK_HOME="/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony"
    fi
fi

echo "============================================"
echo "Compose OHOS Instrumented Test HAP Build"
echo "Build type:  $BUILD_TYPE"
echo "Test modules: $TEST_MODULES"
echo "Renderer:    $RENDERER_BACKEND"
echo "Core renderer mode: $CORE_RENDERER_BACKEND"
echo "Core dir:    $CORE_DIR"
echo "Launcher:    $SCRIPT_DIR"
echo "============================================"

# Step 1: Build core (compile klibs for selected test modules)
if [ "$SKIP_CORE" = false ]; then
    echo ""
    echo "[1/4] Building core (compile Kotlin klibs for selected modules)..."
    cd "$CORE_DIR"

    MODULE_ARGS=""
    if has_test_module "ui" || has_test_module "geometry" || has_test_module "unit" || has_test_module "graphics" || [[ "$RENDERER_BACKEND" == "fusion-renderer" ]]; then
        # ui-geometry/ui-unit/ui-graphics are transitive api dependencies of :compose:ui:ui,
        # so compiling :compose:ui:ui also builds their klibs. When any of these four modules
        # is selected (or the fusion-renderer default pulls in ui), compile :compose:ui:ui.
        MODULE_ARGS="$MODULE_ARGS :compose:ui:ui:compileKotlinOhosArm64"
    fi
    if has_test_module "geometry"; then
        MODULE_ARGS="$MODULE_ARGS :compose:ui:ui-geometry:compileKotlinOhosArm64"
    fi
    if has_test_module "unit"; then
        MODULE_ARGS="$MODULE_ARGS :compose:ui:ui-unit:compileKotlinOhosArm64"
    fi
    if has_test_module "graphics"; then
        MODULE_ARGS="$MODULE_ARGS :compose:ui:ui-graphics:compileKotlinOhosArm64"
    fi
    if has_test_module "animation-core"; then
        MODULE_ARGS="$MODULE_ARGS :compose:animation:animation-core:compileKotlinOhosArm64"
    fi
    if has_test_module "runtime"; then
        MODULE_ARGS="$MODULE_ARGS :compose:runtime:runtime:compileKotlinOhosArm64"
    fi
    if has_test_module "material"; then
        MODULE_ARGS="$MODULE_ARGS :compose:material:material:compileKotlinOhosArm64"
    fi

    if [ -z "$MODULE_ARGS" ]; then
        echo "[1/4] ERROR: No modules selected. Use --modules all|ui|geometry|unit|graphics|animation-core|runtime|material"
        exit 1
    fi

    ./gradlew $MODULE_ARGS ${RENDERER_ARGS[@]+"${RENDERER_ARGS[@]}"} ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"} --no-daemon -q
    echo "[1/4] Core compilation done."
else
    echo "[1/4] Skipping core compilation (--skip-core)."
fi

# Step 2: Build KN shared library (libkn.so) via launcher module
if [ "$SKIP_KN" = false ]; then
    echo ""
    echo "[2/4] Building KN shared library (libkn.so) via ohos-test-launcher..."
    cd "$CORE_DIR"

    LINK_TASK=":$LAUNCHER_PROJECT:linkInstrumentedTestDebugSharedOhosArm64"
    ./gradlew "$LINK_TASK" -PtestModules="$TEST_MODULES" ${RENDERER_ARGS[@]+"${RENDERER_ARGS[@]}"} ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"} --no-daemon -q

    KN_SO="$CORE_DIR/out/$ROOT_PROJECT_NAME/compose/integration-tests/ohos-test-launcher/build/bin/ohosArm64/instrumentedTestDebugShared/libkn.so"

    if [ ! -f "$KN_SO" ]; then
        echo "ERROR: libkn.so not found at $KN_SO"
        exit 1
    fi

    echo "[2/4] KN shared library built: $(du -h "$KN_SO" | cut -f1)"
else
    echo "[2/4] Skipping KN linking (--skip-kn)."
fi

# Step 3: Copy artifacts to HAP entry
echo ""
echo "[3/4] Copying artifacts to HAP entry..."

mkdir -p "$ENTRY_LIBS_DIR"

KN_SO="$CORE_DIR/out/$ROOT_PROJECT_NAME/compose/integration-tests/ohos-test-launcher/build/bin/ohosArm64/instrumentedTestDebugShared/libkn.so"
KN_API_H="$CORE_DIR/out/$ROOT_PROJECT_NAME/compose/integration-tests/ohos-test-launcher/build/bin/ohosArm64/instrumentedTestDebugShared/libkn_api.h"
KN_API_INCLUDE_DIR="$SCRIPT_DIR/entry/src/main/cpp/include"

mkdir -p "$KN_API_INCLUDE_DIR"

if [ -f "$KN_SO" ]; then
    cp "$KN_SO" "$ENTRY_LIBS_DIR/libkn.so"
    echo "  libkn.so → entry/libs/arm64-v8a/ ($(du -h "$ENTRY_LIBS_DIR/libkn.so" | cut -f1))"
else
    echo "  WARNING: libkn.so not found, using existing copy (if any)"
fi

if [ -f "$KN_API_H" ]; then
    cp "$KN_API_H" "$KN_API_INCLUDE_DIR/libkn_api.h"
    echo "  libkn_api.h → entry/src/main/cpp/include/"
fi

echo "[3/4] Artifacts copied."

# Step 4: Build HAP
if [ "$SKIP_HAP" = false ]; then
    echo ""
    echo "[4/4] Building HAP..."
    cd "$SCRIPT_DIR"
    install_ohpm_dependencies
    run_arkui_unit_tests
    HAP_BUILD_START_NS="$(python3 -c 'import time; print(time.time_ns())')"

    if [ -f "hvigorw" ]; then
        ./hvigorw assembleHap --mode module -p module=entry@default -p product=default -p buildMode="$BUILD_TYPE"
        ./hvigorw assembleHap --mode module -p module=entry@ohosTest -p product=default -p buildMode="$BUILD_TYPE"
    elif command -v hvigorw &> /dev/null; then
        hvigorw assembleHap --mode module -p module=entry@default -p product=default -p buildMode="$BUILD_TYPE"
        hvigorw assembleHap --mode module -p module=entry@ohosTest -p product=default -p buildMode="$BUILD_TYPE"
    else
        echo "[4/4] ERROR: hvigorw not found."
        echo "  Ensure DevEco Studio is installed at /Applications/DevEco-Studio.app"
        echo "  Or set DEVECO_STUDIO_HOME to your DevEco installation path."
        exit 1
    fi

    python3 "$CORE_DIR/busytown/ohos/ohos_hap_artifacts.py" capture \
        --hap-dir "$SCRIPT_DIR" \
        --renderer-backend "$RENDERER_BACKEND" \
        --build-start-ns "$HAP_BUILD_START_NS" \
        --modules "$TEST_MODULES" \
        --build-mode "$BUILD_TYPE" \
        --core-renderer-backend "$CORE_RENDERER_BACKEND"
else
    echo "[4/4] Skipping HAP build (--skip-hap)."
fi

echo ""
echo "============================================"
echo "Build complete!"
echo ""
echo "Test modules: $TEST_MODULES"
echo "Renderer backend: $RENDERER_BACKEND"
echo ""
echo "To install and run Hypium tests:"
echo "  Use busytown/ohos/ohos_compose_tests.sh --gate hap --mode run"
echo "  The gate verifies entry/build/ohos-test-artifacts/$RENDERER_BACKEND/manifest.json"
echo "  and rejects unsigned, missing, stale, or hash-mismatched main/test HAPs."
echo ""
echo "To run specific tests:"
echo "  hdc shell aa test -b org.jetbrains.compose.testapp -m entry_test \\"
echo "    -s unittest OpenHarmonyTestRunner -s class ComposeInAppTests#snapshot.read_observer_sees_reads"
echo "============================================"
