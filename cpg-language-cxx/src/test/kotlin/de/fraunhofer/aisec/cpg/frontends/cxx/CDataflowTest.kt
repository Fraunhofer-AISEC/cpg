/*
 * Copyright (c) 2024, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.frontends.cxx

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Declaration
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.FieldDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.PartialDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.expressions.PointerReference
import de.fraunhofer.aisec.cpg.graph.types.SecondOrderType
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.test.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CDataflowTest {
    @Test
    fun testTLSContext() {
        val file = File("src/test/resources/c/dataflow/tls.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
            }
        assertNotNull(tu)

        val main = tu.functions["main"]
        assertNotNull(main)

        val i = assertNotNull(tu.fields["tls_context::i"])
        val j = assertNotNull(tu.fields["tls_context::j"])
        val k = assertNotNull(tu.fields["tls_context::k"])

        val renegotiate = tu.functions["renegotiate"]
        assertNotNull(renegotiate)

        // Our start function and variable/parameter
        val startFunction = renegotiate
        val startVariable = startFunction.parameters["ctx"]!!

        // In this example we want to have the list of all fields of "ctx" that
        // are written to in the start function itself. For this to achieve we can follow the
        // "FULL" dfg flow until the end and collect partial writes on the way.
        val result =
            startVariable.memoryValues
                .singleOrNull { it.name.localName == "derefvalue" }
                ?.followNextFullDFGEdgesUntilHit { it.nextDFG.isEmpty() }
        val flow = result?.fulfilled?.flatMap { it.nodes }
        assertNotNull(flow)
        val fields =
            flow
                .flatMap {
                    it.prevDFGEdges
                        .map(Dataflow::granularity)
                        .filterIsInstance<FieldDataflowGranularity>()
                }
                .mapNotNull(PartialDataflowGranularity<*>::partialTarget)
                .toSet()

        assertEquals(setOf<Declaration>(i, j), fields)
    }

    /**
     * Regression test for #3111: a self-referential address-of reassignment in a loop must not grow
     * the assigned pointer chain without bound. The `&` (PointerReference) wraps every propagated
     * type in one more pointer layer per lap around the loop's dataflow cycle.
     */
    @Test
    fun testPointerReassignment() {
        val file = File("src/test/resources/pointer_reassignment.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
            }
        assertNotNull(tu)

        val f = tu.functions["f"]
        assertNotNull(f)

        // The `&` (PointerReference) inferred types must be bounded (#3111): before the fix, each
        // lap around the loop's dataflow cycle wrapped the propagated type in one more pointer
        // layer, growing the chain until hashing it overflowed the stack. The bound is 10
        // (MAX_POINTER_CHAIN_DEPTH, internal to cpg-core).
        val addressOf = tu.allChildren<PointerReference>().single()
        assertTrue(addressOf.assignedTypes.isNotEmpty())
        assertTrue(
            addressOf.assignedTypes.all { pointerChainDepth(it) <= 10 },
            "expected bounded pointer chains, got ${addressOf.assignedTypes.map { it.name }}",
        )
    }

    private fun pointerChainDepth(type: Type): Int {
        var current: Type = type
        var depth = 0
        while (current is SecondOrderType && depth < 100) {
            depth++
            current = current.elementType
        }
        return depth
    }
}
