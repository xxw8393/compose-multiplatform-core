import org.jetbrains.androidx.build.ComposePublishingTask
import org.jetbrains.androidx.build.ComposePlatforms
import org.jetbrains.androidx.build.ComposeProperties
import org.jetbrains.androidx.build.JetBrainsPublication

// this module depends on all other modules info, so we need to initialize them first
(rootProject.allprojects - project).forEach {
    evaluationDependsOn(it.path)
}

val libraryToComponents = JetBrainsPublication.libraryToComponents
val Project.composeComponent get() = JetBrainsPublication.projectPathToComponent[path]

val parsedComposeProperties = ComposeProperties(project)

tasks.register("publishComposeJb", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    repository = "MavenRepository"
    composeProperties = parsedComposeProperties

    libraries.forEach {
        libraryToComponents[it]?.forEach { publish(rootProject, it) }
    }
}

tasks.register("publishComposeJbToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    libraries.forEach {
        libraryToComponents[it]?.forEach { publish(rootProject, it) }
    }
}

val libraries = project.findProperty("jetbrains.publication.libraries")
    ?.toString()?.split(",")
    ?: libraryToComponents.keys


tasks.register("testDesktop") {
    group = "Compose Multiplatform"
    dependsOn(allTasksForPublishingProjectsWith(name = "desktopTest"))
    dependsOn(allTasksForPublishingProjectsWith(name = "desktopHeadlessTest"))
}

tasks.register("testWeb") {
    group = "Compose Multiplatform"
    dependsOn(testWebJs)
    dependsOn(testWebWasm)
}

val testWebJs = tasks.register("testWebJs") {
    dependsOn(":compose:foundation:foundation:jsTest")
    dependsOn(":compose:material3:material3:jsTest")
    dependsOn(":compose:ui:ui-text:jsTest")
    dependsOn(":compose:ui:ui:jsTest")
    dependsOn(":compose:ui:ui-test:jsTest")
    dependsOn(":navigation:navigation-runtime:jsTest")
}

val testWebWasm = tasks.register("testWebWasm") {
    // TODO: ideally we want to run all wasm tests that are possible but now we deal only with modules that have skikoTests
    dependsOn(":compose:foundation:foundation:wasmJsTest")
    dependsOn(":compose:material3:material3:wasmJsTest")
    dependsOn(":compose:ui:ui-text:wasmJsTest")
    dependsOn(":compose:ui:ui:wasmJsTest")
    dependsOn(":compose:ui:ui-test:wasmJsTest")
    dependsOn(":navigation:navigation-runtime:wasmJsTest")
}

tasks.register("testIos") {
    group = "Compose Multiplatform"
    val suffix = if (System.getProperty("os.arch") == "aarch64") "SimulatorArm64Test" else "X64Test"
    val iosTestSubtaskName = "ios$suffix"

    dependsOn(":compose:runtime:runtime:$iosTestSubtaskName")
    dependsOn(":compose:ui:ui-text:$iosTestSubtaskName")
    dependsOn(":compose:ui:ui:$iosTestSubtaskName")
    dependsOn(":compose:material3:material3:$iosTestSubtaskName")
    dependsOn(":compose:foundation:foundation:$iosTestSubtaskName")
}

val testOhosArm64Paths = listOf(
    ":compose:runtime:runtime",
    ":compose:ui:ui-text",
    ":compose:ui:ui",
    ":compose:ui:ui-graphics",
    ":compose:ui:ui-test",
    ":compose:ui:ui-geometry",
    ":compose:ui:ui-unit",
    ":compose:ui:ui-util",
    ":compose:animation:animation-core",
    ":compose:ui:ui-test-junit4",
    ":compose:material3:material3",
    ":compose:material3:material3-window-size-class",
    ":compose:material3:material3-adaptive-navigation-suite",
    ":compose:material3:adaptive:adaptive-layout",
    ":compose:material3:adaptive:adaptive-navigation3",
    ":compose:foundation:foundation",
    ":collection:collection",
    ":graphics:graphics-shapes",
)
val ohosEnableLinkGate = providers.gradleProperty("ohos.enableLinkGate").orNull?.toBoolean() == true
val testOhosArm64CandidateTasks = buildList {
    add("ohosArm64Test")
    add("compileTestKotlinOhosArm64")
    if (ohosEnableLinkGate) add("linkDebugTestOhosArm64")
}
tasks.register("testOhosArm64") {
    group = "verification"
    description =
        "OHOS arm64: prefers ohosArm64Test, else compileTestKotlinOhosArm64; optional linkDebugTestOhosArm64 when -Pohos.enableLinkGate=true."

    val resolvedLines = mutableListOf<String>()
    testOhosArm64Paths.forEach { path ->
        val targetProject = rootProject.project(path)
        val taskName = testOhosArm64CandidateTasks.firstOrNull {
            targetProject.tasks.findByName(it) != null
        }
        if (taskName != null) {
            dependsOn(targetProject.tasks.named(taskName))
            resolvedLines.add("$path -> $taskName")
        } else {
            logger.warn("testOhosArm64: skip {} (no {})", path, testOhosArm64CandidateTasks.joinToString("/"))
        }
    }
    val resolvedSummary = resolvedLines.joinToString("; ")
    val linkGateEnabled = ohosEnableLinkGate
    doLast {
        this.logger.lifecycle("")
        if (resolvedSummary.isEmpty()) {
            this.logger.lifecycle("testOhosArm64: nothing scheduled (no matching tasks in listed modules).")
        } else {
            this.logger.lifecycle("testOhosArm64: {}", resolvedSummary)
        }
        if (!linkGateEnabled) {
            this.logger.lifecycle(
                "Link gate disabled by default. Enable only in CI when needed: -Pohos.enableLinkGate=true",
            )
        }
    }
}

tasks.register("testComposeJvmUIKitOhos") {
    dependsOn("testComposeModules", "testIos", "testOhosArm64")
}

tasks.register("testRuntimeNative") {
    group = "Compose Multiplatform"
    dependsOn(":compose:runtime:runtime:macosX64Test")
}

tasks.register("testComposeModules") { // used in https://github.com/JetBrains/androidx/tree/jb-main/.github/workflows
    group = "Compose Multiplatform"
    // TODO: download robolectrict to run ui:ui:test
    // dependsOn(":compose:ui:ui:test")

    dependsOn(":compose:ui:ui-graphics:test")
    dependsOn(":compose:ui:ui-geometry:test")
    dependsOn(":compose:ui:ui-unit:test")
    dependsOn(":compose:ui:ui-util:test")
    dependsOn(":compose:runtime:runtime:test")
    dependsOn(":compose:runtime:runtime-saveable:test")
    dependsOn(":compose:material:material:test")
    dependsOn(":compose:material:material-ripple:test")
    dependsOn(":compose:foundation:foundation:test")
    dependsOn(":compose:animation:animation:test")
    dependsOn(":compose:animation:animation-core:test")
    dependsOn(":compose:animation:animation-core:test")

    // TODO: enable ui:ui-text:test
    // dependsOn(":compose:ui:ui-text:test")
    // compose/out/androidx/compose/ui/ui-text/build/intermediates/tmp/manifest/test/debug/tempFile1ProcessTestManifest10207049054096217572.xml Error:
    // android:exported needs to be explicitly specified for <activity>. Apps targeting Android 12 and higher are required to specify an explicit value for `android:exported` when the corresponding component has an intent filter defined.
}

tasks.register("jbApiDump") {
    group = "Compose Multiplatform"
    dependsOn(apiValidationTasks(suffix = "ApiDump"))
}

tasks.register("jbApiCheck") {
    group = "Compose Multiplatform"
    dependsOn(apiValidationTasks(suffix = "ApiCheck"))
}

fun apiValidationTasks(suffix: String) = buildSet<Task> {
    fun Iterable<Task>.filterComposePlatforms(vararg platforms: ComposePlatforms) =
        filter { task ->
            val project = task.project
            val component = project.composeComponent
            platforms.any {
                component != null
                    && it in component.supportedPlatforms
            }
        }

    fun Iterable<Task>.filterComposePlatforms(platforms: Set<ComposePlatforms>) =
        filterComposePlatforms(*platforms.toTypedArray())

    this += allTasksForPublishingProjectsWith(name = "desktop$suffix")
        .filterComposePlatforms(ComposePlatforms.Desktop)

    this += allTasksForPublishingProjectsWith(name = "android$suffix")
        .filterComposePlatforms(ComposePlatforms.ANDROID)

    val klibPlatforms = if (System.getProperty("os.name") == "Mac OS X") {
        ComposePlatforms.GENERATE_KLIB
    } else {
        ComposePlatforms.GENERATE_KLIB - ComposePlatforms.DARWIN
    }
    this += allTasksForPublishingProjectsWith(name = "klib$suffix")
        .filterComposePlatforms(klibPlatforms)
}

fun allTasksForPublishingProjectsWith(name: String): List<Task> =
    rootProject.subprojects.mapNotNull { project ->
         if (JetBrainsPublication.shouldPublish(project)) {
             project.tasks.findByName(name)
         } else {
             null
         }
    }
