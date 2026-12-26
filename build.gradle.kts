import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension

/*
 * Copyright (c) 2019-2021, Fraunhofer AISEC. All rights reserved.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *                    $$$$$$\  $$$$$$$\   $$$$$$\
 *                   $$  __$$\ $$  __$$\ $$  __$$\
 *                   $$ /  \__|$$ |  $$ |$$ /  \__|
 *                   $$ |      $$$$$$$  |$$ |$$$$\
 *                   $$ |      $$  ____/ $$ |\_$$ |
 *                   $$ |  $$\ $$ |      $$ |  $$ |
 *                   \$$$$$   |$$ |      \$$$$$   |
 *                    \______/ \__|       \______/
 *
 */

//
// configure multi module dokka documentation
//
plugins {
    id("org.jetbrains.dokka")
    id("test-report-aggregation")
}

// this is needed for the plugins block
repositories {
    mavenCentral()
}

allprojects {
    group = "de.fraunhofer.aisec"
}

// Configure Dokka for the multi-module cpg project
dokka {
    val tag = when (val configuredVersion = project.version.toString()) {
        "", "unspecified" -> "main"
        else -> configuredVersion
    }
    dokkaPublications.html {
        outputDirectory.set(layout.buildDirectory.dir("dokkaCustomMultiModuleOutput/$tag"))

        // Collect documentation from all subprojects
        subprojects.forEach {
            dependencies {
                dokka(project(":${it.name}"))
            }
        }
    }
    pluginsConfiguration {
        versioning {
            version.set(tag)
        }
    }
}

dependencies {
    testReportAggregation(project(":cpg-core"))
}

// Ensure the Kover coverage report includes integration test execution data.
// The Kover report task reads exec files produced by test tasks, but does not
// depend on integrationTest by default. Without this, the report is generated
// before integration tests run, silently omitting their coverage.
//
// We use matching/configureEach (lazy) so the dependency is wired even though
// integrationTest is registered lazily by the testing block in the convention
// plugin. We only depend on integrationTest tasks that actually exist.
gradle.projectsEvaluated {
    listOf("koverXmlReport", "koverHtmlReport").forEach { taskName ->
        tasks.findByName(taskName)?.let { reportTask ->
            subprojects.forEach { p ->
                p.tasks.matching { it.name == "integrationTest" }.configureEach {
                    reportTask.dependsOn(this)
                }
            }
        }
    }
}

//
// Load the properties that define which frontends to include
//
// this code block also exists in settings.gradle.kts
val enableJavaFrontend: Boolean by extra {
    val enableJavaFrontend: String? by project
    enableJavaFrontend.toBoolean()
}
project.logger.lifecycle("Java frontend is ${if (enableJavaFrontend) "enabled" else "disabled"}")

val enableCXXFrontend: Boolean by extra {
    val enableCXXFrontend: String? by project
    enableCXXFrontend.toBoolean()
}
project.logger.lifecycle("C/C++ frontend is ${if (enableCXXFrontend) "enabled" else "disabled"}")

val enableGoFrontend: Boolean by extra {
    val enableGoFrontend: String? by project
    enableGoFrontend.toBoolean()
}
project.logger.lifecycle("Go frontend is ${if (enableGoFrontend) "enabled" else "disabled"}")

val enablePythonFrontend: Boolean by extra {
    val enablePythonFrontend: String? by project
    enablePythonFrontend.toBoolean()
}
project.logger.lifecycle("Python frontend is ${if (enablePythonFrontend) "enabled" else "disabled"}")

val enableRustFrontend: Boolean by extra {
    val enableRustFrontend: String? by project
    enableRustFrontend.toBoolean()
}
project.logger.lifecycle("Rust frontend is ${if (enableRustFrontend) "enabled" else "disabled"}")

val enableLLVMFrontend: Boolean by extra {
    val enableLLVMFrontend: String? by project
    enableLLVMFrontend.toBoolean()
}
project.logger.lifecycle("LLVM frontend is ${if (enableLLVMFrontend) "enabled" else "disabled"}")

val enableTypeScriptFrontend: Boolean by extra {
    val enableTypeScriptFrontend: String? by project
    enableTypeScriptFrontend.toBoolean()
}
project.logger.lifecycle("TypeScript frontend is ${if (enableTypeScriptFrontend) "enabled" else "disabled"}")

val enableRubyFrontend: Boolean by extra {
    val enableRubyFrontend: String? by project
    enableRubyFrontend.toBoolean()
}
project.logger.lifecycle("Ruby frontend is ${if (enableRubyFrontend) "enabled" else "disabled"}")

val enableJVMFrontend: Boolean by extra {
    val enableJVMFrontend: String? by project
    enableJVMFrontend.toBoolean()
}
project.logger.lifecycle("JVM frontend is ${if (enableJVMFrontend) "enabled" else "disabled"}")

val enableINIFrontend: Boolean by extra {
    val enableINIFrontend: String? by project
    enableINIFrontend.toBoolean()
}
project.logger.lifecycle("INI frontend is ${if (enableINIFrontend) "enabled" else "disabled"}")

val enableCodyzeConsole: Boolean by extra {
    val enableCodyzeConsole: String? by project
    enableCodyzeConsole.toBoolean()
}
project.logger.lifecycle(
    "codyze-console is ${if (enableCodyzeConsole) "enabled" else "disabled"}"
)

val enableAIModule: Boolean by extra {
    val enableAIModule: String? by project
    // codyze-console has a hard, unconditional build dependency on cpg-ai, so codyze-console
    // being enabled always forces cpg-ai on too, even if enableAIModule=false is set explicitly -
    // an explicit false would otherwise just break the codyze-console build.
    val explicitlyEnabled = enableAIModule.toBoolean()
    if (!explicitlyEnabled && enableCodyzeConsole) {
        project.logger.lifecycle("cpg-ai module auto-enabled because codyze-console is enabled")
    }
    explicitlyEnabled || enableCodyzeConsole
}
project.logger.lifecycle("AI module is ${if (enableAIModule) "enabled" else "disabled"}")
