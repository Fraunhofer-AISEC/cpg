import groovy.util.Node
import groovy.util.NodeList
import java.util.Properties

/*
 * Copyright (c) 2021, Fraunhofer AISEC. All rights reserved.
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
plugins {
    id("cpg.application-conventions")
    id("cpg.frontend-dependency-conventions")
    kotlin("plugin.serialization")
    // ToolContract.kt: checks for tests of hosts that register their own tools
    `java-test-fixtures`
}

application {
    // The Gradle module is called cpg-ai (it covers more than just the MCP server, e.g. skills and
    // chat integration), but the binary it produces only starts the MCP server, so it keeps the
    // narrower, established cpg-mcp name.
    applicationName = "cpg-mcp"
    mainClass.set("de.fraunhofer.aisec.cpg.ai.mcp.ApplicationKt")
    // Since we are potentially persisting deeply nested graphs, we need to increase the stack and
    // heap size.
    // Note, that if you are running this IntelliJ, you might need to manually specify this as VM
    // arguments.
    applicationDefaultJvmArgs = listOf("-Xss515m", "-Xmx8g")
}

mavenPublishing {
    pom {
        name.set("Code Property Graph - AI")
        description.set(
            "AI components for the Code Property Graph, such as an MCP server, skills, and chat integration."
        )
        withXml {
            // Modify the XML to exclude dependencies that start with "cpg-language-".
            // This is necessary because we do not want to "leak" the dependency to our dynamically
            // activated frontends to the outside
            val dependenciesNode =
                asNode().children().filterIsInstance<Node>().firstOrNull {
                    it.name().toString() == "{http://maven.apache.org/POM/4.0.0}dependencies"
                }
            dependenciesNode?.children()?.removeIf {
                it is Node &&
                    (it.name().toString() == "{http://maven.apache.org/POM/4.0.0}dependency") &&
                    ((it.get("artifactId") as? NodeList)?.text()?.startsWith("cpg-language-") ==
                        true)
            }
        }
    }
}

dependencies {
    // api, not implementation: the Server type (from Application.kt/McpServer.kt) is part of this
    // module's public API surface, which codyze-console calls directly.
    api(libs.mcp)
    // Koog's MCP integration (McpToolRegistryProvider) only models MCP *tools*, so ChatService
    // still
    // talks to the raw MCP client SDK directly for prompts/resources listing and one-off direct
    // tool
    // invocation (see ChatService.mcp). The tool-calling loop the LLM itself drives goes through
    // Koog's ToolRegistry (McpToolRegistryProvider.fromClient), reusing that same connected client.
    implementation(libs.mcp.client)
    api(libs.koog.agents)
    api(libs.koog.skills)
    implementation(libs.koog.agents.mcp)
    implementation(libs.koog.agents.ext)
    api(libs.ktor.server.cio)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.bundles.ktor.client)
    implementation(libs.ktor.client.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlin.scripting.common)
    implementation(libs.kotlin.scripting.dependencies)
    implementation(libs.kotlin.scripting.jvm)
    implementation(libs.kotlin.scripting.jvm.host)
    testFixturesImplementation(libs.kotlinx.serialization.json)

    // Test dependencies
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation(libs.koog.agents.features.memory)
    testImplementation(testFixtures(project(":cpg-core")))
    // We depend on the C/C++ frontend for testing project analysis with a compilation database,
    // but the frontend is only available if enabled. The corresponding tests are skipped if it is
    // not available.
    findProject(":cpg-language-cxx")?.also { testImplementation(it) }

    // Command line interface support
    implementation(libs.clikt)

    integrationTestImplementation(libs.ktor.server.cio)
    integrationTestImplementation(libs.ktor.server.test.host)
    integrationTestImplementation(libs.mcp.client)
    integrationTestImplementation(libs.ktor.client.cio)
    integrationTestImplementation(libs.ktor.client.content.negotiation)
    integrationTestImplementation(libs.kotlin.reflect)
    implementation(libs.reflections)
    integrationTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // parsing YAML files
    implementation(libs.jacksonyml)

    integrationTestImplementation(libs.mcp)
    integrationTestImplementation(libs.mcp.testing)
    integrationTestImplementation(libs.ktor.serialization.kotlinx.json)
    integrationTestImplementation(project(":cpg-serialization"))
    integrationTestImplementation(project(":cpg-concepts"))
    // We depend on the Python frontend for the integration tests, but the frontend is only
    // available if enabled.
    // If it's not available, the integration tests fail (which is ok). But if we would directly
    // reference the project here, the build system would fail any task since it will not find a
    // non-enabled project.
    findProject(":cpg-language-python")?.also { integrationTestImplementation(it) }

    implementation(project(":cpg-concepts"))
    implementation(project(":cpg-analysis"))
    implementation(project(":cpg-serialization"))
}

// The descriptions of the concept and operation classes exist only as KDoc (the ontology generator
// writes the OWL comments there), which is not part of the compiled classes. System One needs them
// at runtime to tell the classes apart, so they are extracted from the sources of cpg-concepts into
// a properties file (fully qualified class name = description).
val generateOntologyDescriptions by
    tasks.registering {
        val conceptSources = rootDir.resolve("cpg-concepts/src/main/kotlin")
        val outputDir = layout.buildDirectory.dir("generated/resources/ontology-descriptions")
        inputs.dir(conceptSources)
        outputs.dir(outputDir)
        doLast {
            val classWithKDoc =
                Regex(
                    """/\*\*((?:(?!\*/)[\s\S])*)\*/\s*(?:@[\w.]+(?:\([^)]*\))?\s*)*(?:(?:public|internal|open|abstract|sealed|data)\s+)*class\s+(\w+)"""
                )
            val packageLine = Regex("""^package\s+([\w.]+)""", RegexOption.MULTILINE)
            val descriptions = Properties()
            conceptSources
                .walkTopDown()
                .filter {
                    it.isFile &&
                        it.extension == "kt" &&
                        "/graph/concepts/" in it.invariantSeparatorsPath
                }
                .forEach { file ->
                    val source = file.readText()
                    val pkg = packageLine.find(source)?.groupValues?.get(1) ?: return@forEach
                    for (match in classWithKDoc.findAll(source)) {
                        val text =
                            match.groupValues[1]
                                .lines()
                                .map { it.trim().removePrefix("*").trim() }
                                .takeWhile { !it.startsWith("@") }
                                .joinToString(" ")
                                .replace(Regex("""\s+"""), " ")
                                .trim()
                        if (text.isNotEmpty()) descriptions["$pkg.${match.groupValues[2]}"] = text
                    }
                }
            val target =
                outputDir
                    .get()
                    .file("de/fraunhofer/aisec/cpg/ai/systemone/ontology-descriptions.properties")
                    .asFile
            target.parentFile.mkdirs()
            target.outputStream().use {
                descriptions.store(it, "Generated from the KDoc of cpg-concepts")
            }
        }
    }

sourceSets.main { resources.srcDir(generateOntologyDescriptions) }
