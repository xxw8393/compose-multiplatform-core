# 07 — FAQ

Common issues and troubleshooting when developing with CMP-CORE on OHOS.

## Environment and build

**Q: “Cannot find OHOS SDK” / “EglWrapperHookLayer init Failed”**  
- Confirm DevEco Studio is installed and the OpenHarmony SDK is downloaded.  
- On macOS set `OHOS_SDK_HOME` or `DEVECO_STUDIO_HOME` to the SDK root (or DevEco install dir).  
- If it’s “napi_unwrap failed (code 2) on second so load”: in some cases the first load fails and the second recovers; check logs. If it keeps failing, verify NAPI init order and so load timing.

**Q: Build error “Unsupported OHOS target”**  
- Supported OHOS targets are **ohosArm64** and **ohosX64**.  
- Ensure Gradle and Kotlin plugin versions match the repo and `-Pcompose.platforms=ohos` is passed.

**Q: CMake/Ninja not found or wrong version**  
- Use the OpenHarmony SDK’s CMake/Ninja (e.g. under SDK `native/build-tools/cmake/bin`), not the system CMake.  
- Ensure `OHOS_SDK_HOME` points to an SDK that has the `native` directory and `ohos.toolchain.cmake`.

## skikobridge and native libs

**Q: Crash or “cannot find skikobridge / libskikobridge.so”**  
- **skikobridge** is the C++ bridge for NAPI and Compose scheduling; it’s part of the compose C++ project and ships as an so.  
- Ensure the OHOS app loads the compose-related so at startup (order per ETS/project config).  
- If the so is not packaged in the HAP, check native dependencies and so packaging in the DevEco project (e.g. `oh-package.json5` file references).

**Q: skikobridge or EGL init issues with multiple instances**  
- EGL/Context are isolated per instance. For “EglWrapperHookLayer init Failed” or similar, distinguish “context reuse due to surface recreation” from “first full EGL init”.  
- Look for “context reuse”, “surface recreation” in logs; if it persists, enable DEBUG logs and check that instance and Surface lifecycle match.

## Resources and ABI clean

**Q: Build still broken after clean / suspect cache**  
- Run `./gradlew clean` and if needed remove `build/` under modules.  
- If using Maven Local, delete the relevant group/artifact under `~/.m2/repository` and republish.  
- If present, run `cleanTempFiles.sh` to clear IDE/Gradle temp files.

**Q: ABI mismatch (e.g. device arm64 vs emulator x64)**  
- Ensure the CMP-CORE publication includes the device ABI (ohosArm64 or ohosX64).  
- Publishing with `-Pcompose.platforms=ohos` produces both; to build only one ABI you must restrict in the consumer project or publish script.

## Fonts, images, resources

**Q: Font scale / bold not applied**  
- On OHOS, **OHOSResolveInterceptor** and **FontRastrSettings** sync system font scale and bold to Skiko; if UI doesn’t update, check that Compose uses the right `FontFamily.Resolver` and `LocalFontRastrSettings`.  
- Custom fonts must be registered in the app and resolved correctly in the interceptor.

**Q: Image load fails or painterResource not working**  
- OHOS implements `painterResource` etc. using **OhosAssetReader** and RawFile; a single global context is enough for multi-instance (no per-instance AssetReader).  
- If paths or permissions are wrong, check RawFile and resource path config.

## Multi-instance and lifecycle

**Q: One Compose instance fails to create; how to debug**  
- In Debug, logs include ID, reason, and stack; other instances are unaffected.  
- Use the log ID and reason (e.g. NAPI error, resource shortage) to inspect that instance’s params and lifecycle.

**Q: VSync still held / animation keeps running when all instances are in background**  
- Likely an animation or timer not paused in background. Debug builds log “VSync held in background for long time” with stack.  
- Check that PrefetchScheduler, Choreographer, etc. pause or release correctly in background.

## Other

**Q: libkn, collection, or other dependency conflicts**  
- Errors about `collection` or JVM/Android artifact redirection are usually dependency or publish config; check `mpp/build.gradle.kts` for `supportedPlatforms` and artifact redirection.  
- If uikit fails to compile when building OHOS only, that’s expected; disable or exclude uikit when building OHOS only.

**Q: Docs don’t match code**  
- Docs follow the current repo layout; if the repo changed, rely on the latest code, README, and MULTIPLATFORM.md.  
- For implementation details see [08-Architecture-and-Extension](./08-Architecture-and-Extension.md).
