/*
 * Copyright 2020-2021 JetBrains s.r.o. and respective authors and developers.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE.txt file.
 */

package org.jetbrains.androidx.build

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Internal

@CacheableTask
open class ComposePublishingTask : DefaultTask() {
    @get:Internal
    lateinit var repository: String

    @get:Internal
    lateinit var composeProperties: ComposeProperties

    private val targetPlatforms: Set<ComposePlatforms> by lazy {
        composeProperties.targetPlatforms
    }

    fun dependsOnComposeTask(task: String) {
        dependsOn(task)
    }

    fun publish(rootProject: Project, component: ComposeComponent) {
        if (component.customTasks.isNotEmpty()) {
            publish(
                rootProject,
                component.path,
                onlyWithPlatforms = component.supportedPlatforms,
                publications = component.customTasks
            )
        } else {
            publishMultiplatform(rootProject, component)
        }
    }

    private fun publish(
        rootProject: Project,
        projectPath: String,
        publications: Collection<String>
    ) {
        for (publication in publications) {
            dependsOnComposeTask("$projectPath:publish${publication}PublicationTo$repository")
        }
        dependsOnDependencyVerification(rootProject, projectPath)
    }

    private fun publish(
        rootProject: Project,
        projectPath: String,
        publications: Collection<String>,
        onlyWithPlatforms: Set<ComposePlatforms>
    ) {
        if (onlyWithPlatforms.any { it in targetPlatforms }) {
            publish(rootProject, projectPath, publications)
        }
    }

    private fun publishMultiplatform(rootProject: Project, component: ComposeComponent) {
        if (component.supportedPlatforms.none { it in targetPlatforms }) return

        val project = rootProject.findProject(component.path) ?:
            throw IllegalArgumentException("Cannot find project ${component.path}")

        dependsOnComposeTask("${component.path}:publish${ComposePlatforms.KotlinMultiplatform.name}PublicationTo$repository")

        for (platform in component.supportedPlatforms) {
            if (platform !in targetPlatforms) continue

            dependsOnComposePublication(project, platform)
        }
        dependsOnDependencyVerification(project)
    }

    private fun dependsOnComposePublication(project: Project, platform: ComposePlatforms) {
        val taskName = "publish${platform.name}PublicationTo$repository"
        if (project.tasks.findByName(taskName) != null) {
            dependsOnComposeTask("${project.path}:$taskName")
            return
        }

        if (platform == ComposePlatforms.Desktop) {
            val jvmTaskName = "publishJvmPublicationTo$repository"
            if (project.tasks.findByName(jvmTaskName) != null) {
                dependsOnComposeTask("${project.path}:$jvmTaskName")
                return
            }
        }

        logger.warn(
            "Skip ${project.path}:$taskName because the project does not expose this publication."
        )
    }

    private fun dependsOnDependencyVerification(rootProject: Project, projectPath: String) {
        val project = rootProject.findProject(projectPath) ?:
            throw IllegalArgumentException("Cannot find project $projectPath")
        dependsOnDependencyVerification(project)
    }

    private fun dependsOnDependencyVerification(project: Project) {
        if (targetPlatforms.any { it in ComposePlatforms.OHOS }) return

        if (project.tasks.findByName("jbVerifyDependencyVersions") != null) {
            dependsOnComposeTask("${project.path}:jbVerifyDependencyVersions")
        }
    }
}
