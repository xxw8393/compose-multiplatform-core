# Rotation routing regression tests

These Hypium Local Tests import the production ArkTS classes directly. They do
not rewrite source files or use a separate JavaScript implementation of the fix.

- `RouterPageLifecycle.test.ets`: 14 cases for page identity, visibility, delayed
  node attachment, duplicate events and Host disposal.
- `WindowStageManagerRecovery.test.ets`: 20 cases for Window acquisition,
  registration, recovery, reentrancy and disposal.

`List.test.ets` registers both suites alongside the existing local unit tests.
Open the sibling `composeApp` project in DevEco Studio and run this module's
Local Test configuration. With the DevEco Node and Hvigor tools on `PATH`, the
equivalent command from `composeApp` is:

```sh
hvigorw --mode module -p module=compose@default -p product=default \
  -p unitTestMode=true test --no-daemon
```

Check `compose/.test/default/intermediates/test/coverage_data/test_result.txt`
for the executed cases, failures, errors and ignored cases. A successful compile
alone does not establish that the test cases passed.

The fixtures replace platform boundaries with typed doubles and use Hypium
`MockKit` to suppress unrelated Host service startup. A per-manager manual
scheduler controls retry callbacks, including callbacks delivered after disposal;
production uses the default `setTimeout`/`clearTimeout` scheduler. Each case
disposes its instances and clears mocks.

These tests verify ArkTS logic. Actual ArkUI page events, Kotlin/Native messaging
and visible window rotation still require device integration regression.
