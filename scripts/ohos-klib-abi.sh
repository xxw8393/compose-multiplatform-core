#!/usr/bin/env bash
#
# Copyright (c) 2026 Huawei Device Co., Ltd.
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# Published OHOS klib ABI gate (KGP abiValidation).
# Catalog: abi-guard/baselines/published/artifacts.txt
# Catalog must match settings.gradle OHOS modules (46). Drift fails dump/check/update like CMP.
# Dump targets: ohosArm64, ohosX64, plus iosArm64 and iosSimulatorArm64 when declared.
# Usage:
#   ./scripts/ohos-klib-abi.sh dump
#   ./scripts/ohos-klib-abi.sh check
#   ./scripts/ohos-klib-abi.sh update
#
# check prints a summary banner.
# Exit codes: 0 match, 1 ABI diff or ohosArm64/ohosX64 fork / catalog drift, 2 missing dump or baseline.
# Implementation: scripts/ohos_klib_abi.py
set -euo pipefail

OHOS_KLIB_ABI_PROG="$0" exec python3 "$(cd "$(dirname "$0")" && pwd)/ohos_klib_abi.py" "$@"
