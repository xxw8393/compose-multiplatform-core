# 02 — Environment setup

This document lists the environment and version requirements for developing and building CMP-CORE on OHOS in table form. For detailed toolchain setup, refer to the official manuals.

## Checklist

| Item | Requirement | Notes |
| --- | --- | --- |
| **JDK** | 17 | Must be set in `JAVA_HOME`; required by Gradle and Kotlin |
| **Android Studio / IDEA** | Version compatible with AGP in repo `gradle/libs.versions.toml` | For Kotlin/Compose and Android; Gradle JVM needed for OHOS build too |
| **DevEco Studio** | Latest stable (recommended) | OHOS app development, SDK management, device/emulator debugging |
| **OpenHarmony SDK** | SDK bundled with DevEco, including native / toolchains | Provides CMake, Ninja, ohos.toolchain.cmake, hilog, etc. |
| **Gradle** | From repo wrapper | Use `./gradlew`; no separate install required |
| **macOS** | Host for building OHOS native libs (C++/Kotlin Native) | Current OHOS build scripts assume macOS SDK paths |

## JDK

- **Version**: Java 17.  
- **Setup**: Set `JAVA_HOME` to the JDK 17 root.  
- **IDE**: In Android Studio / IDEA, **Build, Execution, Deployment → Build Tools → Gradle**, set Gradle JVM to JDK 17.

## Android Studio / IDEA

- Used to edit Kotlin, Compose, and Gradle; even when only building OHOS you need a working Gradle and Kotlin Multiplatform setup.  
- Version must match **AGP** and **Kotlin** in repo `gradle/libs.versions.toml`.  
- Pull the Android SDK first (see below) so shared logic and scripts can run.

## Android SDK (build script dependency)

- **macOS/Linux**: Use repo script: `./jbdeps/android-sdk/downloadAndroidSdk`.  
- **Windows**: Install via Android Studio SDK Manager and set `ANDROID_SDK_ROOT`.  
- Components and layout should match what the script expects.

## DevEco Studio and OpenHarmony SDK

- **Install**: Download and install [DevEco Studio](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-software-download-V5) and complete [environment setup](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-environment-config-V5).  
- **SDK path** (important):  
  - CMP-CORE’s OHOS native build uses the **OpenHarmony SDK** `native` directory (CMake, Ninja, ohos.toolchain.cmake, etc.).  
  - Default lookup on macOS:  
    - Env `OHOS_SDK_HOME`, or  
    - `DEVECO_STUDIO_HOME` → `Contents/sdk/default/openharmony` (e.g. `/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony`).  
  - If the SDK is elsewhere, set `OHOS_SDK_HOME=/path/to/openharmony` or `DEVECO_STUDIO_HOME=/path/to/DevEco-Studio.app` in `gradle.properties` or the environment.  
- **Version check**: The build checks SDK version; to skip (not recommended), set `ignoreOhosSdkVersionCheck=true` in `gradle.properties`.

## Gradle

- Use the repo **Gradle Wrapper** (`./gradlew`); no separate Gradle install needed.  
- Version is defined in `gradle/wrapper/gradle-wrapper.properties`.

## Environment variables (summary)

| Variable | Purpose | Example (macOS) |
| --- | --- | --- |
| `JAVA_HOME` | JDK 17 root | `/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home` |
| `OHOS_SDK_HOME` | OpenHarmony SDK root | `/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony` |
| `DEVECO_STUDIO_HOME` | DevEco install dir (optional, for deriving SDK) | `/Applications/DevEco-Studio.app` |
| `ANDROID_SDK_ROOT` | Android SDK (Windows or when not using script) | Your actual path |

## Device and emulator

- **Device**: Configure via DevEco Studio ([Run on device](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-run-device-0000001670539800-V5)).  
- **Emulator**: Configure via DevEco ([Run on emulator](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-run-emulator-0000001582636200-V5)).  
- For **hdc**, add the SDK `toolchains` directory to `PATH` and set `HDC_SERVER_PORT` if needed (see official docs).

After completing the above, continue with [03-Quick-Start](./03-Quick-Start.md) to clone, configure, and run the first build.
