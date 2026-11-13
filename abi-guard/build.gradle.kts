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

plugins {
    `kotlin-dsl`
}

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://maven.eazytec-cloud.com/nexus/repository/maven-public/")
    gradlePluginPortal()
}

val kotlinVersion =
    providers.gradleProperty("ktVersion")
        .orElse(providers.environmentVariable("INTEROP_KT_VERSION"))
        .orElse(
            providers.provider {
                val catalog = rootProject.file("../gradle/libs.versions.toml")
                if (!catalog.isFile) {
                    throw GradleException("Set -PktVersion= or INTEROP_KT_VERSION for abi-guard")
                }
                catalog
                    .readLines()
                    .asSequence()
                    .mapNotNull { line ->
                        Regex("""^\s*kotlin\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)
                    }
                    .firstOrNull()
                    ?: throw GradleException("kotlin version not found in libs.versions.toml")
            }
        )
        .get()

dependencies {
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
    testImplementation(kotlin("test-junit"))
    testImplementation(gradleTestKit())
}

gradlePlugin {
    plugins {
        register("ohosPublishedAbi") {
            id = "jetbrains.androidx.ohos-published-abi"
            implementationClass = "org.jetbrains.androidx.abi.OhosPublishedAbiPlugin"
        }
    }
}
