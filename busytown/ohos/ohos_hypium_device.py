#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

from __future__ import annotations

import shlex
import subprocess
import threading
import time
from collections.abc import Mapping
from pathlib import Path
from tempfile import mkdtemp
from typing import Optional, Union


def _tail_lines(text: str, tail_lines: int) -> str:
    """Return the last ``tail_lines`` lines of *text*, sliced in host memory.

    A non-positive ``tail_lines`` returns an empty string. When *text* has at
    most ``tail_lines`` lines it is returned unchanged so trailing newlines and
    exact device formatting are preserved. Otherwise the last ``tail_lines``
    lines are re-joined with ``"\n"`` (a trailing newline is not material for
    the line-based marker parsers that consume this text). Used by
    ``read_hilog_for_pid`` so the device side can run a minimal, cross-version
    compatible hilog query while the interface still honors a tail count.
    """
    if tail_lines <= 0:
        return ""
    lines = text.splitlines()
    if len(lines) <= tail_lines:
        return text
    return "\n".join(lines[-tail_lines:])


class HypiumUnavailableError(RuntimeError):
    pass


class OhosHypiumDevice:
    """Thin host-side adapter over Hypium's standard UiDriver APIs."""

    def __init__(self, serial: str, report_dir: Optional[Path] = None):
        self.serial = serial
        self.report_dir = report_dir or Path(mkdtemp(prefix="compose-ohos-hypium."))
        self.report_dir.mkdir(parents=True, exist_ok=True)
        self._driver = None
        self._keepalive_thread: Optional[threading.Thread] = None
        self._keepalive_stop = threading.Event()

    @classmethod
    def connect(cls, serial: str, report_dir: Optional[Path] = None) -> "OhosHypiumDevice":
        device = cls(serial, report_dir)
        try:
            from hypium.action.device.uidriver import UiDriver
        except ImportError as error:
            raise HypiumUnavailableError(
                "Hypium Python host driver is required for the HAP/Hypium runtime gate. "
                "Install `hypium` and its xdevice runtime dependencies in the CI image; "
                "if the public pip index cannot resolve `xdevice`, configure the OpenHarmony/DevEco package source."
            ) from error
        kwargs = {
            "report_path": str(device.report_dir),
        }
        if serial:
            kwargs["device_sn"] = serial
        device._driver = UiDriver.connect(**kwargs)
        return device

    def close(self) -> None:
        self._stop_keep_screen_on()
        if self._driver is not None:
            self._driver.close()
            self._driver = None

    def __enter__(self) -> "OhosHypiumDevice":
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()

    @property
    def driver(self):
        if self._driver is None:
            raise RuntimeError("Hypium device is not connected")
        return self._driver

    def install_app(self, hap: Path, options: str = "-r") -> str:
        result = self.driver.install_app(str(hap), options)
        return "" if result is None else str(result)

    def shell(self, command: str, timeout: float = 60) -> str:
        result = self.driver.shell(command, timeout=timeout)
        return "" if result is None else str(result)

    def pull_file(self, remote_path: str, local_path: Path, timeout: int = 60) -> None:
        self.driver.pull_file(remote_path, str(local_path), timeout=timeout)

    def touch(self, x: int, y: int) -> None:
        self.driver.touch((x, y))

    def wake_and_unlock(self) -> None:
        unlock = getattr(self.driver, "unlock", None)
        if callable(unlock):
            unlock()
            return
        self.shell("power-shell wakeup >/dev/null 2>&1 || true")

    def keep_screen_on(self, interval_seconds: float = 10.0) -> None:
        """Keep the screen awake for the whole device session via a heartbeat.

        ``wake_and_unlock`` only wakes the device once at launch; the HAP/Hypium
        runtime gate then runs Hypium tests (up to 180s) plus a per-case visual
        golden loop that screenshots the display with ``snapshot_display``. If the
        screen blanks mid-run (OHOS screen-off timeout), every subsequent
        screenshot captures a blank display and the pixel-perfect golden gate
        fails spuriously. This starts a daemon thread that periodically runs
        ``power-shell wakeup`` over an independent hdc subprocess (never through
        the Hypium driver, so it cannot race with the gate's own driver.shell
        calls). ``wakeup`` does not alter on-screen pixels, so it cannot corrupt
        a golden screenshot even if it fires mid-capture. The heartbeat is stopped
        by ``close`` (i.e. when the ``with`` block in run_hap_gate exits).
        """
        if self._keepalive_thread is not None:
            return
        self._keepalive_stop.clear()
        self._keepalive_thread = threading.Thread(
            target=self._keepalive_loop,
            args=(float(interval_seconds),),
            name="ohos-keep-screen-on",
            daemon=True,
        )
        self._keepalive_thread.start()

    def _keepalive_loop(self, interval_seconds: float) -> None:
        while not self._keepalive_stop.wait(interval_seconds):
            try:
                subprocess.run(
                    ["hdc", "-t", self.serial, "shell", "power-shell wakeup"],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=15,
                    check=False,
                )
            except Exception:
                # Heartbeat must never break the gate; a transient hdc error
                # just means the screen may not be re-woken this tick.
                pass

    def _stop_keep_screen_on(self) -> None:
        self._keepalive_stop.set()
        if self._keepalive_thread is not None:
            self._keepalive_thread.join(timeout=5)
            self._keepalive_thread = None

    def force_stop_app(self, bundle: str) -> None:
        self.shell(f"aa force-stop {shlex.quote(bundle)} >/dev/null 2>&1 || true")

    def start_ability(
        self,
        bundle: str,
        module: str,
        ability: str,
        parameters: Optional[Mapping[str, Union[str, int, bool]]] = None,
    ) -> None:
        command = [
            "aa",
            "start",
            "-b",
            bundle,
            "-m",
            module,
            "-a",
            ability,
        ]
        for key, value in (parameters or {}).items():
            if isinstance(value, bool):
                command.extend(["--pb", key, "true" if value else "false"])
            elif isinstance(value, int):
                command.extend(["--pi", key, str(value)])
            else:
                command.extend(["--ps", key, str(value)])
        self.shell(" ".join(shlex.quote(token) for token in command))

    def run_hypium_test(self, bundle: str, module: str, runner: str) -> str:
        return self.shell(
            f"aa test -b {shlex.quote(bundle)} -m {shlex.quote(module)} "
            f"-s unittest {shlex.quote(runner)}",
            timeout=180,
        )

    def pidof(self, bundle: str, retries: int = 10, interval: float = 0.5) -> str:
        """Return the single numeric PID of *bundle*, retrying briefly after start.

        Rejects empty/multiple/non-numeric output so a stale or ambiguous result
        cannot be mistaken for the current run. Never clears global hilog.
        """
        last_raw = ""
        for _ in range(max(1, retries)):
            raw = self.shell(f"pidof {shlex.quote(bundle)}", timeout=10).strip()
            last_raw = raw
            pids = [p for p in raw.split() if p]
            if len(pids) == 1 and pids[0].isdigit():
                return pids[0]
            time.sleep(interval)
        raise RuntimeError(
            f"Could not resolve a single PID for {bundle} "
            f"(got: {last_raw!r}); ensure the ability started"
        )

    def read_hilog_for_pid(self, pid: str, tail_lines: int = 4000) -> str:
        """Read non-blocking hilog for *pid* only; tail slicing happens in host memory.

        The device command is deliberately minimal and cross-version compatible:
        ``hilog -x -P <pid>`` (non-blocking, PID-isolated). Different HarmonyOS
        versions accept different hilog flag combinations; in particular the
        ``-z <n>`` tail-lines flag is not accepted together with ``-x`` on some
        systems (the device returns an incompatible-arguments error and the host
        never receives the visual markers, causing a timeout). To stay compatible
        across versions, the device only runs the non-blocking PID-isolated
        query — no ``-z``, no ``grep``/``tail`` pipe, and never a global
        ``hilog -r`` clear. The host then keeps the last ``tail_lines`` lines of
        the returned text in memory and hands only that slice to callers.
        """
        raw = self.shell(
            f"hilog -x -P {shlex.quote(pid)}",
            timeout=30,
        )
        return _tail_lines(raw, tail_lines)

    def capture_lossless_png(self, remote_path: str, local_path: Path) -> None:
        # Hypium capture_screen is JPEG-only in current releases. Keep PNG for pixel-perfect goldens.
        self.shell(f"snapshot_display -f {shlex.quote(remote_path)} -t png", timeout=30)
        self.pull_file(remote_path, local_path, timeout=30)
