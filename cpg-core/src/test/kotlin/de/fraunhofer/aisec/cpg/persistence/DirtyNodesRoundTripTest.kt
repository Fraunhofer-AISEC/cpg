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
package de.fraunhofer.aisec.cpg.persistence

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.test.GraphExamples
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DirtyNodesRoundTripTest {
    @Test
    fun testRoundTripDirtyNodes() {
        val original = GraphExamples.getShortcutClass()
        // Pick two nodes and mark them dirty for specific passes (directly, bypassing the
        // astParent-based translationResult lookup, to isolate (de)serialization).
        val nodes = original.allChildrenWithOverlays<Node>().take(2).toList()
        original.markDirty(nodes[0], SymbolResolver::class)
        original.markDirty(nodes[0], DFGPass::class)
        original.markDirty(nodes[1], SymbolResolver::class)

        val originalCount = original.dirtyNodes.size
        val originalPasses = original.dirtyNodes[nodes[0]]?.size ?: 0
        assertTrue(originalCount >= 2, "expected dirty entries; got $originalCount")
        assertEquals(2, originalPasses, "node0 should have 2 dirty passes")

        val restored = deserializeFromJson(serializeToJson(original))

        // The restored dirty map must reference the restored node instances.
        val restoredNodes = restored.allChildrenWithOverlays<Node>().toList()
        val restoredNode0 = restoredNodes.first { it.name.toString() == nodes[0].name.toString() }
        val restoredNode1 = restoredNodes.first { it.name.toString() == nodes[1].name.toString() }

        println(
            "dirtyNodes: original size=$originalCount, restored size=${restored.dirtyNodes.size}"
        )

        // The IdentityHashMap must contain the restored node instances as keys (identity match).
        assertTrue(
            restored.dirtyNodes.containsKey(restoredNode0),
            "restored node0 must be a dirty key",
        )
        assertTrue(
            restored.dirtyNodes.containsKey(restoredNode1),
            "restored node1 must be a dirty key",
        )
        val restoredPasses0 = restored.dirtyNodes[restoredNode0]
        println("node0 dirty passes: ${restoredPasses0?.map { it.simpleName }}")
        assertEquals(2, restoredPasses0?.size, "node0's dirty passes must round-trip")
        assertTrue(
            restoredPasses0?.contains(SymbolResolver::class) == true &&
                restoredPasses0.contains(DFGPass::class),
            "node0's dirty passes must include SymbolResolver and DFGPass",
        )
        val restoredPasses1 = restored.dirtyNodes[restoredNode1]
        assertEquals(1, restoredPasses1?.size, "node1's dirty passes must round-trip")
        assertTrue(
            restoredPasses1?.contains(SymbolResolver::class) == true,
            "node1's dirty passes must include SymbolResolver",
        )
    }
}
