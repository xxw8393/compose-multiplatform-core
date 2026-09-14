#
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
#

set -euo pipefail

RETRY_MAX_ATTEMPTS="${RETRY_MAX_ATTEMPTS:-3}"
RETRY_DELAY_SECONDS="${RETRY_DELAY_SECONDS:-10}"
ENABLE_ANDROID="${ENABLE_ANDROID:-true}"
ENABLE_OHOS_ARM64="${ENABLE_OHOS_ARM64:-true}"
ENABLE_OHOS_X64="${ENABLE_OHOS_X64:-true}"
ENABLE_UIKIT="${ENABLE_UIKIT:-true}"

is_dependency_download_error() {
local log_file="$1"
grep -Eiq \
 'Could not resolve|Could not GET|Could not HEAD|Read timed out|Connection reset|Connection timed out|Temporary failure|503 Service Unavailable|502 Bad Gateway|Failed to fetch|ArtifactResolveException|Could not download' \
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

# =========== START DOWNLOAD commandlinetools ===========
export ANDROID_SDK_ROOT="$PWD/jbdeps/android-sdk"
export ANDROID_HOME="$ANDROID_SDK_ROOT"

mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
mkdir -p "$ANDROID_SDK_ROOT/download"

curl -L \
  https://dl.google.com/android/repository/commandlinetools-mac_arm64-15859902_latest.zip \
  -o "$ANDROID_SDK_ROOT/download/android-commandlinetools.zip"

rm -rf "$ANDROID_SDK_ROOT/download/android-commandlinetools"
mkdir -p "$ANDROID_SDK_ROOT/download/android-commandlinetools"

unzip -q \
  "$ANDROID_SDK_ROOT/download/android-commandlinetools.zip" \
  -d "$ANDROID_SDK_ROOT/download/android-commandlinetools"

rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/latest"
mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools/latest"

cp -R \
  "$ANDROID_SDK_ROOT/download/android-commandlinetools/cmdline-tools/." \
  "$ANDROID_SDK_ROOT/cmdline-tools/latest/"

export PATH="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$ANDROID_SDK_ROOT/platform-tools:$PATH"

yes | sdkmanager --licenses >/dev/null || true

sdkmanager "platform-tools"

echo "ANDROID_SDK_ROOT=$ANDROID_SDK_ROOT"
sdkmanager --version
ls -la "$ANDROID_SDK_ROOT"

# =========== END DOWNLOAD commandlinetools ===========

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
echo "ERROR: JAVA_HOME must point to an installed JDK."
exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"
echo "Using JAVA_HOME: $JAVA_HOME"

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

#run_with_dependency_retry "downloadAndroidSdk" ./jbdeps/android-sdk/downloadAndroidSdk
run_with_dependency_retry "publishComposeJbToMavenLocal" ./gradlew :mpp:publishComposeJbToMavenLocal "-Pcompose.platforms=$COMPOSE_PLATFORMS_ARG"
