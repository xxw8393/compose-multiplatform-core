# 03 — Quick start

This document gives the minimal steps to go from zero to running CMP-CORE on OHOS: clone, configure, run the build script, and get artifacts that OHOS apps can use, then build and run an HAP in DevEco.

## Prerequisites

- [02-Environment-Setup](./02-Environment-Setup.md) done: JDK 17, Android SDK, DevEco Studio, OpenHarmony SDK, and env vars.  
- CMP-CORE’s OHOS native build is currently supported only on **macOS**.

## Step 1: Clone the repository

```bash
git clone <repo-url>
cd compose_multiplatform_core_doc   # or your actual root directory name
```

## Step 2: Configure environment

1. **Confirm JDK 17**  
   ```bash
   java -version   # should be 17.x
   echo $JAVA_HOME # should point to JDK 17
   ```

2. **(macOS) Download Android SDK if needed**  
   ```bash
   ./jbdeps/android-sdk/downloadAndroidSdk
   ```

3. **Confirm OpenHarmony SDK**  
   - With default DevEco install, usually no extra setup.  
   - If the SDK is not in the default path, add to project root `gradle.properties` (or env):  
     ```properties
     OHOS_SDK_HOME=/path/to/openharmony
     # or
     DEVECO_STUDIO_HOME=/path/to/DevEco-Studio.app
     ```

## Step 3: Run the build script (publish to Maven Local)

From the repository root:

```bash
./scripts/build-ohos.sh
```

The script will:

1. Run `./jbdeps/android-sdk/downloadAndroidSdk` to ensure the Android SDK is present.  
2. Run the Gradle task to publish Compose libraries to **Maven Local** (`~/.m2/repository`) for **android, ohos, uikit**, e.g.:  
   ```bash
   ./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit
   ```

After a successful build, OHOS AAR/klib etc. will be in Maven Local for OHOS app projects to depend on.

## Step 4 (optional): Validate with the Sample project

If you have the **Sample project** (e.g. `ovcompose-sample`), you can run the OHOS app there after publishing to Maven Local to **test and validate** this repo.

1. **This repo is published to Maven Local**  
   Ensure step 3 is done (`./gradlew :mpp:publishComposeJbToMavenLocal` or `./scripts/build-ohos.sh`).

2. **Build compose.har (required for OHOS)**  
   - The OHOS side also needs **compose.har**, produced by building the **composeApp** project in this repo inside DevEco.  
   - Open the OHOS App project in this repo with **DevEco Studio**:  
     **`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`**  
   - Build in DevEco to get **compose.har** (output location depends on DevEco; usually under that project’s build output).

3. **Manually replace compose.har in the Sample**  
   - **Copy** the built `compose.har` into the Sample’s HAR dependency directory, e.g.:  
     **`<Sample-project>/harmonyApp/entry/libs/compose.har`**  
   - Overwrite the existing file. This is the current manual release process.

4. **Run from the Sample**  
   - Open the Sample project (e.g. `ovcompose-sample`) and run/debug the OHOS app from DevEco or Gradle.  
   - The Sample will resolve this repo’s Compose dependencies from **Maven Local** and use the replaced **compose.har** to validate CMP-CORE.

## Step 5: Depend on CMP-CORE and run HAP (general)

When not using the Sample or when integrating into your own OHOS app:

1. **Depend on locally published CMP-CORE**  
   Add a Maven Local repository and depend on CMP-CORE OHOS artifacts (e.g. `compose.ui.ui-arkui`, `compose.runtime.runtime`). Module names and versions are defined in the repo’s `mpp/build.gradle.kts` and publish script.

2. **compose.har**  
   If the app depends on compose via HAR (e.g. `entry/oh-package.json5`: `"compose": "file:./libs/compose.har"`), build compose.har from this repo’s composeApp as in step 4 and place it in the app’s `libs/` directory.

3. **Integrate Compose in ArkTS**  
   Load native libs via NAPI and call **ComposeArkUIViewController**, then embed the returned view handle in ArkUI. See [05-Self-Rendering-Guide](./05-Self-Rendering-Guide.md).

4. **Build and run HAP**  
   Select device or emulator in DevEco, build and install the HAP.

## Summary

- **Clone** → **Configure** → **Run `./scripts/build-ohos.sh` (or `./gradlew :mpp:publishComposeJbToMavenLocal`)** → For Sample validation: **Open composeApp in DevEco, build compose.har → Manually replace in Sample’s entry/libs → Run from Sample**.  
- To only verify that CMP-CORE builds and publishes for OHOS, step 3 is enough; running on OHOS also requires building and replacing compose.har; see [04-Build-and-Run](./04-Build-and-Run.md).
