#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

from __future__ import annotations

import argparse
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Tuple

from ohos_visual_goldens import sanitize_golden_id

try:
    from PIL import Image
except ImportError as error:
    print(
        "ERROR: Pillow is required for OHOS screenshot golden assertions. "
        "Install python3 Pillow in the CI image.",
        file=sys.stderr,
    )
    raise SystemExit(2) from error


@dataclass(frozen=True)
class CompareStats:
    same: int
    different: int
    total: int

    @property
    def different_percent(self) -> float:
        if self.total == 0:
            return 0.0
        return self.different * 100.0 / self.total


def crop_actual(
    actual_path: Path,
    x: int,
    y: int,
    width: int,
    height: int,
) -> tuple[Image.Image, tuple[int, int]]:
    if width <= 0 or height <= 0:
        raise ValueError(f"Invalid crop size {width}x{height}")
    with Image.open(actual_path) as source:
        image = source.convert("RGBA")
        image_width, image_height = image.size
        if x < 0 or y < 0 or x + width > image_width or y + height > image_height:
            raise ValueError(
                f"Crop ({x},{y},{width},{height}) is outside screenshot {image_width}x{image_height}"
            )
        return image.crop((x, y, x + width, y + height)), image.size


def archive_stale_screenshot_artifacts(output_dir: Path, golden_id: str) -> list[Path]:
    """Move stale expected/diff artifacts for golden_id aside before this run.

    Any existing ``{golden_id}_expected.png`` or ``{golden_id}_diff.png`` in
    ``output_dir`` (including symlinks) is renamed into ``output_dir/obsolete/``
    under a unique name so a previous run's artifacts cannot be mistaken for
    this run's evidence. Never deletes or overwrites. ``actual.png`` is not
    archived (it is rewritten each run). Returns the list of moved paths (empty
    when nothing was stale). The unique name uses ``time.time_ns()`` and safely
    increments a counter if a candidate already exists.
    """
    moved: list[Path] = []
    obsolete_dir = output_dir / "obsolete"
    for stale in (
        output_dir / f"{golden_id}_expected.png",
        output_dir / f"{golden_id}_diff.png",
    ):
        if not stale.exists() and not stale.is_symlink():
            continue
        obsolete_dir.mkdir(parents=True, exist_ok=True)
        ts = time.time_ns()
        candidate = obsolete_dir / f"{stale.stem}_{ts}{stale.suffix}"
        counter = 1
        while candidate.exists() or candidate.is_symlink():
            candidate = obsolete_dir / f"{stale.stem}_{ts}-{counter}{stale.suffix}"
            counter += 1
        stale.rename(candidate)
        moved.append(candidate)
    return moved


def compare_images(
    expected: Image.Image,
    actual: Image.Image,
    channel_tolerance: int,
) -> Tuple[CompareStats, Optional[Image.Image]]:
    if expected.size != actual.size:
        raise ValueError(f"Size mismatch: expected={expected.size}, actual={actual.size}")

    expected_rgba = expected.convert("RGBA")
    actual_rgba = actual.convert("RGBA")
    width, height = actual_rgba.size
    expected_pixels = expected_rgba.load()
    actual_pixels = actual_rgba.load()
    diff = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    diff_pixels = diff.load()

    same = 0
    different = 0
    tolerance = max(0, channel_tolerance)
    for py in range(height):
        for px in range(width):
            e = expected_pixels[px, py]
            a = actual_pixels[px, py]
            matches = all(abs(int(e[i]) - int(a[i])) <= tolerance for i in range(4))
            if matches:
                same += 1
            else:
                different += 1
                diff_pixels[px, py] = (255, 0, 255, 255)

    stats = CompareStats(same=same, different=different, total=width * height)
    return stats, None if different == 0 else diff


def screen_size_label(screen_size: tuple[int, int]) -> str:
    width, height = screen_size
    return f"{width}x{height}"


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Assert an OHOS screenshot crop against a golden image."
    )
    parser.add_argument("--actual", required=True, type=Path)
    parser.add_argument("--golden-dir", required=True, type=Path)
    parser.add_argument("--golden-id", required=True)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--x", required=True, type=int)
    parser.add_argument("--y", required=True, type=int)
    parser.add_argument("--width", required=True, type=int)
    parser.add_argument("--height", required=True, type=int)
    parser.add_argument("--channel-tolerance", default=0, type=int)
    parser.add_argument("--max-diff-pixels", default=0, type=int)
    parser.add_argument("--max-diff-percent", default=0.0, type=float)
    parser.add_argument("--update-goldens", action="store_true")
    args = parser.parse_args()

    golden_id = sanitize_golden_id(args.golden_id)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    args.golden_dir.mkdir(parents=True, exist_ok=True)

    actual_output = args.output_dir / f"{golden_id}_actual.png"
    expected_output = args.output_dir / f"{golden_id}_expected.png"
    diff_output = args.output_dir / f"{golden_id}_diff.png"
    actual_crop, screen_size = crop_actual(args.actual, args.x, args.y, args.width, args.height)
    screen_label = screen_size_label(screen_size)
    screen_golden_dir = args.golden_dir / screen_label
    golden_path = screen_golden_dir / f"{golden_id}.png"

    # Archive stale expected/diff (and symlinks) from a previous run BEFORE
    # generating this run's artifacts, so a prior run's evidence cannot be
    # mistaken for the current run's. Never deletes; renames to obsolete/.
    moved_paths = archive_stale_screenshot_artifacts(args.output_dir, golden_id)
    # Always emit the unified evidence field, even when nothing was stale
    # (empty value), so every exit (update/missing/size-mismatch/PASS/FAIL)
    # carries the same artifact-freshness marker.
    stale_artifacts_suffix = " staleArtifactsMoved=" + ",".join(str(p) for p in moved_paths)

    if args.update_goldens:
        screen_golden_dir.mkdir(parents=True, exist_ok=True)
        actual_crop.save(actual_output)
        actual_crop.save(golden_path)
        print(
            f"UPDATED: golden={golden_path} actual={actual_output} "
            f"screenSize={screen_label}{stale_artifacts_suffix}"
        )
        return 0

    if not golden_path.exists():
        print(
            f"FAIL: missing golden={golden_path} actual={actual_output} "
            f"screenSize={screen_label}{stale_artifacts_suffix}",
            file=sys.stderr,
        )
        return 1

    with Image.open(golden_path) as expected_source:
        expected = expected_source.convert("RGBA")
        expected.save(expected_output)
        actual_crop.save(actual_output)
        try:
            stats, diff = compare_images(
                expected=expected,
                actual=actual_crop,
                channel_tolerance=args.channel_tolerance,
            )
        except ValueError as error:
            print(
                f"FAIL: {error} golden={golden_path} actual={actual_output} "
                f"expected={expected_output} screenSize={screen_label}{stale_artifacts_suffix}",
                file=sys.stderr,
            )
            return 1

    if diff is not None:
        diff.save(diff_output)

    allowed_pixels = max(0, args.max_diff_pixels)
    allowed_percent = max(0.0, args.max_diff_percent)
    passed = (
        stats.different <= allowed_pixels
        and stats.different_percent <= allowed_percent
    )
    result = (
        f"same={stats.same} different={stats.different} "
        f"differentPercent={stats.different_percent:.6f} "
        f"channelTolerance={max(0, args.channel_tolerance)} "
        f"maxDiffPixels={allowed_pixels} maxDiffPercent={allowed_percent:.6f} "
        f"golden={golden_path} actual={actual_output} expected={expected_output} "
        f"screenSize={screen_label}"
    )
    if diff is not None:
        result += f" diff={diff_output}"
    result += stale_artifacts_suffix

    if passed:
        print(f"PASS: {result}")
        return 0

    print(f"FAIL: {result}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
