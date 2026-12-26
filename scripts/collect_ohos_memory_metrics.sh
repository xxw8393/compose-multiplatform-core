#!/usr/bin/env bash
set -euo pipefail

# Collects OHOS 5-dimension memory & handle snapshots for leak/peak comparison (#18).
# Dimensions:
#   1. Kotlin heap (GC / allocated)
#   2. Native heap (RSS / PSS / jemalloc)
#   3. GPU / EGL textures & DirectContext count
#   4. Image cache bytes / hit rate
#   5. StableRef / A11y semantic cache count
#
# Usage:
#   scripts/collect_ohos_memory_metrics.sh <package_name> [label]
#
# Output is written to stdout and optionally saved under build/ohos-memory/<label>.txt

PACKAGE_NAME="${1:-}"
LABEL="${2:-snapshot-$(date +%Y%m%d-%H%M%S)}"
OUT_DIR="build/ohos-memory"

if [[ -z "${PACKAGE_NAME}" ]]; then
  echo "Usage: $0 <package_name> [label]" >&2
  exit 1
fi

mkdir -p "${OUT_DIR}"
OUT_FILE="${OUT_DIR}/${LABEL}.txt"

if ! command -v hdc >/dev/null 2>&1; then
  echo "[WARN] 'hdc' not found in PATH. Writing template report to ${OUT_FILE}."
  {
    echo "label=${LABEL}"
    echo "package=${PACKAGE_NAME}"
    echo "timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "status=hdc_unavailable"
    echo "dimensions=kotlin_heap,native_heap,gpu_egl,image_cache,stable_ref_a11y"
  } | tee "${OUT_FILE}"
  exit 0
fi

{
  echo "=== OHOS Memory Snapshot: ${LABEL} ==="
  echo "package=${PACKAGE_NAME}"
  echo "timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "--- hidumper mem ---"
  hdc shell "hidumper --mem \$(pidof ${PACKAGE_NAME})" 2>&1 || true
  echo "--- hilog compose/skia/stableRef markers ---"
  hdc shell "hilog -x | grep -E 'OhosMemory|OhosSkiaMemoryTrim|OhosImageMemoryPolicy|IdempotentStableRef|OhosDisposable'" 2>&1 || true
} | tee "${OUT_FILE}"
