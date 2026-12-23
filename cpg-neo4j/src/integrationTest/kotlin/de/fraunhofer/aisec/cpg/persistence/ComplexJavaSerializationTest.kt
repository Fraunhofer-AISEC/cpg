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
import de.fraunhofer.aisec.cpg.frontends.java.JavaLanguage
import de.fraunhofer.aisec.cpg.graph.AstNode
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.declarations.Field
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.ast.AstEdge
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.graph.edges.flows.ContextSensitiveDataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.EvaluationOrder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration test that serializes and deserializes a complex Java codebase (see
 * `ComplexExample.java`) and verifies that the graph structure — node counts, node types, edge
 * counts, AST edges, EOG edges, DFG edges, function signatures, and field/variable declarations —
 * all survive the round trip.
 *
 * Unlike [SerializationRoundTripTest], which checks only function names and basic context survival,
 * this test performs a detailed structural comparison across the full default-passes graph: it
 * compares per-type node counts, per-type edge counts, AST parent/child relationships, EOG branch
 * properties, DFG granularity/derefDepth distributions, and ContextSensitiveDataflow
 * callingContexts. This exercises the large majority of the JacksonSerializer's read and write
 * paths with real-world graph shapes (loops, switch, try/catch/finally, lambdas, inner classes,
 * generics, static fields).
 */
class ComplexJavaSerializationTest {

    private val resourceDir = File("src/integrationTest/resources/serialization").absoluteFile

    @Test
    fun testComplexJavaRoundTrip() {
        val sourceFile = File(resourceDir, "ComplexExample.java")
        assertTrue(sourceFile.exists(), "Test resource $sourceFile must exist")

        val config =
            TranslationConfiguration.builder()
                .sourceLocations(sourceFile)
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
                .build()
        val original = TranslationManager.builder().config(config).build().analyze().get()
        assertNotNull(original, "Analysis must produce a TranslationResult")

        val json = serializeToJson(original)
        assertTrue(json.isNotBlank(), "Serialized JSON must not be empty")

        val restored = deserializeFromJson(json)
        assertNotNull(restored, "Deserialized TranslationResult must not be null")

        // --- Node-level comparisons ---
        assertNodeCountsEqual(original, restored)
        assertNodeTypeDistributionEqual(original, restored)
        assertFunctionsEqual(original, restored)
        assertFieldsEqual(original, restored)
        assertVariablesEqual(original, restored)

        // --- Edge-level comparisons ---
        assertEdgeCountsEqual(original, restored)
        assertAstEdgesIntact(original, restored)
        assertEogEdgesIntact(original, restored)
        assertDfgEdgesIntact(original, restored)

        // --- Context / config survival ---
        assertContextSurvives(original, restored)
    }

    /** Total node count (AST + overlays) must be identical after the round trip. */
    private fun assertNodeCountsEqual(original: Node, restored: Node) {
        val origNodes = original.allChildrenWithOverlays<Node>()
        val restNodes = restored.allChildrenWithOverlays<Node>()
        assertEquals(
            origNodes.size,
            restNodes.size,
            "Total node count must match (original=${origNodes.size}, restored=${restNodes.size})",
        )
    }

    /** The distribution of node types (by simple class name) must be identical. */
    private fun assertNodeTypeDistributionEqual(original: Node, restored: Node) {
        val origTypes =
            original
                .allChildrenWithOverlays<Node>()
                .groupingBy { it::class.simpleName ?: "unknown" }
                .eachCount()
        val restTypes =
            restored
                .allChildrenWithOverlays<Node>()
                .groupingBy { it::class.simpleName ?: "unknown" }
                .eachCount()
        assertEquals(origTypes, restTypes, "Node type distribution must match after round trip.")
    }

    /** Function declarations (name + parameter count) must survive the round trip. */
    private fun assertFunctionsEqual(original: Node, restored: Node) {
        data class FuncSig(val name: String, val paramCount: Int)

        val origFuncs =
            original
                .allChildrenWithOverlays<Function>()
                .map { FuncSig(it.name.toString(), it.parameters.size) }
                .sortedBy { it.name }
        val restFuncs =
            restored
                .allChildrenWithOverlays<Function>()
                .map { FuncSig(it.name.toString(), it.parameters.size) }
                .sortedBy { it.name }
        assertEquals(
            origFuncs,
            restFuncs,
            "Function declarations (name + param count) must match after round trip.",
        )
    }

    /** Field declarations must survive the round trip. */
    private fun assertFieldsEqual(original: Node, restored: Node) {
        val origFields =
            original.allChildrenWithOverlays<Field>().map { it.name.toString() }.sorted()
        val restFields =
            restored.allChildrenWithOverlays<Field>().map { it.name.toString() }.sorted()
        assertEquals(origFields, restFields, "Field declaration names must match after round trip.")
    }

    /** Variable declarations must survive the round trip. */
    private fun assertVariablesEqual(original: Node, restored: Node) {
        val origVars =
            original.allChildrenWithOverlays<Variable>().map { it.name.toString() }.sorted()
        val restVars =
            restored.allChildrenWithOverlays<Variable>().map { it.name.toString() }.sorted()
        assertEquals(origVars, restVars, "Variable declaration names must match after round trip.")
    }

    /**
     * Total edge count, grouped by edge type (simple class name), must be identical. This catches
     * edge collections that were silently dropped or duplicated during relinking. Includes
     * [ContextSensitiveDataflow] edges, which are now fully restored with their `callingContexts`.
     */
    private fun assertEdgeCountsEqual(original: Node, restored: Node) {
        val origEdges = collectEdgeCounts(original)
        val restEdges = collectEdgeCounts(restored)
        assertEquals(
            origEdges,
            restEdges,
            "Edge type counts must match after round trip.\n" +
                "Original: $origEdges\n" +
                "Restored: $restEdges",
        )
    }

    private fun collectEdgeCounts(root: Node): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        for (node in root.allChildrenWithOverlays<Node>()) {
            for (edge in node.edges<Edge<Node>>()) {
                val name = edge::class.simpleName ?: "unknown"
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        return counts
    }

    /**
     * Every AST edge's target must have an `astParent` pointing back to the source node. This
     * verifies that parent/child relationships are correctly relinked.
     */
    private fun assertAstEdgesIntact(original: Node, restored: Node) {
        var checked = 0
        for (node in restored.allChildrenWithOverlays<Node>()) {
            for (edge in node.edges<AstEdge<AstNode>>()) {
                val target = edge.end
                assertNotNull(target.astParent, "AST edge target must have a non-null astParent")
                assertEquals(
                    node,
                    target.astParent as? Node,
                    "AST edge target's astParent must point back to the edge source",
                )
                checked++
            }
        }
        assertTrue(checked > 0, "The graph must contain at least one AST edge to verify")
    }

    /**
     * EOG edge counts and the distribution of `branch` values (true/false/null) must match the
     * original. This verifies that [EvaluationOrder] edges — including their `branch` property —
     * survive relinking.
     */
    private fun assertEogEdgesIntact(original: Node, restored: Node) {
        val origBranches = branchCounts(original)
        val restBranches = branchCounts(restored)
        assertEquals(
            origBranches,
            restBranches,
            "EOG edge branch distribution (true/false/null) must match after round trip.",
        )
    }

    private fun branchCounts(root: Node): Map<Boolean?, Int> =
        root
            .allChildrenWithOverlays<Node>()
            .flatMap { it.edges<EvaluationOrder>() }
            .groupingBy { it.branch }
            .eachCount()

    /**
     * DFG edge count, granularity distribution, and derefDepth distribution must all match exactly.
     * [ContextSensitiveDataflow] edges (including their `callingContexts`) are also fully restored.
     */
    private fun assertDfgEdgesIntact(original: Node, restored: Node) {
        val origDfg =
            original.allChildrenWithOverlays<Node>().flatMap {
                it.edges<Dataflow>().filter { e -> e::class == Dataflow::class }
            }
        val restDfg =
            restored.allChildrenWithOverlays<Node>().flatMap {
                it.edges<Dataflow>().filter { e -> e::class == Dataflow::class }
            }
        assertEquals(
            origDfg.size,
            restDfg.size,
            "Plain DFG edge count must match (original=${origDfg.size}, restored=${restDfg.size})",
        )

        // Granularity distribution (by type) must match exactly.
        val origGran =
            origDfg.groupingBy { it.granularity::class.simpleName ?: "?" }.eachCount().toSortedMap()
        val restGran =
            restDfg.groupingBy { it.granularity::class.simpleName ?: "?" }.eachCount().toSortedMap()
        assertEquals(
            origGran,
            restGran,
            "DFG granularity distribution must match after round trip.",
        )

        // derefDepth distribution must match exactly.
        val origDeref =
            origDfg.groupingBy { it.derefDepth?.name ?: "null" }.eachCount().toSortedMap()
        val restDeref =
            restDfg.groupingBy { it.derefDepth?.name ?: "null" }.eachCount().toSortedMap()
        assertEquals(
            origDeref,
            restDeref,
            "DFG derefDepth distribution must match after round trip.",
        )

        // ContextSensitiveDataflow edges (including callingContexts) must be fully restored.
        val origCsdfg =
            original.allChildrenWithOverlays<Node>().flatMap {
                it.edges<ContextSensitiveDataflow>()
            }
        val restCsdfg =
            restored.allChildrenWithOverlays<Node>().flatMap {
                it.edges<ContextSensitiveDataflow>()
            }
        assertEquals(
            origCsdfg.size,
            restCsdfg.size,
            "ContextSensitiveDataflow edge count must match (original=${origCsdfg.size}, restored=${restCsdfg.size})",
        )
        if (origCsdfg.isNotEmpty()) {
            val origCtxCount = origCsdfg.sumOf { it.callingContexts.size }
            val restCtxCount = restCsdfg.sumOf { it.callingContexts.size }
            assertEquals(
                origCtxCount,
                restCtxCount,
                "Total callingContexts count must match (original=$origCtxCount, restored=$restCtxCount)",
            )
        }
    }

    /** The restored [TranslationContext], config, scope tree, and type manager must survive. */
    private fun assertContextSurvives(original: TranslationResult, restored: TranslationResult) {
        val ctx = restored.finalCtx
        assertNotNull(ctx, "finalCtx must be restored")
        assertNotNull(ctx.config, "config must be restored")
        assertNotNull(ctx.scopeManager, "scopeManager must be restored")
        assertNotNull(ctx.scopeManager.globalScope, "globalScope must be restored")
        assertTrue(
            ctx.scopeManager.globalScope.children.isNotEmpty(),
            "globalScope should have children (the scope tree)",
        )
        assertNotNull(ctx.typeManager, "typeManager must be restored")
        assertTrue(ctx.availableLanguages.isNotEmpty(), "availableLanguages should be restored")
    }
}
