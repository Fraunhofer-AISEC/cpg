/*
 * Copyright (c) 2026, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.frontends.java

import com.github.javaparser.ParserConfiguration
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.get
import de.fraunhofer.aisec.cpg.graph.problems
import de.fraunhofer.aisec.cpg.graph.records
import de.fraunhofer.aisec.cpg.graph.types.UnknownType
import de.fraunhofer.aisec.cpg.graph.variables
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ClasspathTest {
    /** The jar of JavaParser itself, which we use as an external library in our test. */
    private val javaParserJar =
        Path.of(ParserConfiguration::class.java.protectionDomain.codeSource.location.toURI())

    private fun analyzeDirectory(directory: Path): TranslationResult {
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(directory.toFile())
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
                .build()
        return TranslationManager.builder().config(config).build().analyze().get()
    }

    private fun analyze(configuration: JavaFrontendConfiguration?): TranslationResult {
        val builder =
            TranslationConfiguration.builder()
                .sourceLocations(File("src/test/resources/Classpath.java"))
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
        configuration?.let { builder.configureFrontend<JavaLanguageFrontend>(it) }
        return TranslationManager.builder().config(builder.build()).build().analyze().get()
    }

    @Test
    fun testClasspath() {
        // Without the classpath, we cannot know the return type of the external method
        val withoutClasspath = analyze(null)
        val call = withoutClasspath.calls["getLanguageLevel"]
        assertNotNull(call)
        assertIs<UnknownType>(call.type)

        val withClasspath = analyze(JavaFrontendConfiguration(classpath = listOf(javaParserJar)))
        val resolvedCall = withClasspath.calls["getLanguageLevel"]
        assertNotNull(resolvedCall)
        assertEquals(
            "com.github.javaparser.ParserConfiguration.LanguageLevel",
            resolvedCall.type.name.toString(),
        )
    }

    @Test
    fun testSourceRootOfSinglePackage() {
        val result = analyzeDirectory(Path.of("src/test/resources/sourceRoot/app"))
        assertEquals("char", result.calls["charAt"]?.type?.name?.toString())
    }

    @Test
    fun testPackageNotMatchingDirectory(@TempDir directory: Path) {
        directory
            .resolve("Reader.java")
            .writeText("package app; class Reader { char first() { return \"a\".charAt(0); } }")

        val result = analyzeDirectory(directory)
        assertEquals("char", result.calls["charAt"]?.type?.name?.toString())
    }

    @Test
    fun testSourceRootNotNarrowerThanCommonPath(@TempDir directory: Path) {
        // The source root of Reader.java is "module", but "shared" is located next to it
        directory
            .resolve("module/app")
            .createDirectories()
            .resolve("Reader.java")
            .writeText(
                "package app; class Reader { char first(shared.Entry e) { return e.word.charAt(0); } }"
            )
        directory
            .resolve("shared")
            .createDirectories()
            .resolve("Entry.java")
            .writeText("package shared; public class Entry { public String word; }")

        val result = analyzeDirectory(directory)
        assertEquals("char", result.calls["charAt"]?.type?.name?.toString())
    }

    @Test
    fun testSupertypesWithinSinglePackage(@TempDir directory: Path) {
        val app = directory.resolve("app").createDirectories()
        app.resolve("Color.java").writeText("package app; enum Color { RED }")

        val result = analyzeDirectory(app)
        val superTypes =
            result.finalCtx.typeManager.resolvedTypes
                .filter { it.name.toString() == "app.Color" }
                .flatMap { type -> type.superTypes.map { it.name.toString() } }
        assertContains(superTypes, "java.lang.Enum")
    }

    @Test
    fun testSourceRootsOfMavenLayout(@TempDir directory: Path) {
        val main = directory.resolve("src/main/java/app").createDirectories()
        main.resolve("Entry.java").writeText("package app; class Entry { String word; }")
        main
            .resolve("Reader.java")
            .writeText(
                "package app; class Reader { char first(Entry e) { return e.word.charAt(0); } }"
            )
        directory
            .resolve("src/test/java/app")
            .createDirectories()
            .resolve("ReaderTest.java")
            .writeText("package app; class ReaderTest {}")

        val result = analyzeDirectory(directory)
        assertEquals("char", result.calls["charAt"]?.type?.name?.toString())
    }

    @Test
    fun testSiblingPackageOutsideAnalyzedDirectory(@TempDir directory: Path) {
        directory
            .resolve("app")
            .createDirectories()
            .resolve("Reader.java")
            .writeText(
                "package app; class Reader { char first(shared.Entry e) { return e.word.charAt(0); } }"
            )
        directory
            .resolve("shared")
            .createDirectories()
            .resolve("Entry.java")
            .writeText("package shared; public class Entry { public String word; }")

        val result = analyzeDirectory(directory.resolve("app"))
        assertEquals("char", result.calls["charAt"]?.type?.name?.toString())
    }

    @Test
    fun testModernSyntax() {
        val result = analyze(JavaFrontendConfiguration(classpath = listOf(javaParserJar)))
        assertTrue(
            result.problems.none { "not supported" in it.problem },
            "unexpected problems: ${result.problems.map { it.problem }}",
        )
        assertNotNull(result.records["Point"])
        assertNotNull(result.variables["p"])
    }
}
