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

import androidx.build.AndroidXMultiplatformExtension
import androidx.build.lazyReadFile
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.tomlj.Toml
import org.tomlj.TomlTable

/**
 * Loads the artifact-redirection version registry from `redirectversions.toml` (repo root) once per
 * build. The `[versions]` table maps a redirect-coordinate group prefix (e.g. `androidx.compose`) to
 * the `androidx.*` version the redirect points at.
 */
abstract class RedirectVersionsService : BuildService<RedirectVersionsService.Parameters> {
    interface Parameters : BuildServiceParameters {
        var tomlFileName: String
        var tomlFileContents: Provider<String>
    }

    /** Group prefix (e.g. `androidx.compose`) -> redirect version. */
    val versions: Map<String, String> by lazy {
        val parsed = Toml.parse(parameters.tomlFileContents.get())
        if (parsed.hasErrors()) {
            val issues =
                parsed.errors().joinToString("\n") {
                    "${parameters.tomlFileName}:${it.position()}: ${it.message}"
                }
            throw GradleException("${parameters.tomlFileName} has issues.\n$issues")
        }
        val table: TomlTable =
            parsed.getTable("versions")
                ?: throw GradleException("${parameters.tomlFileName} is missing the [versions] table")
        // tomlj treats a dotted String key as a path lookup, so the dotted group keys must be read
        // via the literal single-segment List overload (getString(listOf(key))), not getString(key).
        table.keySet().associateWith { key ->
            table.getString(listOf(key))
                ?: throw GradleException(
                    "${parameters.tomlFileName}: [versions] \"$key\" must be a string",
                )
        }
    }

    companion object {
        private const val TOML_FILE_NAME = "redirectversions.toml"

        internal fun registerOrGet(project: Project): Provider<RedirectVersionsService> {
            val contents = project.lazyReadFile(TOML_FILE_NAME)
            return project.gradle.sharedServices.registerIfAbsent(
                "redirectVersionsService",
                RedirectVersionsService::class.java,
            ) { spec ->
                spec.parameters.tomlFileName = TOML_FILE_NAME
                spec.parameters.tomlFileContents = contents
            }
        }
    }
}

/**
 * Project extension exposing the `redirectversions.toml` registry to build scripts (Groovy):
 * `project.redirectVersions.get("androidx.navigationevent")`. The key is an **exact** group; a
 * missing key fails fast — a build script asking for a redirect version it never registered is
 * always a bug.
 */
open class RedirectVersions(private val service: Provider<RedirectVersionsService>) {
    /** Exact lookup; throws if [key] is not in `redirectversions.toml`. */
    fun get(key: String): String =
        service.get().versions[key]
            ?: throw GradleException(
                "[artifactRedirection] no redirect version for '$key'. Add it to the [versions] " +
                    "table in redirectversions.toml.",
            )

    /** Exact lookup; null if [key] is not registered. */
    fun findOrNull(key: String): String? = service.get().versions[key]
}

/** Registers the [RedirectVersions] extension (`project.redirectVersions`). Idempotent. */
internal fun Project.registerRedirectVersionsExtension() {
    if (extensions.findByName("redirectVersions") == null) {
        extensions.create(
            "redirectVersions",
            RedirectVersions::class.java,
            RedirectVersionsService.registerOrGet(this),
        )
    }
}

/**
 * Look up an artifact-redirection version hierarchically from the most specific
 * (`<groupId>.<projectName>`) down to the least specific (`<groupId-prefix>`). E.g. for
 * `groupId = "androidx.compose.runtime"` and `project.name = "runtime"` searches:
 * `androidx.compose.runtime.runtime`, `androidx.compose.runtime`, `androidx.compose`, `androidx`.
 * Returns null if none is set.
 *
 * Reads the `[versions]` table of `redirectversions.toml`. The publication replacement uses it to
 * resolve the `androidx.*` coordinate a redirect target points at.
 */
fun Project.findArtifactRedirectionVersion(groupId: String): String? {
    val versions = RedirectVersionsService.registerOrGet(this).get().versions
    val parts = groupId.split(".") + name
    val variations = (parts.size downTo 1).map { i -> parts.take(i).joinToString(".") }
    return variations.firstNotNullOfOrNull { versions[it] }
}

/**
 * Builds every redirected target from an empty parallel source graph that depends on its upstream
 * AndroidX coordinate. Fork-built targets remain attached to the real common source graph.
 */
internal fun Project.applyParallelRedirectGraph(
    kmp: KotlinMultiplatformExtension,
    mpe: AndroidXMultiplatformExtension,
) {
    afterEvaluate {
        val decls = mpe.redirectTargetDecls
        if (decls.isEmpty()) return@afterEvaluate

        val redirectTargetNames = mpe.redirectTargetNames.toSet()
        val coords =
            decls.map { decl ->
                val group = decl.redirectCoordinate.group
                val version =
                    decl.redirectCoordinate.version
                        ?: findArtifactRedirectionVersion(group)
                        ?: error(
                            "[artifactRedirection] $path: target '${decl.targetName}' has no " +
                                "version and no version is registered for '$group'",
                        )
                "$group:$name:$version"
            }.distinct()
        val redirectCoord =
            coords.singleOrNull()
                ?: error(
                    "[artifactRedirection] $path: redirect targets resolve to multiple " +
                        "coordinates: $coords",
                )

        val graphRoot = layout.buildDirectory.dir("generated/redirectGraph").get().asFile
        fun emptyDirFor(name: String, withFile: Boolean): java.io.File {
            val dir = graphRoot.resolve(name).resolve("kotlin")
            dir.mkdirs()
            if (withFile) {
                val file = dir.resolve("EmptyRedirectRoot.kt")
                if (!file.exists()) {
                    file.writeText("// Generated redirect root for '$path'.\n")
                }
            }
            return dir
        }

        val allTargetNames = kmp.targets.map { it.name }.filter { it != "metadata" }.toSet()
        val forkBuiltExists = (allTargetNames - redirectTargetNames).isNotEmpty()
        val redirectCommonMain = kmp.sourceSets.maybeCreate("redirectCommonMain")
        redirectCommonMain.kotlin.setSrcDirs(
            listOf(emptyDirFor("redirectCommonMain", withFile = true))
        )
        redirectCommonMain.resources.setSrcDirs(emptyList<Any>())
        dependencies.add("${redirectCommonMain.name}Api", redirectCoord)

        // Preserve the common dependency graph on the redirected platform artifact. Project
        // dependencies publish their own platform redirects and therefore continue the chain.
        listOf("Api", "Implementation").forEach { kind ->
            configurations.findByName("commonMain$kind")?.dependencies?.toList()?.forEach { dep ->
                dependencies.add("${redirectCommonMain.name}$kind", dep)
            }
        }

        if (!forkBuiltExists) {
            kmp.sourceSets.configureEach { sourceSet ->
                if (sourceSet.name == redirectCommonMain.name) return@configureEach
                sourceSet.kotlin.setSrcDirs(
                    listOf(emptyDirFor(sourceSet.name, withFile = false))
                )
                sourceSet.resources.setSrcDirs(emptyList<Any>())
            }
        } else {
            redirectTargetNames.forEach { targetName ->
                kmp.sourceSets.findByName("${targetName}Main")?.let { sourceSet ->
                    sourceSet.kotlin.setSrcDirs(
                        listOf(emptyDirFor("${targetName}Main", withFile = false))
                    )
                    sourceSet.resources.setSrcDirs(emptyList<Any>())
                }
            }
        }

        val redirectJavaTasks =
            if (!forkBuiltExists) {
                null
            } else {
                redirectTargetNames
                    .map { "compile${it.replaceFirstChar(Char::uppercase)}MainJava" }
                    .toSet()
            }
        tasks.withType(JavaCompile::class.java).configureEach { task ->
            if (redirectJavaTasks == null || task.name in redirectJavaTasks) {
                task.setSource(files())
            }
        }

        //region ohos
        // Redirected leaves belong to redirectCommonMain only so they can compile as empty
        // forwarding artifacts. That build-only graph must not participate in published source-set
        // intersection: a consumer targeting Android plus a locally built Native platform would
        // otherwise intersect redirectCommonMain with commonMain and see neither one. A normal
        // available-at redirect has no source set for the redirected variant (for example,
        // Foundation's Android variant), so publish the parallel leaves the same way.
        val redirectVariantNames =
            redirectTargetNames.flatMapTo(mutableSetOf()) { targetName ->
                setOf("${targetName}ApiElements", "${targetName}RuntimeElements")
            }
        val projectStructureMetadataFile =
            layout.buildDirectory.file(
                "kotlinProjectStructureMetadata/kotlin-project-structure-metadata.json"
            )
        tasks.matching { it.name == "generateProjectStructureMetadata" }.configureEach { task ->
            task.doLast {
                val metadataFile = projectStructureMetadataFile.get().asFile
                val gson = GsonBuilder().setPrettyPrinting().create()
                val metadata = gson.fromJson(metadataFile.readText(), JsonObject::class.java)
                metadata
                    .getAsJsonObject("projectStructure")
                    .getAsJsonArray("variants")
                    .map { it.asJsonObject }
                    .filter { it.get("name").asString in redirectVariantNames }
                    .forEach { it.add("sourceSet", gson.toJsonTree(emptyList<String>())) }
                metadataFile.writeText(gson.toJson(metadata))
            }
        }
        //endregion

        logger.lifecycle(
            "[artifactRedirection] {} -> {} (parallel graph: {} redirect target(s), forkBuilt={})",
            path,
            redirectCoord,
            redirectTargetNames.size,
            forkBuiltExists,
        )
    }
}

//region ohos
/** Selects the Skiko leaf artifact matching the configured OHOS renderer backend. */
internal fun Project.configureOhosSkikoDependencyResolution() {
    val ohosSkikoVersion = versionCatalogVersion("skikoOhos")
    val rendererBackendMode = OhosRendererBackendMode.from(this)
    configurations.configureEach { configuration ->
        // Must cover every configuration in the OHOS graph, not only the ones named "ohos*":
        // KGP also creates `metadataOhosMainCompileClasspath` (and `resolvableOhos*CompilationApi`)
        // for the OHOS metadata compilation. A missed one keeps resolving the upstream Skiko
        // (0.150.1) while the sibling `ohosMainResolvableDependenciesMetadata` gets the fork, so
        // fork-only APIs (DirectContext.purgeUnlockedResources / performDeferredCleanup) become
        // invisible in "compileOhosMainKotlinMetadata" even though the platform klib declares them.
        if (!configuration.name.contains("ohos", ignoreCase = true)) {
            return@configureEach
        }
        configuration.resolutionStrategy.eachDependency { details ->
            val requested = details.requested
            if (
                requested.group == "org.jetbrains.skiko" &&
                    requested.name in setOf("skiko-ohosarm64", "skiko-ohosx64")
            ) {
                when (rendererBackendMode) {
                    // Shared FQN only from api; fusion overlay is added separately in
                    // OhosBuildConfig (Maven fusionrenderer does not depend on api).
                    OhosRendererBackendMode.BOTH,
                    OhosRendererBackendMode.FUSION_RENDERER -> {
                        details.useTarget(
                            "org.jetbrains.skiko:${requested.name}-api:$ohosSkikoVersion"
                        )
                        details.because(
                            "OHOS overlay: api klib is the sole shared-FQN declarer"
                        )
                    }
                    OhosRendererBackendMode.SKIA -> {
                        details.useVersion(ohosSkikoVersion)
                        details.because("the OHOS build includes the Skia renderer")
                    }
                }
            } else if (
                requested.group == "org.jetbrains.skiko" && requested.name == "skiko"
            ) {
                details.useVersion(ohosSkikoVersion)
                details.because("OHOS uses the forked Skiko build")
            }
        }
    }

    // Keep the resolved OHOS Skiko coordinates in published POM dependencies as well.
    pluginManager.withPlugin("maven-publish") {
        extensions
            .getByType(PublishingExtension::class.java)
            .publications
            .withType(MavenPublication::class.java)
            .configureEach { publication ->
                if (publication.name.startsWith("ohos", ignoreCase = true)) {
                    publication.versionMapping { mapping ->
                        mapping.allVariants { variant -> variant.fromResolutionResult() }
                    }
                }
            }
    }
}

/** Reads one required version from the root project's `libs` catalog. */
internal fun Project.versionCatalogVersion(alias: String): String =
    rootProject.extensions
        .getByType(VersionCatalogsExtension::class.java)
        .named("libs")
        .findVersion(alias)
        .get()
        .requiredVersion

//endregion
