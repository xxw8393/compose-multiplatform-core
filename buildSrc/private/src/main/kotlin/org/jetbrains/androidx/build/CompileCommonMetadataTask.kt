/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.androidx.build

import java.net.URLClassLoader
import java.util.Properties
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.buildtools.api.CompilationResult
import org.jetbrains.kotlin.buildtools.api.ExperimentalBuildToolsApi
import org.jetbrains.kotlin.buildtools.api.KotlinLogger
import org.jetbrains.kotlin.buildtools.api.KotlinToolchains
import org.jetbrains.kotlin.buildtools.api.SharedApiClassesClassLoader
import org.jetbrains.kotlin.buildtools.api.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.buildtools.api.arguments.ExperimentalCompilerArgument
import org.jetbrains.kotlin.buildtools.api.arguments.MetadataArguments
import org.jetbrains.kotlin.buildtools.api.arguments.enums.KotlinVersion
import org.jetbrains.kotlin.buildtools.api.arguments.enums.MetadataTargetPlatform
import org.jetbrains.kotlin.buildtools.api.metadata.KotlinMetadataPlatformToolchain

/**
 * Compiles a single source set to a platform-neutral metadata KLIB using the Build Tools API.
 *
 * The caller supplies common metadata dependencies and the logical platform families supported by
 * the published API, including redirected platforms. No additional platform target is created.
 * Native intermediate source sets and their platform compilations remain the caller's
 * responsibility. The compiler runtime must contain the matching BTA implementation and all of its
 * dependencies.
 *
 * This task deliberately does not implement KotlinCompilationTask: the repository's compiler-plugin
 * configuration only supports KGP's own task implementations. All compiler inputs are explicit
 * here.
 */
@CacheableTask
@OptIn(ExperimentalBuildToolsApi::class, ExperimentalCompilerArgument::class)
abstract class CompileCommonMetadataTask : DefaultTask() {
    /** Kotlin source files or source directories belonging to this source set only. */
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Isolated BTA implementation, compiler, and their transitive runtime dependencies. */
    @get:Classpath abstract val compilerRuntime: ConfigurableFileCollection

    /** Metadata and standard libraries already selected by KGP for the source set. */
    @get:Classpath abstract val metadataClasspath: ConfigurableFileCollection

    @get:Classpath abstract val compilerPluginClasspath: ConfigurableFileCollection

    /** Raw values for the compiler's -P option, such as plugin:plugin.id:key=value. */
    @get:Input abstract val compilerPluginOptions: ListProperty<String>

    /** Additional common-compiler arguments; sources and destinations are configured separately. */
    @get:Input abstract val freeCompilerArgs: ListProperty<String>

    @get:Input abstract val languageVersion: Property<String>

    @get:Input abstract val apiVersion: Property<String>

    @get:Input abstract val moduleName: Property<String>

    @get:Input abstract val optIns: ListProperty<String>

    /** Compiler platform names, for example JVM and Native, not Gradle target names. */
    @get:Input abstract val targetPlatforms: ListProperty<String>

    @get:Classpath abstract val refinesPaths: ConfigurableFileCollection

    @get:Classpath abstract val friendPaths: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @get:Inject protected abstract val fileSystemOperations: FileSystemOperations

    init {
        compilerPluginOptions.convention(emptyList())
        freeCompilerArgs.convention(emptyList())
        optIns.convention(emptyList())
    }

    @TaskAction
    fun compile() {
        val sourceFiles =
            sources.asFileTree
                .matching { it.include("**/*.kt", "**/*.kts") }
                .files
                .sortedBy { it.absolutePath }
                .map { it.toPath() }
        val platforms =
            targetPlatforms
                .get()
                .map { name ->
                    MetadataTargetPlatform.entries.firstOrNull { it.stringValue == name }
                        ?: throw GradleException("Unsupported common metadata platform: $name")
                }
                .distinct()
        if (platforms.isEmpty()) {
            throw GradleException("Common metadata compilation requires logical target platforms")
        }
        val language = parseVersion(languageVersion.get())
        val api = parseVersion(apiVersion.get())
        val destination = outputDirectory.get().asFile
        val runtime = compilerRuntime.files.map { it.toURI().toURL() }.toTypedArray()
        if (runtime.isEmpty()) {
            throw GradleException("Common metadata compilation requires a BTA compiler runtime")
        }

        // BTA only shares its public API with the plugin classloader. Close both the session and
        // implementation classloader after this non-incremental compilation.
        URLClassLoader(runtime, SharedApiClassesClassLoader()).use { classLoader ->
            val toolchains = KotlinToolchains.loadImplementation(classLoader)
            val operation =
                toolchains
                    .getToolchain(KotlinMetadataPlatformToolchain::class.java)
                    .metadataKlibCompilationOperationBuilder(sourceFiles, destination.toPath())
            operation.compilerArguments.apply {
                applyArgumentStrings(
                    buildList {
                        addAll(freeCompilerArgs.get())
                        if (!compilerPluginClasspath.isEmpty) {
                            add(
                                "-Xplugin=" +
                                    compilerPluginClasspath.files.joinToString(",") {
                                        it.absolutePath
                                    }
                            )
                        }
                        compilerPluginOptions.get().forEach { option ->
                            add("-P")
                            add(option)
                        }
                    }
                )
                this[MetadataArguments.CLASSPATH] = metadataClasspath.files.map { it.toPath() }
                this[MetadataArguments.MODULE_NAME] = moduleName.get()
                this[MetadataArguments.X_TARGET_PLATFORM] = platforms
                this[MetadataArguments.X_REFINES_PATHS] = refinesPaths.files.map { it.toPath() }
                this[MetadataArguments.X_FRIEND_PATHS] = friendPaths.files.map { it.toPath() }
                this[CommonCompilerArguments.LANGUAGE_VERSION] = language
                this[CommonCompilerArguments.API_VERSION] = api
                this[CommonCompilerArguments.OPT_IN] =
                    (this[CommonCompilerArguments.OPT_IN] + optIns.get()).distinct()
            }

            // Reusing a directory without cleaning it leaves declarations from removed sources.
            fileSystemOperations.delete { it.delete(destination) }
            val taskLogger = logger
            val compilerLogger =
                object : KotlinLogger {
                    override val isDebugEnabled: Boolean
                        get() = taskLogger.isDebugEnabled

                    override fun error(msg: String, throwable: Throwable?) {
                        taskLogger.error(msg, throwable)
                    }

                    override fun warn(msg: String, throwable: Throwable?) {
                        taskLogger.warn(msg, throwable)
                    }

                    override fun info(msg: String) = taskLogger.info(msg)

                    override fun debug(msg: String) = taskLogger.debug(msg)

                    override fun lifecycle(msg: String) = taskLogger.lifecycle(msg)
                }
            toolchains.createBuildSession().use { session ->
                val result =
                    session.executeOperation(
                        operation.build(),
                        toolchains.createInProcessExecutionPolicy(),
                        compilerLogger,
                    )
                if (result != CompilationResult.COMPILATION_SUCCESS) {
                    throw GradleException("Common metadata compilation failed: $result")
                }
            }
        }

        val manifest = destination.resolve("default/manifest")
        if (!manifest.isFile) {
            throw GradleException("Common metadata compiler did not produce $manifest")
        }
        val properties = Properties().apply { manifest.inputStream().use { load(it) } }
        // Common KLIBs may omit this property; an explicit Native platform is never acceptable.
        val platform = properties.getProperty("builtins_platform")
        if (platform != null && platform != "COMMON") {
            throw GradleException("Expected common metadata, but $manifest declares $platform")
        }
    }

    private fun parseVersion(value: String): KotlinVersion =
        KotlinVersion.entries.firstOrNull { it.stringValue == value }
            ?: throw GradleException("Unsupported common metadata language/API version: $value")
}
