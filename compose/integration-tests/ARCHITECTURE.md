# OHOS Instrumented Test Architecture

This file is a compatibility entry point for developers looking under
`compose/integration-tests/`.

The authoritative CMP for OpenHarmony developer test architecture document
lives in:

```text
docs/cmp-openharmony-test-architecture.md
```

The developer guide lives in:

```text
docs/ohos-compose-test-guide.md
```

Current architecture summary:

- `busytown/ohos/ohos_compose_tests.sh` is the thin CI shell entrypoint.
- Python modules under `busytown/ohos/` orchestrate KN build, HAP build/run,
  Hypium execution, host-driven visual cases, PNG golden comparison, quarantine,
  tier presets, and structured reports.
- `compose/integration-tests/ohos-test-launcher` links the selected test modules
  into the generated `libkn.so`.
- `compose/integration-tests/ohos-test-hap` is the signed HAP/Hypium test shell.
- `compose/integration-tests/ohos-test-goldens` contains one shared PNG golden
  baseline for Skia Renderer and Fusion Renderer.

Do not follow older architecture notes that require copying renderer shared
libraries or adding RTTI shim sources. Those are not part of the current HAP
test shell.
