# OHOS Instrumented Test Guide

This file is a compatibility entry point for developers looking under
`compose/integration-tests/`.

The current CMP for OpenHarmony test guide lives in:

```text
docs/ohos-compose-test-guide.md
```

The current architecture document lives in:

```text
docs/cmp-openharmony-test-architecture.md
```

Use the repo-root CI entrypoint for all normal build/run flows:

```bash
bash busytown/ohos/ohos_compose_tests.sh --self-test
bash busytown/ohos/ohos_compose_tests.sh --gate hap --mode build --modules ui --renderer-backend fusion-renderer
```

Do not follow older manual flows that require copying renderer shared libraries
or adding RTTI shim sources. The current HAP test shell links the generated
`libkn.so`, uses the compose OHPM package through `ohpm install`, and drives
visual tests through the Python/Hypium gate.
