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
import de.fraunhofer.aisec.cpg.frontends.java.JavaLanguage
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.astEdges
import de.fraunhofer.aisec.cpg.graph.functions
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end integration test: translate real source → JSON round-trip → Neo4j persistence.
 *
 * This test exercises the full persistence pipeline:
 * 1. Translate a real source file with a real language frontend (C++ / Java).
 * 2. Serialize the [TranslationResult] to JSON via [serializeToJson].
 * 3. Deserialize it back via [deserializeFromJson].
 * 4. Assert the deserialized graph is structurally identical to the original.
 * 5. Push the deserialized result to a real Neo4j database via [pushToNeo4j].
 * 6. Query the database to verify nodes and edges were persisted.
 *
 * This covers code paths that unit tests (using [TestLanguage]) cannot reach: real frontend node
 * types, scope trees, type hierarchies, EOG/DFG edges, overlay nodes, and the Neo4j persistence
 * layer ([Common.kt], [Neo4J.kt]).
 *
 * Requires a running Neo4j instance at `neo4j://localhost:7687` with APOC installed.
 */
class FullPipelineIntegrationTest {

    private val resourceDir = File("src/integrationTest/resources/serialization").absoluteFile

    private fun translate(
        sourceFile: String,
        language: TranslationConfiguration.Builder.() -> TranslationConfiguration.Builder,
    ): TranslationResult {
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(File(resourceDir, sourceFile))
                .defaultPasses()
                .language()
                .build()
        return TranslationManager.builder().config(config).build().analyze().get()
    }

    /** Asserts the deserialized graph is structurally identical to the original. */
    private fun assertGraphIntact(original: TranslationResult, restored: TranslationResult) {
        val origNodes = original.allChildrenWithOverlays<Node>().size
        val restNodes = restored.allChildrenWithOverlays<Node>().size
        assertEquals(origNodes, restNodes, "Node count must match after round-trip")

        val origAst = original.allChildrenWithOverlays<Node>().sumOf { it.astEdges.size }
        val restAst = restored.allChildrenWithOverlays<Node>().sumOf { it.astEdges.size }
        assertEquals(origAst, restAst, "AST edge count must match")

        val origEog = original.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size }
        val restEog = restored.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size }
        assertEquals(origEog, restEog, "EOG edge count must match")

        val origDfg = original.allChildrenWithOverlays<Node>().sumOf { it.nextDFGEdges.size }
        val restDfg = restored.allChildrenWithOverlays<Node>().sumOf { it.nextDFGEdges.size }
        assertEquals(origDfg, restDfg, "DFG edge count must match")

        val origFuncs = original.functions.map { it.name.toString() }.toSet()
        val restFuncs = restored.functions.map { it.name.toString() }.toSet()
        assertEquals(origFuncs, restFuncs, "Function names must match")

        val ctx = restored.finalCtx
        assertNotNull(ctx, "finalCtx must be restored")
        assertTrue(ctx.availableLanguages.isNotEmpty(), "availableLanguages must be restored")
        assertNotNull(ctx.scopeManager.globalScope, "globalScope must be restored")
        assertNotNull(ctx.config, "config must be restored")
        assertTrue(ctx.executedFrontends.isNotEmpty(), "executedFrontends must be reinstantiated")
    }

    @Test
    fun testCppFullPipeline() {
        val original = translate("hello.cpp") { registerLanguage<CPPLanguage>() }

        val json = serializeToJson(original)
        assertTrue(json.isNotEmpty(), "JSON must not be empty")
        val restored = deserializeFromJson(json)
        assertNotNull(restored, "deserialized result must not be null")

        assertGraphIntact(original, restored)

        // Push the deserialized result to Neo4j
        restored.pushToNeo4j()

        // Verify the persisted node count matches the deserialized graph
        connect().use { session ->
            val nodeCount =
                session.run("MATCH (n) RETURN count(n) AS cnt").single().get("cnt").asLong()
            assertEquals(
                restored.allChildrenWithOverlays<Node>().size.toLong(),
                nodeCount,
                "Neo4j node count must match the deserialized graph",
            )
        }
    }

    @Test
    fun testJavaFullPipeline() {
        val original = translate("Hello.java") { registerLanguage<JavaLanguage>() }

        val json = serializeToJson(original)
        assertTrue(json.isNotEmpty(), "JSON must not be empty")
        val restored = deserializeFromJson(json)
        assertNotNull(restored, "deserialized result must not be null")

        assertGraphIntact(original, restored)

        // Push the deserialized result to Neo4j
        restored.pushToNeo4j()

        // Verify the persisted node count matches the deserialized graph
        connect().use { session ->
            val nodeCount =
                session.run("MATCH (n) RETURN count(n) AS cnt").single().get("cnt").asLong()
            assertEquals(
                restored.allChildrenWithOverlays<Node>().size.toLong(),
                nodeCount,
                "Neo4j node count must match the deserialized graph",
            )
        }
    }

    /**
     * Translates the larger `client.cpp` fixture, round-trips it through JSON, and pushes the
     * deserialized result to Neo4j, verifying that the persisted function count matches.
     */
    @Test
    fun testLargeCppRoundTripAndNeo4j() {
        val original = translate("../client.cpp") { registerLanguage<CPPLanguage>() }
        assertTrue(original.functions.size > 10, "client.cpp should have many functions")

        val json = serializeToJson(original)
        val restored = deserializeFromJson(json)
        assertNotNull(restored)

        assertGraphIntact(original, restored)

        // Push the deserialized result to Neo4j
        restored.pushToNeo4j()

        // Verify the persisted Function node count matches the deserialized graph
        connect().use { session ->
            val funcCount =
                session
                    .run("MATCH (n:Function) RETURN count(n) AS cnt")
                    .single()
                    .get("cnt")
                    .asLong()
            assertEquals(
                restored.functions.size.toLong(),
                funcCount,
                "Neo4j Function node count must match the deserialized graph",
            )
        }
    }
}
