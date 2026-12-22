/*
 * Copyright (c) 2025, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.persistence

import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.cxx.CPPLanguage
import de.fraunhofer.aisec.cpg.frontends.golang.GoLanguage
import de.fraunhofer.aisec.cpg.frontends.java.JavaLanguage
import de.fraunhofer.aisec.cpg.frontends.python.PythonLanguage
import de.fraunhofer.aisec.cpg.frontends.ruby.RubyLanguage
import de.fraunhofer.aisec.cpg.frontends.typescript.TypeScriptLanguage
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.functions
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests that verify JSON serialization/deserialization round-trips for real source
 * files across multiple language frontends. Each test translates a small source file, serializes
 * the [TranslationResult] to JSON, deserializes it back, and checks that the graph structure,
 * context, managers, and frontend metadata survive the round trip.
 */
class SerializationRoundTripTest {

    private val resourceDir = File("src/integrationTest/resources/serialization").absoluteFile

    private fun roundTrip(
        sourceFile: String,
        configBuilder: TranslationConfiguration.Builder.() -> TranslationConfiguration.Builder,
    ): Pair<TranslationResult, TranslationResult> {
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(File(resourceDir, sourceFile))
                .defaultPasses()
                .configBuilder()
                .build()
        val result = TranslationManager.builder().config(config).build().analyze().get()
        assertNotNull(result)

        val json = serializeToJson(result)
        assertTrue(json.isNotEmpty(), "Serialized JSON must not be empty")

        val restored = deserializeFromJson(json)
        assertNotNull(restored, "Deserialized TranslationResult must not be null")

        return result to restored
    }

    private fun assertBasicRoundTrip(original: TranslationResult, restored: TranslationResult) {
        val origNodes = original.allChildrenWithOverlays<Node>().size
        val restNodes = restored.allChildrenWithOverlays<Node>().size
        // Allow a small difference for nodes that may be skipped during deserialization.
        assertTrue(
            restNodes >= origNodes - 5,
            "Restored node count ($restNodes) should be close to original ($origNodes)",
        )

        // Functions should survive the round trip.
        val origFuncs = original.functions.map { it.name.toString() }.toSet()
        val restFuncs = restored.functions.map { it.name.toString() }.toSet()
        assertEquals(origFuncs, restFuncs, "Function names should match after round trip")

        // Context/managers should be restored.
        val ctx = restored.finalCtx
        assertNotNull(ctx, "finalCtx must be restored")
        assertTrue(
            ctx.availableLanguages.isNotEmpty(),
            "availableLanguages should be restored (got ${ctx.availableLanguages.size})",
        )
        assertNotNull(ctx.scopeManager.globalScope, "globalScope must be restored")
        assertTrue(
            ctx.scopeManager.globalScope.children.isNotEmpty(),
            "globalScope should have children (the scope tree)",
        )
        assertNotNull(ctx.scopeManager.currentScope, "currentScope must be restored")
        assertNotNull(ctx.typeManager, "typeManager must be restored")
        assertNotNull(ctx.config, "config must be restored")

        // Frontends should be reinstantiated from saved Language node references.
        assertTrue(
            ctx.executedFrontends.isNotEmpty(),
            "executedFrontends should be reinstantiated (got ${ctx.executedFrontends.size})",
        )
        // The frontend's language must match the original language.
        val restoredFrontendLang = ctx.executedFrontends.first().language
        assertEquals(
            original.finalCtx.executedFrontends.first().language::class,
            restoredFrontendLang::class,
            "restored frontend's language should match the original",
        )
    }

    @Test
    fun testCppRoundTrip() {
        val (original, restored) = roundTrip("hello.cpp") { registerLanguage<CPPLanguage>() }
        assertBasicRoundTrip(original, restored)
    }

    @Test
    fun testJavaRoundTrip() {
        val (original, restored) = roundTrip("Hello.java") { registerLanguage<JavaLanguage>() }
        assertBasicRoundTrip(original, restored)
    }

    @Test
    fun testGoRoundTrip() {
        val (original, restored) = roundTrip("hello.go") { registerLanguage<GoLanguage>() }
        assertBasicRoundTrip(original, restored)
    }

    @Test
    fun testPythonRoundTrip() {
        val (original, restored) = roundTrip("hello.py") { registerLanguage<PythonLanguage>() }
        assertBasicRoundTrip(original, restored)
    }

    @Test
    fun testRubyRoundTrip() {
        val (original, restored) = roundTrip("hello.rb") { registerLanguage<RubyLanguage>() }
        assertBasicRoundTrip(original, restored)
    }

    @Test
    fun testTypeScriptRoundTrip() {
        val (original, restored) = roundTrip("hello.ts") { registerLanguage<TypeScriptLanguage>() }
        assertBasicRoundTrip(original, restored)
    }
}
