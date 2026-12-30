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
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.PointerAccess
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.EvaluationOrder
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.passes.Pass
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.passes.inference.DFGFunctionSummaries
import de.fraunhofer.aisec.cpg.project.Architecture
import de.fraunhofer.aisec.cpg.project.OperatingSystem
import de.fraunhofer.aisec.cpg.project.TargetEnvironment
import de.fraunhofer.aisec.cpg.test.GraphExamples
import java.io.File
import java.nio.file.Path
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Round-trip tests for [serializeToJson] / [deserializeFromJson]. They build a small,
 * self-contained graph via [GraphExamples], serialize it to JSON and deserialize it again, and then
 * check that the essential structure survives the trip.
 */
class JacksonSerializerTest {

    /**
     * A configuration without the default passes, so that the built graph stays a plain AST (no
     * EOG/DFG edges and, importantly, no pass-computed caches such as
     * [de.fraunhofer.aisec.cpg.graph.declarations.Function.functionSummary]). This keeps these
     * tests focused on the (de)serialization machinery itself.
     */
    private fun minimalConfig(): TranslationConfiguration =
        TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()

    @Test
    fun testRoundTripPreservesNodes() {
        val original = GraphExamples.getShortcutClass(minimalConfig())

        val json = serializeToJson(original)
        assertTrue(json.isNotBlank(), "The serialized JSON should not be empty.")

        val restored = deserializeFromJson(json)

        // The whole graph, reachable from the restored translation result, must contain exactly the
        // same nodes (by id) as the original graph.
        val originalIds = original.allChildrenWithOverlays<Node>().map { it.id }.toSet()
        val restoredIds = restored.allChildrenWithOverlays<Node>().map { it.id }.toSet()

        assertEquals(
            originalIds,
            restoredIds,
            "The restored graph should contain exactly the same node ids as the original one.",
        )
    }

    @Test
    fun testRoundTripPreservesNames() {
        val original = GraphExamples.getShortcutClass(minimalConfig())

        val restored = deserializeFromJson(serializeToJson(original))

        val originalNames = original.allChildrenWithOverlays<Node>().map { it.name.toString() }
        val restoredNames = restored.allChildrenWithOverlays<Node>().map { it.name.toString() }

        assertEquals(
            originalNames.sorted(),
            restoredNames.sorted(),
            "The restored graph should preserve all node names.",
        )
    }

    /**
     * Counts, over all [EvaluationOrder] edges in the graph rooted at [root], how many carry each
     * `branch` value (`true`, `false`, or `null`). `branch` is a good witness for edge-property
     * round-tripping because it is set by the EOG pass (e.g. on the two out-edges of a conditional)
     * and cannot be re-derived by simply re-adding the target during relinking.
     *
     * We compare these aggregate counts rather than keying on endpoint ids: a [Node]'s id is a hash
     * of its (pass-computed) content, and the default passes do not reproduce byte-identical ids on
     * a freshly linked graph, so an id-keyed comparison would test id stability, not edge
     * properties.
     */
    private fun branchCounts(root: Node): Map<Boolean?, Int> =
        root
            .allChildrenWithOverlays<Node>()
            .flatMap { it.edges<EvaluationOrder>() }
            .groupingBy { it.branch }
            .eachCount()

    @Test
    fun testRoundTripPreservesEdgeProperties() {
        // Use the default passes so that the graph actually has EOG edges with `branch` set.
        val original = GraphExamples.getShortcutClass()

        val originalCounts = branchCounts(original)
        assertTrue(
            originalCounts.keys.any { it != null },
            "The example graph should contain at least one branch edge to make this test meaningful.",
        )

        val restored = deserializeFromJson(serializeToJson(original))

        assertEquals(
            originalCounts,
            branchCounts(restored),
            "The restored graph should preserve every EOG edge's `branch` property (true/false/unset).",
        )
    }

    /**
     * All scopes reachable from [root]: the scope of every node, plus every ancestor reached by
     * walking `parent` links upwards. This spans the whole restored scope object web.
     */
    private fun allScopes(root: Node): Set<Scope> =
        root
            .allChildrenWithOverlays<Node>()
            .mapNotNull { it.scope }
            .flatMap { generateSequence(it as Scope?) { s -> s.parent } }
            .toSet()

    @Test
    fun testRoundTripRestoresScopeObjectWeb() {
        val original = GraphExamples.getShortcutClass(minimalConfig())

        // Sanity check: the example graph really does attach scopes to its nodes.
        assertTrue(
            original.allChildrenWithOverlays<Node>().any { it.scope != null },
            "The example graph should have nodes with a scope to make this test meaningful.",
        )

        val restored = deserializeFromJson(serializeToJson(original))

        // The scope tree (node -> scope, and scope -> parent) must be reconstructed identically:
        // the
        // same set of scope names, and the same set of scopes reaching a global scope through their
        // parent chain, as in the original.
        fun scopeNames(root: Node) = allScopes(root).map { it.name.toString() }.sorted()

        fun scopesWithGlobal(root: Node) = allScopes(root).count { it.globalScope != null }

        assertEquals(
            scopeNames(original),
            scopeNames(restored),
            "The restored scope object web should preserve the original scope names.",
        )
        assertEquals(
            scopesWithGlobal(original),
            scopesWithGlobal(restored),
            "The restored scope tree should preserve the parent chains reaching a global scope.",
        )
    }

    /**
     * The [TranslationConfiguration] is serialized via [TranslationResult.finalCtx] and read back
     * through its [TranslationConfiguration.Builder]. This verifies that non-default config values
     * survive the round trip and that a usable, non-null [TranslationManager] carrying the restored
     * config is rebuilt on deserialization — a prerequisite for continuing translation (e.g. via
     * [TranslationManager.addSource]) on a deserialized result.
     */
    @Test
    fun testRoundTripPreservesConfigAndRebuildsManager() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<TestLanguage>()
                .failOnError(true)
                .loadIncludes(true)
                .codeInNodes(false)
                .build()
        val original = GraphExamples.getShortcutClass(config)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredConfig = restored.finalCtx.config

        assertEquals(true, restoredConfig.failOnError)
        assertEquals(true, restoredConfig.loadIncludes)
        assertEquals(false, restoredConfig.codeInNodes)

        assertNotNull(restored.translationManager, "translationManager must not be null")
        assertFalse(
            restored.translationManager.isCancelled(),
            "a freshly built manager must not be cancelled",
        )
        assertEquals(
            restoredConfig,
            restored.translationManager.config,
            "the restored manager must carry the restored config",
        )
    }

    /**
     * Function summaries registered via
     * [TranslationConfiguration.Builder.registerFunctionSummaries] are parsed into a
     * [DFGFunctionSummaries] cache. This verifies that the parsed entries survive the round trip:
     * the config is serialized with its [functionSummaryEntries] and rebuilt on deserialization via
     * [DFGFunctionSummaries.fromEntries], without the original input files.
     */
    @Test
    fun testRoundTripPreservesFunctionSummaries() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<TestLanguage>()
                .registerFunctionSummaries(File("src/test/resources/function-dfg.json"))
                .build()
        val originalEntries = config.functionSummaries.entries
        assertTrue(originalEntries.isNotEmpty(), "The test data should contain summaries.")

        val original = GraphExamples.getShortcutClass(config)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredEntries = restored.finalCtx.config.functionSummaries.entries

        assertEquals(
            originalEntries.size,
            restoredEntries.size,
            "The restored config should contain the same number of summary entries.",
        )
        assertEquals(
            originalEntries.toSet(),
            restoredEntries.toSet(),
            "The restored function summary entries should match the original ones.",
        )
    }

    // -------------------------------------------------------------------------------------------
    // Config field round-trip: Path, Regex, KClass, Uuid
    // -------------------------------------------------------------------------------------------

    /**
     * [TranslationConfiguration] fields of type [Path] ([includePaths], [includeWhitelist]) and the
     * [TargetEnvironment.sysroot] must survive the round trip. This exercises [PathSerializer] /
     * [PathDeserializer].
     */
    @Test
    fun testRoundTripPreservesPaths() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<TestLanguage>()
                .includePath("/usr/include")
                .includePath("/opt/local/include")
                .includeWhitelist("/usr/include/stdio.h")
                .targetEnvironment(
                    TargetEnvironment(
                        os = OperatingSystem.LINUX,
                        architecture = Architecture.X86_64,
                        env = emptyMap(),
                        sysroot = Path.of("/sysroot"),
                    )
                )
                .build()
        val original = GraphExamples.getShortcutClass(config)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredConfig = restored.finalCtx.config

        assertEquals(
            listOf(Path.of("/usr/include"), Path.of("/opt/local/include")),
            restoredConfig.includePaths,
            "includePaths must survive the round trip",
        )
        assertEquals(
            listOf(Path.of("/usr/include/stdio.h")),
            restoredConfig.includeWhitelist,
            "includeWhitelist must survive the round trip",
        )
        assertEquals(
            Path.of("/sysroot"),
            restoredConfig.targetEnvironment.sysroot,
            "sysroot must survive the round trip",
        )
    }

    /**
     * [TranslationConfiguration.exclusionPatternsByRegex] must survive the round trip. This
     * exercises [RegexSerializer] / [RegexDeserializer].
     */
    @Test
    fun testRoundTripPreservesRegexPatterns() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<TestLanguage>()
                .exclusionPatterns(Regex("^test_.*"), Regex(".*\\.tmp$"))
                .build()
        val original = GraphExamples.getShortcutClass(config)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredConfig = restored.finalCtx.config

        assertEquals(
            listOf("^test_.*", ".*\\.tmp$"),
            restoredConfig.exclusionPatternsByRegex.map { it.pattern },
            "Regex patterns must survive the round trip",
        )
    }

    /**
     * [TranslationConfiguration.flatRegisteredPasses] is a `List<KClass<out Pass<*>>>` serialized
     * via [KClassSerializer] and deserialized via [KClassDeserializer]. This verifies that the pass
     * class list survives the round trip.
     */
    @Test
    fun testRoundTripPreservesRegisteredPasses() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<TestLanguage>()
                .defaultPasses()
                .build()
        val originalPasses = config.flatRegisteredPasses
        assertTrue(originalPasses.isNotEmpty(), "Default passes should be non-empty")

        val original = GraphExamples.getShortcutClass(config)
        val restored = deserializeFromJson(serializeToJson(original))
        val restoredPasses = restored.finalCtx.config.flatRegisteredPasses

        assertEquals(
            originalPasses.map { it.qualifiedName },
            restoredPasses.map { it.qualifiedName },
            "Registered pass classes must survive the round trip",
        )
    }

    /**
     * [TranslationResult.dirtyNodes] is an `IdentityHashMap<Node, MutableList<KClass<out
     * Pass<*>>>>`. This test verifies that node keys are resolved via [resolveNodeMap] and KClass
     * values via [KClassDeserializer], covering both paths.
     */
    @Test
    fun testRoundTripDirtyNodesKClassValues() {
        val original = GraphExamples.getShortcutClass(minimalConfig())
        val dirtyNode = original.allChildrenWithOverlays<Node>().first()
        original.markDirty(dirtyNode, SymbolResolver::class)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredNode =
            restored.allChildrenWithOverlays<Node>().first { node: Node ->
                node.name.toString() == dirtyNode.name.toString()
            }

        assertEquals(1, restored.dirtyNodes.size, "dirtyNodes must have exactly one key")
        assertTrue(restored.dirtyNodes.containsKey(restoredNode), "dirty node must be a key")
        val restoredPasses = restored.dirtyNodes[restoredNode]
        assertEquals(
            listOf<KClass<out Pass<*>>>(SymbolResolver::class),
            restoredPasses?.toList(),
            "KClass dirty-pass values must survive the round trip",
        )
    }

    /**
     * [Node.id] is a computed [Uuid] derived from [Node.hashCode] and the parent's id. It is
     * serialized as a JSON object (`READ_ONLY` access), but on deserialization it is recomputed
     * from the graph structure rather than read from the JSON. This test verifies that the
     * recomputed ids match the originals, confirming the graph structure is faithfully restored.
     */
    @Test
    fun testRoundTripPreservesNodeIds() {
        val original = GraphExamples.getShortcutClass(minimalConfig())
        val restored = deserializeFromJson(serializeToJson(original))

        val origIds = original.allChildrenWithOverlays<Node>().map { it.id.toString() }.toSet()
        val restIds = restored.allChildrenWithOverlays<Node>().map { it.id.toString() }.toSet()

        assertEquals(
            origIds,
            restIds,
            "Node Uuid ids must match after round trip (recomputed from structure)",
        )
    }

    /**
     * [Dataflow.functionSummary] and [Dataflow.derefDepth] are `open var` / `override var`
     * properties with non-final backing fields, so [applyEdgeProperties] can set them. This test
     * verifies they survive a round trip, including on a [ContextSensitiveDataflow] subclass.
     */
    @Test
    fun testRoundTripPreservesFunctionSummaryAndDerefDepth() {
        val original = GraphExamples.getShortcutClass(minimalConfig())
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        assertTrue(nodes.size >= 2, "need at least 2 nodes")
        val src = nodes[0]
        val dst = nodes[1]

        // Add a plain Dataflow edge with functionSummary and derefDepth set.
        src.nextDFGEdges.add(
            dst,
            init = { start, end ->
                Dataflow(start, end).apply {
                    functionSummary = true
                    derefDepth = PointerAccess.ADDRESS
                }
            },
        )

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredSrc = restoredNodes.first { it.name.toString() == src.name.toString() }

        val fsEdge = restoredSrc.nextDFGEdges.firstOrNull { it.functionSummary }
        assertNotNull(fsEdge, "functionSummary must survive the round trip")
        assertEquals(
            PointerAccess.ADDRESS,
            fsEdge.derefDepth,
            "derefDepth must survive the round trip",
        )
    }
}
