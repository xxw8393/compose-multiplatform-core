# Copyright (c) 2026 Huawei Device Co., Ltd.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
"""Check the fresh Hypium host report written by the SDK previewer."""

import re
import sys
from pathlib import Path


def check(report: Path) -> None:
    suite = ""
    case = ""
    ltpo_cases = 0
    for line in report.read_text(encoding="utf-8").splitlines():
        if line.startswith("class="):
            suite = line.removeprefix("class=")
        elif line.startswith("test="):
            case = line.removeprefix("test=")
        elif line.startswith("result="):
            if line != "result=Success" and (suite == "RenderFrameManager" or line != "result=Ignore"):
                raise ValueError(f"{suite}.{case}: {line}")
            if suite == "RenderFrameManager":
                ltpo_cases += 1
        elif line.startswith("Tests run:"):
            summary = re.fullmatch(r"Tests run: (\d+), Failure: 0, Error: 0, Pass: (\d+), Ignore: (\d+)", line)
            if not summary or int(summary[1]) != int(summary[2]) + int(summary[3]) or not ltpo_cases:
                raise ValueError(f"RenderFrameManager cases: {ltpo_cases}. {line}")
            print(f"RenderFrameManager: {ltpo_cases} passed. {line}")
            return
    raise ValueError("Missing Hypium test summary")


if __name__ == "__main__":
    try:
        check(Path(sys.argv[1]))
    except (OSError, ValueError) as error:
        sys.exit(f"ArkUI host tests failed: {error}")
