# OHOS purgeable visibility

This integration forwards layer visibility, image component hints, app background
changes and visibility-pass pin batches to the Fusion renderer. Lazy reuse-pool
slots are reported invisible while remaining composed for reuse. Fusion activation
installs the hooks; Android, Desktop, Web, Darwin and self-render Skia keep their
existing visibility behavior.

## Coordinated dependencies

This Core change is intended to land together with the matching Skiko and
Fusion-render purgeable changes. The current `develop-0.150.2-OH` Skiko API and
published `0.150.2-0.1.0-01` artifacts do not yet contain the required interfaces.
Port `skiko-purgeable.patch` and `fusion-render-purgeable.patch` to the current
release lines and publish matching API and Fusion overlays before enabling the
Core release. There is no separate Core feature switch.

The required Skiko API is:

- `org.jetbrains.skiko.node.RenderNode.visible` and `componentType`
- `org.jetbrains.skiko.node.notifyAppBackground(Boolean)`
- `org.jetbrains.skiko.beginPurgeablePagePinPass()`
- `org.jetbrains.skiko.endPurgeablePagePinPass(): Boolean`
- `org.jetbrains.skiko.flushPurgeablePagePinPass(): Boolean`

The existing publication versions and default Skiko versions are preserved.
For a coordinated build before the next dependency release, use:

```sh
./gradlew -PohosSkikoVersion=<matching-purgeable-version> \
  :compose:ui:ui:compileKotlinOhosArm64
```

`SKIKO_OHOS_VERSION` is also supported; the Gradle property takes precedence.
Both the `both` and `fusion-renderer` backend modes require the matching dependency
artifacts. The `skia` backend mode does not compile the Fusion integration or
reference its purgeable functions.

Validate compilation and native linking with the matching dependency build, then
verify foreground/background transitions, page alpha changes, lazy slot reuse and
scrolling offscreen and back on a device. Builds using older dependencies cannot
validate this integration or its memory benefit.
