#!/usr/bin/env bash
set -euo pipefail

# Standard OHOS memory regression runner (#19).
# Scenarios:
#   1. push_pop_20x       - Open/close target route 20 times and compare baseline vs post snapshot
#   2. bg_fg_10x          - Switch background/foreground 10 times
#   3. long_list_scroll   - Scroll long LazyColumn back and forth
#
# Usage:
#   scripts/run_ohos_memory_regression.sh <package_name>

PACKAGE_NAME="${1:-}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [[ -z "${PACKAGE_NAME}" ]]; then
  echo "Usage: $0 <package_name>" >&2
  exit 1
fi

echo "[1/3] Collecting baseline snapshot..."
"${SCRIPT_DIR}/collect_ohos_memory_metrics.sh" "${PACKAGE_NAME}" "baseline"

echo "[2/3] Please run the 3 standard scenarios on the OHOS device (or hook ohd/uitest commands here):"
echo "  - push_pop_20x: Push/Pop Compose route 20 times"
echo "  - bg_fg_10x: Background/Foreground switch 10 times"
echo "  - long_list_scroll: Rapidly scroll long LazyColumn back and forth"

echo "[3/3] Collecting post-run snapshot..."
"${SCRIPT_DIR}/collect_ohos_memory_metrics.sh" "${PACKAGE_NAME}" "post"

echo "[DONE] Compare build/ohos-memory/baseline.txt vs build/ohos-memory/post.txt."
