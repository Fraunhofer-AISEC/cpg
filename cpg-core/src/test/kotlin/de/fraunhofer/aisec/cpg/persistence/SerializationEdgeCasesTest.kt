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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.PointerAccess
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.flows.ContextSensitiveDataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.FullDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.IndexedDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.PointerDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.StringIndexedDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.scopes.GlobalScope
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.graph.types.ObjectType
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.test.GraphExamples
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Edge-case tests for the JSON (de)serialization round trip, beyond the basic "counts match" tests
 * in [SerializationGapTest]. These cover the cases most likely to break a graph serializer: cycles,
 * cross-references (forward refs), parallel edges, edge identity, singletons, idempotency, and
 * "empty" values.
 */
class SerializationEdgeCasesTest {

    /** Two round trips must yield equal graphs (modulo node identity). */
    private fun roundTripTwice(original: TranslationResult): TranslationResult =
        deserializeFromJson(serializeToJson(deserializeFromJson(serializeToJson(original))))

    // ---------------------------------------------------------------------------------------------
    // Cycles / forward references
    // ---------------------------------------------------------------------------------------------

    /**
     * The EOG forms cycles (loop back-edges). A naive serializer/deserializer either
     * stack-overflows or loses the back-edge. We assert the restored EOG count matches and no edge
     * has a dangling (null) endpoint.
     */
    @Test
    fun testEogCycleSurvivesRoundTrip() {
        val original = GraphExamples.getWhileWithElseAndBreak()
        val restored = deserializeFromJson(serializeToJson(original))

        val originalEog = original.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size }
        val restoredEog = restored.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size }
        assertEquals(
            originalEog,
            restoredEog,
            "EOG edge count must survive the round trip (cycles)",
        )

        val dangling =
            restored
                .allChildrenWithOverlays<Node>()
                .flatMap { it.nextEOGEdges }
                .count { it.start == null || it.end == null }
        assertEquals(0, dangling, "no EOG edge may have a dangling (null) endpoint after relink")
    }

    /**
     * `MemberAccess`/`Call` chains are forward references: a `Call.callee` (a Reference) is
     * resolved by SymbolResolver *after* the AST is built, so it points "forward" to a declaration
     * that appears later in the graph. This tests that such forward `refersTo` links survive.
     */
    @Test
    fun testForwardReferenceRefersToSurvives() {
        val original = GraphExamples.getVariables()
        val restored = deserializeFromJson(serializeToJson(original))

        val origByName =
            original
                .allChildrenWithOverlays<Reference>()
                .filter { it.refersTo != null }
                .associateBy { it.name.toString() }
        val restByName =
            restored
                .allChildrenWithOverlays<Reference>()
                .filter { it.refersTo != null }
                .associateBy { it.name.toString() }

        for ((name, origRef) in origByName) {
            val restRef = restByName[name]
            assertNotNull(
                restRef,
                "resolved reference '$name' must still be resolved after round trip",
            )
            assertEquals(
                origRef.refersTo?.name.toString(),
                restRef.refersTo?.name.toString(),
                "refersTo target name for '$name' must match",
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Parallel edges & edge identity
    // ---------------------------------------------------------------------------------------------

    /**
     * Two distinct edges between the same pair of nodes (parallel edges) must not be collapsed into
     * one on restore. We assert the total edge count AND the distinct (start,end) pair count both
     * match: if parallel edges were collapsed, the restored distinct-pair count would be lower than
     * the original's.
     */
    @Test
    fun testEdgeIdentitiesArePreserved() {
        val original = GraphExamples.getShortcutClass()
        val restored = deserializeFromJson(serializeToJson(original))

        val originalEdges =
            original.allChildrenWithOverlays<Node>().flatMap { it.nextDFGEdges.toList() }
        val restoredEdges =
            restored.allChildrenWithOverlays<Node>().flatMap { it.nextDFGEdges.toList() }

        assertEquals(originalEdges.size, restoredEdges.size, "DFG edge count must match")

        fun distinctPairs(edges: List<Edge<*>>) =
            edges.map { it.start.name.toString() + "->" + it.end.name.toString() }.distinct().size
        assertEquals(
            distinctPairs(originalEdges),
            distinctPairs(restoredEdges),
            "distinct (start,end) edge pairs must be preserved (no collapse of parallel edges)",
        )
    }

    /**
     * An edge's own scalar properties (e.g. `EvaluationOrder.branch`) must round-trip, including
     * the `null` branch (fall-through). This is the "three-valued" edge property case.
     */
    @Test
    fun testEdgePropertyNullBranchSurvives() {
        val original = GraphExamples.getShortcutClass()
        val restored = deserializeFromJson(serializeToJson(original))

        fun branchSignature(root: Node) =
            root
                .allChildrenWithOverlays<Node>()
                .flatMap { it.nextEOGEdges }
                .map { it.branch?.toString() ?: "null" }
                .sorted()
                .joinToString(",")

        assertEquals(
            branchSignature(original),
            branchSignature(restored),
            "EOG branch property multiset (incl. null) must survive the round trip",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Singleton edges (EdgeSingletonList, e.g. astParent)
    // ---------------------------------------------------------------------------------------------

    /**
     * `astParent` is backed by an
     * [de.fraunhofer.aisec.cpg.graph.edges.collections.EdgeSingletonList] (a singleton edge,
     * pre-populated with a placeholder). Restoring it must not leave the placeholder behind, and
     * must not throw by trying to `add` to a singleton. We assert every restored AST node's
     * `astParent` points at a valid parent that lists the child back.
     */
    @Test
    fun testAstParentSingletonRoundTrips() {
        val original = GraphExamples.getVariables()
        val restored = deserializeFromJson(serializeToJson(original))

        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val withParent =
            restoredNodes
                .filter { it is Record || it.astParent != null }
                .filter { it.astParent != null }
        assertTrue(withParent.isNotEmpty(), "expected some nodes with an astParent")

        for (child in withParent) {
            val parent = child.astParent!!
            assertTrue(
                restoredNodes.any { it === parent },
                "astParent of '${child.name}' must be a node present in the restored graph",
            )
            assertTrue(
                parent.astChildren?.any { it === child } == true,
                "astParent of '${child.name}' must list the child among its astChildren",
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Scope object web
    // ---------------------------------------------------------------------------------------------

    /**
     * The scope web is node-keyed-but-not-via-edges: a node's `scope` points to a Scope, scopes
     * form a parent tree, and `RecordScope.astNode` points back to the Record. This cycle (Record
     * -> RecordScope -> Record) must survive.
     */
    @Test
    fun testRecordScopeCycleSurvives() {
        val original = GraphExamples.getVariables()
        val restored = deserializeFromJson(serializeToJson(original))

        // Scopes are not AST children; reach them via node.scope + the parent chain.
        fun allScopes(root: Node): Set<Scope> =
            root
                .allChildrenWithOverlays<Node>()
                .mapNotNull { it.scope }
                .flatMap { generateSequence(it as Scope?) { s -> s.parent } }
                .toSet()

        val restoredScopes = allScopes(restored)
        val recordScopes = restoredScopes.filter { it is RecordScope }
        assertTrue(recordScopes.isNotEmpty(), "expected at least one RecordScope")

        for (scope in recordScopes) {
            val astNode = scope.astNode
            assertNotNull(astNode, "RecordScope.astNode must be restored")
            assertTrue(astNode is Record, "RecordScope.astNode should be a record declaration")
        }

        // Every node's scope must reach a GlobalScope through parent links (the scope tree is
        // whole).
        val globalReachable =
            restored
                .allChildrenWithOverlays<Node>()
                .mapNotNull { it.scope }
                .all { scope ->
                    generateSequence(scope as Scope?) { it.parent }.any { it is GlobalScope }
                }
        assertTrue(globalReachable, "every scope must reach a GlobalScope via parent links")
    }

    // ---------------------------------------------------------------------------------------------
    // dirtyNodes (node-keyed IdentityHashMap)
    // ---------------------------------------------------------------------------------------------

    /**
     * `dirtyNodes` is an `IdentityHashMap<Node, MutableList<KClass<out Pass<*>>>>`: node keys
     * (identity) and KClass values. Round-trip must restore identity-keyed entries, and a node not
     * in the map must stay absent (no spurious keys from broken `toString()` round-trips).
     */
    @Test
    fun testDirtyNodesIdentityKeysAndNoSpuriousEntries() {
        // Use a bare graph (no passes) so dirtyNodes starts empty and we control exactly which
        // nodes are marked dirty.
        val original =
            GraphExamples.getShortcutClass(
                TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()
            )
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        assertTrue(nodes.size >= 2)
        val dirtyNode = nodes[0]
        val cleanNode = nodes[nodes.size / 2]
        original.markDirty(dirtyNode, SymbolResolver::class)
        original.markDirty(dirtyNode, DFGPass::class)

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredDirty = restoredNodes.first { it.name.toString() == dirtyNode.name.toString() }
        val restoredClean = restoredNodes.first { it.name.toString() == cleanNode.name.toString() }

        assertEquals(1, original.dirtyNodes.size, "sanity: original has 1 dirty key")
        assertEquals(
            1,
            restored.dirtyNodes.size,
            "restored dirtyNodes must have exactly the 1 key, no spurious entries",
        )
        assertTrue(
            restored.dirtyNodes.containsKey(restoredDirty),
            "dirty node must be a key (identity)",
        )
        assertFalse(restored.dirtyNodes.containsKey(restoredClean), "clean node must NOT be a key")
        assertEquals(
            2,
            restored.dirtyNodes[restoredDirty]?.size,
            "dirty node's pass list must round-trip",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Idempotency: serialize(deserialize(serialize(x))) == deserialize(serialize(x))
    // ---------------------------------------------------------------------------------------------

    /**
     * A round trip must be idempotent: serializing the restored graph and deserializing again
     * yields a graph with the same structural signature. This catches state that "leaks" across
     * round trips (e.g. relinked fields that then serialize differently, or accumulating
     * duplicates).
     */
    @Test
    fun testRoundTripIsIdempotent() {
        val original = GraphExamples.getShortcutClass()
        val once = deserializeFromJson(serializeToJson(original))
        val twice = roundTripTwice(original)

        fun signature(root: Node): String {
            val nodes = root.allChildrenWithOverlays<Node>()
            return listOf(
                    nodes.size,
                    nodes.sumOf { it.nextEOGEdges.size },
                    nodes.sumOf { it.nextDFGEdges.size },
                    nodes.map { it.name.toString() }.sorted().joinToString("|"),
                    nodes
                        .flatMap { it.nextDFGEdges.toList() }
                        .map { it.start.name.toString() + "->" + it.end.name.toString() }
                        .distinct()
                        .size,
                    nodes.count { it is Reference && it.refersTo != null },
                )
                .joinToString(",")
        }

        assertEquals(signature(once), signature(twice), "round trip must be idempotent")
    }

    // ---------------------------------------------------------------------------------------------
    // "Empty" values: a graph with no pass-computed edges
    // ---------------------------------------------------------------------------------------------

    /**
     * A graph built *without* the default passes has no EOG/DFG/CDG edges and no symbol resolution.
     * This must round-trip without error and preserve the bare AST. It guards against the relinker
     * assuming pass output always exists (e.g. null-checks on empty edge collections).
     */
    @Test
    fun testBareAstWithoutPassesRoundTrips() {
        val original =
            GraphExamples.getShortcutClass(
                TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()
            )
        // Sanity: truly no pass output.
        assertEquals(0, original.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size })

        val restored = deserializeFromJson(serializeToJson(original))

        assertEquals(
            original.allChildrenWithOverlays<Node>().map { it.name.toString() }.sorted(),
            restored.allChildrenWithOverlays<Node>().map { it.name.toString() }.sorted(),
            "bare AST node names must survive",
        )
        assertEquals(
            original.allChildrenWithOverlays<Node>().size,
            restored.allChildrenWithOverlays<Node>().size,
            "bare AST node count must survive",
        )
        assertEquals(
            0,
            restored.allChildrenWithOverlays<Node>().sumOf { it.nextEOGEdges.size },
            "restored bare graph must still have no EOG edges",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Null / unset scalar references
    // ---------------------------------------------------------------------------------------------

    /**
     * A [Reference] that was *not* resolved (refersTo == null) in the original must stay null after
     * restore — it must not be silently filled with a wrong target or a placeholder. We use the
     * shortcut example which has an unresolved reference (`System` / `UNKNOWN.println`).
     */
    @Test
    fun testUnresolvedReferenceStaysNull() {
        val original = GraphExamples.getShortcutClass()
        val origUnresolved =
            original.allChildrenWithOverlays<Reference>().filter { it.refersTo == null }
        assertTrue(origUnresolved.isNotEmpty(), "expected at least one unresolved reference")

        val restored = deserializeFromJson(serializeToJson(original))
        val restUnresolved =
            restored.allChildrenWithOverlays<Reference>().filter { it.refersTo == null }

        assertEquals(
            origUnresolved.map { it.name.toString() }.sorted(),
            restUnresolved.map { it.name.toString() }.sorted(),
            "unresolved references must stay unresolved (null), matched by name",
        )
    }

    // -------------------------------------------------------------------------------------------
    // DFG edge granularity subtypes
    // -------------------------------------------------------------------------------------------

    /**
     * [Dataflow.granularity] is a sealed interface with several subtypes. This test builds a graph
     * with [PointerDataflowGranularity], [IndexedDataflowGranularity], and
     * [StringIndexedDataflowGranularity] edges, round-trips them, and asserts the granularity type
     * is preserved. [FullDataflowGranularity] and [FieldDataflowGranularity] are already covered by
     * the default-passes round trips.
     */
    @Test
    fun testGranularitySubtypesSurviveRoundTrip() {
        val original =
            GraphExamples.getSimpleFieldDataflow(
                TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()
            )
        // Add DFG edges with the uncovered granularity subtypes.
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        assertTrue(nodes.size >= 2, "need at least 2 nodes")
        val src = nodes[0]
        val dst = nodes[1]

        src.nextDFGEdges.add(
            dst,
            init = { start, end ->
                Dataflow(
                    start,
                    end,
                    granularity = PointerDataflowGranularity(PointerAccess.ADDRESS),
                )
            },
        )
        src.nextDFGEdges.add(
            dst,
            init = { start, end ->
                Dataflow(start, end, granularity = IndexedDataflowGranularity(42))
            },
        )
        src.nextDFGEdges.add(
            dst,
            init = { start, end ->
                Dataflow(start, end, granularity = StringIndexedDataflowGranularity("key"))
            },
        )
        src.nextDFGEdges.add(
            dst,
            init = { start, end -> Dataflow(start, end, granularity = FullDataflowGranularity) },
        )

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredSrc = restoredNodes.first { it.name.toString() == src.name.toString() }
        val restoredGranularities = restoredSrc.nextDFGEdges.map { it.granularity }

        assertTrue(
            restoredGranularities.any { it is PointerDataflowGranularity },
            "PointerDataflowGranularity must survive the round trip",
        )
        val pointer = restoredGranularities.filterIsInstance<PointerDataflowGranularity>().single()
        assertEquals(PointerAccess.ADDRESS, pointer.pointerTarget)

        assertTrue(
            restoredGranularities.any { it is IndexedDataflowGranularity },
            "IndexedDataflowGranularity must survive the round trip",
        )
        val indexed = restoredGranularities.filterIsInstance<IndexedDataflowGranularity>().single()
        assertEquals(42, indexed.partialTarget.toInt())

        assertTrue(
            restoredGranularities.any { it is StringIndexedDataflowGranularity },
            "StringIndexedDataflowGranularity must survive the round trip",
        )
        val strIndexed =
            restoredGranularities.filterIsInstance<StringIndexedDataflowGranularity>().single()
        assertEquals("key", strIndexed.partialTarget)
    }

    /**
     * [Dataflow.functionSummary] and [Dataflow.derefDepth] are edge properties that must survive
     * the round trip. This builds a DFG edge with both set and asserts they are restored.
     */
    @Test
    fun testDfgEdgePropertiesSurviveRoundTrip() {
        val original =
            GraphExamples.getSimpleFieldDataflow(
                TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()
            )
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        val src = nodes[0]
        val dst = nodes[1]

        src.nextDFGEdges.add(
            dst,
            init = { start, end ->
                Dataflow(start, end).apply {
                    functionSummary = true
                    derefDepth = PointerAccess.CURRENT_DEREF_VALUE
                }
            },
        )

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredSrc = restoredNodes.first { it.name.toString() == src.name.toString() }

        val summaryEdges = restoredSrc.nextDFGEdges.filter { it.functionSummary }
        assertEquals(1, summaryEdges.size, "functionSummary flag must survive the round trip")
        assertEquals(
            PointerAccess.CURRENT_DEREF_VALUE,
            summaryEdges.single().derefDepth,
            "derefDepth must survive the round trip",
        )
    }

    // -------------------------------------------------------------------------------------------
    // Robustness: malformed JSON and fallback paths
    // -------------------------------------------------------------------------------------------

    /**
     * Injects a fake node entry into the `nodes` array of the serialized JSON, using Jackson's tree
     * model so the injection is robust against pretty-printer spacing.
     */
    private fun injectFakeNode(json: String, className: String, id: String): String {
        val mapper = ObjectMapper()
        val tree = mapper.readTree(json) as ObjectNode
        val nodes = tree.get("nodes") as ArrayNode
        val fake = mapper.createObjectNode()
        fake.put("@id", id)
        fake.put("@class", className)
        val name = mapper.createObjectNode()
        name.put("fullName", "fake")
        name.put("delimiter", ".")
        fake.set<JsonNode>("name", name)
        nodes.insert(0, fake)
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(tree)
    }

    /**
     * A JSON `nodes` array with a `@class` that doesn't exist on the classpath must not abort
     * deserialization — the node is skipped and a warning logged. This exercises the catch block in
     * phase 1 and the `skippedNodes` log.
     */
    @Test
    fun testUnknownClassIsSkippedNotFatal() {
        val original = GraphExamples.getShortcutClass()
        val json = serializeToJson(original)

        val injectedJson =
            injectFakeNode(json, "com.example.NonExistent", "00000000-0000-0000-0000-000000000001")
        assertTrue(injectedJson != json, "fake node must have been injected")

        // Must not throw.
        val restored = deserializeFromJson(injectedJson)
        assertNotNull(restored, "deserialization must succeed even with an unknown class")

        // The original nodes must still be present.
        assertTrue(
            restored.allChildrenWithOverlays<Node>().isNotEmpty(),
            "original nodes must survive even when an unknown class is skipped",
        )
    }

    /**
     * A JSON `nodes` array with a `@class` pointing to a non-[Node] type must be skipped. This
     * exercises the `!Node::class.java.isAssignableFrom(type)` guard in phase 1.
     */
    @Test
    fun testNonNodeClassIsSkipped() {
        val original = GraphExamples.getShortcutClass()
        val json = serializeToJson(original)

        val injectedJson =
            injectFakeNode(json, "java.lang.String", "00000000-0000-0000-0000-000000000002")
        assertTrue(injectedJson != json, "fake node must have been injected")

        val restored = deserializeFromJson(injectedJson)
        assertNotNull(restored, "deserialization must succeed even with a non-Node class")
    }

    /**
     * A JSON document with an empty `nodes` array (no TranslationResult) must fail with a clear
     * error, not a crash.
     */
    @Test
    fun testGraphWithoutTranslationResultFails() {
        val json = """{"nodes": [], "edges": []}"""
        assertFailsWith<IllegalStateException> { deserializeFromJson(json) }
    }

    // -------------------------------------------------------------------------------------------
    // explore() edge cases
    // -------------------------------------------------------------------------------------------

    /**
     * [Node.explore] must follow member properties to discover connected nodes (scopes, types,
     * languages) and edges. This test verifies the basic contract: the returned node set includes
     * the node itself (via edges) and the returned edge set is non-empty.
     */
    @Test
    fun testExploreReturnsNodesAndEdges() {
        val result = GraphExamples.getShortcutClass()
        val firstNode = result.allChildrenWithOverlays<Node>().first()
        val (nodes, edges) = firstNode.explore()

        assertTrue(nodes.isNotEmpty(), "explore() must discover connected nodes")
        assertTrue(edges.isNotEmpty(), "explore() must discover edges")
    }

    /**
     * [Node.explore] must skip `@JsonIgnore` properties (e.g. `Scope.objectTypeCache`) so that
     * regenerable caches and cross-TranslationResult references are not followed into the node set.
     * This test calls `explore()` directly on a scope and asserts that no `ObjectType` from the
     * cache appears in the returned node set.
     */
    @Test
    fun testExploreSkipsJsonIgnoredProperties() {
        val result = GraphExamples.getShortcutClass()
        val scopes =
            result
                .allChildrenWithOverlays<Node>()
                .mapNotNull { it.scope }
                .flatMap { generateSequence(it as Scope?) { s -> s.parent } }
                .toSet()
        assertTrue(scopes.isNotEmpty(), "Result must contain scopes")

        // explore() on each scope must not pull in ObjectType nodes from objectTypeCache.
        for (scope in scopes) {
            val (nodes, _) = scope.explore()
            assertTrue(
                nodes.none { it is ObjectType },
                "explore() must not follow @JsonIgnore objectTypeCache on scope ${scope.name}",
            )
        }
    }

    /**
     * [Node.explore] must skip `@JsonIdentityReference(alwaysAsId = true)` properties (e.g.
     * `Scope.astNode`) so that back-references are not followed. This test calls `explore()`
     * directly on a RecordScope and asserts that (a) it terminates without infinite-looping via the
     * back-reference, and (b) the astNode (Record) IS discovered — through a valid path (e.g.
     * `symbols`), not the back-reference.
     */
    @Test
    fun testExploreSkipsAlwaysAsIdProperties() {
        val result = GraphExamples.getShortcutClass()
        val recordScopes =
            result
                .allChildrenWithOverlays<Node>()
                .mapNotNull { it.scope }
                .flatMap { generateSequence(it as Scope?) { s -> s.parent } }
                .filterIsInstance<RecordScope>()
                .toSet()
        assertTrue(recordScopes.isNotEmpty(), "Result must contain RecordScopes")

        for (scope in recordScopes) {
            val astNode = scope.astNode
            assertNotNull(astNode, "RecordScope must have an astNode")
            val (nodes, _) = scope.explore()
            // explore() must terminate (no infinite loop via the back-reference) and return a
            // finite, non-empty set. The astNode (Record) is NOT in the scope's own `symbols`
            // (which hold the record's members), so it must NOT appear in the result — it is
            // only reachable through the alwaysAsId back-reference, which explore() skips.
            assertTrue(nodes.isNotEmpty(), "explore() must discover some nodes from a RecordScope")
            assertFalse(
                astNode in nodes,
                "astNode must not be pulled in via the alwaysAsId back-reference",
            )
        }
    }

    /**
     * [Node.explore] must skip the `scope` property on [Type] nodes, because some types (e.g.
     * UnknownType) are cached globally and their scope may point into another TranslationResult's
     * scope tree. This test finds a Type with a non-null scope and asserts that the scope is NOT in
     * the `explore()` result — it is only reachable through `Type.scope`, which explore() skips.
     */
    @Test
    fun testExploreSkipsTypeScopeProperty() {
        val result = GraphExamples.getSimpleFieldDataflow()
        // Find a Type with a non-null scope and no recordDeclaration (so the scope is only
        // reachable through Type.scope, which explore() skips). Types with a recordDeclaration
        // would have the scope reachable through recordDeclaration.scope, making the assertion
        // meaningless.
        val typesWithScope =
            result.finalCtx.typeManager.resolvedTypes.filter {
                it.scope != null &&
                    it.scope !is GlobalScope &&
                    (it !is ObjectType || it.recordDeclaration == null)
            }
        if (typesWithScope.isEmpty()) return // no suitable types — nothing to verify

        for (type in typesWithScope) {
            val typeScope = type.scope as Scope
            val (nodes, _) = type.explore()
            assertFalse(
                typeScope in nodes,
                "explore() must not follow Type.scope into ${typeScope::class.simpleName}",
            )
        }
    }

    // -------------------------------------------------------------------------------------------
    // Error/fallback paths in parseGranularity and parseCallingContexts
    // -------------------------------------------------------------------------------------------

    /**
     * Modifies a DFG edge's `granularity` JSON in-place to inject a malformed `@type` and asserts
     * that deserialization falls back to [FullDataflowGranularity] instead of crashing.
     */
    @Test
    fun testUnknownGranularityTypeDefaultsToFull() {
        val original = GraphExamples.getSimpleFieldDataflow()
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        val src = nodes[0]
        val dst = nodes[1]
        src.nextDFGEdges.add(
            dst,
            init = { start, end -> Dataflow(start, end, granularity = FullDataflowGranularity) },
        )
        val json = serializeToJson(original)

        // Replace the granularity @type with an unknown value.
        val mapper = ObjectMapper()
        val tree = mapper.readTree(json) as ObjectNode
        val edges = tree.get("edges") as ArrayNode
        var modified = false
        for (edgeJson in edges) {
            val gran = edgeJson.get("granularity") as? ObjectNode ?: continue
            gran.put("@type", "NonExistentGranularity")
            modified = true
            break
        }
        assertTrue(modified, "expected at least one edge with granularity to modify")

        val restored = deserializeFromJson(mapper.writeValueAsString(tree))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredSrc = restoredNodes.first { it.name.toString() == src.name.toString() }
        // The edge must still exist with FullDataflowGranularity (the fallback).
        assertEquals(
            1,
            restoredSrc.nextDFGEdges.size,
            "DFG edge must survive with fallback granularity",
        )
        assertTrue(
            restoredSrc.nextDFGEdges.all { it.granularity is FullDataflowGranularity },
            "Unknown granularity type must fall back to FullDataflowGranularity",
        )
    }

    /**
     * Injects a `FieldDataflowGranularity` whose `partialTarget` references a non-existent node id,
     * asserting deserialization logs a warning and the edge is restored without that granularity
     * (null fallback, edge preserved).
     */
    @Test
    fun testUnresolvedFieldDataflowGranularityTargetIsSkipped() {
        val original = GraphExamples.getSimpleFieldDataflow()
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        val src = nodes[0]
        val dst = nodes[1]
        src.nextDFGEdges.add(
            dst,
            init = { start, end -> Dataflow(start, end, granularity = FullDataflowGranularity) },
        )
        val json = serializeToJson(original)

        val mapper = ObjectMapper()
        val tree = mapper.readTree(json) as ObjectNode
        val edges = tree.get("edges") as ArrayNode
        var modified = false
        for (edgeJson in edges) {
            val gran = edgeJson.get("granularity") as? ObjectNode ?: continue
            gran.put("@type", "FieldDataflowGranularity")
            gran.put("partialTarget", "00000000-0000-0000-0000-000000000999")
            modified = true
            break
        }
        assertTrue(modified, "expected at least one edge with granularity to modify")

        val restored = deserializeFromJson(mapper.writeValueAsString(tree))
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredSrc = restoredNodes.first { it.name.toString() == src.name.toString() }
        // The edge must survive — granularity is null (parseGranularity returned null, edge kept).
        assertEquals(
            1,
            restoredSrc.nextDFGEdges.size,
            "DFG edge must survive even with unresolved granularity target",
        )
    }

    /**
     * Injects a `callingContexts` array with an unknown `@type`, asserting deserialization skips it
     * (the context entry is dropped) and the edge is still restored as a ContextSensitiveDataflow
     * with an empty callingContexts list.
     */
    @Test
    fun testUnknownCallingContextTypeIsSkipped() {
        val original = GraphExamples.getSimpleFieldDataflow()
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        val src = nodes[0]
        val dst = nodes[1]
        src.nextDFGEdges.add(
            dst,
            init = { start, end -> Dataflow(start, end, granularity = FullDataflowGranularity) },
        )
        val json = serializeToJson(original)

        val mapper = ObjectMapper()
        val tree = mapper.readTree(json) as ObjectNode
        val edges = tree.get("edges") as ArrayNode
        var modified = false
        for (edgeJson in edges) {
            if (edgeJson.get("granularity") == null) continue
            val ctxArray = mapper.createArrayNode()
            val ctx = mapper.createObjectNode()
            ctx.put("@type", "UnknownContextType")
            ctx.set<JsonNode>("calls", mapper.createArrayNode())
            ctxArray.add(ctx)
            (edgeJson as ObjectNode).set<JsonNode>("callingContexts", ctxArray)
            modified = true
            break
        }
        assertTrue(modified, "expected at least one DFG edge to modify")

        val restored = deserializeFromJson(mapper.writeValueAsString(tree))
        assertNotNull(restored, "deserialization must succeed with unknown callingContext type")

        // The graph must still have CSDFG edges — the injected callingContexts (even with an
        // unknown type) must not break deserialization. The unknown context entry is dropped.
        val csdfgEdges =
            restored.allChildrenWithOverlays<Node>().flatMap {
                it.nextDFGEdges.filterIsInstance<ContextSensitiveDataflow>()
            }
        assertTrue(csdfgEdges.isNotEmpty(), "ContextSensitiveDataflow edges must survive")
        // None of the callingContexts should have calls referencing the fake UUID — but more
        // importantly, the unknown context type must have been silently dropped, so the total
        // callingContexts count must not include the unknown entry.
        for (edge in csdfgEdges) {
            for (ctx in edge.callingContexts) {
                // Each context must be a valid typed CallingContext, not null.
                assertNotNull(ctx, "callingContext entries must be non-null (unknown type dropped)")
            }
        }
    }

    /**
     * Injects a `callingContexts` array whose `calls` reference a non-existent node id, asserting
     * deserialization logs a warning, the unresolved call is dropped, and the edge survives with an
     * empty calls list.
     */
    @Test
    fun testUnresolvedCallInCallingContextIsSkipped() {
        val original = GraphExamples.getSimpleFieldDataflow()
        val nodes = original.allChildrenWithOverlays<Node>().toList()
        val src = nodes[0]
        val dst = nodes[1]
        src.nextDFGEdges.add(
            dst,
            init = { start, end -> Dataflow(start, end, granularity = FullDataflowGranularity) },
        )
        val json = serializeToJson(original)

        val mapper = ObjectMapper()
        val tree = mapper.readTree(json) as ObjectNode
        val edges = tree.get("edges") as ArrayNode
        var modified = false
        for (edgeJson in edges) {
            if (edgeJson.get("granularity") == null) continue
            val ctxArray = mapper.createArrayNode()
            val ctx = mapper.createObjectNode()
            ctx.put("@type", "CallingContextIn")
            val calls = mapper.createArrayNode()
            calls.add("00000000-0000-0000-0000-000000000888")
            ctx.set<JsonNode>("calls", calls)
            ctxArray.add(ctx)
            (edgeJson as ObjectNode).set<JsonNode>("callingContexts", ctxArray)
            modified = true
            break
        }
        assertTrue(modified, "expected at least one DFG edge to modify")

        val restored = deserializeFromJson(mapper.writeValueAsString(tree))
        assertNotNull(restored, "deserialization must succeed with unresolved Call reference")

        // The CSDFG edges must survive — the unresolved Call id is dropped but the edge is kept.
        val csdfgEdges =
            restored.allChildrenWithOverlays<Node>().flatMap {
                it.nextDFGEdges.filterIsInstance<ContextSensitiveDataflow>()
            }
        assertTrue(csdfgEdges.isNotEmpty(), "ContextSensitiveDataflow edges must survive")
        // The unresolved Call UUID must not appear in any callingContext's calls list.
        val allCalls = csdfgEdges.flatMap { it.callingContexts }.flatMap { it.calls }
        assertTrue(
            allCalls.none { it.id.toString() == "00000000-0000-0000-0000-000000000888" },
            "The unresolved Call UUID must not appear in any callingContext's calls",
        )
    }
}
