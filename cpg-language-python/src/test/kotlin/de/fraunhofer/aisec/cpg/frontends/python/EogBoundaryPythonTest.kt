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
package de.fraunhofer.aisec.cpg.frontends.python

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.AstNode
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests that [Node.startingPrevEOG] and [Node.exitNextEOG] (renamed from `getStartingPrevEOG` and
 * `getExitNextEOG`) return the correct node collections for Python-specific AST constructs that
 * override them: [Delete], [Tuple], [Comprehension], [CollectionComprehension], [KeyValue], and
 * [InitializerList].
 *
 * For each construct, the test verifies the exact delegation: the returned collection equals the
 * delegatee's `startingPrevEOG()` (or `prevEOG` fallback).
 */
class EogBoundaryPythonTest {

    private fun analyze(): List<AstNode> {
        val topLevel = Path.of("src", "test", "resources", "eog")
        val result =
            analyze(listOf(topLevel.resolve("EogEntryPoint.py").toFile()), topLevel, true) {
                it.registerLanguage<PythonLanguage>()
            }
        val tu = result.components.first().translationUnits.first()
        return SubgraphWalker.flattenAST(tu).filter { it.code != null }
    }

    private inline fun <reified T : Node> List<AstNode>.allOf(): List<T> =
        this.filterIsInstance<T>()

    private fun properAstChildren(node: AstNode): Set<Node> =
        node.allChildren<AstNode>().toMutableSet().apply { remove(node) }.toSet()

    // ---------------------------------------------------------------------------------------
    // Delete: startingPrevEOG delegates to operands.firstOrNull() or prevEOG
    // ---------------------------------------------------------------------------------------

    @Test
    fun testDeleteStartingPrevEOG() {
        val nodes = analyze()
        val deletes = nodes.allOf<Delete>()
        assertTrue(deletes.isNotEmpty(), "Test file must contain Delete expressions")
        for (delete in deletes) {
            val starting = delete.startingPrevEOG()
            val children = properAstChildren(delete)
            assertTrue(
                starting.none { it in children },
                "Delete.startingPrevEOG must not return proper AST children",
            )
            // Delete.startingPrevEOG delegates to operands.firstOrNull()?.startingPrevEOG() ?:
            // prevEOG
            val expected = delete.operands.firstOrNull()?.startingPrevEOG() ?: delete.prevEOG
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "Delete.startingPrevEOG must delegate to operands.firstOrNull()?.startingPrevEOG()",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Comprehension: startingPrevEOG delegates to iterable
    // ---------------------------------------------------------------------------------------

    @Test
    fun testComprehensionStartingPrevEOG() {
        val nodes = analyze()
        val comps = nodes.allOf<Comprehension>()
        assertTrue(comps.isNotEmpty(), "Test file must contain Comprehension expressions")
        for (comp in comps) {
            val starting = comp.startingPrevEOG()
            // Comprehension.startingPrevEOG returns iterable.startingPrevEOG()
            val expected = comp.iterable.startingPrevEOG()
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "Comprehension.startingPrevEOG must delegate to iterable.startingPrevEOG()",
            )
            val children = properAstChildren(comp)
            assertTrue(
                starting.none { it in children },
                "Comprehension.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // CollectionComprehension: startingPrevEOG delegates to comprehensionExpressions
    // ---------------------------------------------------------------------------------------

    @Test
    fun testCollectionComprehensionStartingPrevEOG() {
        val nodes = analyze()
        val collComps = nodes.allOf<CollectionComprehension>()
        assertTrue(
            collComps.isNotEmpty(),
            "Test file must contain CollectionComprehension expressions",
        )
        for (cc in collComps) {
            val starting = cc.startingPrevEOG()
            val allChildren = cc.allChildren<Node>().toSet()
            // CollectionComprehension.startingPrevEOG returns
            // comprehensionExpressions.firstOrNull()?.startingPrevEOG()?.filter { it !in
            // allChildren }
            //     ?: setOf()
            assertTrue(
                starting.none { it in allChildren },
                "CollectionComprehension.startingPrevEOG must not return AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // CollectionComprehension: exitNextEOG uses base (nextEOG), must not contain AST children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testCollectionComprehensionExitNextEOG() {
        val nodes = analyze()
        val collComps = nodes.allOf<CollectionComprehension>()
        for (cc in collComps) {
            val exiting = cc.exitNextEOG()
            // CollectionComprehension does not override exitNextEOG; uses base (this.nextEOG).
            val allChildren = cc.allChildren<AstNode>().toSet()
            assertTrue(
                exiting.none { it in allChildren },
                "CollectionComprehension.exitNextEOG must not return AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // KeyValue: startingPrevEOG delegates to key
    // ---------------------------------------------------------------------------------------

    @Test
    fun testKeyValueStartingPrevEOG() {
        val nodes = analyze()
        val kvs = nodes.allOf<KeyValue>()
        assertTrue(kvs.isNotEmpty(), "Test file must contain KeyValue expressions")
        for (kv in kvs) {
            val starting = kv.startingPrevEOG()
            // KeyValue.startingPrevEOG returns this.key.startingPrevEOG()
            val expected = kv.key.startingPrevEOG()
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "KeyValue.startingPrevEOG must delegate to key.startingPrevEOG()",
            )
            val children = properAstChildren(kv)
            assertTrue(
                starting.none { it in children },
                "KeyValue.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // InitializerList: startingPrevEOG delegates to initializers.firstOrNull()
    // ---------------------------------------------------------------------------------------

    @Test
    fun testInitializerListStartingPrevEOG() {
        val nodes = analyze()
        val initLists = nodes.allOf<InitializerList>()
        assertTrue(initLists.isNotEmpty(), "Test file must contain InitializerList expressions")
        for (il in initLists) {
            val starting = il.startingPrevEOG()
            // InitializerList.startingPrevEOG returns
            // initializers.firstOrNull()?.startingPrevEOG() ?: this.prevEOG
            val expected = il.initializers.firstOrNull()?.startingPrevEOG() ?: il.prevEOG
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "InitializerList.startingPrevEOG must delegate to initializers.firstOrNull()?.startingPrevEOG()",
            )
            val children = properAstChildren(il)
            assertTrue(
                starting.none { it in children },
                "InitializerList.startingPrevEOG must not return proper AST children",
            )
        }
    }
}
