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
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests that verify the JSON serializer loses no graph nodes on a serialize →
 * deserialize round-trip, using two C++ fixtures of different complexity:
 * - `client.cpp` — a TLS client with includes, function calls, and string handling.
 * - `large.cpp` — structs, inheritance, templates, recursion, loops, switch, typedefs, and memory
 *   management.
 *
 * The graph node count ([allChildrenWithOverlays]) and the per-type node distribution must be
 * identical before and after the round-trip. This catches both outright node loss and silent
 * type-mangling (e.g. a node deserialized as a different subtype).
 *
 * The JSON `"nodes"` array count is **not** compared: it includes non-graph objects (e.g. orphan
 * types in [TypeManager.resolvedTypes]) that are rebuilt differently during deserialization, making
 * it an unreliable measure of graph-node fidelity.
 */
class NodeLossTest {

    private val resourceDir = File("src/integrationTest/resources").absoluteFile

    private fun assertNoNodeLoss(sourceFile: String) {
        val file = File(resourceDir, sourceFile)
        assertTrue(file.exists(), "Test resource $file must exist")

        val config =
            TranslationConfiguration.builder()
                .sourceLocations(file)
                .defaultPasses()
                .registerLanguage<CPPLanguage>()
                .build()
        val result = TranslationManager.builder().config(config).build().analyze().get()
        assertNotNull(result, "Analysis must produce a TranslationResult")

        val json = serializeToJson(result)
        assertTrue(json.isNotBlank(), "Serialized JSON must not be empty")

        val restored = deserializeFromJson(json)
        assertNotNull(restored, "Deserialized TranslationResult must not be null")

        // Total graph node count must be identical.
        val origNodes = result.allChildrenWithOverlays<Node>()
        val restNodes = restored.allChildrenWithOverlays<Node>()
        assertEquals(
            origNodes.size,
            restNodes.size,
            "Graph node count must be identical after round-trip (original=${origNodes.size}, restored=${restNodes.size})",
        )

        // Per-type node distribution must be identical — catches silent type-mangling.
        val origTypes =
            origNodes.groupingBy { it::class.qualifiedName ?: "unknown" }.eachCount().toSortedMap()
        val restTypes =
            restNodes.groupingBy { it::class.qualifiedName ?: "unknown" }.eachCount().toSortedMap()
        assertEquals(
            origTypes,
            restTypes,
            "Node type distribution must be identical after round-trip",
        )
    }

    @Test
    fun testNoNodeLossClient() {
        assertNoNodeLoss("client.cpp")
    }

    @Test
    fun testNoNodeLossLarge() {
        assertNoNodeLoss("serialization/large.cpp")
    }

    /**
     * Collects all scopes reachable from the [TranslationResult]'s scope tree (BFS from
     * globalScope).
     */
    private fun collectScopes(result: TranslationResult): List<Scope> {
        val global = result.finalCtx?.scopeManager?.globalScope ?: return emptyList()
        val all = mutableListOf<Scope>()
        val queue = ArrayDeque<Scope>()
        queue.add(global)
        while (queue.isNotEmpty()) {
            val scope = queue.removeFirst()
            all.add(scope)
            queue.addAll(scope.children)
        }
        return all
    }

    /**
     * Verifies that [Scope.typedefs] (a `Map<Name, Typedef>` whose keys are serialized via
     * [NameKeySerializer] and resolved by [resolveNodeMap]) survives the round trip. `large.cpp`
     * declares several typedefs (`Int32`, `UInt64`, `Point`, `PointPtr`, `Comparator`).
     */
    @Test
    fun testTypedefsSurviveRoundTrip() {
        val file = File(resourceDir, "serialization/large.cpp")
        assertTrue(file.exists(), "Test resource $file must exist")

        val config =
            TranslationConfiguration.builder()
                .sourceLocations(file)
                .defaultPasses()
                .registerLanguage<CPPLanguage>()
                .build()
        val result = TranslationManager.builder().config(config).build().analyze().get()
        assertNotNull(result)

        val origScopes = collectScopes(result).filter { it.typedefs.isNotEmpty() }
        assertFalse(origScopes.isEmpty(), "Test fixture must produce typedefs")

        val origTypedefNames = origScopes.flatMap { it.typedefs.keys }.map { it.toString() }.toSet()
        assertTrue("Int32" in origTypedefNames, "Expected typedef 'Int32' in original")
        assertTrue("Point" in origTypedefNames, "Expected typedef 'Point' in original")
        assertTrue("PointPtr" in origTypedefNames, "Expected typedef 'PointPtr' in original")

        val json = serializeToJson(result)
        assertTrue("\"typedefs\"" in json, "Serialized JSON must contain a 'typedefs' field")

        val restored = deserializeFromJson(json)
        assertNotNull(restored)

        val restTypedefNames =
            collectScopes(restored)
                .filter { it.typedefs.isNotEmpty() }
                .flatMap { it.typedefs.keys }
                .map { it.toString() }
                .toSet()

        assertEquals(
            origTypedefNames,
            restTypedefNames,
            "Typedef alias names must survive the round trip",
        )
    }
}
