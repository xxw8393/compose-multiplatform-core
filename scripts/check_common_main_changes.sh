#!/usr/bin/env bash
set -euo pipefail

# Checks whether a git diff touches shared commonMain / skikoMain source sets.
# Usage:
#   scripts/check_common_main_changes.sh [base_ref] [head_ref]
# Defaults:
#   base_ref: HEAD~1
#   head_ref: HEAD

BASE_REF="${1:-HEAD~1}"
HEAD_REF="${2:-HEAD}"

CHANGED_SHARED=$(git diff --name-only "${BASE_REF}..${HEAD_REF}" | grep -E '/src/(commonMain|skikoMain)/' || true)

if [[ -n "${CHANGED_SHARED}" ]]; then
  echo "[WARNING] Shared source sets (commonMain / skikoMain) were modified between ${BASE_REF} and ${HEAD_REF}:"
  echo "${CHANGED_SHARED}" | sed 's/^/  - /'
  echo ""
  echo "Please confirm in the PR description:"
  echo "  1. Why this change cannot be isolated in ohosMain."
  echo "  2. Whether a corresponding upstream PR/issue is planned."
  echo "  3. What unit tests cover the shared behavior."
  exit 0
fi

echo "[OK] No commonMain / skikoMain changes detected between ${BASE_REF} and ${HEAD_REF}."
