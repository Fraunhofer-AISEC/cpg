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

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.test.GraphExamples
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Demonstration test for the JSON (de)serialization round trip. Runs the default passes, so the
 * graph actually contains pass-computed state (symbol resolution via [Reference.refersTo], DFG
 * edges, ...). Shows which parts of that state survive the round trip and which are silently lost.
 *
 * Results (observed):
 * - node names / nodes: preserved
 * - DFG edges (EdgeCollection): preserved (60 -> 60)
 * - Reference.refersTo (plain node ref, SymbolResolver output): LOST (27 -> 0)
 *
 * The gap: `refersTo` is a plain node-typed property (not an EdgeCollection). It is emitted as a
 * bare @id reference on the write path, filtered out in phase 1 on the read path (see
 * SettableBeanProperty.referencesNodes), but phase 2 only re-linked EdgeCollection fields plus the
 * scope "object web" — plain node references such as `refersTo` were never re-linked.
 *
 * After fix B (relinkNodeReferences), both the scalar `refersTo` and the collection `candidates`
 * round-trip.
 */
class SerializationGapDemoTest {

    @Test
    fun testRoundTripPreservesPassComputedState() {
        val original = GraphExamples.getShortcutClass()
        val originalRefs = original.allChildrenWithOverlays<Reference>()
        val originalResolved = originalRefs.count { it.refersTo != null }
        val originalCandidates = originalRefs.count { it.candidates.isNotEmpty() }
        assertTrue(originalResolved > 0, "expected some resolved references in the original graph")

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredRefs = restored.allChildrenWithOverlays<Reference>()
        val restoredResolved = restoredRefs.count { it.refersTo != null }
        val restoredCandidates = restoredRefs.count { it.candidates.isNotEmpty() }

        // Structural round trip still works (node names survive).
        assertEquals(
            original.allChildrenWithOverlays<Node>().map { it.name.toString() }.sorted(),
            restored.allChildrenWithOverlays<Node>().map { it.name.toString() }.sorted(),
            "node names should survive the round trip",
        )

        println(
            "refersTo: original resolved=$originalResolved, restored resolved=$restoredResolved"
        )
        println("candidates: original=$originalCandidates, restored=$restoredCandidates")
        assertEquals(
            originalResolved,
            restoredResolved,
            "Reference.refersTo (SymbolResolver output) should survive the round trip",
        )
        assertEquals(
            originalCandidates,
            restoredCandidates,
            "Reference.candidates (call resolution) should survive the round trip",
        )
    }

    @Test
    fun testRoundTripDfgEdges() {
        val original = GraphExamples.getShortcutClass()
        val originalDfg = original.allChildrenWithOverlays<Node>().sumOf { it.nextDFGEdges.size }

        val restored = deserializeFromJson(serializeToJson(original))
        val restoredDfg = restored.allChildrenWithOverlays<Node>().sumOf { it.nextDFGEdges.size }

        println("DFG edges: original=$originalDfg, restored=$restoredDfg")
        // This PASSES: EdgeCollection fields are re-linked in phase 2.
        assertEquals(originalDfg, restoredDfg, "DFG edges should survive the round trip")
    }

    @Test
    fun testRoundTripAdditionalNodes() {
        val original = GraphExamples.getShortcutClass()
        // `additionalNodes` are free-floating nodes not reachable from the AST. Take an existing
        // node and park it in `additionalNodes` so we can verify the field (and the node it
        // references) survives the round trip.
        val extra = original.allChildrenWithOverlays<Node>().first()
        original.additionalNodes.add(extra)

        val restored = deserializeFromJson(serializeToJson(original))

        println(
            "additionalNodes: original=${original.additionalNodes.size}, restored=${restored.additionalNodes.size}"
        )
        assertTrue(
            restored.additionalNodes.any { it.name.toString() == extra.name.toString() },
            "additionalNodes should survive the round trip",
        )
    }
}
