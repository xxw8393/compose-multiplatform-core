#!/usr/bin/env bash
# Published OHOS klib ABI gate (KGP abiValidation) for the modules in
# abi-guard/baselines/published/artifacts.txt.
# Usage:
#   ./scripts/ohos-klib-abi.sh dump
#   ./scripts/ohos-klib-abi.sh check
#   ./scripts/ohos-klib-abi.sh update
#
# check prints a summary banner.
# Exit codes: 0 match, 1 ABI diff or ohosArm64/ohosX64 fork, 2 missing dump or baseline.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

action="${1:-check}"
shift || true
case "$action" in
  dump) task=":dumpOhosPublishedAbi" ;;
  check) task=":checkOhosPublishedAbi" ;;
  update) task=":updateOhosPublishedAbi" ;;
  *)
    echo "Usage: $0 {dump|check|update}" >&2
    exit 2
    ;;
esac

default_kt_version() {
  sed -n 's/^kotlin = "\(.*\)"/\1/p' "$ROOT/gradle/libs.versions.toml" | head -1
}

gradle_args=(
  "$task"
  --no-configuration-cache
  --no-configure-on-demand
)
if [[ "$action" == "check" ]]; then
  gradle_args+=(--continue)
fi

has_property() {
  local prop="$1"
  shift
  local arg
  for arg in "$@"; do
    if [[ "$arg" == "-P${prop}="* ]]; then
      return 0
    fi
  done
  return 1
}

if [[ -n "${INTEROP_KT_VERSION:-}" ]] && ! has_property ktVersion "$@"; then
  gradle_args+=("-PktVersion=${INTEROP_KT_VERSION}")
elif ! has_property ktVersion "$@"; then
  kt="$(default_kt_version)"
  if [[ -n "$kt" ]]; then
    gradle_args+=("-PktVersion=${kt}")
  fi
fi

if [[ "$action" == "check" ]]; then
  rm -f \
    "$ROOT/build/ohos-published-abi/exit-code" \
    "$ROOT/out/compose-multiplatform-core/build/ohos-published-abi/exit-code"
fi

bootstrap_args=(--no-configuration-cache)
for arg in "${gradle_args[@]}" "$@"; do
  case "$arg" in
    -P*|-D*|--offline) bootstrap_args+=("$arg") ;;
  esac
done
./gradlew -p "$ROOT/abi-guard" jar "${bootstrap_args[@]}"

set +e
./gradlew --init-script "$ROOT/abi-guard/init.gradle" "${gradle_args[@]}" "$@"
gradle_code=$?
set -e

if [[ "$action" == "check" ]]; then
  exit_file=""
  for candidate in \
    "$ROOT/build/ohos-published-abi/exit-code" \
    "$ROOT/out/compose-multiplatform-core/build/ohos-published-abi/exit-code"
  do
    if [[ -f "$candidate" ]]; then
      exit_file="$candidate"
      break
    fi
  done
  if [[ -n "$exit_file" ]]; then
    file_code="$(tr -d '[:space:]' < "$exit_file")"
    if [[ "$file_code" != "0" ]]; then
      exit "$file_code"
    fi
  fi
fi

exit "$gradle_code"
