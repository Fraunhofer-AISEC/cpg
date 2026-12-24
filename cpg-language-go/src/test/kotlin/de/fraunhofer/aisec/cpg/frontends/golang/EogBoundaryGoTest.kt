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
package de.fraunhofer.aisec.cpg.frontends.golang

import de.fraunhofer.aisec.cpg.graph.AstNode
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildren
import de.fraunhofer.aisec.cpg.graph.declarations.Tuple
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests that [Node.startingPrevEOG] (renamed from `getStartingPrevEOG`) returns the correct node
 * collection for [Tuple] declarations produced by the Go frontend (multiple return values).
 *
 * Tuple.startingPrevEOG delegates to `initializer?.startingPrevEOG() ?: setOf()`.
 */
class EogBoundaryGoTest {

    private fun analyze(): List<AstNode> {
        val topLevel = Path.of("src", "test", "resources", "eog")
        val result =
            analyze(listOf(topLevel.resolve("EogEntryPoint.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        val tu = result.components.first().translationUnits.first()
        return SubgraphWalker.flattenAST(tu).filter { it.code != null }
    }

    private fun properAstChildren(node: AstNode): Set<Node> =
        node.allChildren<AstNode>().toMutableSet().apply { remove(node) }.toSet()

    @Test
    fun testTupleStartingPrevEOG() {
        val nodes = analyze()
        val tuples = nodes.filterIsInstance<Tuple>()
        assertTrue(tuples.isNotEmpty(), "Test file must contain Tuple declarations")
        for (tuple in tuples) {
            val starting = tuple.startingPrevEOG()
            // Tuple.startingPrevEOG: initializer?.startingPrevEOG() ?: setOf()
            val expected = tuple.initializer?.startingPrevEOG() ?: emptySet()
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "Tuple.startingPrevEOG must delegate to initializer?.startingPrevEOG()",
            )
            val children = properAstChildren(tuple)
            assertTrue(
                starting.none { it in children },
                "Tuple.startingPrevEOG must not return proper AST children",
            )
        }
    }
}
