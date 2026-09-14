# 07 - 常见问题

本文汇总使用 CMP-CORE 在鸿蒙上开发时的常见问题与排障思路，便于快速定位与解决。

## 环境与构建

**Q：提示找不到 OHOS SDK / EglWrapperHookLayer init Failed**  
- 确认已安装 DevEco Studio 且 OpenHarmony SDK 已下载。  
- 在 macOS 上设置 `OHOS_SDK_HOME` 或 `DEVECO_STUDIO_HOME`，指向 SDK 根目录（或 DevEco 安装目录）。  
- 若为「第二次加载 so 时 napi_unwrap 失败（code 2）」：部分场景下首次加载失败、第二次恢复是预期行为，可查看日志中是否已有说明；若持续失败，检查 NAPI 初始化顺序与 so 加载时机。

**Q：构建报错 Unsupported OHOS target**  
- 当前支持的 OHOS 目标为 **ohosArm64**、**ohosX64**。  
- 确认 Gradle 与 Kotlin 插件版本与仓库一致，且 `-Pcompose.platforms=ohos` 已传入。

**Q：CMake/Ninja 找不到或版本不对**  
- 使用 OpenHarmony SDK 自带的 CMake/Ninja（位于 SDK 的 `native/build-tools/cmake/bin` 等），不要依赖系统自带的 CMake。  
- 确保 `OHOS_SDK_HOME` 指向的 SDK 包含 `native` 目录及 `ohos.toolchain.cmake`。

## skikobridge 与 native 库

**Q：运行时崩溃或找不到 skikobridge / libskikobridge.so**  
- **skikobridge** 是 C++ 侧桥接层，负责 NAPI 与 Compose 调度等，已合入 compose 的 C++ 工程并产出 so。  
- 确认鸿蒙应用在启动时正确加载了 compose 相关 so（加载顺序以 ETS/工程配置为准）。  
- 若 so 未随 HAP 打包，检查 DevEco 工程中 native 依赖与 so 的打包配置（如 `oh-package.json5` 中的 file 引用）。

**Q：多实例下 skikobridge 或 EGL 初始化异常**  
- 多实例场景下 EGL/Context 会按实例隔离；若出现「EglWrapperHookLayer init Failed」或类似日志，注意区分是「Surface 重建导致的 context 复用」还是「首次完整 EGL 初始化」。  
- 查看是否有「context reuse」「surface recreation」等日志，便于区分；若问题持续，可开启 DEBUG 日志并检查实例与 Surface 生命周期是否一一对应。

## 资源与 ABI 清理

**Q：清理后构建仍异常 / 怀疑缓存**  
- 执行 `./gradlew clean`，必要时删除各模块下的 `build/`。  
- 若使用 Maven Local，可删除 `~/.m2/repository` 中对应 group/artifact 的目录后重新发布。  
- 若有 `cleanTempFiles.sh`，可执行以清理 IDE/Gradle 临时文件。

**Q：ABI 不匹配（如真机 arm64 与模拟器 x64）**  
- 确认依赖的 CMP-CORE 发布物包含当前设备架构（ohosArm64 或 ohosX64）。  
- 发布时使用 `-Pcompose.platforms=ohos` 会同时产出两种架构；若只打某一架构，需在消费方工程或发布脚本中限定。

## 字体、图片与资源

**Q：字体缩放 / 粗体不生效**  
- 鸿蒙侧通过 **OHOSResolveInterceptor**、**FontRastrSettings** 等将系统字体缩放与粗体设置同步到 Skiko 渲染；若 UI 未更新，检查是否在 Compose 中使用了正确的 `FontFamily.Resolver` 与 `LocalFontRastrSettings`。  
- 自定义字体需在应用侧注册并在拦截器中正确解析。

**Q：图片加载失败或 painterResource 不可用**  
- 鸿蒙侧实现了 `painterResource` 等能力，依赖 **OhosAssetReader** 与 RawFile 等 API；多实例下使用全局 context 即可，无需按实例隔离 AssetReader。  
- 若路径或权限有误，检查 RawFile 与资源路径配置。

## 多实例与生命周期

**Q：某 Compose 实例创建失败，如何排查**  
- Debug 模式下会有带 ID、原因与堆栈的日志；其他实例不受影响。  
- 根据日志中的 ID 与原因（如 NAPI 错误、资源不足）排查该实例的入参与生命周期。

**Q：所有实例进后台后仍占用 VSync / 动画停不下来**  
- 可能有常驻动画或定时器未随后台暂停。Debug 模式下会记录「长时间在后台仍持有 VSync」的堆栈，便于定位。  
- 检查 PrefetchScheduler、Choreographer 等是否在后台正确暂停或释放。

## 其他

**Q：libkn、collection 等依赖冲突**  
- 若出现与 `collection`、JVM/Android 产物重定向相关的错误，多为依赖解析或发布配置问题；确认 `mpp/build.gradle.kts` 中各组件的 `supportedPlatforms` 与 artifact 重定向配置一致。  
- 若提示 uikit 在仅 OHOS 构建时无法编译，属预期：仅构建 OHOS 时可关闭或排除 uikit 相关模块。

**Q：文档与代码不一致**  
- 文档以「当前仓库结构」为准；若仓库有更新，以最新代码与 README、MULTIPLATFORM.md 为准。  
- 进阶实现细节可参考 [08-Architecture-and-Extension_zh.md](./08-Architecture-and-Extension_zh.md)。
