#
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
#

set -euo pipefail

usage() {
cat <<'EOF'
Usage: ./scripts/build-ohos.sh [options]

OHOS / Compose CI build wrapper (publishComposeJbToMavenLocal).

Options (append matching Gradle -P flags for acceptance / diagnostics builds):
  --ohos-debug-enabled            -Pandroidx.kLogLevel=DEBUG
  --ohos-trace-enabled            -Pandroidx.ohosTraceEnabled=true
  --ohos-ltpo-diagnostics-enabled -Pandroidx.ohosLtpoDiagnostics=true
  -h, --help                      Show this help

Example (all three options):
  ./scripts/build-ohos.sh \
    --ohos-debug-enabled \
    --ohos-trace-enabled \
    --ohos-ltpo-diagnostics-enabled

Environment:
  ENABLE_ANDROID, ENABLE_OHOS_ARM64, ENABLE_OHOS_X64, ENABLE_UIKIT,
  RETRY_MAX_ATTEMPTS, RETRY_DELAY_SECONDS, GRADLE_USER_HOME, JAVA_HOME,
  ANDROID_HOME, ANDROID_SDK_ROOT
EOF
}

OHOS_DEBUG_ENABLED=false
OHOS_TRACE_ENABLED=false
OHOS_LTPO_DIAGNOSTICS_ENABLED=false

while [ "$#" -gt 0 ]; do
case "$1" in
 --ohos-debug-enabled)
   OHOS_DEBUG_ENABLED=true
   shift
   ;;
 --ohos-trace-enabled)
   OHOS_TRACE_ENABLED=true
   shift
   ;;
 --ohos-ltpo-diagnostics-enabled)
   OHOS_LTPO_DIAGNOSTICS_ENABLED=true
   shift
   ;;
 -h|--help)
   usage
   exit 0
   ;;
 --)
   shift
   break
   ;;
 -*)
   echo "ERROR: Unknown option: $1" >&2
   usage >&2
   exit 1
   ;;
 *)
   echo "ERROR: Unexpected argument: $1" >&2
   usage >&2
   exit 1
   ;;
esac
done

RETRY_MAX_ATTEMPTS="${RETRY_MAX_ATTEMPTS:-3}"
RETRY_DELAY_SECONDS="${RETRY_DELAY_SECONDS:-10}"
ENABLE_ANDROID="${ENABLE_ANDROID:-true}"
ENABLE_OHOS_ARM64="${ENABLE_OHOS_ARM64:-true}"
ENABLE_OHOS_X64="${ENABLE_OHOS_X64:-true}"
ENABLE_UIKIT="${ENABLE_UIKIT:-true}"

is_dependency_download_error() {
local log_file="$1"
grep -Eiq \
 'Could not resolve|Could not GET|Could not HEAD|Read timed out|Connection reset|Connection timed out|Temporary failure|503 Service Unavailable|502 Bad Gateway|Failed to fetch|ArtifactResolveException|Could not download|Verification of Gradle distribution failed' \
 "$log_file"
}

run_with_dependency_retry() {
local step_name="$1"
shift

local attempt=1
local max_attempts delay log_file
max_attempts="$RETRY_MAX_ATTEMPTS"
delay="$RETRY_DELAY_SECONDS"

while [ "$attempt" -le "$max_attempts" ]; do
 log_file="$(mktemp)"
 echo "[build-ohos] [$step_name] attempt ${attempt}/${max_attempts}"

 if "$@" 2>&1 | tee "$log_file"; then
   rm -f "$log_file"
   return 0
 fi

 if [ "$attempt" -lt "$max_attempts" ] && is_dependency_download_error "$log_file"; then
   echo "[build-ohos] [$step_name] dependency download seems failed, retrying in ${delay}s..."
   rm -f "$log_file"
   sleep "$delay"
   attempt=$((attempt + 1))
   continue
 fi

 rm -f "$log_file"
 return 1
done
}

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
echo "ERROR: JAVA_HOME must point to an installed JDK."
exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"
echo "Using JAVA_HOME: $JAVA_HOME"

find_android_sdk() {
    [[ -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME" ]] && echo "$ANDROID_HOME" && return
    [[ -n "${ANDROID_SDK_ROOT:-}" && -d "$ANDROID_SDK_ROOT" ]] && echo "$ANDROID_SDK_ROOT" && return
    [[ -d "$HOME/Library/Android/sdk" ]] && echo "$HOME/Library/Android/sdk" && return
    [[ -d "$HOME/Android/Sdk" ]] && echo "$HOME/Android/Sdk" && return
    [[ -d "/opt/android-sdk" ]] && echo "/opt/android-sdk" && return
    [[ -d "/usr/local/share/android-sdk" ]] && echo "/usr/local/share/android-sdk" && return
    return 1
}

if [[ -z "${ANDROID_HOME:-}" ]]; then
    ANDROID_HOME="$(find_android_sdk)" || {
        echo "Android SDK not found"
        exit 1
    }
    export ANDROID_HOME
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$PROJECT_ROOT"

export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PROJECT_ROOT/.gradle-ci}"
mkdir -p "$GRADLE_USER_HOME"
./gradlew --stop 2>/dev/null || true

COMPOSE_PLATFORMS=()
if [ "$ENABLE_ANDROID" = "true" ]; then
COMPOSE_PLATFORMS+=("android")
fi
if [ "$ENABLE_OHOS_ARM64" = "true" ]; then
COMPOSE_PLATFORMS+=("ohosArm64")
fi
if [ "$ENABLE_OHOS_X64" = "true" ]; then
COMPOSE_PLATFORMS+=("ohosX64")
fi
if [ "$ENABLE_UIKIT" = "true" ]; then
COMPOSE_PLATFORMS+=("uikit")
fi

if [ "${#COMPOSE_PLATFORMS[@]}" -eq 0 ]; then
echo "ERROR: No compose platforms enabled. Set at least one of ENABLE_ANDROID, ENABLE_OHOS_ARM64, ENABLE_OHOS_X64, ENABLE_UIKIT to true."
exit 1
fi

COMPOSE_PLATFORMS_ARG="$(IFS=,; echo "${COMPOSE_PLATFORMS[*]}")"

GRADLE_EXTRA_ARGS=("-Pcompose.platforms=$COMPOSE_PLATFORMS_ARG")
if [ "$OHOS_DEBUG_ENABLED" = "true" ]; then
GRADLE_EXTRA_ARGS+=("-Pandroidx.kLogLevel=DEBUG")
fi
if [ "$OHOS_TRACE_ENABLED" = "true" ]; then
GRADLE_EXTRA_ARGS+=("-Pandroidx.ohosTraceEnabled=true")
fi
if [ "$OHOS_LTPO_DIAGNOSTICS_ENABLED" = "true" ]; then
GRADLE_EXTRA_ARGS+=("-Pandroidx.ohosLtpoDiagnostics=true")
fi

if [ "$OHOS_DEBUG_ENABLED" = "true" ] || [ "$OHOS_TRACE_ENABLED" = "true" ] || [ "$OHOS_LTPO_DIAGNOSTICS_ENABLED" = "true" ]; then
echo "[build-ohos] OHOS diagnostics Gradle properties:"
[ "$OHOS_DEBUG_ENABLED" = "true" ] && echo "  -Pandroidx.kLogLevel=DEBUG"
[ "$OHOS_TRACE_ENABLED" = "true" ] && echo "  -Pandroidx.ohosTraceEnabled=true"
[ "$OHOS_LTPO_DIAGNOSTICS_ENABLED" = "true" ] && echo "  -Pandroidx.ohosLtpoDiagnostics=true"
fi

#run_with_dependency_retry "downloadAndroidSdk" ./jbdeps/android-sdk/downloadAndroidSdk
run_with_dependency_retry "publishComposeJbToMavenLocal" ./gradlew :mpp:publishComposeJbToMavenLocal "${GRADLE_EXTRA_ARGS[@]}"
