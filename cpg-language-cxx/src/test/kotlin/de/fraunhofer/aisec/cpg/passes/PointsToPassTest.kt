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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.frontends.cxx.CLanguage
import de.fraunhofer.aisec.cpg.frontends.cxx.CPPLanguage
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Field
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Parameter
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.edges.flows.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.helpers.toIdentitySet
import de.fraunhofer.aisec.cpg.query.dataFlow
import de.fraunhofer.aisec.cpg.test.analyze
import de.fraunhofer.aisec.cpg.test.analyzeAndGetFirstTU
import de.fraunhofer.aisec.cpg.test.assertInvokes
import de.fraunhofer.aisec.cpg.test.assertLocalName
import java.io.File
import kotlin.collections.singleOrNull
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration

class PointsToPassTest {
    @Test
    fun testSummaryAppliesThroughParametersOfAnInferredRecordType() {
        val file = File("src/test/resources/pointsToPass/inferred_record.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                // Explicit, so the test does not depend on PointsToPass being a default pass
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(
                    File("src/test/resources/pointsToPass/inferred_record.yml")
                )
            }
        assertNotNull(tu)

        // read_into(&value, h) copies what h refers to into value (see inferred_record.yml). The
        // record of Handle is only inferred, so h is treated like a parameter of an unknown type
        // and reading value afterward reads the memory behind the caller's h.
        val reader = tu.functions["reader"]
        assertNotNull(reader)
        val afterRead = reader.variables["afterRead"]?.initializer
        assertNotNull(afterRead)
        val reached = mutableSetOf<Node>()
        val worklist = ArrayDeque(listOf<Node>(afterRead))
        while (worklist.isNotEmpty()) {
            val node = worklist.removeFirst()
            if (reached.add(node)) worklist.addAll(node.prevDFG)
        }
        assertTrue(
            reached.any { it is ParameterMemoryValue && it.name.parent?.toString() == "reader.h" },
            "the memory behind reader's h does not reach value, only $reached",
        )
    }

    @Test
    fun testBasics() {
        val file = File("src/test/resources/pointsToPass/basics.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val iDecl = tu.allChildren<Variable> { it.location?.region?.startLine == 4 }.first()
        val jDecl = tu.allChildren<Variable> { it.location?.region?.startLine == 5 }.first()
        val aDecl = tu.allChildren<Variable> { it.location?.region?.startLine == 6 }.first()
        val bDecl = tu.allChildren<Variable> { it.location?.region?.startLine == 7 }.first()

        // Literals
        val literal0 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 4 }.first()
        assertNotNull(literal0)
        val literal1 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 5 }.first()
        assertNotNull(literal1)
        val literal1Line11 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 11 }.first()
        assertNotNull(literal1Line11)
        val literal2 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 9 }.first()
        assertNotNull(literal2)
        val literal3 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 17 }.first()
        assertNotNull(literal3)

        // PointerReferences
        val iPointerRef =
            tu.allChildren<PointerReference> { it.location?.region?.startLine == 6 }.first()
        val jPointerRef =
            tu.allChildren<PointerReference> { it.location?.region?.startLine == 15 }.first()

        // PointerDeReferences
        val aPointerDerefLine12 =
            tu.allChildren<PointerDereference> { it.location?.region?.startLine == 12 }.first()
        val aPointerDerefLine14 =
            tu.allChildren<PointerDereference> { it.location?.region?.startLine == 14 }.first()
        val aPointerDerefLine16 =
            tu.allChildren<PointerDereference> { it.location?.region?.startLine == 16 }.first()
        val aPointerDerefLine17 =
            tu.allChildren<PointerDereference> { it.location?.region?.startLine == 17 }.first()
        val bPointerDerefLine18 =
            tu.allChildren<PointerDereference> { it.location?.region?.startLine == 18 }.first()

        // References
        val iRefLine6 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 6 && it.location?.region?.startColumn == 11
                }
                .first()
        assertNotNull(iRefLine6)
        val iRefLine8 = tu.allChildren<Reference> { it.location?.region?.startLine == 8 }.first()
        assertNotNull(iRefLine8)
        val iRefLine9 = tu.allChildren<Reference> { it.location?.region?.startLine == 9 }.first()
        assertNotNull(iRefLine9)
        val iRefLine10 = tu.allChildren<Reference> { it.location?.region?.startLine == 10 }.first()
        assertNotNull(iRefLine10)
        val iRefLeftLine11 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 11 && it.location?.region?.startColumn == 3
                }
                .first()
        assertNotNull(iRefLeftLine11)
        val iRefRightLine11 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 11 && it.location?.region?.startColumn == 7
                }
                .first()
        assertNotNull(iRefRightLine11)
        val iRefLine13 = tu.allChildren<Reference> { it.location?.region?.startLine == 13 }.first()
        assertNotNull(iRefLine13)

        val aRefLine7 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 7 && it.name.localName == "a"
                }
                .first()
        assertNotNull(aRefLine7)
        val aRefLine12 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 12 &&
                        it.name.localName == "a" &&
                        it.location?.region?.startColumn == 19
                }
                .first()
        assertNotNull(aRefLine12)
        val aRefLine14 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 14 &&
                        it.name.localName == "a" &&
                        it.location?.region?.startColumn == 19
                }
                .first()
        assertNotNull(aRefLine14)
        val aRefLine15 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 15 && it.name.localName == "a"
                }
                .first()
        assertNotNull(aRefLine15)

        // UnaryOperators
        val iUO = tu.allChildren<UnaryOperator> { it.location?.region?.startLine == 13 }.first()
        assertNotNull(iUO)

        // BinaryOperators
        val binOp = tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 11 }.first()
        assertNotNull(binOp)

        // Line 4
        assertLocalName("i", iDecl.memoryAddresses.singleOrNull())
        assertEquals(literal0, iDecl.fullMemoryValues.singleOrNull())
        assertEquals(literal0, iDecl.prevDFG.singleOrNull())

        // Line 5
        assertLocalName("j", jDecl.memoryAddresses.singleOrNull())
        assertEquals(literal1, jDecl.fullMemoryValues.singleOrNull())
        assertEquals(literal1, jDecl.prevDFG.singleOrNull())

        // Line 6
        assertLocalName("a", aDecl.memoryAddresses.singleOrNull())
        assertEquals(iPointerRef, aDecl.prevDFG.singleOrNull())
        assertEquals(iDecl.memoryAddresses.singleOrNull(), aDecl.fullMemoryValues.singleOrNull())

        assertEquals(iDecl, iRefLine6.prevDFG.singleOrNull())
        assertEquals(literal0, iRefLine6.fullMemoryValues.singleOrNull())

        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            iPointerRef.fullMemoryValues.singleOrNull(),
        )
        assertTrue(iPointerRef.memoryAddresses.isEmpty())
        assertEquals(iDecl.memoryAddresses.single(), iPointerRef.fullMemoryValues.first())
        assertEquals(iDecl.memoryAddresses.single(), iPointerRef.prevFullDFG.singleOrNull())
        assertEquals(
            iRefLine6,
            iPointerRef.prevDFGEdges
                .firstOrNull { it.granularity is PartialDataflowGranularity<*> }
                ?.start,
        )

        // Line 7
        assertLocalName("b", bDecl.memoryAddresses.singleOrNull())
        assertEquals(aRefLine7, bDecl.prevFullDFG.singleOrNull())
        assertEquals(iDecl.memoryAddresses.singleOrNull(), bDecl.fullMemoryValues.singleOrNull())
        assertEquals(aDecl, aRefLine7.prevFullDFG.singleOrNull())

        // Line 8
        assertEquals(1, iRefLine8.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), iRefLine8.memoryAddresses.first())
        assertEquals(1, iRefLine8.fullMemoryValues.size)
        assertEquals(literal0, iRefLine8.fullMemoryValues.first())
        assertEquals(iDecl, iRefLine8.prevFullDFG.singleOrNull())

        // Line 9
        assertEquals(1, iRefLine9.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), iRefLine9.memoryAddresses.first())
        assertEquals(1, iRefLine9.fullMemoryValues.size)
        assertEquals(literal2, iRefLine9.fullMemoryValues.filterIsInstance<Literal<*>>().first())
        assertEquals(literal2, iRefLine9.prevFullDFG.singleOrNull())

        // Line 10
        assertEquals(1, iRefLine10.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), iRefLine10.memoryAddresses.first())
        assertEquals(1, iRefLine10.fullMemoryValues.size)
        assertEquals(literal2, iRefLine10.fullMemoryValues.first())
        assertEquals(iRefLine9, iRefLine10.prevFullDFG.singleOrNull())

        // Line 11
        assertEquals(1, iRefLeftLine11.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), iRefLeftLine11.memoryAddresses.first())
        assertEquals(1, iRefLeftLine11.fullMemoryValues.size)
        assertEquals(binOp, iRefLeftLine11.fullMemoryValues.singleOrNull())
        assertEquals(binOp, iRefLeftLine11.prevFullDFG.singleOrNull())

        assertEquals(2, binOp.prevDFG.size)
        assertEquals(setOf<Node>(iRefRightLine11, literal1Line11), binOp.prevDFG)
        assertEquals(binOp, binOp.memoryValues.firstOrNull())

        // Line 12
        assertEquals(1, aPointerDerefLine12.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine12.memoryAddresses.first(),
        )
        assertEquals(1, aPointerDerefLine12.fullMemoryValues.size)
        assertEquals(binOp, aPointerDerefLine12.fullMemoryValues.singleOrNull())
        assertEquals(iRefLeftLine11, aPointerDerefLine12.prevFullDFG.singleOrNull())
        assertEquals(
            aRefLine12,
            aPointerDerefLine12.prevDFGEdges
                .first { it.granularity is PartialDataflowGranularity<*> }
                .start,
        )

        // Line 13
        assertEquals(iRefLine13, iUO.prevDFG.singleOrNull())
        assertEquals(iUO, iUO.memoryValues.singleOrNull())
        assertEquals(mutableSetOf<Node>(iRefLeftLine11, iUO), iRefLine13.prevDFG)
        assertEquals(binOp, iRefLine13.memoryValues.singleOrNull())

        // Line 14
        assertEquals(1, aPointerDerefLine14.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine14.memoryAddresses.first(),
        )
        assertEquals(1, aPointerDerefLine14.fullMemoryValues.size)
        assertEquals(iUO, aPointerDerefLine14.fullMemoryValues.first())
        assertEquals(iUO.input, aPointerDerefLine14.prevFullDFG.singleOrNull())
        assertEquals(
            aRefLine14,
            aPointerDerefLine14.prevDFGEdges
                .first { it.granularity is PartialDataflowGranularity<*> }
                .start,
        )

        // Line 15
        assertTrue(jPointerRef.memoryAddresses.isEmpty())
        assertEquals(1, jPointerRef.fullMemoryValues.size)
        assertEquals(jDecl.memoryAddresses.single(), jPointerRef.fullMemoryValues.first())
        assertEquals(1, aRefLine15.memoryAddresses.size)
        assertEquals(aDecl.memoryAddresses.singleOrNull(), aRefLine15.memoryAddresses.first())
        assertEquals(1, aRefLine15.fullMemoryValues.size)
        assertEquals(jDecl.memoryAddresses.single(), aRefLine15.fullMemoryValues.first())
        assertEquals(jPointerRef, aRefLine15.prevFullDFG.singleOrNull())
        assertEquals(jDecl.memoryAddresses.singleOrNull(), jPointerRef.prevFullDFG.singleOrNull())
        assertEquals(
            jPointerRef.input,
            jPointerRef.prevDFGEdges.first { it.granularity is PartialDataflowGranularity<*> }.start,
        )

        // Line 16
        assertEquals(1, aPointerDerefLine16.memoryAddresses.size)
        assertEquals(
            jDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine16.memoryAddresses.first(),
        )
        assertEquals(1, aPointerDerefLine16.fullMemoryValues.size)
        assertEquals(literal1, aPointerDerefLine16.fullMemoryValues.first())
        assertEquals(jDecl, aPointerDerefLine16.prevFullDFG.singleOrNull())
        assertEquals(
            aPointerDerefLine16.input,
            aPointerDerefLine16.prevDFGEdges
                .first { it.granularity is PartialDataflowGranularity<*> }
                .start,
        )

        // Line 17
        assertEquals(1, aPointerDerefLine17.memoryAddresses.size)
        assertEquals(
            jDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine17.memoryAddresses.first(),
        )
        assertEquals(1, aPointerDerefLine17.fullMemoryValues.size)
        assertEquals(literal3, aPointerDerefLine17.fullMemoryValues.first())
        assertEquals(literal3, aPointerDerefLine17.prevFullDFG.singleOrNull())
        assertEquals(
            aPointerDerefLine17.input,
            aPointerDerefLine17.prevDFGEdges
                .first { it.granularity is PartialDataflowGranularity<*> }
                .start,
        )

        // Line 18
        assertEquals(1, bPointerDerefLine18.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            bPointerDerefLine18.memoryAddresses.first(),
        )
        assertEquals(1, bPointerDerefLine18.fullMemoryValues.size)
        assertEquals(iUO, bPointerDerefLine18.fullMemoryValues.first())
        assertEquals(iRefLine13, bPointerDerefLine18.prevFullDFG.singleOrNull())
        assertEquals(
            bPointerDerefLine18.input,
            bPointerDerefLine18.prevDFGEdges
                .first { it.granularity is PartialDataflowGranularity<*> }
                .start,
        )
    }

    @Test
    fun testConditions() {
        val file = File("src/test/resources/pointsToPass/conditions.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val iDecl = tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 4 }.first()
        val jDecl = tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 5 }.first()

        // PointerDerefs
        val aPointerDerefLine27 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 9 && it.name.localName == "a"
                }
                .first()
        val aPointerDerefLine30 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 12 && it.name.localName == "a"
                }
                .first()
        val aPointerDerefLine32 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 14 && it.name.localName == "a"
                }
                .first()
        val aPointerDerefLine37 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 19 && it.name.localName == "a"
                }
                .first()

        // UnaryOperator
        val iUO = tu.allChildren<UnaryOperator> { it.location?.region?.startLine == 17 }.first()

        // Line 27
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine27.memoryAddresses.firstOrNull(),
        )
        assertEquals(1, aPointerDerefLine27.fullMemoryValues.size)
        assertEquals(iDecl.fullMemoryValues.first(), aPointerDerefLine27.fullMemoryValues.first())

        // Line 30
        assertEquals(
            jDecl.memoryAddresses.singleOrNull(),
            aPointerDerefLine30.memoryAddresses.firstOrNull(),
        )
        assertEquals(1, aPointerDerefLine30.fullMemoryValues.size)
        assertEquals(jDecl.fullMemoryValues.first(), aPointerDerefLine30.fullMemoryValues.first())

        // Line 32
        assertEquals(2, aPointerDerefLine32.memoryAddresses.size)
        assertNotNull(iDecl.memoryAddresses.singleOrNull())
        assertNotNull(jDecl.memoryAddresses.singleOrNull())
        assertEquals(
            setOf(iDecl.memoryAddresses.single(), jDecl.memoryAddresses.single()),
            aPointerDerefLine32.memoryAddresses,
        )
        assertEquals(2, aPointerDerefLine32.fullMemoryValues.size)
        assertTrue(aPointerDerefLine32.fullMemoryValues.contains(iDecl.fullMemoryValues.first()))
        assertTrue(aPointerDerefLine32.fullMemoryValues.contains(jDecl.fullMemoryValues.first()))

        // Line 37
        assertEquals(2, aPointerDerefLine37.memoryAddresses.size)
        assertTrue(
            aPointerDerefLine37.memoryAddresses.containsAll(
                setOf(iDecl.memoryAddresses.single(), jDecl.memoryAddresses.single())
            )
        )
        assertEquals(3, aPointerDerefLine37.fullMemoryValues.size)
        assertTrue(aPointerDerefLine37.fullMemoryValues.contains(iDecl.fullMemoryValues.first()))
        assertTrue(aPointerDerefLine37.fullMemoryValues.contains(jDecl.fullMemoryValues.first()))
        assertTrue(aPointerDerefLine37.fullMemoryValues.contains(iUO))
    }

    @Test
    fun testStructs() {
        val file = File("src/test/resources/pointsToPass/structs.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // References
        val saLine51 = tu.allChildren<MemberAccess> { it.location?.region?.startLine == 13 }.first()
        val sbLine52 = tu.allChildren<MemberAccess> { it.location?.region?.startLine == 14 }.first()
        val saLine53 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 15 && it.name.localName == "a"
                }
                .first()
        val sbLine53 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 15 && it.name.localName == "b"
                }
                .first()
        val paLine55 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 17 && it.name.localName == "a"
                }
                .first()
        val pbLine55 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 17 && it.name.localName == "b"
                }
                .first()
        val paLine56 = tu.allChildren<MemberAccess> { it.location?.region?.startLine == 18 }.first()
        val pbLine57 = tu.allChildren<MemberAccess> { it.location?.region?.startLine == 19 }.first()
        val paLine59 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 21 && it.name.localName == "a"
                }
                .first()
        val pbLine59 =
            tu.allChildren<MemberAccess> {
                    it.location?.region?.startLine == 21 && it.name.localName == "b"
                }
                .first()

        // Literals
        val literal1 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 13 }.first()
        val literal2 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 14 }.first()
        val literal3 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 18 }.first()
        val literal4 = tu.allChildren<Literal<*>> { it.location?.region?.startLine == 19 }.first()

        // Line 51
        assertEquals(1, saLine51.memoryAddresses.size)
        assertEquals(1, saLine51.fullMemoryValues.size)
        assertEquals(literal1, saLine51.fullMemoryValues.firstOrNull())

        // Line 52
        assertEquals(1, sbLine52.memoryAddresses.size)
        assertEquals(1, sbLine52.fullMemoryValues.size)
        assertEquals(literal2, sbLine52.fullMemoryValues.firstOrNull())

        // Line 53
        assertEquals(1, saLine53.memoryAddresses.size)
        assertEquals(1, saLine53.fullMemoryValues.size)
        assertEquals(literal1, saLine53.fullMemoryValues.firstOrNull())
        assertEquals(saLine51, saLine53.prevFullDFG.firstOrNull())
        assertEquals(
            saLine53.base,
            saLine53.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )

        assertEquals(1, sbLine53.memoryAddresses.size)
        assertEquals(1, sbLine53.fullMemoryValues.size)
        assertEquals(literal2, sbLine53.fullMemoryValues.firstOrNull())
        assertEquals(sbLine52, sbLine53.prevFullDFG.firstOrNull())
        assertEquals(
            sbLine53.base,
            sbLine53.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )

        // Line 55
        assertEquals(1, paLine55.memoryAddresses.size)
        assertEquals(saLine51.memoryAddresses.first(), paLine55.memoryAddresses.first())
        assertEquals(1, paLine55.fullMemoryValues.size)
        assertEquals(literal1, paLine55.fullMemoryValues.first())
        assertEquals(saLine51, paLine55.prevFullDFG.firstOrNull())
        assertEquals(
            paLine55.base,
            paLine55.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )

        assertEquals(1, pbLine55.memoryAddresses.size)
        assertEquals(sbLine52.memoryAddresses.first(), pbLine55.memoryAddresses.first())
        assertEquals(1, pbLine55.fullMemoryValues.size)
        assertEquals(literal2, pbLine55.fullMemoryValues.first())
        assertEquals(literal2, pbLine55.fullMemoryValues.first())
        assertEquals(sbLine52, pbLine55.prevFullDFG.firstOrNull())
        assertEquals(
            pbLine55.base,
            pbLine55.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )

        // Line 56
        assertEquals(1, paLine56.memoryAddresses.size)
        assertEquals(saLine51.memoryAddresses.first(), paLine56.memoryAddresses.first())
        assertEquals(1, paLine56.fullMemoryValues.size)
        assertEquals(literal3, paLine56.fullMemoryValues.first())
        assertEquals(literal3, paLine56.prevDFG.singleOrNull())

        // Line 57
        assertEquals(1, pbLine57.memoryAddresses.size)
        assertEquals(sbLine52.memoryAddresses.first(), pbLine57.memoryAddresses.first())
        assertEquals(1, pbLine57.fullMemoryValues.size)
        assertEquals(literal4, pbLine57.fullMemoryValues.first())
        assertEquals(literal4, pbLine57.prevDFG.singleOrNull())

        // Line 59
        assertEquals(1, paLine59.memoryAddresses.size)
        assertEquals(saLine51.memoryAddresses.first(), paLine59.memoryAddresses.first())
        assertEquals(1, paLine59.fullMemoryValues.size)
        assertEquals(literal3, paLine59.fullMemoryValues.first())
        assertEquals(paLine56, paLine59.prevFullDFG.singleOrNull())
        assertEquals(
            paLine59.base,
            paLine59.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )

        assertEquals(1, pbLine59.memoryAddresses.size)
        assertEquals(sbLine52.memoryAddresses.first(), pbLine59.memoryAddresses.first())
        assertEquals(1, pbLine59.fullMemoryValues.size)
        assertEquals(literal4, pbLine59.fullMemoryValues.first())
        assertEquals(pbLine57, pbLine59.prevFullDFG.singleOrNull())
        assertEquals(
            pbLine59.base,
            pbLine59.prevDFGEdges.first { it.granularity is FieldDataflowGranularity }.start,
        )
    }

    @Test
    fun testArrays() {
        // Uses arrays.c/.cpp, which contain only the arrays() function (extracted from
        // pointsto.cpp). Exercises the same array-subscription PointsTo behavior as the
        // array_init tests above.
        for (file in
            listOf(
                File("src/test/resources/pointsToPass/arrays.c"),
                File("src/test/resources/pointsToPass/arrays.cpp"),
            )) {
            val tu =
                analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                    it.registerLanguage<CLanguage>()
                    it.registerLanguage<CPPLanguage>()
                    it.registerPass<PointsToPass>()
                }
            assertNotNull(tu)

            // References
            val n0Line7 =
                tu.allChildren<Subscription> { it.location?.region?.startLine == 7 }.first()
            val n0Line8 =
                tu.allChildren<Subscription> { it.location?.region?.startLine == 8 }.first()
            val n0Line9 =
                tu.allChildren<Subscription> { it.location?.region?.startLine == 9 }.first()
            val niLine12 =
                tu.allChildren<Subscription> { it.location?.region?.startLine == 12 }.first()
            val njLine15 =
                tu.allChildren<Subscription> { it.location?.region?.startLine == 15 }.first()

            // Literals
            val literal1 =
                tu.allChildren<Literal<*>> { it.location?.region?.startLine == 8 && it.value == 1 }
                    .first()

            // Expressions
            val exprLine12 =
                tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 12 }.first()

            // Line 7
            assertEquals(1, n0Line7.memoryAddresses.size)
            assertEquals(1, n0Line7.fullMemoryValues.size)
            assertTrue(n0Line7.fullMemoryValues.first() is UnknownMemoryValue)

            // Line 8
            assertEquals(1, n0Line8.memoryAddresses.size)
            assertEquals(1, n0Line8.fullMemoryValues.size)
            assertEquals(literal1, n0Line8.fullMemoryValues.firstOrNull())
            assertEquals(literal1, n0Line8.prevDFG.singleOrNull())

            // Line 9
            assertEquals(1, n0Line9.memoryAddresses.size)
            assertEquals(1, n0Line9.fullMemoryValues.size)
            assertEquals(literal1, n0Line9.fullMemoryValues.firstOrNull())
            assertEquals(n0Line8, n0Line9.prevFullDFG.singleOrNull())

            // Line 12
            assertEquals(1, niLine12.memoryAddresses.size)
            assertEquals(1, niLine12.fullMemoryValues.size)
            assertEquals(exprLine12, niLine12.fullMemoryValues.firstOrNull())
            assertEquals(exprLine12, niLine12.prevFullDFG.singleOrNull())

            // Line 15
            assertEquals(1, njLine15.memoryAddresses.size)
            // We have 3 memory values here:
            // The unknown one from n[j]. But since we overapproximate, we also have the value of
            // the base, which is the same as the value of n[0], so the literal 1. Additionally,
            // the variable-index write n[i] = i + 100 (line 12) overapproximates to the base, so
            // its value (the i + 100 expression) is also found here.
            assertEquals(3, njLine15.fullMemoryValues.size)
            assertEquals(
                1,
                njLine15.fullMemoryValues
                    .filter { it is UnknownMemoryValue && it.name.localName == "j" }
                    .size,
            )
            assertContains(njLine15.fullMemoryValues, literal1)
            // The variable-index read n[j] overapproximates to the base address, so its
            // prevFullDFG contains the writes stored there: n[0] = 1 (stored at the base
            // because data[0] resolves to the base via the special-cased offset 0) and
            // n[i] = i + 100 (stored at the base because variable-index writes overapproximate).
            assertEquals(2, njLine15.prevFullDFG.size)
        }
    }

    @Test
    fun testMemcpy() {
        val file = File("src/test/resources/pointsToPass/memcpy.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val aDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 4 }.firstOrNull()
        assertNotNull(aDecl)
        val bDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 5 }.firstOrNull()
        assertNotNull(bDecl)
        val cDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 6 }.firstOrNull()
        assertNotNull(cDecl)
        val caddrDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 7 }.firstOrNull()
        assertNotNull(caddrDecl)
        val dDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 8 }.firstOrNull()
        assertNotNull(dDecl)
        val eDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 9 }.firstOrNull()
        assertNotNull(eDecl)
        val fDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 10 }.firstOrNull()
        assertNotNull(fDecl)
        val gDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 11 }.firstOrNull()
        assertNotNull(gDecl)
        val hDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 12 }.firstOrNull()
        assertNotNull(hDecl)

        val paDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 14 }.firstOrNull()
        assertNotNull(paDecl)
        val pbDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 15 }.firstOrNull()
        assertNotNull(pbDecl)
        val pcDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 16 }.firstOrNull()
        assertNotNull(pcDecl)
        val pdDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 17 }.firstOrNull()
        assertNotNull(pdDecl)
        val peDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 18 }.firstOrNull()
        assertNotNull(peDecl)
        val pfDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 19 }.firstOrNull()
        assertNotNull(pfDecl)
        val pgDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 20 }.firstOrNull()
        assertNotNull(pgDecl)
        val phDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 21 }.firstOrNull()
        assertNotNull(phDecl)

        // References
        val aRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 86 &&
                        it.name.localName == "a"
                }
                .firstOrNull()
        assertNotNull(aRef)
        val bRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 93 &&
                        it.name.localName == "b"
                }
                .firstOrNull()
        assertNotNull(bRef)
        val cRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 100 &&
                        it.name.localName == "c"
                }
                .firstOrNull()
        assertNotNull(cRef)
        val dRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 107 &&
                        it.name.localName == "d"
                }
                .firstOrNull()
        assertNotNull(dRef)
        val eRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 114 &&
                        it.name.localName == "e"
                }
                .firstOrNull()
        assertNotNull(eRef)
        val fRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 43 &&
                        it.location?.region?.startColumn == 121 &&
                        it.name.localName == "f"
                }
                .firstOrNull()
        assertNotNull(fRef)
        val paRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 91 &&
                        it.name.localName == "pa"
                }
                .firstOrNull()
        assertNotNull(paRef)
        val pbRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 100 &&
                        it.name.localName == "pb"
                }
                .firstOrNull()
        assertNotNull(pbRef)
        val pcRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 109 &&
                        it.name.localName == "pc"
                }
                .firstOrNull()
        assertNotNull(pcRef)
        val pdRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 118 &&
                        it.name.localName == "pd"
                }
                .firstOrNull()
        assertNotNull(pdRef)
        val peRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 127 &&
                        it.name.localName == "pe"
                }
                .firstOrNull()
        assertNotNull(peRef)
        val pfRef =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 44 &&
                        it.location?.region?.startColumn == 136 &&
                        it.name.localName == "pf"
                }
                .firstOrNull()
        assertNotNull(pfRef)

        val aPointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "a"
                }
                .firstOrNull()
        assertNotNull(aPointerRef)
        val bPointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "b"
                }
                .firstOrNull()
        assertNotNull(bPointerRef)
        val cPointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "c"
                }
                .firstOrNull()
        assertNotNull(cPointerRef)
        val dPointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "d"
                }
                .firstOrNull()
        assertNotNull(dPointerRef)
        val ePointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "e"
                }
                .firstOrNull()
        assertNotNull(ePointerRef)
        val fPointerRef =
            tu.allChildren<PointerReference> {
                    it.location?.region?.startLine == 43 && it.name.localName == "f"
                }
                .firstOrNull()
        assertNotNull(fPointerRef)

        // PointerDerefs
        val paPointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pa"
                }
                .firstOrNull()
        assertNotNull(paPointerDeref)
        val pbPointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pb"
                }
                .firstOrNull()
        assertNotNull(pbPointerDeref)
        val pcPointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pc"
                }
                .firstOrNull()
        assertNotNull(pcPointerDeref)
        val pdPointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pd"
                }
                .firstOrNull()
        assertNotNull(pdPointerDeref)
        val pePointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pe"
                }
                .firstOrNull()
        assertNotNull(pePointerDeref)
        val pfPointerDeref =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 44 && it.name.localName == "pf"
                }
                .firstOrNull()
        assertNotNull(pfPointerDeref)

        // Calls
        val ceLine112 =
            tu.functions["testmemcpy"]
                .calls { it.name.localName == "memcpy" && it.location?.region?.startLine == 27 }
                .first()
        assertNotNull(ceLine112)

        val ceLine115 =
            tu.functions["testmemcpy"]
                .calls { it.name.localName == "memcpy" && it.location?.region?.startLine == 30 }
                .first()
        assertNotNull(ceLine115)

        val ceLine118 =
            tu.functions["testmemcpy"]
                .calls { it.name.localName == "memcpy" && it.location?.region?.startLine == 33 }
                .first()
        assertNotNull(ceLine118)

        val ceLine121 =
            tu.functions["testmemcpy"]
                .calls { it.name.localName == "memcpy" && it.location?.region?.startLine == 36 }
                .first()
        assertNotNull(ceLine121)

        val ceLine125 =
            tu.functions["testmemcpy"]
                .calls { it.name.localName == "memcpy" && it.location?.region?.startLine == 40 }
                .first()
        assertNotNull(ceLine125)

        // Functions
        val memcpyFD = ceLine112.invokes.singleOrNull()
        assertNotNull(memcpyFD)

        // memcpy PMVs
        val memcpySrcDeref =
            memcpyFD.parameters[1]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(memcpySrcDeref)

        val memcpyDstDeref =
            memcpyFD.parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(memcpyDstDeref)

        // DFGs for the memcpys
        // We need incoming DFGs from the arguments to the Parameters
        for (i in 0..2) {
            assertEquals(memcpyFD.parameters[i], ceLine112.arguments[i].nextDFG.singleOrNull())
        }
        // And from the argument's derefvalues to the parameterMemoryValue's derefvalues
        assertEquals(
            1,
            aDecl.nextDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        (it.callingContexts.singleOrNull() as? CallingContextIn)?.calls ==
                            mutableListOf(ceLine112) &&
                        it.end == memcpySrcDeref
                }
                .size,
        )
        assertEquals(
            1,
            aDecl.nextDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        (it.callingContexts.singleOrNull() as? CallingContextIn)?.calls ==
                            mutableListOf(ceLine115) &&
                        it.end == memcpySrcDeref
                }
                .size,
        )
        assertEquals(
            1,
            aDecl.nextDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        (it.callingContexts.singleOrNull() as? CallingContextIn)?.calls ==
                            mutableListOf(ceLine118) &&
                        it.end == memcpySrcDeref
                }
                .size,
        )
        assertEquals(
            1,
            aDecl.nextDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        (it.callingContexts.singleOrNull() as? CallingContextIn)?.calls ==
                            mutableListOf(ceLine121) &&
                        it.end == memcpySrcDeref
                }
                .size,
        )
        assertEquals(
            paDecl,
            (memcpySrcDeref.prevDFGEdges.singleOrNull {
                    it is ContextSensitiveDataflow &&
                        (it.callingContexts.singleOrNull() as? CallingContextIn)?.calls ==
                            mutableListOf(ceLine125)
                } as ContextSensitiveDataflow)
                .start,
        )

        // The flow within the memcpy from one deref-PMV to the other
        assertEquals(memcpyDstDeref, memcpySrcDeref.nextDFG.singleOrNull())

        // Result of memcpy in Line 112
        assertEquals(1, bRef.memoryAddresses.size)
        assertEquals(bDecl.memoryAddresses.singleOrNull(), bRef.memoryAddresses.first())
        assertEquals(1, bRef.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), bRef.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            bRef.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine112)
                }
                ?.start,
        )

        assertEquals(1, pbPointerDeref.memoryAddresses.size)
        assertEquals(bDecl.memoryAddresses.singleOrNull(), pbPointerDeref.memoryAddresses.first())
        assertEquals(1, pbPointerDeref.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), pbPointerDeref.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            pbPointerDeref.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine112)
                }
                ?.start,
        )

        // Result of memcpy in Line 115
        assertEquals(1, cRef.memoryAddresses.size)
        assertEquals(cDecl.memoryAddresses.singleOrNull(), cRef.memoryAddresses.first())
        assertEquals(1, cRef.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), cRef.fullMemoryValues.first())
        assertEquals(aDecl.fullMemoryValues.first(), cRef.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            cRef.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine115)
                }
                ?.start,
        )

        assertEquals(1, pcPointerDeref.memoryAddresses.size)
        assertEquals(cDecl.memoryAddresses.singleOrNull(), pcPointerDeref.memoryAddresses.first())
        assertEquals(1, pcPointerDeref.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), pcPointerDeref.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            pcPointerDeref.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine115)
                }
                ?.start,
        )

        // Result of memcpy in Line 118
        assertEquals(1, dRef.memoryAddresses.size)
        assertEquals(dDecl.memoryAddresses.singleOrNull(), dRef.memoryAddresses.first())
        assertEquals(1, dRef.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), dRef.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            dRef.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine118)
                }
                ?.start,
        )

        assertEquals(1, pdPointerDeref.memoryAddresses.size)
        assertEquals(dDecl.memoryAddresses.singleOrNull(), pdPointerDeref.memoryAddresses.first())
        assertEquals(1, pdPointerDeref.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), pdPointerDeref.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            pdPointerDeref.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine118)
                }
                ?.start,
        )

        // Result of memcpy in Line 121
        assertEquals(1, eRef.memoryAddresses.size)
        assertEquals(eDecl.memoryAddresses.singleOrNull(), eRef.memoryAddresses.first())
        assertEquals(1, eRef.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), eRef.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            eRef.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine121)
                }
                ?.start,
        )

        assertEquals(1, pePointerDeref.memoryAddresses.size)
        assertEquals(eDecl.memoryAddresses.singleOrNull(), pePointerDeref.memoryAddresses.first())
        assertEquals(1, pePointerDeref.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), pePointerDeref.fullMemoryValues.first())
        assertEquals(
            memcpyDstDeref,
            pePointerDeref.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine121)
                }
                ?.start,
        )

        // Result of memcpy in Line 125
        assertEquals(1, fRef.memoryAddresses.size)
        assertEquals(fDecl.memoryAddresses.singleOrNull(), fRef.memoryAddresses.first())
        assertEquals(1, fRef.fullMemoryValues.size)
        assertEquals(fDecl.fullMemoryValues.first(), fRef.fullMemoryValues.first())
        // Here, we overwrote the pointer instead of the variable, so f was still the last time
        // written by its declaration
        assertEquals(fDecl, fRef.prevDFG.singleOrNull())

        assertEquals(1, pfPointerDeref.memoryAddresses.size)
        assertEquals(aDecl.memoryAddresses.singleOrNull(), pfPointerDeref.memoryAddresses.first())
        assertEquals(1, pfPointerDeref.fullMemoryValues.size)
        assertEquals(aDecl.fullMemoryValues.first(), pfPointerDeref.fullMemoryValues.first())
        // *pf now points to a, so that's it's last write
        assertEquals(aDecl, pfPointerDeref.prevFullDFG.singleOrNull())
        // but pf was written in the memcpy
        assertEquals(
            memcpyDstDeref,
            pfRef.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine125)
                }
                ?.start,
        )

        // memcpy overwrites the memcpySrcDeref, so the only incoming DFG edge should be from the
        // source deref
        assertEquals(memcpySrcDeref, memcpyDstDeref.prevDFG.single())
    }

    @Test
    fun testPointerToPointer() {
        val file = File("src/test/resources/pointsToPass/pointertopointer.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val aDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 5 }.firstOrNull()
        assertNotNull(aDecl)
        val bDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 6 }.firstOrNull()
        assertNotNull(bDecl)
        val cDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 7 }.firstOrNull()
        assertNotNull(cDecl)

        // References
        val aRefLine138 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 9 && it.name.localName == "a"
                }
                .firstOrNull()
        assertNotNull(aRefLine138)
        val bRefLine138 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 9 &&
                        it.name.localName == "b" &&
                        it.location?.region?.startColumn == 65
                }
                .firstOrNull()
        assertNotNull(bRefLine138)
        val bRefLine139 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 10 && it.name.localName == "b"
                }
                .firstOrNull()
        assertNotNull(bRefLine139)
        val cRefLine139 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 10 &&
                        it.name.localName == "c" &&
                        it.location?.region?.startColumn == 68
                }
                .firstOrNull()
        assertNotNull(cRefLine139)

        // PointerDereferences
        val bPointerDerefLine138 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 9 && it.name.localName == "b"
                }
                .firstOrNull()
        assertNotNull(bPointerDerefLine138)
        val cPointerDerefLine139 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 10 && it.name.localName == "c"
                }
                .firstOrNull()
        assertNotNull(cPointerDerefLine139)
        val cPointerDerefLine140 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 11 &&
                        it.name.localName == "c" &&
                        it.input is PointerDereference &&
                        it.location?.region?.startColumn == 40
                }
                .singleOrNull()

        // Literals
        val literal10 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 5 }.firstOrNull()
        assertNotNull(literal10)

        assertNotNull(cPointerDerefLine140)

        // Line 138
        assertEquals(1, aRefLine138.memoryAddresses.size)
        assertEquals(aDecl.memoryAddresses.singleOrNull(), aRefLine138.memoryAddresses.first())
        assertEquals(1, aRefLine138.fullMemoryValues.size)
        assertEquals(literal10, aRefLine138.fullMemoryValues.first())
        assertEquals(1, aRefLine138.prevDFG.size)
        assertEquals(aDecl, aRefLine138.prevDFG.first())

        assertEquals(1, bRefLine138.memoryAddresses.size)
        assertEquals(bDecl.memoryAddresses.singleOrNull(), bRefLine138.memoryAddresses.first())
        assertEquals(1, bRefLine138.fullMemoryValues.size)
        assertEquals(aDecl.memoryAddresses.single(), bRefLine138.fullMemoryValues.first())

        assertEquals(2, bRefLine138.prevDFG.size)
        assertEquals(
            aDecl,
            bRefLine138.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                ?.start,
        )
        assertEquals(bDecl, bRefLine138.prevFullDFG.singleOrNull())

        assertEquals(1, bPointerDerefLine138.memoryAddresses.size)
        assertEquals(
            aDecl.memoryAddresses.singleOrNull(),
            bPointerDerefLine138.memoryAddresses.first(),
        )
        assertEquals(1, bPointerDerefLine138.fullMemoryValues.size)
        assertEquals(literal10, bPointerDerefLine138.fullMemoryValues.first())
        // Full DFG to the declaration of a and partial DFG to the input
        assertEquals(2, bPointerDerefLine138.prevDFG.size)
        assertEquals(aDecl, bPointerDerefLine138.prevFullDFG.singleOrNull())
        assertEquals(
            bPointerDerefLine138.input,
            bPointerDerefLine138.prevDFGEdges
                .filter { it.granularity != FullDataflowGranularity }
                .map { it.start }
                .singleOrNull(),
        )

        // Line 139
        assertEquals(1, bRefLine139.memoryAddresses.size)
        assertEquals(bDecl.memoryAddresses.singleOrNull(), bRefLine139.memoryAddresses.first())
        assertEquals(1, bRefLine139.fullMemoryValues.size)
        assertEquals(aDecl.memoryAddresses.single(), bRefLine139.fullMemoryValues.first())

        assertEquals(2, bRefLine139.prevDFG.size)
        assertEquals(
            aDecl,
            bRefLine139.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                ?.start,
        )
        assertEquals(bDecl, bRefLine139.prevFullDFG.singleOrNull())

        assertEquals(1, cRefLine139.memoryAddresses.size)
        assertEquals(cDecl.memoryAddresses.singleOrNull(), cRefLine139.memoryAddresses.first())
        assertEquals(1, cRefLine139.fullMemoryValues.size)
        assertEquals(bDecl.memoryAddresses.single(), cRefLine139.fullMemoryValues.first())
        assertEquals(3, cRefLine139.prevDFGEdges.size)
        assertEquals(cDecl, cRefLine139.prevFullDFG.singleOrNull())
        assertEquals(
            bDecl,
            cRefLine139.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                ?.start,
        )
        assertEquals(
            aDecl,
            cRefLine139.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                ?.start,
        )

        assertEquals(1, cPointerDerefLine139.memoryAddresses.size)
        assertEquals(
            bDecl.memoryAddresses.singleOrNull(),
            cPointerDerefLine139.memoryAddresses.first(),
        )
        assertEquals(1, cPointerDerefLine139.fullMemoryValues.size)
        assertEquals(aDecl.memoryAddresses.single(), cPointerDerefLine139.fullMemoryValues.first())
        assertEquals(3, cPointerDerefLine139.prevDFG.size)
        assertEquals(bDecl, cPointerDerefLine139.prevFullDFG.singleOrNull())
        assertEquals(
            aDecl,
            cPointerDerefLine139.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                ?.start,
        )
        assertEquals(
            1,
            cPointerDerefLine139.prevDFGEdges
                .filter {
                    it.granularity is PartialDataflowGranularity<*> &&
                        it.start == cPointerDerefLine139.input
                }
                .size,
        )

        // Line 140
        assertEquals(1, cPointerDerefLine140.memoryAddresses.size)
        assertEquals(
            aDecl.memoryAddresses.singleOrNull(),
            cPointerDerefLine140.memoryAddresses.first(),
        )
        assertEquals(1, cPointerDerefLine140.fullMemoryValues.size)
        assertEquals(literal10, cPointerDerefLine140.fullMemoryValues.first())
        assertEquals(2, cPointerDerefLine140.prevDFG.size)
        assertEquals(aDecl, cPointerDerefLine140.prevFullDFG.singleOrNull())
        assertEquals(
            cPointerDerefLine140.input,
            cPointerDerefLine140.prevDFGEdges
                .filter { it.granularity != FullDataflowGranularity }
                .map { it.start }
                .singleOrNull(),
        )
    }

    @Test
    fun testGhidraCode() {
        val file = File("src/test/resources/pointsToPass/ghidra_code.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Parameter
        val param1Line145 =
            tu.allChildren<Parameter> { it.location?.region?.startLine == 3 }.singleOrNull()
        assertNotNull(param1Line145)

        val param1Line193 =
            tu.allChildren<Parameter> { it.location?.region?.startLine == 51 }.singleOrNull()
        assertNotNull(param1Line193)

        // References
        val local20Line159 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 17 && it.name.localName == "local_20"
                }
                .singleOrNull()
        assertNotNull(local20Line159)
        val param1Line159 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 17 && it.name.localName == "param_1"
                }
                .singleOrNull()
        assertNotNull(param1Line159)

        val param1Line160 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 18 && it.name.localName == "param_1"
                }
                .singleOrNull()
        assertNotNull(param1Line160)

        val local30Line165 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 23 && it.name.localName == "local_30"
                }
                .singleOrNull()
        assertNotNull(local30Line165)

        val local18Line165 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 23 && it.name.localName == "local_18"
                }
                .singleOrNull()
        assertNotNull(local18Line165)

        val local10Line166 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 24 && it.name.localName == "local_10"
                }
                .singleOrNull()
        assertNotNull(local10Line166)

        val local28Line167 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 25 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28Line167)

        val local28Line172 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 30 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28Line172)

        val local10Line172 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 30 && it.name.localName == "local_10"
                }
                .singleOrNull()
        assertNotNull(local10Line172)

        val local28Line177 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 35 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28Line177)

        val local10Line177 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 35 && it.name.localName == "local_10"
                }
                .singleOrNull()
        assertNotNull(local10Line177)

        val local28Line179 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 37 &&
                        it.name.localName == "local_28" &&
                        it.location?.region?.startColumn == 19
                }
                .singleOrNull()
        assertNotNull(local28Line179)

        val local28Line180 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 38 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28Line180)

        val local28DerefLine181 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 39 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28DerefLine181)

        val local28Line182 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 40 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28Line182)

        // PointerDereferences
        val local28DerefLine179 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 37 && it.name.localName == "local_28"
                }
                .singleOrNull()
        assertNotNull(local28DerefLine179)

        val local18DerefLine190 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 48 && it.name.localName == "local_18"
                }
                .singleOrNull()
        assertNotNull(local18DerefLine190)

        val param1DerefDerefLine190 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 48 &&
                        it.name.localName == "param_1" &&
                        it.location?.region?.startColumn == 32
                }
                .singleOrNull()
        assertNotNull(param1DerefDerefLine190)

        val param1DerefLine201 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 59 && it.name.localName == "param_1"
                }
                .singleOrNull()
        assertNotNull(param1DerefLine201)

        val param1SSELine202 =
            tu.allChildren<Subscription> { it.location?.region?.startLine == 60 }.first()
        assertNotNull(param1SSELine202)

        // Literals
        val literal10Line166 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 24 }.first()
        assertNotNull(literal10Line166)

        val literal0Line167 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 25 }.first()
        assertNotNull(literal0Line167)

        val literal0Line177 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 35 }.first()
        assertNotNull(literal0Line177)

        // MemberAccesss
        val meLine201 =
            tu.allChildren<MemberAccess> { it.location?.region?.startLine == 59 }.first()
        assertNotNull(meLine201)

        // Calls
        val ceLine172 = tu.allChildren<Call> { it.location?.region?.startLine == 30 }.first()
        assertNotNull(ceLine172)

        val ceLine177 = tu.allChildren<Call> { it.location?.region?.startLine == 35 }.first()
        assertNotNull(ceLine177)

        val ceLine180 = tu.allChildren<Call> { it.location?.region?.startLine == 38 }.first()
        assertNotNull(ceLine180)

        val ceLine183 = tu.allChildren<Call> { it.location?.region?.startLine == 41 }.first()
        assertNotNull(ceLine183)

        val ceLine201 = tu.allChildren<Call> { it.location?.region?.startLine == 59 }.first()
        assertNotNull(ceLine201)

        // Functions
        val memsetFD = ceLine177.invokes.singleOrNull()
        assertNotNull(memsetFD)

        // Subscriptions
        val sseLine181 =
            tu.allChildren<Subscription> { it.location?.region?.startLine == 39 }.first()
        assertNotNull(sseLine181)

        // FunctionSummaries
        val fdecallkeytoout =
            tu.allChildren<Function> { it.name.localName == "ecall_key_to_out" }.first()
        assertNotNull(fdecallkeytoout)

        val fsecallkeytoout = fdecallkeytoout.functionSummary
        assertNotNull(fsecallkeytoout)

        val fssgxecallkeytoout =
            tu.allChildren<Function> { it.name.localName == "sgx_ecall_key_to_out" }
                .first()
                .functionSummary
        assertNotNull(fssgxecallkeytoout)

        // Line 159
        assertEquals(1, local20Line159.fullMemoryValues.size)
        assertEquals(1, param1Line159.fullMemoryValues.size)
        assertEquals(
            param1Line159.fullMemoryValues.first(),
            local20Line159.fullMemoryValues.first(),
        )

        // Effect from Line 160
        assertEquals(1, local30Line165.fullMemoryValues.size)
        assertTrue(local30Line165.fullMemoryValues.first() is ParameterMemoryValue)
        assertEquals(
            "sgx_ecall_key_to_out.param_1.derefvalue",
            local30Line165.fullMemoryValues.firstOrNull()?.name.toString(),
        )

        // Line 165
        assertEquals(1, local18Line165.fullMemoryValues.size)
        assertTrue(local18Line165.fullMemoryValues.first() is ParameterMemoryValue)
        assertEquals(
            "sgx_ecall_key_to_out.param_1.derefvalue",
            local18Line165.fullMemoryValues.firstOrNull()?.name.toString(),
        )

        // Line 167
        assertEquals(1, local28Line167.fullMemoryValues.size)
        assertEquals(literal0Line167, local28Line167.fullMemoryValues.firstOrNull())

        // Line 172
        assertEquals(1, local28Line172.fullMemoryValues.size)
        assertTrue(
            local28Line172.fullMemoryValues.singleOrNull { it.name.localName == "dlmalloc" }
                is UnknownMemoryValue
        )
        assertEquals(ceLine172, local28Line172.prevDFG.singleOrNull())

        // Line 177
        assertEquals(
            memsetFD.parameters[1],
            ceLine177.arguments[1]
                .nextDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine177)
                }
                ?.end,
        )
        assertEquals(
            memsetFD.parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start,
            memsetFD.parameters[1]
                .fullMemoryValues
                .filterIsInstance<ParameterMemoryValue>()
                .singleOrNull()
                ?.nextDFG
                ?.singleOrNull(),
        )

        // Line 179
        assertEquals(2, local28Line179.fullMemoryValues.size)
        assertTrue(local28Line179.fullMemoryValues.contains(literal0Line167))
        assertLocalName(
            "dlmalloc",
            local28Line179.fullMemoryValues.filterIsInstance<UnknownMemoryValue>().singleOrNull(),
        )
        assertEquals(
            setOf<Node>(local28Line167, local28Line172),
            local28Line179.prevFullDFG.toSet(),
        )

        assertEquals(2, local28DerefLine179.fullMemoryValues.size)
        assertTrue(local28DerefLine179.fullMemoryValues.contains(literal0Line177))
        assertEquals(
            1,
            local28DerefLine179.fullMemoryValues
                .filterIsInstance<UnknownMemoryValue>()
                .filter { it.name.localName == "0" }
                .size,
        )

        assertEquals(3, local28DerefLine179.prevDFG.size)
        assertEquals(2, local28DerefLine179.prevFullDFG.size)
        assertEquals(
            memsetFD.parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start,
            local28DerefLine179.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine177)
                }
                ?.start,
        )
        assertLocalName(
            "0.derefvalue",
            local28DerefLine179.prevFullDFG.firstOrNull { it is UnknownMemoryValue },
        )
        assertEquals(
            local28DerefLine179.input,
            local28DerefLine179.prevDFGEdges
                .firstOrNull { it.granularity !is FullDataflowGranularity }
                ?.start,
        )

        // Line 180
        assertEquals(
            literal0Line167,
            local28Line180.fullMemoryValues.filterIsInstance<Literal<*>>().singleOrNull(),
        )
        assertLocalName(
            "dlmalloc",
            local28Line180.fullMemoryValues.filterIsInstance<UnknownMemoryValue>().singleOrNull(),
        )
        assertEquals(
            mutableSetOf<Node>(local28Line167, local28Line172),
            local28Line180.prevFullDFG.toMutableSet(),
        )

        // Line 181
        assertEquals(2, local28DerefLine181.fullMemoryValues.size)
        assertEquals(
            1,
            local28DerefLine181.fullMemoryValues
                .filterIsInstance<UnknownMemoryValue>()
                .filter { it.name.localName == "DAT_0011b1c8" }
                .size,
        )
        assertEquals(
            1,
            local28DerefLine181.fullMemoryValues
                .filterIsInstance<UnknownMemoryValue>()
                .filter { it.name.localName == "CONCAT71" }
                .size,
        )

        assertEquals(5, local28DerefLine181.prevDFG.size)
        // One full context sensitive edge to *param_1 in Line 201
        assertEquals(
            1,
            local28DerefLine181.prevDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine180) &&
                        it.start == param1DerefLine201
                }
                .size,
        )
        // A partial context sensitive edge to param_1[1] in Line 202
        assertEquals(
            1,
            local28DerefLine181.prevDFGEdges
                .filter {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine180) &&
                        it.start == param1SSELine202 &&
                        it.granularity is PartialDataflowGranularity<*>
                }
                .size,
        )
        // A partial edge to the deref's input
        assertEquals(
            1,
            local28DerefLine181.prevDFGEdges
                .filter {
                    it.granularity is PartialDataflowGranularity<*> &&
                        it.start == local28DerefLine181.input
                }
                .size,
        )
        // Two FS edges to ecall_key_to_out. One partial and one full
        // Note that we don't have a shortFS edge to local_28, b/c it doesn't contribute to the new
        // value assigned to it's dereference
        assertEquals(
            ceLine180,
            local28DerefLine181.prevDFGEdges
                .singleOrNull {
                    it.functionSummary &&
                        it !is ContextSensitiveDataflow &&
                        it.granularity is FullDataflowGranularity
                }
                ?.start,
        )
        assertEquals(
            ceLine180,
            local28DerefLine181.prevDFGEdges
                .singleOrNull {
                    it.functionSummary &&
                        it !is ContextSensitiveDataflow &&
                        it.granularity is PartialDataflowGranularity<*>
                }
                ?.start,
        )

        assertEquals(1, sseLine181.fullMemoryValues.size)
        assertEquals(
            1,
            sseLine181.fullMemoryValues
                .filter { it is UnknownMemoryValue && it.name.localName == "DAT_0011b1c8" }
                .size,
        )

        assertEquals(3, sseLine181.prevDFG.size)
        // One DFG-Edge to the SSE in Line 202
        assertEquals(
            param1SSELine202,
            sseLine181.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine180) &&
                        it.granularity == FullDataflowGranularity &&
                        !it.functionSummary
                }
                ?.start,
        )
        // One Summary edge to the Call
        assertEquals(
            ceLine180,
            sseLine181.prevDFGEdges
                .singleOrNull { it.functionSummary && it.granularity is FullDataflowGranularity }
                ?.start,
        )

        // One IndexedDataFlowGranularity edge to the base
        assertEquals(
            sseLine181.arrayExpression,
            sseLine181.prevDFGEdges
                .singleOrNull { it.granularity is IndexedDataflowGranularity }
                ?.start,
        )

        // Line 190
        assertEquals(1, local18DerefLine190.memoryAddresses.size)
        assertTrue(local18DerefLine190.memoryAddresses.firstOrNull() is ParameterMemoryValue)
        assertLocalName("derefvalue", local18DerefLine190.memoryAddresses.firstOrNull())
        assertEquals(3, local18DerefLine190.fullMemoryValues.size)
        assertTrue(
            local18DerefLine190.fullMemoryValues.any {
                it is UnknownMemoryValue && it.name.localName == "CONCAT71"
            }
        )
        assertTrue(
            local18DerefLine190.fullMemoryValues.any {
                it is UnknownMemoryValue && it.name.localName == "DAT_0011b1c8"
            }
        )
        assertEquals(
            1,
            local18DerefLine190.fullMemoryValues
                .filter { it is ParameterMemoryValue && it.name.localName == "derefderefvalue" }
                .size,
        )

        assertEquals(
            3,
            local18DerefLine190.prevDFGEdges
                .filter { it.granularity !is PointerDataflowGranularity }
                .size,
        )
        // The partial edge to the input
        assertEquals(
            1,
            local18DerefLine190.prevDFGEdges
                .filter {
                    it.granularity is PartialDataflowGranularity<*> &&
                        it.start == local18DerefLine190.input
                }
                .size,
        )
        // the context sensitive edge to the first deref PMV of memcpy_verw_s
        assertEquals(
            ceLine183.invokes
                .singleOrNull()
                .parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start,
            local18DerefLine190.prevDFGEdges
                .singleOrNull {
                    it.granularity !is PointerDataflowGranularity &&
                        it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine183)
                }
                ?.start,
        )
        // When we didn't enter a single if-statement, *local_18 should be the derefderef-value of
        // param_1
        assertLocalName(
            "derefderefvalue",
            local18DerefLine190.prevDFGEdges
                .singleOrNull {
                    it.granularity is FullDataflowGranularity && it !is ContextSensitiveDataflow
                }
                ?.start as? ParameterMemoryValue,
        )

        assertEquals(
            3,
            param1DerefDerefLine190.prevDFGEdges
                .filter { it.granularity !is PointerDataflowGranularity }
                .size,
        )
        // the partial edge
        assertEquals(
            1,
            param1DerefDerefLine190.prevDFGEdges
                .filter {
                    it.granularity is PartialDataflowGranularity<*> &&
                        it.start == param1DerefDerefLine190.input
                }
                .size,
        )
        // if we didn't enter any if, we would still have the original derefderefvalue from param_1
        assertLocalName(
            "derefderefvalue",
            param1DerefDerefLine190.prevDFGEdges
                .singleOrNull {
                    it.granularity !is PointerDataflowGranularity &&
                        it !is ContextSensitiveDataflow &&
                        it.granularity !is PartialDataflowGranularity<*> &&
                        it.start is ParameterMemoryValue
                }
                ?.start,
        )
        // the context sensitive edge to the first deref PMV of memcpy_verw_s
        assertEquals(
            ceLine183.invokes
                .singleOrNull()
                .parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start,
            param1DerefDerefLine190.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine183)
                }
                ?.start,
        )

        // Line 201
        assertEquals(1, param1DerefLine201.fullMemoryValues.size)
        assertLocalName(
            "CONCAT71",
            param1DerefLine201.fullMemoryValues.singleOrNull { it is UnknownMemoryValue },
        )

        // Line 202
        assertEquals(1, param1SSELine202.fullMemoryValues.size)
        assertTrue(
            param1SSELine202.fullMemoryValues.any {
                it is UnknownMemoryValue && it.name.localName == "DAT_0011b1c8"
            }
        )

        // FunctionSummary of ecall_key_to_out
        assertEquals(1, fsecallkeytoout.size)
        assertTrue(fsecallkeytoout.entries.firstOrNull()?.key is Parameter)
        assertLocalName("param_1", fsecallkeytoout.entries.firstOrNull()?.key)
        assertEquals(
            2,
            fsecallkeytoout.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.none { it == true } }
                ?.size,
        )
        assertEquals(
            2,
            fsecallkeytoout.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.any { it == true } }
                ?.size,
        )
        fsecallkeytoout.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.none { it == true } }
            ?.any { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "CONCAT71" }
            ?.let { assertTrue(it) }
        fsecallkeytoout.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.none { it == true } }
            ?.any { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "DAT_0011b1c8" }
            ?.let { assertTrue(it) }
        fsecallkeytoout.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.any { it == true } }
            ?.all { it.srcNode == fdecallkeytoout }
            ?.let { assertTrue(it) }

        // FunctionSummary of sgx_ecall_key_to_out
        assertEquals(1, fssgxecallkeytoout.filter { it.key !is Return }.size)
        assertTrue(
            fssgxecallkeytoout.filter { it.key !is Return }.entries.firstOrNull()?.key is Parameter
        )
        assertLocalName(
            "param_1",
            fssgxecallkeytoout.filter { it.key !is Return }.entries.firstOrNull()?.key,
        )
        assertEquals(
            3,
            fssgxecallkeytoout.filter { it.key !is Return }.entries.firstOrNull()?.value?.size,
        )
        assertEquals(
            2,
            fssgxecallkeytoout
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { it.properties.none { it == true } }
                ?.size,
        )
        assertEquals(
            1,
            fssgxecallkeytoout
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { it.properties.any { it == true } }
                ?.size,
        )
        assertEquals(
            1,
            fssgxecallkeytoout
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "CONCAT71" }
                ?.size,
        )
        assertEquals(
            1,
            fssgxecallkeytoout
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "DAT_0011b1c8" }
                ?.size,
        )
    }

    @Test
    fun testFunctionSummaries() {
        val file = File("src/test/resources/pointsToPass/function_summaries.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val iDecl =
            tu.allChildren<Variable> {
                    it.location?.region?.startLine == 21 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iDecl)

        val jDecl =
            tu.allChildren<Variable> {
                    it.location?.region?.startLine == 22 && it.name.localName == "j"
                }
                .firstOrNull()
        assertNotNull(jDecl)

        // References
        val iRefLine208 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 5 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iRefLine208)

        val iRefLine230Left =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 27 &&
                        it.name.localName == "i" &&
                        it.location?.region?.startColumn == 3
                }
                .firstOrNull()
        assertNotNull(iRefLine230Left)

        val iRefLine230Right =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 27 &&
                        it.name.localName == "i" &&
                        it.location?.region?.startColumn == 9
                }
                .firstOrNull()
        assertNotNull(iRefLine230Right)

        val iRefLine231 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 28 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iRefLine231)

        val iRefLine234 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 31 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iRefLine234)

        val iRefLine237 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 34 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iRefLine237)

        val iRefLine240 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 37 && it.name.localName == "i"
                }
                .firstOrNull()
        assertNotNull(iRefLine240)

        val iRefLine242Left =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 39 &&
                        it.name.localName == "i" &&
                        it.location?.region?.startColumn == 3
                }
                .firstOrNull()
        assertNotNull(iRefLine242Left)

        val iRefLine242Right =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 39 &&
                        it.name.localName == "i" &&
                        it.location?.region?.startColumn == 19
                }
                .firstOrNull()
        assertNotNull(iRefLine242Right)

        val pRefLine242 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 39 && it.name.localName == "p"
                }
                .firstOrNull()
        assertNotNull(pRefLine242)

        // Dereferences
        val pDerefLine231 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 28 && it.name.localName == "p"
                }
                .firstOrNull()
        assertNotNull(pDerefLine231)

        val pDerefLine234 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 31 && it.name.localName == "p"
                }
                .firstOrNull()
        assertNotNull(pDerefLine234)

        val pDerefLine237 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 34 && it.name.localName == "p"
                }
                .firstOrNull()
        assertNotNull(pDerefLine237)

        val pDerefLine240 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 37 && it.name.localName == "p"
                }
                .firstOrNull()
        assertNotNull(pDerefLine240)

        // BinaryOperators
        val binOpLine207 =
            tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 4 }.firstOrNull()
        assertNotNull(binOpLine207)

        val binOpLine212 =
            tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 9 }.firstOrNull()
        assertNotNull(binOpLine212)

        // Calls
        val ceLine230 = tu.allChildren<Call> { it.location?.region?.startLine == 27 }.firstOrNull()
        assertNotNull(ceLine230)

        val ceLine233 = tu.allChildren<Call> { it.location?.region?.startLine == 30 }.firstOrNull()
        assertNotNull(ceLine233)

        val ceLine236 = tu.allChildren<Call> { it.location?.region?.startLine == 33 }.firstOrNull()
        assertNotNull(ceLine236)

        val ceLine239 = tu.allChildren<Call> { it.location?.region?.startLine == 36 }.firstOrNull()
        assertNotNull(ceLine239)

        val ceLine242 = tu.allChildren<Call> { it.location?.region?.startLine == 39 }.firstOrNull()
        assertNotNull(ceLine242)

        // Functions
        val unknownFuncFD = tu.functions["unknownFunc"]
        assertNotNull(unknownFuncFD)

        // Line 230
        assertEquals(ceLine230, iRefLine230Left.prevFullDFG.singleOrNull())
        assertEquals(binOpLine207, iRefLine230Left.fullMemoryValues.singleOrNull())
        assertEquals(1, iRefLine230Right.nextDFG.size)
        assertLocalName("i", iRefLine230Right.nextDFG.singleOrNull { it is Parameter })

        // Line 231
        assertEquals(binOpLine207, iRefLine231.fullMemoryValues.singleOrNull())
        assertEquals(1, pDerefLine231.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), pDerefLine231.memoryAddresses.first())
        assertEquals(iRefLine230Left, iRefLine231.prevFullDFG.singleOrNull())
        assertEquals(iRefLine230Left, pDerefLine231.prevFullDFG.singleOrNull())

        // Line 234
        assertEquals(1, pDerefLine234.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            pDerefLine234.memoryAddresses.firstOrNull(),
        )
        assertEquals(1, iRefLine234.fullMemoryValues.size)
        assertTrue(iRefLine234.fullMemoryValues.contains(binOpLine212))
        assertEquals(2, iRefLine234.prevFunctionSummaryDFG.size)
        assertTrue(iRefLine234.prevFunctionSummaryDFG.contains(ceLine233.arguments[0]))
        assertTrue(iRefLine234.prevFunctionSummaryDFG.contains(ceLine233))
        assertEquals(1, pDerefLine234.fullMemoryValues.size)
        assertTrue(pDerefLine234.fullMemoryValues.contains(binOpLine212))
        assertEquals(2, pDerefLine234.prevFunctionSummaryDFG.size)
        assertTrue(pDerefLine234.prevFunctionSummaryDFG.contains(ceLine233.arguments[0]))
        assertTrue(pDerefLine234.prevFunctionSummaryDFG.contains(ceLine233))
        assertEquals(1, pDerefLine234.memoryAddresses.size)
        assertEquals(iDecl.memoryAddresses.singleOrNull(), pDerefLine234.memoryAddresses.first())

        // Line 237
        assertEquals(1, pDerefLine237.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            pDerefLine237.memoryAddresses.firstOrNull(),
        )
        assertEquals(1, pDerefLine237.fullMemoryValues.size)
        assertTrue(pDerefLine237.fullMemoryValues.contains(jDecl.fullMemoryValues.firstOrNull()))
        assertEquals(
            setOf(ceLine236, ceLine236.arguments[1]),
            pDerefLine237.prevFunctionSummaryDFG.toSet(),
        )

        // Line 240
        assertEquals(1, pDerefLine240.memoryAddresses.size)
        assertEquals(
            iDecl.memoryAddresses.singleOrNull(),
            pDerefLine240.memoryAddresses.firstOrNull(),
        )
        assertEquals(1, pDerefLine240.fullMemoryValues.size)
        assertTrue(pDerefLine240.fullMemoryValues.contains(binOpLine212))
        assertEquals(2, pDerefLine240.prevFunctionSummaryDFG.size)
        assertTrue(pDerefLine240.prevFunctionSummaryDFG.contains(ceLine239.arguments[0]))
        assertTrue(pDerefLine240.prevFunctionSummaryDFG.contains(ceLine239))
        assertEquals(1, iRefLine240.fullMemoryValues.size)
        assertTrue(iRefLine240.fullMemoryValues.contains(binOpLine212))
        assertEquals(2, iRefLine240.prevFunctionSummaryDFG.size)
        assertTrue(iRefLine240.prevFunctionSummaryDFG.contains(ceLine239.arguments[0]))
        assertTrue(iRefLine240.prevFunctionSummaryDFG.contains(ceLine239))

        // Line 242
        // Make sure that we created a dummy function summary for the unknownFunc
        assertEquals(3, unknownFuncFD.functionSummary.entries.singleOrNull()?.value?.size)
        assertEquals(
            2,
            unknownFuncFD.functionSummary.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.any { it == true } }
                ?.size,
        )
        assertEquals(
            1,
            unknownFuncFD.functionSummary.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.none { it == true } }
                ?.size,
        )

        assertEquals(1, iRefLine242Left.fullMemoryValues.size)
        assertLocalName(
            "unknownFunc",
            iRefLine242Left.fullMemoryValues.singleOrNull { it is UnknownMemoryValue },
        )

        assertEquals(1, ceLine242.arguments[0].prevFullDFG.size)
        assertEquals(1, ceLine242.arguments[1].prevFullDFG.size)

        // Both arguments have a nextDFG to the Parameter and from there to the
        // Function
        assertEquals(
            unknownFuncFD,
            ceLine242.arguments[0].nextFullDFG.singleOrNull()?.nextDFG?.singleOrNull(),
        )
        assertEquals(
            unknownFuncFD,
            ceLine242.arguments[1].nextFullDFG.singleOrNull()?.nextDFG?.singleOrNull(),
        )

        // And from the Call to the Function
        assertEquals(unknownFuncFD, ceLine242.prevFullDFG.singleOrNull())
        assertEquals(2, ceLine242.prevFunctionSummaryDFG.size)
        assertEquals(
            mutableSetOf<Node>(ceLine242.arguments[0], ceLine242.arguments[1]),
            ceLine242.prevFunctionSummaryDFG.toMutableSet(),
        )
    }

    @Test
    fun testSubstructs() {
        val file = File("src/test/resources/c/dataflow/tls.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
                it.configurePass<PointsToPass>(PointsToPass.Configuration(addressLength = 64))
            }
        assertNotNull(tu)

        // FunctionSummaries
        val fSread =
            tu.allChildren<Function> { it.name.localName == "mbedtls_ssl_read" }
                .first()
                .functionSummary
        assertNotNull(fSread)

        val fSinnerrenegotiate =
            tu.allChildren<Function> { it.name.localName == "inner_renegotiate" }
                .first()
                .functionSummary
        assertNotNull(fSinnerrenegotiate)

        val fSrenegotiate =
            tu.allChildren<Function> { it.name.localName == "renegotiate" }.first().functionSummary
        assertNotNull(fSrenegotiate)

        // Literals
        val literal1 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 26 }.firstOrNull()
        assertNotNull(literal1)

        val literal2 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 27 }.firstOrNull()
        assertNotNull(literal2)

        val literal3 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 28 }.firstOrNull()
        assertNotNull(literal3)

        val literal4 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 29 }.firstOrNull()
        assertNotNull(literal4)

        val literal5 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 20 }.firstOrNull()
        assertNotNull(literal5)

        val literal6 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 15 }.firstOrNull()
        assertNotNull(literal6)

        val literal7 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 16 }.firstOrNull()
        assertNotNull(literal7)

        // References
        val ctxLine43 =
            tu.allChildren<Reference> { it.location?.region?.startLine == 43 }.firstOrNull()
        assertNotNull(ctxLine43)

        // Initial State
        println(ctxLine43)

        // Function Summary for mbedtls_ssl_read
        // Start with the precise function summaries:
        assertEquals(1, fSread.size)
        val preciseFSread =
            fSread.entries.firstOrNull()?.value?.filter { it.properties.none { it == true } }
        assertNotNull(preciseFSread)
        assertEquals(4, preciseFSread.size)
        assertTrue(preciseFSread.any { it.srcNode == literal1 && it.subAccessName == "i" })
        assertTrue(preciseFSread.any { it.srcNode == literal2 && it.subAccessName == "j" })
        assertTrue(preciseFSread.any { it.srcNode == literal3 && it.subAccessName == "k" })
        assertTrue(preciseFSread.any { it.srcNode == literal4 && it.subAccessName == "session.l" })

        // Function Summary for inner_renegotiate
        assertEquals(1, fSinnerrenegotiate.size)
        val preciseFSinnerrenegotiate =
            fSinnerrenegotiate.entries.firstOrNull()?.value?.filter {
                it.properties.none { it == true }
            }
        assertNotNull(preciseFSinnerrenegotiate)
        assertEquals(2, preciseFSinnerrenegotiate.size)
        assertTrue(
            preciseFSinnerrenegotiate.any { it.srcNode == literal6 && it.subAccessName == "j" }
        )
        assertTrue(
            preciseFSinnerrenegotiate.any {
                it.srcNode == literal7 && it.subAccessName == "session.l"
            }
        )

        // Function Summary for renegotiate
        assertEquals(1, fSrenegotiate.size)
        val preciseFSrenegotiate =
            fSrenegotiate.entries.firstOrNull()?.value?.filter { it.properties.none { it == true } }
        assertNotNull(preciseFSrenegotiate)
        assertEquals(3, preciseFSrenegotiate.size)
        assertTrue(preciseFSrenegotiate.any { it.srcNode == literal5 && it.subAccessName == "i" })
        assertTrue(preciseFSrenegotiate.any { it.srcNode == literal6 && it.subAccessName == "j" })
        assertTrue(
            preciseFSrenegotiate.any { it.srcNode == literal7 && it.subAccessName == "session.l" }
        )
    }

    @Test
    fun testPointerToPointerFunctionSummaries() {
        val file = File("src/test/resources/pointsToPass/pointer_to_pointer_fs.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // FunctionSummaries
        val changepointerFS =
            tu.functions.first { it.name.localName == "changepointer" }.functionSummary

        // References
        val p2pLine262 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 20 &&
                        it.location?.region?.startColumn == 101 &&
                        it.name.localName == "p2p"
                }
                .singleOrNull()
        assertNotNull(p2pLine262)
        val p2pLine264 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 22 &&
                        it.location?.region?.startColumn == 101 &&
                        it.name.localName == "p2p"
                }
                .singleOrNull()
        assertNotNull(p2pLine264)

        // PointerDereferences
        val pDerefLine246 = tu.functions["changepointer"].refs[0]
        assertNotNull(pDerefLine246)

        val pDerefDerefLine247 = tu.functions["changepointer"].refs[3]
        assertNotNull(pDerefDerefLine247)

        // Declarations
        val oldvalDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 14 }.singleOrNull()
        assertNotNull(oldvalDecl)
        val newvalDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 17 }.singleOrNull()
        assertNotNull(newvalDecl)
        val pOldvalDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 15 }.singleOrNull()
        assertNotNull(pOldvalDecl)
        val pNewvalDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 18 }.singleOrNull()
        assertNotNull(pNewvalDecl)
        val p2pDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 16 }.singleOrNull()
        assertNotNull(p2pDecl)

        // Literals
        val literal1 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 14 }.singleOrNull()
        assertNotNull(literal1)
        val literal2 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 17 }.singleOrNull()
        assertNotNull(literal2)

        // Test the FS of changepointer
        assertEquals(
            2,
            changepointerFS.entries
                .first { it.key.name.localName == "p" }
                .value
                .filter { it.properties.none { it == true } }
                .size,
        )
        assertEquals(
            4,
            changepointerFS.entries
                .first { it.key.name.localName == "p" }
                .value
                .filter { it.properties.any { it == true } }
                .size,
        )
        assertEquals(
            1,
            changepointerFS.entries
                .first { it.key.name.localName == "newp" }
                .value
                .filter { it.properties.none { it == true } }
                .size,
        )
        assertEquals(
            2,
            changepointerFS.entries
                .first { it.key.name.localName == "newp" }
                .value
                .filter { it.properties.any { it == true } }
                .size,
        )

        // p2p before the call in Line 262
        assertEquals(3, p2pLine262.prevDFGEdges.size)
        assertEquals(1, p2pLine262.fullMemoryValues.size)
        assertEquals(pOldvalDecl.memoryAddresses.single(), p2pLine262.fullMemoryValues.first())
        assertEquals(
            1,
            p2pLine262.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                .size,
        )
        assertEquals(
            pOldvalDecl,
            p2pLine262.prevDFGEdges
                .first { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                .start,
        )
        assertEquals(
            1,
            p2pLine262.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .size,
        )
        assertEquals(
            oldvalDecl,
            p2pLine262.prevDFGEdges
                .first { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .start,
        )

        // Test the result on p2p
        assertEquals(3, p2pLine264.prevDFGEdges.size)
        assertEquals(1, p2pLine264.fullMemoryValues.size)
        assertEquals(pOldvalDecl.memoryAddresses.single(), p2pLine264.fullMemoryValues.first())
        assertEquals(
            1,
            p2pLine264.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                .size,
        )
        assertEquals(
            pDerefLine246,
            p2pLine264.prevDFGEdges
                .first { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                .start,
        )
        assertEquals(
            1,
            p2pLine264.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .size,
        )
        assertEquals(
            pDerefDerefLine247,
            p2pLine264.prevDFGEdges
                .first { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .start,
        )
    }

    @Test
    fun testGlobalVariables() {
        val file = File("src/test/resources/pointsToPass/global_variables.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
                it.configurePass<PointsToPass>(PointsToPass.Configuration(addressLength = 64))
            }
        assertNotNull(tu)

        // Declarations
        val keyDecl =
            tu.allChildren<ValueDeclaration> { it.location?.region?.startLine == 3 }.first()
        assertNotNull(keyDecl)

        // PointerReferences
        val keyPointerRefLine314 =
            tu.allChildren<PointerReference> {
                    it.name.localName == "key" && it.location?.region?.startLine == 50
                }
                .singleOrNull()
        assertNotNull(keyPointerRefLine314)

        val keyPointerRefLine318 =
            tu.allChildren<PointerReference> {
                    it.name.localName == "key" && it.location?.region?.startLine == 54
                }
                .singleOrNull()
        assertNotNull(keyPointerRefLine318)

        // The values should always be unknown b/c really know what to put for global variables
        val keyValues =
            tu.allChildren<Reference> {
                    it !is PointerDereference &&
                        it !is PointerReference &&
                        it.name.localName == "key"
                }
                .flatMap { it.fullMemoryValues }
                .toIdentitySet()
        assertEquals(
            1,
            keyValues.filter { it is UnknownMemoryValue && it.name.localName == "key" }.size,
        )

        // The global Declaration has as prevDFG all possible values
        assertEquals(
            1,
            keyDecl.prevDFG
                .filter { it is UnknownMemoryValue && it.name.localName == "sgx_get_key.secret" }
                .size,
        )

        // All references with READ access have as prevDFG the global Declaration
        val keyPrevDFGs =
            tu.allChildren<Reference> {
                    it !is PointerDereference &&
                        it !is PointerReference &&
                        it.name.localName == "key" &&
                        it.access == AccessValues.READ
                }
                .flatMap { it.prevDFG }
                .toIdentitySet()

        // Ensure that all read key-references point to keyDecl as prevDFG
        assertEquals(keyDecl, keyPrevDFGs.singleOrNull())

        // all references with WRITE access have the global Declaration as nextDFG
        val keyNextDFGs =
            tu.allChildren<Reference> {
                    it !is PointerDereference &&
                        it !is PointerReference &&
                        it.name.localName == "key" &&
                        it.access == AccessValues.WRITE
                }
                .flatMap { it.nextDFG }
                .toIdentitySet()

        // Ensure that all key-references point to keyDecl as nextDFG
        assertEquals(keyDecl, keyNextDFGs.singleOrNull())
    }

    @Test
    fun testCallingContexts() {
        val file = File("src/test/resources/pointsToPass/calling_contexts.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Declarations
        val jDecl = tu.functions["testCallingContexts"].variables["j"]

        // Calls
        val ceLine380 = tu.allChildren<Call> { it.location?.region?.startLine == 17 }.singleOrNull()
        assertNotNull(ceLine380)

        val ceLine384 = tu.allChildren<Call> { it.location?.region?.startLine == 21 }.singleOrNull()
        assertNotNull(ceLine384)

        val ceLine386 = tu.allChildren<Call> { it.location?.region?.startLine == 23 }.singleOrNull()
        assertNotNull(ceLine386)

        val ceLine390 = tu.allChildren<Call> { it.location?.region?.startLine == 27 }.singleOrNull()
        assertNotNull(ceLine390)

        // arguments
        val iArgLine380 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 17 && it.location?.region?.startColumn == 11
                }
                .singleOrNull()
        assertNotNull(iArgLine380)

        val iArgLine384 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 21 && it.location?.region?.startColumn == 11
                }
                .singleOrNull()
        assertNotNull(iArgLine384)

        val pArgLine386 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 23 && it.name.localName == "p"
                }
                .singleOrNull()
        assertNotNull(pArgLine386)

        // BinaryOperators
        val binOpLine207 =
            tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 4 }.singleOrNull()
        assertNotNull(binOpLine207)

        val binOpLine212 =
            tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 9 }.singleOrNull()
        assertNotNull(binOpLine212)

        // References
        val iRefLeftLine380 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 17 && it.location?.region?.startColumn == 5
                }
                .singleOrNull()
        assertNotNull(iRefLeftLine380)

        val iRefLeftLine384 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 21 && it.location?.region?.startColumn == 5
                }
                .singleOrNull()
        assertNotNull(iRefLeftLine384)

        val jLine388 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 25 && it.name.localName == "j"
                }
                .singleOrNull()
        assertNotNull(jLine388)

        val pDerefLine388 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 25 && it.name.localName == "p"
                }
                .singleOrNull()
        assertNotNull(pDerefLine388)

        val jLine392 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 29 && it.name.localName == "j"
                }
                .singleOrNull()
        assertNotNull(jLine392)

        val jLine394 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 31 && it.name.localName == "j"
                }
                .singleOrNull()
        assertNotNull(jLine394)

        val pDerefLeftLine212 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 9 &&
                        it.location?.region?.startColumn == 3 &&
                        it.name.localName == "p"
                }
                .singleOrNull()
        assertNotNull(pDerefLeftLine212)

        val pDerefLine394 =
            tu.allChildren<PointerDereference> {
                    it.location?.region?.startLine == 31 && it.name.localName == "p"
                }
                .singleOrNull()
        assertNotNull(pDerefLine394)

        // Functions
        val incpFD = tu.functions.firstOrNull { it.name.localName == "incp" }
        assertNotNull(incpFD)

        val incFD = tu.functions.firstOrNull { it.name.localName == "inc" }
        assertNotNull(incFD)

        // ParameterMemoryValues
        val incpDerefValue =
            incpFD.parameters[0]
                .memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(incpDerefValue)

        // Literals
        val literal0 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 13 }.singleOrNull()
        assertNotNull(literal0)

        val literal1 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 14 }.singleOrNull()
        assertNotNull(literal1)

        val literal2 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 29 }.singleOrNull()
        assertNotNull(literal2)

        // Call in Line 380
        assertEquals(1, iArgLine380.nextDFGEdges.size)
        // Argument's nextDFG should point to the ParameterMemoryValue of the Function
        assertEquals(incFD.parameters.first(), iArgLine380.nextDFGEdges.first().end)
        assertEquals(
            mutableListOf(ceLine380),
            ((iArgLine380.nextDFGEdges.first() as ContextSensitiveDataflow)
                    .callingContexts
                    .singleOrNull() as CallingContextIn)
                .calls,
        )

        // The value of the return statement flows first to the FD and then to the Call
        assertEquals(1, ceLine380.prevDFGEdges.size)
        assertEquals(incFD, ceLine380.prevDFGEdges.singleOrNull()?.start)
        assertEquals(
            mutableListOf(ceLine380),
            ((ceLine380.prevDFGEdges.first() as ContextSensitiveDataflow)
                    .callingContexts
                    .singleOrNull() as CallingContextOut)
                .calls,
        )

        assertEquals(binOpLine207, iRefLeftLine380.fullMemoryValues.singleOrNull())
        // The Call flows to the lhs
        assertEquals(1, ceLine380.nextDFG.size)
        assertEquals(iRefLeftLine380, ceLine380.nextDFG.singleOrNull())

        // Call in Line 384
        // Argument's nextDFG should point to the ParameterMemoryValue of the Function
        assertEquals(incFD.parameters.first(), iArgLine384.nextDFGEdges.first().end)
        assertEquals(
            mutableListOf(ceLine384),
            ((iArgLine384.nextDFGEdges.first() as ContextSensitiveDataflow)
                    .callingContexts
                    .singleOrNull() as CallingContextIn)
                .calls,
        )

        // The value of the return statement in the FD flows to the Call
        assertEquals(1, ceLine384.prevDFGEdges.size)
        assertEquals(incFD, ceLine384.prevDFGEdges.singleOrNull()?.start)
        assertEquals(
            mutableListOf(ceLine384),
            ((ceLine384.prevDFGEdges.first() as ContextSensitiveDataflow)
                    .callingContexts
                    .singleOrNull() as CallingContextOut)
                .calls,
        )

        assertEquals(binOpLine207, iRefLeftLine384.fullMemoryValues.singleOrNull())
        // The Call flows to the lhs
        assertEquals(1, ceLine384.nextDFG.size)
        assertEquals(iRefLeftLine384, ceLine384.nextDFG.singleOrNull())

        // Call in Line 386
        // Argument's nextDFG should point to the ParameterMemoryValue of the Function
        assertEquals(1, pArgLine386.nextDFGEdges.filter { !it.functionSummary }.size)
        assertEquals(
            mutableListOf(ceLine386),
            ((pArgLine386.nextDFGEdges.singleOrNull { !it.functionSummary }
                        as? ContextSensitiveDataflow)
                    ?.callingContexts
                    ?.singleOrNull() as CallingContextIn)
                .calls,
        )
        assertEquals(
            incpFD.parameters[0],
            pArgLine386.nextDFGEdges.singleOrNull { !it.functionSummary }?.end,
        )

        assertEquals(
            jDecl,
            incpDerefValue.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(ceLine386)
                }
                ?.start,
        )

        // print Line 388
        assertEquals(1, jLine388.prevDFGEdges.filter { !it.functionSummary }.size)
        assertEquals(
            mutableListOf(ceLine386),
            ((jLine388.prevDFGEdges.singleOrNull {
                        !it.functionSummary && it is ContextSensitiveDataflow
                    } as ContextSensitiveDataflow)
                    .callingContexts
                    .singleOrNull() as? CallingContextOut)
                ?.calls,
        )
        assertEquals(setOf(ceLine386, pArgLine386), jLine388.prevFunctionSummaryDFG.toSet())

        assertEquals(4, pDerefLine388.prevDFGEdges.size)
        // One real DF to the value set by incp
        assertEquals(
            pDerefLeftLine212,
            pDerefLine388.prevDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        !it.functionSummary &&
                        (it.callingContexts.singleOrNull() as? CallingContextOut)?.calls ==
                            mutableListOf(ceLine386)
                }
                ?.start,
        )
        // The partial edge to the input
        assertEquals(
            pDerefLine388.input,
            pDerefLine388.prevDFGEdges
                .singleOrNull { it.granularity is PartialDataflowGranularity<*> }
                ?.start,
        )
        assertEquals(setOf(ceLine386, pArgLine386), pDerefLine388.prevFunctionSummaryDFG.toSet())

        // print Line 394
        assertEquals(1, jLine394.prevDFGEdges.size)
        assertTrue(jLine394.prevDFGEdges.first() !is ContextSensitiveDataflow)
        assertEquals(jLine392, jLine394.prevDFG.singleOrNull())
        assertEquals(literal2, jLine394.fullMemoryValues.singleOrNull())

        assertEquals(2, pDerefLine394.prevDFGEdges.size)
        assertEquals(
            pDerefLine394.input,
            pDerefLine394.prevDFGEdges
                .singleOrNull { it.granularity is PartialDataflowGranularity<*> }
                ?.start,
        )
        assertEquals(
            jLine392,
            pDerefLine394.prevDFGEdges
                .singleOrNull { it.granularity !is PartialDataflowGranularity<*> }
                ?.start,
        )
        assertEquals(literal2, pDerefLine394.fullMemoryValues.singleOrNull())
    }

    @Test
    fun testUnaryOps() {
        val file = File("src/test/resources/pointsToPass/unary_ops.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // References
        val iLine405 =
            tu.allChildren<Reference> {
                    it.name.localName == "i" && it.location?.region?.startLine == 9
                }
                .singleOrNull()
        assertNotNull(iLine405)

        val iLine409 =
            tu.allChildren<Reference> {
                    it.name.localName == "i" && it.location?.region?.startLine == 13
                }
                .singleOrNull()
        assertNotNull(iLine409)

        // UnaryOperators
        val uOPLine403 =
            tu.allChildren<UnaryOperator> { it.location?.region?.startLine == 7 }.singleOrNull()
        assertNotNull(uOPLine403)

        val uOPLine407 =
            tu.allChildren<UnaryOperator> { it.location?.region?.startLine == 11 }.singleOrNull()
        assertNotNull(uOPLine407)

        assertEquals(setOf<Node>(uOPLine407), uOPLine407.fullMemoryValues)

        // Literals
        val literal1 =
            tu.allChildren<Literal<*>> { it.location?.region?.startLine == 4 }.singleOrNull()
        assertNotNull(literal1)

        // printf in Line 405
        assertEquals(2, iLine405.fullMemoryValues.size)
        assertEquals(mutableSetOf<Node>(literal1, uOPLine403), iLine405.fullMemoryValues)

        // printf in Line 409
        assertEquals(1, iLine409.prevDFG.size)
        assertEquals(mutableSetOf<Node>(uOPLine407.input), iLine409.prevDFG)
        assertEquals(1, iLine409.fullMemoryValues.size)
        assertEquals(mutableSetOf<Node>(uOPLine407), iLine409.fullMemoryValues)
    }

    @Test
    fun testShortFS() {
        val file = File("src/test/resources/pointsToPass/short_fs.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Function
        val func = tu.functions["testShortFS"]
        assertNotNull(func)

        // Literals
        val literal0 = func.literals.singleOrNull { it.value as? Int == 0 }
        assertNotNull(literal0)

        val literal3 = tu.functions["set"].literals.singleOrNull { it.value as? Int == 3 }
        assertNotNull(literal3)

        // Declarations
        val iDecl = func.variables["i"]
        assertNotNull(iDecl)

        // References
        val iLine424 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 15 && it.name.localName == "i"
                }
                .singleOrNull()
        assertNotNull(iLine424)

        val jLine424 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 15 && it.name.localName == "j"
                }
                .singleOrNull()
        assertNotNull(jLine424)

        val iLine428 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 19 && it.name.localName == "i"
                }
                .singleOrNull()
        assertNotNull(iLine428)

        val iLine432 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 23 && it.name.localName == "i"
                }
                .singleOrNull()
        assertNotNull(iLine432)

        val iLine436 =
            tu.allChildren<Reference> {
                    it.location?.region?.startLine == 27 && it.name.localName == "i"
                }
                .singleOrNull()
        assertNotNull(iLine436)

        // UnaryOperator
        val binOP =
            tu.allChildren<BinaryOperator> { it.location?.region?.startLine == 4 }.singleOrNull()
        assertNotNull(binOP)

        // Calls
        val addCE1 = func.calls("add")[0]
        assertNotNull(addCE1)

        val addCE2 = func.calls("add")[1]
        assertNotNull(addCE2)

        val addCE3 = func.calls("add")[2]
        assertNotNull(addCE3)

        val setCE = func.calls("set")[0]
        assertNotNull(setCE)

        // Line 422
        assertEquals(1, addCE1.arguments[0].fullMemoryValues.size)
        assertTrue(addCE1.arguments[0].fullMemoryValues.contains(iDecl.memoryAddresses.single()))

        assertEquals(2, addCE1.prevFunctionSummaryDFG.size)
        assertTrue(addCE1.prevFunctionSummaryDFG.contains(literal0))
        assertTrue(addCE1.prevFunctionSummaryDFG.contains(addCE1.arguments[0]))

        // Line 424
        assertEquals(1, iLine424.fullMemoryValues.size)
        assertTrue(iLine424.fullMemoryValues.contains(binOP))
        assertEquals(
            setOf(addCE1, addCE1.arguments[0], addCE1.arguments[1]),
            iLine424.prevFunctionSummaryDFG.toSet(),
        )
        assertEquals(1, addCE1.invokes.size)

        // Line 426
        assertEquals(1, addCE2.arguments[0].fullMemoryValues.size)
        assertTrue(addCE2.arguments[0].fullMemoryValues.contains(iDecl.memoryAddresses.single()))
        assertEquals(
            setOf(addCE2.arguments[0], addCE2.arguments[1]),
            addCE2.prevFunctionSummaryDFG.toSet(),
        )

        // Line 428
        assertEquals(1, iLine428.fullMemoryValues.size)
        assertTrue(iLine428.fullMemoryValues.contains(binOP))
        assertEquals(
            setOf(addCE2, addCE2.arguments[0], addCE2.arguments[1]),
            iLine428.prevFunctionSummaryDFG.toSet(),
        )

        // Line 430
        assertEquals(1, addCE3.arguments[0].fullMemoryValues.size)
        assertTrue(addCE3.arguments[0].fullMemoryValues.contains(iDecl.memoryAddresses.single()))
        assertEquals(2, addCE3.prevFunctionSummaryDFG.size)
        assertTrue(addCE3.prevFunctionSummaryDFG.contains(addCE3.arguments[0]))
        assertTrue(addCE3.prevFunctionSummaryDFG.contains(addCE3.arguments[1]))

        // Line 432
        assertEquals(1, iLine432.fullMemoryValues.size)
        assertTrue(iLine432.fullMemoryValues.contains(binOP))
        assertEquals(
            setOf(addCE3, addCE3.arguments[0], addCE3.arguments[1]),
            iLine432.prevFunctionSummaryDFG.toSet(),
        )

        // Line 434
        assertEquals(1, setCE.arguments[0].fullMemoryValues.size)
        assertTrue(setCE.arguments[0].fullMemoryValues.contains(iDecl.memoryAddresses.single()))
        // No info flows from the parameters to the final result, therefore no shortFS edges
        assertEquals(0, setCE.prevFunctionSummaryDFG.size)

        // Line 436
        assertEquals(1, iLine436.fullMemoryValues.size)
        assertTrue(iLine436.fullMemoryValues.contains(literal3))
        assertEquals(setCE, iLine436.prevFunctionSummaryDFG.singleOrNull())
    }

    @Test
    fun testStrnCopyToDeref() {
        val file = File("src/test/resources/pointsToPass/strncpy_to_deref.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val strncpytoderefFD = tu.functions["strncpytoderef"]
        assertNotNull(strncpytoderefFD)

        val teststrncpyFD = tu.functions["teststrncpy"]
        assertNotNull(teststrncpyFD)

        val cRefLine461 = teststrncpyFD.calls["printf"]?.arguments?.get(1)
        assertNotNull(cRefLine461)

        val bInitializer = teststrncpyFD.variables["b"]?.initializer
        assertNotNull(bInitializer)

        // Final result
        // TODO: This could also be the original value since there is an if
        assertEquals(bInitializer, cRefLine461.memoryValues.singleOrNull())
    }

    @Test
    fun testStackedCallingContexts() {
        val file = File("src/test/resources/pointsToPass/stacked_calling_contexts.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val veryInnerFuncFD = tu.functions["very_inner_func"]
        assertNotNull(veryInnerFuncFD)

        val innerFuncFD = tu.functions["inner_func"]
        assertNotNull(innerFuncFD)

        val outerFuncFD = tu.functions["outer_func"]
        assertNotNull(outerFuncFD)

        val mainFD = tu.functions["teststackedcallingcontexts"]
        assertNotNull(mainFD)

        // References
        val pDerefLine466Left = veryInnerFuncFD.refs[0]
        assertNotNull(pDerefLine466Left)

        val pRefLine466Left = veryInnerFuncFD.refs[1]
        assertNotNull(pRefLine466Left)

        val pDerefLine466Right = veryInnerFuncFD.refs[2]
        assertNotNull(pDerefLine466Right)

        val pRefLine466Right = veryInnerFuncFD.refs[3]
        assertNotNull(pRefLine466Right)

        val iRefLine483 = mainFD.refs[4]
        assertNotNull(iRefLine483)

        val pDerefLine483 = mainFD.refs[5]
        assertNotNull(pDerefLine483)

        // Declarations
        val iDecl = mainFD.variables["i"]
        assertNotNull(iDecl)

        // Calls
        val veryInnerFuncCE = innerFuncFD.calls["very_inner_func"]
        assertNotNull(veryInnerFuncCE)

        val innerFuncCE = outerFuncFD.calls["inner_func"]
        assertNotNull(innerFuncCE)

        val outerFuncCE = mainFD.calls["outer_func"]
        assertNotNull(outerFuncCE)

        // The flow for the deref into the very_inner_func
        val pOuterDerefPMV =
            mainFD.variables["i"]
                ?.nextDFGEdges
                ?.singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(outerFuncCE)
                }
                ?.end
        assertNotNull(pOuterDerefPMV)

        val pInnerDerefPMV =
            pOuterDerefPMV.nextDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(innerFuncCE)
                }
                ?.end
        assertNotNull(pInnerDerefPMV)

        val pVeryInnerDerefPMV =
            pInnerDerefPMV.nextDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(veryInnerFuncCE)
                }
                ?.end
        assertNotNull(pVeryInnerDerefPMV)

        // for the pointer address
        val pOuterPMV =
            outerFuncCE.arguments[0]
                .nextDFGEdges
                .singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(outerFuncCE)
                }
                ?.end
        assertNotNull(pOuterPMV)

        val pInnerPMV =
            pOuterPMV.nextDFG
                .singleOrNull()
                ?.nextDFGEdges
                ?.singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(innerFuncCE)
                }
                ?.end
        assertNotNull(pInnerPMV)

        val pVeryInnerPMV =
            pInnerPMV.nextDFG
                .singleOrNull()
                ?.nextDFGEdges
                ?.singleOrNull {
                    it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls == mutableListOf(veryInnerFuncCE)
                }
                ?.end
        assertNotNull(pVeryInnerPMV)

        assertEquals(mutableSetOf<Node>(pRefLine466Left, pRefLine466Right), pVeryInnerPMV.nextDFG)

        // the flow from the left *p_very_inner to the printf in Line 483
        assertEquals(
            setOf(pDerefLine483, iRefLine483),
            pDerefLine466Left.nextDFGEdges
                .filter {
                    it.granularity is FullDataflowGranularity &&
                        it.derefDepth == null &&
                        it is ContextSensitiveDataflow &&
                        it.callingContexts.singleOrNull()?.calls ==
                            mutableListOf(veryInnerFuncCE, innerFuncCE, outerFuncCE)
                }
                .map { it.end }
                .toSet(),
        )

        // Check ContextSensitive DF between literal 0 in Line 478 and *p in Line 483
        assertEquals(
            1,
            mainFD.literals
                .first()
                .followDFGEdgesUntilHit(
                    collectFailedPaths = false,
                    direction = Forward(GraphToFollow.DFG),
                    sensitivities = OnlyFullDFG + FieldSensitive + ContextSensitive,
                    scope = Interprocedural(),
                    predicate = { it == mainFD.refs[5] },
                )
                .fulfilled
                .size,
        )
    }

    @Test
    fun testGhidra2() {
        val file = File("src/test/resources/pointsToPass/ghidra2.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // FunctionSummaries
        val fdecallkeytoout2 =
            tu.allChildren<Function> { it.name.localName == "ecall_key_to_out2" }.first()
        assertNotNull(fdecallkeytoout2)

        val fsecallkeytoout2 = fdecallkeytoout2.functionSummary
        assertNotNull(fsecallkeytoout2)

        val fssgxecallkeytoout2 =
            tu.allChildren<Function> { it.name.localName == "sgx_ecall_key_to_out2" }
                .first()
                .functionSummary
        assertNotNull(fssgxecallkeytoout2)

        assertEquals(1, fsecallkeytoout2.size)
        assertTrue(fsecallkeytoout2.entries.firstOrNull()?.key is Parameter)
        assertLocalName("outptr", fsecallkeytoout2.entries.firstOrNull()?.key)
        assertEquals(
            2,
            fsecallkeytoout2.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.none { it == true } }
                ?.size,
        )
        assertEquals(
            2,
            fsecallkeytoout2.entries
                .singleOrNull()
                ?.value
                ?.filter { it.properties.any { it == true } }
                ?.size,
        )
        fsecallkeytoout2.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.none { it == true } }
            ?.any { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "CONCAT71" }
            ?.let { assertTrue(it) }
        fsecallkeytoout2.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.none { it == true } }
            ?.any { (it.srcNode as? UnknownMemoryValue)?.name?.toString() == "key._8_8_" }
            ?.let { assertTrue(it) }
        fsecallkeytoout2.entries
            .singleOrNull()
            ?.value
            ?.filter { it.properties.any { it == true } }
            ?.all { it.srcNode == fdecallkeytoout2 }
            ?.let { assertTrue(it) }

        // FunctionSummary of sgx_ecall_key_to_out
        assertEquals(1, fssgxecallkeytoout2.filter { it.key !is Return }.size)
        assertTrue(
            fssgxecallkeytoout2.filter { it.key !is Return }.entries.firstOrNull()?.key is Parameter
        )
        assertLocalName(
            "pms",
            fssgxecallkeytoout2.filter { it.key !is Return }.entries.firstOrNull()?.key,
        )
        // 6: 4 from the in_outptr, and 2 from the in_ucptr
        assertEquals(
            5,
            fssgxecallkeytoout2.filter { it.key !is Return }.entries.firstOrNull()?.value?.size,
        )
        assertEquals(
            4,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { it.properties.none { it == true } }
                ?.size,
        )
        assertEquals(
            1,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { it.properties.any { it == true } }
                ?.size,
        )
        // From the in_outptr: The unknown value from CONCAT71 in Line 497
        assertEquals(
            1,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "CONCAT71" }
                ?.size,
        )
        // From the in_outptr: The unknown value from the global key variable in Line 498
        assertEquals(
            1,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { (it.srcNode as? UnknownMemoryValue)?.name?.toString() == "key._8_8_" }
                ?.size,
        )

        // From the in_ucptr: The literal0 set in Line 548
        val memsetParam1 =
            tu.functions["sgx_ecall_key_to_out2"]
                .calls
                .filter { it.name.localName == "memset" }[1]
                .arguments[1]
        assertNotNull(memsetParam1)

        assertEquals(
            memsetParam1,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.singleOrNull { it.srcNode is Literal<*> }
                ?.srcNode,
        )

        // From the in_ucptr: The deref value of the literal0 set in Line 548 (in case the
        // memcpy_verw_s in Line 554 is called)
        assertEquals(
            1,
            fssgxecallkeytoout2
                .filter { it.key !is Return }
                .entries
                .firstOrNull()
                ?.value
                ?.filter { (it.srcNode as? UnknownMemoryValue)?.name?.localName == "0" }
                ?.size,
        )
    }

    @Test
    fun testFetchingValuesFromGeneralState() {
        val file = File("src/test/resources/EVP_CIPHER_CTX_init.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)
    }

    @Test
    fun testRecursion() {
        val file = File("src/test/resources/pointsToPass/recursion.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)
    }

    @Test
    fun testShortFS2() {
        val file = File("src/test/resources/pointsToPass/short_fs2.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)
        val outerSubFSEntries =
            tu.functions
                .singleOrNull { it.name.localName == "outer_sub" }
                ?.functionSummary
                ?.entries
                ?.singleOrNull()
        assertNotNull(outerSubFSEntries)
        val outerSubShortFSEntries = outerSubFSEntries.value.filter { it.properties.contains(true) }
        // One short FS for the parameter, one for the function itself
        assertEquals(2, outerSubShortFSEntries.size)
    }

    @Test
    fun testCompoundAssignment() {
        val file = File("src/test/resources/pointsToPass/compound_assignment.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)
        val fd = tu.functions["test_compound"]
        assertNotNull(fd)

        val compoundAssign = fd.assigns[2]
        assertNotNull(compoundAssign)

        val prevDFGs = compoundAssign.lhs.single().prevDFG
        assertEquals(3, prevDFGs.size)
        // One DFG edge to the assign, and two to the assignments in the branches
        assertTrue(prevDFGs.contains(fd.assigns[0].lhs.single()))
        assertTrue(prevDFGs.contains(fd.assigns[1].lhs.single()))
        assertTrue(prevDFGs.contains(compoundAssign))
    }

    @Test
    fun testBlockAssignment() {
        val file = File("src/test/resources/pointsToPass/compound_assignment.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)
        val fd = tu.functions["test_compound"]
        assertNotNull(fd)

        val blockAssignment = fd.assigns[3]
        assertNotNull(blockAssignment)

        val rhs = blockAssignment.rhs.single()
        assertNotNull(rhs)
        val prevDFGEndpoints = rhs.collectAllPrevDFGPaths().map { it.nodes.last() }
        assertEquals(prevDFGEndpoints.size, 5)
        // we should have a DFG to all literals assigned to i
        fd.assigns
            .map { it.rhs.single() }
            .filterIsInstance<Literal<*>>()
            .forEach { assertTrue(prevDFGEndpoints.contains(it)) }
        // and to the i in the compound assign
        assertTrue(
            prevDFGEndpoints.contains(fd.assigns.single { it.isCompoundAssignment }.lhs.single())
        )
    }

    @Test
    fun testLoopSensitivity() {
        val file = File("src/test/resources/pointsToPass/loop_sensitivity.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        val fd = tu.functions["loop_sensitivity"]
        assertNotNull(fd)

        val printedA = fd.calls[0].arguments[1]
        assertNotNull(printedA)

        val aDecl = fd.variables[0]
        assertNotNull(aDecl)

        val aRefIf = fd.refs.filter { it.name.localName == "a" }[0]
        assertNotNull(aRefIf)

        val aRefElse = fd.refs.filter { it.name.localName == "a" }[2]
        assertNotNull(aRefElse)

        assertEquals(printedA.prevDFG.toSet(), setOf(aDecl, aRefIf, aRefElse))
    }

    @Test
    fun testArrayInitializer() {
        val file = File("src/test/resources/pointsToPass/arrayinitializer.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        val testFD = tu.functions["test_array_initializer"]
        assertNotNull(testFD)

        val numbers0 = testFD.allChildren<Subscription>()[0]
        assertNotNull(numbers0)

        val unknownAssigns0 = testFD.allChildren<Subscription>()[1]
        assertNotNull(unknownAssigns0)

        val knownAssigns0 = testFD.allChildren<Subscription>()[2]
        assertNotNull(knownAssigns0)

        val numbersInitFirstElement = testFD.literals[0]
        assertNotNull(numbersInitFirstElement)

        val unknownAssignsAssign1 = testFD.assignments[2]
        assertNotNull(unknownAssignsAssign1)
        val unknownAssignsAssign2 = testFD.assignments[3]
        assertNotNull(unknownAssignsAssign2)

        val knownAssignsAssign2 = testFD.assignments[6]
        assertNotNull(knownAssignsAssign2)
        val knownAssignsAssign3 = testFD.assignments[7]
        assertNotNull(knownAssignsAssign3)

        // We initialized numbers with a set of static literals. Hence, while numbers[0] prevFullDFG
        // should point to the literal, it's base prevFullDFG points to the lastwrite, which is the
        // variable declaration
        assertEquals(numbersInitFirstElement, numbers0.prevFullDFG.single())
        assertEquals(testFD.variables["numbers"], numbers0.base.prevFullDFG.singleOrNull())

        // unknown_assigns was initialized with a constructor, but we don't know the struct, so we
        // expect a prevDFG edge to every lastWrite of a field, which are the two targets of the
        // assigns
        assertEquals(
            setOf(unknownAssignsAssign1.target as Node, unknownAssignsAssign2.target as Node),
            unknownAssigns0.prevFullDFG.toSet(),
        )
        // The base of unknownAssigns0 points to its variable declaration
        // TODO: We could also check for the partial DFG Edges
        assertEquals(
            tu.variables("unknown_assigns").single(),
            unknownAssigns0.base.prevFullDFG.singleOrNull(),
        )

        // For known_assigns, we know the struct, so we expect the prevDFG edge to point to the
        // lastWrite of the first element
        assertEquals(knownAssignsAssign2.target as Node, knownAssigns0.prevFullDFG.singleOrNull())
        // The base of the known_assigns points to its variable declaration
        // TODO: We could also check for the partial DFG Edges
        assertEquals(
            tu.variables("known_assigns").single(),
            knownAssigns0.base.prevFullDFG.singleOrNull(),
        )
    }

    @Test
    fun testPMVDataflows() {
        val file = File("src/test/resources/pointsToPass/pmvdataflows.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        val fD = tu.functions["test_PMV_flows"]
        assertNotNull(fD)

        val lastvVar7 = fD.refs[9]
        assertNotNull(lastvVar7)

        // We expect exactly one DFG from the derefderefPMV of the "main" function to the vVar7 in
        // the printf
        val paths = lastvVar7.collectAllPrevFullDFGPaths()
        assertEquals(
            1,
            paths
                .map { it.nodes.last() }
                .filter {
                    (it as? ParameterMemoryValue)?.name?.toString() ==
                        "test_PMV_flows.param_1.derefderefvalue"
                }
                .toSet()
                .size,
        )
    }

    @Test
    fun testFunctionSummaryDerefs() {
        val file = File("src/test/resources/pointsToPass/pointerderefs.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val testFunc = tu.functions["testPointerDerefDFs"]
        assertNotNull(testFunc)

        val freeFunc = tu.functions["free"]
        assertNotNull(freeFunc)

        val fooFunc = tu.functions["foo"]
        assertNotNull(fooFunc)

        val printStuffFunc = tu.functions["printstuff"]
        assertNotNull(printStuffFunc)

        val barFunc = tu.functions["bar"]
        assertNotNull(barFunc)

        // Calls
        val printStuffCall = testFunc.calls["printstuff"]
        assertNotNull(printStuffCall)

        val fooCall = testFunc.calls["foo"]
        assertNotNull(fooCall)

        val freeCall = testFunc.calls["free"]
        assertNotNull(freeCall)

        val barCall = testFunc.calls["bar"]
        assertNotNull(barCall)

        // The printf in printstuff
        val innerprintfCall = printStuffFunc.calls["printf"]
        assertNotNull(innerprintfCall)

        // Parameters and PMVs
        val fooParam = fooFunc.parameters.single()
        assertNotNull(fooParam)
        val fooDerefPMV = fooParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(fooDerefPMV)

        val freeParam = freeFunc.parameters[0]
        val freeDerefPMV = freeParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(freeDerefPMV)

        val barParam = barFunc.parameters[0]
        val barDerefPMV = barParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(barDerefPMV)

        val printStuffParam = printStuffFunc.parameters.single()
        val printStuffDerefPMV =
            printStuffParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(printStuffDerefPMV)
        val printStuffDerefDerefPMV =
            printStuffParam.memoryValues.singleOrNull { it.name.localName == "derefderefvalue" }
        assertNotNull(printStuffDerefDerefPMV)

        // Arguments
        val printStuffArg = printStuffCall.arguments[0]
        assertNotNull(printStuffArg)
        assertTrue(printStuffArg is PointerReference)

        val printfArg = testFunc.calls("printf").single().arguments[1]
        assertNotNull(printfArg)

        val fooArg = fooCall.arguments.single()
        assertNotNull(fooArg)

        val barArg = barCall.arguments.single()
        assertNotNull(barArg)

        val innerprintfArg = innerprintfCall.arguments[1]
        assertNotNull(innerprintfArg)

        // Actual tests
        // First the easier things. For the call to the function foo, we except the lhs of the
        // assign to point to the derefPMV
        assertEquals(fooArg, fooParam.prevFullDFG.singleOrNull())
        assertEquals(
            testFunc.assignments[1].target as? Node,
            fooDerefPMV.prevFullDFG.singleOrNull(),
        )

        // Next the call to free
        // We hardcoded that there should be an unknownMemoryValue "freedMemory" coming into the
        // DerefPMV
        assertLocalName(
            "freedMemory",
            (freeDerefPMV.prevDFGEdges.singleOrNull {
                    it !is ContextSensitiveDataflow &&
                        it.granularity is FullDataflowGranularity &&
                        it.start is UnknownMemoryValue
                } as Dataflow)
                .start,
        )

        // At the printf, the *p should have as prevDFG free's derefPMV, while
        // the p should have the variable as it has not been changed
        assertEquals(freeDerefPMV, printfArg.prevFullDFG.singleOrNull())
        assertEquals(
            testFunc.variables["p"],
            (printfArg as PointerDereference).input.prevFullDFG.singleOrNull(),
        )

        // The slightly tricky stuff, the call to bar after the free
        /* We except the following incoming DFG-Edges into the bar call:
         1) The Reference p to the param0
         2) free's PMVderefValue that assigns the UnknownMemoryValue(freedMemory) to the param's deref PMV
        */
        assertEquals(barArg, barParam.prevFullDFG.singleOrNull())
        assertEquals(freeDerefPMV, barDerefPMV.prevFullDFG.singleOrNull())

        // The very tricky stuff, the call to printstuff after the free
        /* We except the following incoming DFG-Edges into the printcall:
          1) The pointerReference &p to the param0
          2) The variable p to the param's deref PMV
          3) ? to the param's derefderef PMV
        */
        // 1) the argument (&p) from the call points to the param
        assertEquals(printStuffCall.arguments[0], printStuffParam.prevDFG.singleOrNull())

        // the variable param of the free function points to the derefvalue
        assertEquals(testFunc.variables["p"], printStuffDerefPMV.prevDFG.singleOrNull())

        // The nextDFG edge of free's DerefPMV points to the printFuncs first param's derefderefPMV
        assertEquals(freeDerefPMV, printStuffDerefDerefPMV.prevDFG.singleOrNull())

        // Now we are in the printstuff function
        // The *s in the rhs of the assignment
        val sPointerDerefence = printStuffFunc.assignments.single().value
        assertNotNull(sPointerDerefence)

        assertEquals(printStuffDerefPMV, sPointerDerefence.prevFullDFG.single())
        assertEquals(printStuffDerefDerefPMV, innerprintfArg.prevFullDFG.singleOrNull())
    }

    @Test
    fun testMemberArguments() {
        val file = File("src/test/resources/pointsToPass/memberarguments.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val testFunc = tu.functions["testMemberArg"]
        assertNotNull(testFunc)

        val strlcpyFunc = tu.functions["strlcpy"]
        assertNotNull(strlcpyFunc)

        // Calls
        val printfCall1 = testFunc.calls("printf")[0]
        assertNotNull(printfCall1)

        val printfCall2 = testFunc.calls("printf")[1]
        assertNotNull(printfCall2)

        val strlcpyCall = testFunc.calls["strlcpy"]
        assertNotNull(strlcpyCall)

        val memsetCall = testFunc.calls["memset"]
        assertNotNull(memsetCall)

        val memsetFunc = memsetCall.invokes.single()
        assertNotNull(memsetFunc)

        // Args
        val printf1Arg = printfCall1.arguments[1]
        assertNotNull(printf1Arg)

        val printf2Arg1 = printfCall2.arguments[1]
        assertNotNull(printf2Arg1)

        val printf2Arg2 = printfCall2.arguments[2]
        assertNotNull(printf2Arg2)

        val strlcpySrcArg = strlcpyCall.arguments[1]
        assertNotNull(strlcpySrcArg)

        val strlcpyDstArg = strlcpyCall.arguments[0]
        assertNotNull(strlcpyDstArg)

        val strlcpyDstArgBase = (removePossibleCasts(strlcpyDstArg) as? MemberAccess)?.base
        assertNotNull(strlcpyDstArgBase)

        val strlcpyDstArgBaseBase = (strlcpyDstArgBase as? MemberAccess)?.base
        assertNotNull(strlcpyDstArgBaseBase)

        val memsetDstArg = memsetCall.arguments[0]
        assertNotNull(memsetDstArg)

        // Params and PMVs
        val testFuncParam = testFunc.parameters.single()

        val testFuncDerefPMV =
            testFuncParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(testFuncDerefPMV)

        // The returned PointerReference
        val finalConfPointerReference = testFunc.returns.single().returnValue as? PointerReference
        assertNotNull(finalConfPointerReference)

        val memsetDstParam = memsetFunc.parameters[0]
        val memsetDstDerefPMV =
            memsetDstParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }

        val strlDstParam = strlcpyFunc.parameters[0]
        val strlDstDerefPMV =
            strlDstParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(strlDstDerefPMV)

        // Actual tests
        // For the arg of the printf, we except a Full prevDFG to the variable. Additionally, due to
        // the memset, we expect 3 DEREF_VALUE edges:
        // One full, one to the "st.s" and one to the "st" field.
        // Note: Since we don't know much about conf_t, all member accesses resolve to the same
        // address, causing the 3 different edges to the same value
        assertEquals(4, printf1Arg.prevDFG.size)
        assertEquals(testFunc.variables["conf"], printf1Arg.prevFullDFG.singleOrNull())
        assertEquals(
            memsetDstDerefPMV,
            printf1Arg.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE &&
                        it.granularity is FullDataflowGranularity
                }
                ?.start,
        )
        assertEquals(
            memsetDstDerefPMV,
            printf1Arg.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st"
                }
                ?.start,
        )
        assertEquals(
            memsetDstDerefPMV,
            printf1Arg.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st.s"
                }
                ?.start,
        )

        // The 2nd argument to strlcpy should have a prevDFG with FieldGranularity to its base. From
        // there, we expect a Full DFG to the PMV derefvalue of parameter c
        assertEquals(
            testFuncDerefPMV,
            (strlcpySrcArg.prevDFGEdges.singleOrNull { it.granularity is FieldDataflowGranularity }
                    as Dataflow)
                .start
                .prevFullDFG
                .single(),
        )

        // For the 2nd printf, we except the prevFullDFG of the `conf` to point to the variable
        // "conf". Additionally, as above, we except 3 DEREF_VALUE edges with different
        // granularities.
        assertEquals(4, printf2Arg1.prevDFG.size)
        assertEquals(testFunc.variables["conf"], printf2Arg1.prevFullDFG.singleOrNull())
        assertEquals(
            strlDstDerefPMV,
            printf2Arg1.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall && it.granularity is FullDataflowGranularity
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            printf2Arg1.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st"
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            printf2Arg1.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st.s"
                }
                .start,
        )

        // conf.st has as prevFullDFG the field declaration
        // Additionally, we expect: One FieldGranularityEdge to the base and the same 3 DEREF_VALUE
        // edges as for conf. Note that 2 (a full and a partial for ".st" would be enough, but as
        // noted above, they all point to the same memory address, so they get the same DFG edges
        //
        assertEquals(5, printf2Arg2.prevDFG.size)
        assertEquals(tu.fields["st"], printf2Arg2.prevFullDFG.singleOrNull())
        assertEquals(
            (printf2Arg2 as MemberAccess).base as Node,
            (printf2Arg2.prevDFGEdges.singleOrNull { it.granularity is FieldDataflowGranularity }
                    as Dataflow)
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            printf2Arg2.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall && it.granularity is FullDataflowGranularity
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            printf2Arg2.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st"
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            printf2Arg2.prevDFGEdges
                .single {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == strlcpyCall &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st.s"
                }
                .start,
        )

        // The returned pointerreference has 6 prevDFG edges
        // a full one to the memory address of conf
        // a DEREF-VALUE edge to the variable declaration of conf
        // a pointerReference granularity edge to the input
        // 3 DEREF-DEREF-VALUE edges to the param of strlcpy
        assertEquals(6, finalConfPointerReference.prevDFG.size)
        assertEquals(
            finalConfPointerReference.input.memoryAddresses.single(),
            finalConfPointerReference.prevFullDFG.singleOrNull(),
        )
        assertEquals(
            finalConfPointerReference.input,
            finalConfPointerReference.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "PointerReference"
                }
                ?.start,
        )
        assertEquals(
            strlDstDerefPMV,
            finalConfPointerReference.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE &&
                        it.granularity is FullDataflowGranularity
                }
                ?.start,
        )
        assertEquals(
            strlDstDerefPMV,
            finalConfPointerReference.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st"
                }
                ?.start,
        )
        assertEquals(
            strlDstDerefPMV,
            finalConfPointerReference.prevDFGEdges
                .singleOrNull {
                    it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE &&
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "st.s"
                }
                ?.start,
        )
    }

    @Test
    fun testRealCode() {
        val file = File("src/test/resources/pointsToPass/realcode.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val testFunc = tu.functions["real_code"]
        assertNotNull(testFunc)

        val strlcpyFunc = tu.functions["strlcpy"]
        assertNotNull(strlcpyFunc)

        val memsetFunc = tu.functions["memset"]
        assertNotNull(memsetFunc)

        val mainFunc = tu.functions["main"]
        assertNotNull(mainFunc)

        // Calls
        val scCall = testFunc.calls["sc"]
        assertNotNull(scCall)

        val strlcpy1Call = testFunc.calls("strlcpy")[0]
        assertNotNull(strlcpy1Call)

        val strlcpy2Call = testFunc.calls("strlcpy")[1]
        assertNotNull(strlcpy2Call)

        val memset1Call = testFunc.calls("memset")[0]
        assertNotNull(memset1Call)

        val memset2Call = testFunc.calls("memset")[1]
        assertNotNull(memset2Call)

        val realCodeCall = mainFunc.calls["real_code"]
        assertNotNull(realCodeCall)

        // Call Args
        val scArg2 = scCall.arguments[1]
        assertNotNull(scArg2)

        val strlcpy2DstArg = strlcpy2Call.arguments[0]
        assertNotNull(strlcpy2DstArg)
        val strlcpy2DstArgBase = (removePossibleCasts(strlcpy2DstArg) as? MemberAccess)?.base
        assertNotNull(strlcpy2DstArgBase)
        val strlcpy2DstArgBaseBase = (strlcpy2DstArgBase as? MemberAccess)?.base
        assertNotNull(strlcpy2DstArgBaseBase)

        val strlcpy2SrcArg = strlcpy2Call.arguments[1]
        assertNotNull(strlcpy2SrcArg)

        val realCodeCallArg = realCodeCall.arguments.single()
        val realCodeCallArgInput = (realCodeCallArg as? PointerReference)?.input
        assertNotNull(realCodeCallArgInput)

        // Params and PMVs
        val testFuncParam = testFunc.parameters.single()
        val testFuncDerefPMV =
            testFuncParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }

        val strlDstParam = strlcpyFunc.parameters[0]
        val strlDstDerefPMV =
            strlDstParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(strlDstDerefPMV)

        val strlSrcParam = strlcpyFunc.parameters[1]
        val strlSrcDerefPMV =
            strlSrcParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(strlSrcDerefPMV)

        val realCodeParam = testFunc.parameters.single()
        val realCodeDerefPMV =
            realCodeParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(realCodeDerefPMV)
        val realCodeDerefDerefPMV =
            realCodeParam.memoryValues.singleOrNull { it.name.localName == "derefderefvalue" }
        assertNotNull(realCodeDerefDerefPMV)

        val mainFuncArgv = mainFunc.parameters.last()
        val mainFuncArgvDerefDerefPMV =
            mainFuncArgv.memoryValues.singleOrNull { it.name.localName == "derefderefvalue" }
        assertNotNull(realCodeDerefDerefPMV)

        // Other stuff
        val bdgh1 = testFunc.assignments[2].target as? MemberAccess
        assertNotNull(bdgh1)
        val bdg1 = bdgh1.base as? MemberAccess
        assertNotNull(bdg1)
        val bd1 = bdg1.base as? MemberAccess
        assertNotNull(bd1)
        val b1 = bd1.base
        assertNotNull(b1)

        // The base of the 2nd write to credentials within the constructor
        val credentialLastWrite = mainFunc.refs[4]
        val credentialAssign1 = mainFunc.assigns[0]
        val credentialAssign2 = mainFunc.assigns[1]
        assertEquals(credentialAssign2, (credentialLastWrite.astParent as? MemberAccess)?.astParent)

        // Actual tests
        // From all MemberAccesses a-><Something>, we except a prevDFG at FieldGranularity to their
        // base, and from there to the parameter a
        assertEquals(
            setOf(testFuncDerefPMV),
            testFunc
                .allChildren<MemberAccess> { it.base.name.localName == "a" }
                .mapNotNull {
                    it.prevDFGEdges
                        .singleOrNull { it.granularity is FieldDataflowGranularity }
                        ?.start
                        ?.prevFullDFG
                }
                .flatten()
                .toSet(),
        )

        // Let's analyze the assign after the strlcpy. Here, both the b and the b.d should have 2
        // partial prevDFGto to the strlcpy dstParam
        // Note: Since we only detect the first subaccess (so b.d in this case), we don't have a
        // prevDFG Edge to the strlcpy in Line 11 from here
        // TODO: We have deref(deref)value edges to the strlcpy PMV, not sure if this makes sense
        // Start with b
        // 3 edges: The full to the variable, the fieldgranularity and three derefvalue edges, which
        // all point to the PMV of strlcpy
        // TODO: shouldn't b also have partial edges to other previous writes such as the other
        // strlcpy?
        assertEquals(5, b1.prevDFG.size)
        assertEquals(testFunc.variables("b").single(), b1.prevFullDFG.single())
        assertEquals(
            bd1,
            b1.prevDFGEdges.single { (it.granularity is FieldDataflowGranularity) }.start,
        )
        assertEquals(3, b1.prevDFGEdges.filter { it.derefDepth != null }.size)
        assertEquals(
            strlDstDerefPMV,
            b1.prevDFGEdges
                .single {
                    it.granularity is FullDataflowGranularity &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            b1.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "d" &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )
        assertEquals(
            strlDstDerefPMV,
            b1.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "d.f" &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )
        // Now the b.d
        // We have 5 edges:
        // A full to the field declaration and another full to the member b.d.g in this line
        // TODO: (not sure where the prevDFG to the member is coming from)
        // Additionally, the same current-deref-value edges as for b.
        assertEquals(5, bd1.prevDFGEdges.size)
        assertContains(bd1.prevFullDFG, tu.fields["d"] as Field)
        assertEquals(
            strlDstDerefPMV,
            bd1.prevDFGEdges
                .single {
                    it.granularity is FullDataflowGranularity &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )

        assertEquals(
            strlDstDerefPMV,
            bd1.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "d" &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )
        // For "f", we have no edge to the memset in Line 13 b/c the edge is overwritten by the
        // strlcpy in Line 16
        assertEquals(
            strlDstDerefPMV,
            bd1.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "d.f" &&
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.single() == strlcpy2Call
                }
                .start,
        )

        // Back in the main function, let's check the prevDFGs from the PointerReference argument to
        // real_code
        // For the argument itself, the prevFullDFG is the memoryAddress from credentials
        assertLocalName(
            "credentials",
            realCodeCallArg.prevFullDFG.singleOrNull { it is MemoryAddress },
        )
        // For the argument's input we have 6 prevDFG edges
        // + The prevFullDFG is the variable
        // + 2 partial ones to the bases of the writes in the constructor
        // + 2 current-deref-value edges to the lhs in the constructor, since dereferencing
        // credentials should
        // bring us to the first element in the struct, and since we don't know the struct, we
        // create dfg-edges to all of them
        // + a current-deref-deref-value to argv
        assertEquals(6, realCodeCallArgInput.prevDFG.size)
        assertEquals(
            mainFunc.variables("credentials").single(),
            realCodeCallArgInput.prevFullDFG.singleOrNull(),
        )
        assertEquals(
            (credentialAssign1.lhs.single() as? MemberAccess)?.base as Node,
            realCodeCallArgInput.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "ssid"
                }
                .start,
        )
        assertEquals(
            (credentialAssign2.lhs.single() as? MemberAccess)?.base as Node,
            realCodeCallArgInput.prevDFGEdges
                .single {
                    ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                        ?.name
                        ?.localName == "pswd"
                }
                .start,
        )
        assertEquals(
            mutableSetOf<Node>(credentialAssign1.lhs.single(), credentialAssign2.lhs.single()),
            realCodeCallArgInput.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                .mapTo(mutableSetOf()) { it.start },
        )
        assertEquals(
            mainFuncArgvDerefDerefPMV,
            realCodeCallArgInput.prevDFGEdges
                .single { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .start,
        )

        // The derefPMV has 3 prevFullDFG edges: The variable, and also the edges of the partial
        // writes
        // TODO: the partial writes should have a partial Granularity
        assertEquals(
            setOf(
                mainFunc.variables("credentials").single(),
                (credentialAssign1.lhs.single() as MemberAccess).base,
                (credentialAssign2.lhs.single() as MemberAccess).base,
            ),
            realCodeDerefPMV.prevFullDFG.toSet(),
        )

        // The derefderefPMV and the currentderefderefValues of the argument point to both
        // memberAccesses, as the struct is unknown
        assertEquals(
            setOf(
                credentialAssign1.lhs.singleOrNull() as Node,
                credentialAssign2.lhs.singleOrNull() as Node,
            ),
            realCodeDerefDerefPMV.prevFullDFG.toSet(),
        )

        assertEquals(
            setOf(
                credentialAssign1.lhs.singleOrNull() as Node,
                credentialAssign2.lhs.singleOrNull() as Node,
            ),
            realCodeCallArg.prevDFGEdges
                .filter { it.derefDepth == PointerAccess.CURRENT_DEREF_DEREF_VALUE }
                .map { it.start }
                .toSet(),
        )

        // The final test: We should now have a DFG-Path from the 2nd argument of the sc Call to the
        // argv Parameter of main
        assertTrue(
            (scArg2.collectAllPrevDFGPaths().map { it.nodes.last() }.toSet() as LinkedHashSet<*>)
                .contains(mainFunc.parameters[1])
        )
    }

    @Test
    fun testStructReference() {
        val file = File("src/test/resources/pointsToPass/structreference.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val testFunc = tu.functions["CWE416_Use_After_Free__malloc_free_struct_07_bad"]
        assertNotNull(testFunc)

        val printStructLineFunc = tu.functions["printStructLine"]
        assertNotNull(printStructLineFunc)

        val freeFunc = tu.functions["free"]
        assertNotNull(freeFunc)

        // Calls
        val printStructLineCall = testFunc.calls["printStructLine"]
        assertNotNull(printStructLineCall)

        val freeCall = testFunc.calls["free"]
        assertNotNull(freeCall)

        // Args
        val printStructLineArg = printStructLineCall.arguments.single()
        val printStructLineArgInput = (printStructLineArg as? PointerReference)?.input
        val printStructLineArgBase = (printStructLineArgInput as? Subscription)?.base
        assertNotNull(printStructLineArgBase)

        // Parameters and PMVs
        val printStructLineParam = printStructLineFunc.parameters.single()

        val printStructLineDerefPMV =
            printStructLineParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(printStructLineDerefPMV)

        val freeParam = freeFunc.parameters.single()
        val freeDerefPMV = freeParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }

        // Stuff
        val dataIIntOneLine23 = testFunc.assignments[3].target as? MemberAccess
        assertNotNull(dataIIntOneLine23)

        val dataIIntTwoLine24 = testFunc.assignments[4].target as? MemberAccess
        assertNotNull(dataIIntTwoLine24)

        val dataLine17 = testFunc.assignments[2].target
        assertNotNull(dataLine17)

        val dataLine14 = testFunc.assignments[1].target
        assertNotNull(dataLine14)

        val IindexLine23 = testFunc.refs("i")[0]
        assertNotNull(IindexLine23)

        val IindexLine24 = testFunc.refs("i")[1]
        assertNotNull(IindexLine24)

        // We except the following DFG-Edges for the printStructLine Call
        // 2) The argument has a DFG-Edge to the param
        // 3) The currentderefvalue edge of the arg is the derefValue of free

        // 1) the argument as well as data have 4 prevDFG edges:
        //   + a ContextSensitive deref_deref_value to the PMVDerefValue of free
        // TODO: If we are being picky, since the partial edge points to "i", should we really have
        // both partials?
        //   + a partial one to the base of the write to data[i].intOne in Line 24
        //   + a partial one to the base of the write to data[i].intTwo in Line 245
        //   + a Full one to the real initialization (Line 17)
        //   + a Full one to the initialization to null ( Line 14)
        // First the checks for data
        assertEquals(5, printStructLineArgBase.prevDFG.size)
        assertEquals(2, printStructLineArgBase.prevFullDFG.size)
        assertEquals(
            freeDerefPMV,
            printStructLineArgBase.prevDFGEdges
                .singleOrNull {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == freeCall && it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE
                }
                ?.start,
        )
        assertEquals(
            (dataIIntOneLine23.base as? Subscription)?.arrayExpression,
            printStructLineArgBase.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        IindexLine23
                }
                ?.start,
        )
        assertEquals(
            (dataIIntTwoLine24.base as? Subscription)?.arrayExpression,
            printStructLineArgBase.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        IindexLine24
                }
                ?.start,
        )

        assertNotNull(printStructLineArgBase.prevDFG.singleOrNull { it == dataLine17 })
        assertNotNull(printStructLineArgBase.prevDFG.singleOrNull { it == dataLine14 })

        // Now the same for the argument. Here we have an additional pointerReference-Edge
        assertEquals(6, printStructLineArg.prevDFG.size)
        assertEquals(
            freeDerefPMV,
            printStructLineArg.prevDFGEdges
                .singleOrNull {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == freeCall
                }
                ?.start,
        )
        assertEquals(
            (dataIIntOneLine23.base as? Subscription)?.arrayExpression,
            printStructLineArg.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        IindexLine23
                }
                ?.start,
        )
        assertEquals(
            (dataIIntTwoLine24.base as? Subscription)?.arrayExpression,
            printStructLineArg.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        IindexLine24
                }
                ?.start,
        )
        assertNotNull(printStructLineArg.prevDFG.singleOrNull { it == dataLine17 })
        assertNotNull(printStructLineArg.prevDFG.singleOrNull { it == dataLine14 })
        assertEquals(
            printStructLineArg.input,
            printStructLineArg.prevDFGEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "PointerReference"
                }
                ?.start,
        )

        // For data[0], we expect the following prevDFG Edges:
        // 1) The fullprevDFG to the PMVDerefValue of free (and to the original assignment in Line
        // 14 if we didn't enter the if in Line 15)
        // 2) the index prevDFG
        assertTrue(printStructLineArgInput.prevFullDFG.contains(freeDerefPMV))
        assertEquals(
            1,
            printStructLineArgInput.prevDFGEdges
                .filter { it.granularity !is FullDataflowGranularity }
                .size,
        )
    }

    @Test
    fun testDeleteDoesNotBecomePrevDfgOfPointerRead() {
        val file = File("src/test/resources/simpleDelete.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }

        assertNotNull(tu)

        val xInit =
            tu.refs.singleOrNull { it.name.localName == "x" && it.location?.region?.startLine == 6 }
        assertNotNull(xInit)
        val xAssign =
            tu.refs.singleOrNull {
                it is PointerDereference &&
                    it.name.localName == "x" &&
                    it.location?.region?.startLine == 7
            }
        assertNotNull(xAssign)
        val xAssignInput =
            tu.refs.singleOrNull {
                it !is PointerDereference &&
                    it.name.localName == "x" &&
                    it.location?.region?.startLine == 7
            }
        assertNotNull(xAssignInput)
        val xRefDelete =
            tu.refs.singleOrNull { it.name.localName == "x" && it.location?.region?.startLine == 8 }
        assertNotNull(xRefDelete)
        val xDerefUse =
            tu.refs.singleOrNull {
                it is PointerDereference &&
                    it.name.localName == "x" &&
                    it.location?.region?.startLine == 10
            }
        assertNotNull(xDerefUse)
        val delete = tu.allChildren<Delete>().singleOrNull()
        assertNotNull(delete)

        // From the assign to X, we except no prevDFG edges expect the rhs b/c the value is written
        // to
        assertTrue(xInit.prevDFG.singleOrNull() is New)

        // From the assign to x*, we expect a single prevFullDFG to the rhs
        // It's input has one prevFullDFG, which points to the init in Line 6
        assertEquals(1, xAssign.prevFullDFG.filter { (it as? Literal<*>)?.value == 5L }.size)
        assertEquals(xInit, xAssignInput.prevDFG.singleOrNull())

        // The x handed to delete has one prevFullDFG to the init
        assertEquals(xInit, xRefDelete.prevFullDFG.singleOrNull())
        // Its currentderefValue points to the 5LL
        assertEquals(
            xAssign,
            xRefDelete.prevDFGEdges
                .singleOrNull { it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE }
                ?.start,
        )

        assertContains(delete.nextDFG, xDerefUse)

        assertTrue(xInit !in delete.nextDFG)
        assertTrue(xInit !in xRefDelete.nextDFG)
        assertTrue(xAssignInput !in delete.nextDFG)
        assertTrue(xAssignInput !in xRefDelete.nextDFG)

        assertContains(xDerefUse.prevDFG, delete)
    }

    @Test
    fun testCreationOfPMVsForWrongTypes() {
        val file = File("src/test/resources/pointsToPass/freeint.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }

        assertNotNull(tu)

        // Functions
        val freeFunc = tu.functions["free"]
        assertNotNull(freeFunc)

        // Params and PMVs
        val freeParam = freeFunc.parameters.single()
        val freeDerefPMV = freeParam.memoryValues.singleOrNull { it.name.localName == "derefvalue" }
        assertNotNull(freeDerefPMV)

        // Usually we wouldn't calculate a PMV for the free function b/c we hand it an int
        // However, since we have a (hardcoded) FS expecting a PMV we expect the defined DF to the
        // UMV(freedMemory)
        // nevertheless
        assertTrue(
            (freeDerefPMV as ParameterMemoryValue).prevFullDFG.any {
                (it as? UnknownMemoryValue)?.name?.localName == "freedMemory"
            }
        )
    }

    @Test
    fun testStructureParameter() {
        val file = File("src/test/resources/pointsToPass/structures.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }

        assertNotNull(tu)

        // Functions
        val mainFunc = tu.functions["CWE416_Use_After_Free__malloc_free_struct_64_bad"]
        assertNotNull(mainFunc)

        val badFunc = tu.functions["CWE416_Use_After_Free__malloc_free_struct_64b_badSink"]
        assertNotNull(badFunc)

        val freeFunc = tu.functions["free"]
        assertNotNull(freeFunc)

        val printFunc = tu.functions["printStructLine"]
        assertNotNull(printFunc)

        // Parameters and PMVs
        val badParam = badFunc.parameters.single()
        val badDerefPMV =
            badParam.memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(badDerefPMV)
        val badDerefDerefPMV =
            badParam.memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefderefvalue"
                }
                ?.start
        assertNotNull(badDerefDerefPMV)

        val freeParam = freeFunc.parameters.single()
        val freeDerefPMV =
            freeParam.memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(freeDerefPMV)

        // The actual test. We expect a DF from free's DerefPMV to the two PointerDerefences in
        // printStructLine
        val endNodes = freeDerefPMV.collectAllNextFullDFGPaths().map { it.nodes.last() }.toSet()
        // Size 3: The two derefs plus the Subscription that is the call argument
        assertEquals(3, endNodes.size)
        printFunc.allChildren<PointerDereference>().forEach { deref ->
            assertContains(endNodes, deref)
        }
    }

    @Test
    fun testReturnedDerefs() {
        val file = File("src/test/resources/pointsToPass/returnfree.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val testFunc = tu.functions("returnfreed").single()
        val mainFunc = tu.functions("main").single()

        // Calls
        val printfCall2 = mainFunc.calls("printf")[1]
        assertNotNull(printfCall2)

        val printfCall3 = mainFunc.calls("printf")[2]
        assertNotNull(printfCall3)

        val testCall2 = mainFunc.calls("returnfreed")[1]
        assertNotNull(testCall2)

        // Stuff
        val testFuncFS = testFunc.functionSummary
        val pointerDerefLine22 = printfCall2.arguments[2]
        assertNotNull(pointerDerefLine22)

        val pointerDerefLine23 = printfCall3.arguments[1]
        assertNotNull(pointerDerefLine23)

        // The actual tests

        // We expect the FS to contain two keys, one for each return.
        assertEquals(2, testFuncFS.entries.size)
        // This return in Line 11 has 2 values, the malloc at depth 0 and the
        // hardcoded UMV freedMemory at
        // depth 1
        val return2Entry = testFuncFS.entries.singleOrNull { it.key === testFunc.returns[1] }
        assertNotNull(return2Entry)
        assertEquals(2, return2Entry.value.size)
        assertLocalName(
            "malloc",
            return2Entry.value.single { it.destValueDepth == 1 }.srcNode as? UnknownMemoryValue,
        )
        assertLocalName(
            "freedMemory",
            return2Entry.value.single { it.destValueDepth == 2 }.srcNode as? UnknownMemoryValue,
        )

        // The argument to the 2nd printf call should have as deref value the UMV(freedMemory)
        // written by the test function
        assertEquals(
            "free.charPtr0.derefvalue",
            (printfCall2.arguments[1]
                    .prevDFGEdges
                    .singleOrNull {
                        (it as? ContextSensitiveDataflow)
                            ?.callingContexts
                            ?.singleOrNull()
                            ?.calls
                            ?.any { it === testCall2 } == true &&
                            it.derefDepth == PointerAccess.CURRENT_DEREF_VALUE
                    }
                    ?.start as? ParameterMemoryValue)
                ?.name
                ?.toString(),
        )

        // The pointerDeref in the 2nd printf has to prevFullDFGs: The freedMemoryValue and the UMV
        // of NULL
        assertEquals(2, pointerDerefLine22.prevFullDFG.size)
        assertEquals(
            "free.charPtr0.derefvalue",
            pointerDerefLine22.prevFullDFG
                .singleOrNull { it is ParameterMemoryValue }
                ?.name
                ?.toString(),
        )
        assertEquals(
            "0.derefvalue",
            pointerDerefLine22.prevFullDFG
                .singleOrNull { it is UnknownMemoryValue }
                ?.name
                ?.toString(),
        )
        // The prevFullDFG of the last printf should also point to the hardcoded freedMemoryValue
        // and the UMV(null)
        assertEquals(2, pointerDerefLine23.prevFullDFG.size)
        assertEquals(
            "free.charPtr0.derefvalue",
            pointerDerefLine23.prevFullDFG
                .singleOrNull { it is ParameterMemoryValue }
                ?.name
                ?.toString(),
        )
        assertEquals(
            "0.derefvalue",
            pointerDerefLine23.prevFullDFG
                .singleOrNull { it is UnknownMemoryValue }
                ?.name
                ?.toString(),
        )
    }

    @Test
    fun testMemberWriteDFG() {
        val file = File("src/test/resources/pointsToPass/member_write_in_function.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val mainFunc = tu.functions("main").single()
        val setPointXFunc = tu.functions("set_point_x").single()

        // Calls
        val printfCall1 = mainFunc.calls("printf").first()
        val printfCall2 = mainFunc.calls("printf").last()
        val setPointXCall = mainFunc.calls[1]
        assertNotNull(setPointXCall)

        // Args
        val pxArg1 = printfCall1.arguments[1] as? MemberAccess
        assertNotNull(pxArg1)
        val pyArg1 = printfCall1.arguments[2] as? MemberAccess
        assertNotNull(pyArg1)
        val pxArg2 = printfCall2.arguments[1] as? MemberAccess
        assertNotNull(pxArg2)
        val pyArg2 = printfCall2.arguments[2] as? MemberAccess
        assertNotNull(pyArg2)

        // Variables, Structs and Fields
        val pVar = mainFunc.variables["p"]
        assertNotNull(pVar)

        val xField = tu.fields["x"]
        assertNotNull(xField)

        val yField = tu.fields["y"]
        assertNotNull(yField)

        // Div
        val pxWrite = mainFunc.assigns[0].lhs.single() as? MemberAccess
        assertNotNull(pxWrite)

        val pyWrite = mainFunc.assigns[1].lhs.single() as? MemberAccess
        assertNotNull(pyWrite)

        val ppyWrite = mainFunc.assigns[2].lhs.single() as? MemberAccess
        assertNotNull(ppyWrite)

        val ppxWrite = setPointXFunc.assigns.single().lhs.single()
        assertNotNull(ppxWrite)

        // The actual tests
        // In the 1st printf, p.x should have 2 prevDFG Edges:
        // 1) One full to the lhs of the assign in Line 14
        // 2) The fieldGranularity Edge to the base
        assertEquals(2, pxArg1.prevDFG.size)
        assertEquals(pxWrite, pxArg1.prevFullDFG.singleOrNull())
        assertEquals(
            pxArg1.base,
            pxArg1.prevDFGEdges.singleOrNull { it.granularity is FieldDataflowGranularity }?.start,
        )

        // p.y should have the following DFG-Edges
        // 1) One full to the lhs of the assign in Line 15
        // 2) The fieldGranularity Edge to the base
        assertEquals(2, pyArg1.prevDFG.size)
        assertEquals(pyWrite, pyArg1.prevFullDFG.singleOrNull())
        assertEquals(
            pyArg1.base,
            pyArg1.prevDFGEdges.singleOrNull { it.granularity is FieldDataflowGranularity }?.start,
        )

        // Their bases should have the same DFG edges:
        // 1) One full to the variable
        // 2) A partial to the lhs of the assign in Line 14
        // 3) A partial to the lhs of the assign in Line 15
        setOf(pxArg1.base, pyArg1.base).forEach { base ->
            assertEquals(3, base.prevDFG.size)
            assertEquals(pVar, base.prevFullDFG.singleOrNull())
            assertEquals(
                pxWrite.base,
                base.prevDFGEdges
                    .singleOrNull {
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "x"
                    }
                    ?.start,
            )
            assertEquals(
                pyWrite.base,
                base.prevDFGEdges
                    .singleOrNull {
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "y"
                    }
                    ?.start,
            )
        }

        ///////////////////////////////////// 2nd printf /////////////////

        // The p.x from the 2nd printf should have 4 prevDFG Edges:
        // 1) A fullDFG to the lhs of the assign in the set_point_x function
        // 2) The fieldGranularity Edge to the base
        // 3+4) The shortFS edges to the parameter and the call of set_point_x
        assertEquals(4, pxArg2.prevDFG.size)
        assertEquals(
            ppxWrite,
            pxArg2.prevDFGEdges
                .singleOrNull {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.single() == setPointXCall
                }
                ?.start,
        )
        assertEquals(
            1,
            pxArg2.prevDFGEdges.filter { it.granularity is FieldDataflowGranularity }.size,
        )
        assertEquals(
            setOf(setPointXCall.arguments[1], setPointXCall),
            pxArg2.prevFunctionSummaryDFG.toSet(),
        )

        // The p.y from the printf should have 2 prevDFG Edges:
        // 1) A fullDFG to the lhs of the assign in Line 19
        // 2) The fieldGranularity Edge to the base
        assertEquals(ppyWrite, pyArg2.prevFullDFG.single())
        assertEquals(
            pyArg2.base,
            pyArg2.prevDFGEdges.singleOrNull { it.granularity is FieldDataflowGranularity }?.start,
        )

        // Their basees have the same DFG-Edges:
        // 1) One Full to the variable
        // 2) One to the last write of field y in Line 18
        // 3) One to the last write of field x via set_point_x
        // 4+5) 2 ShortFS Edges to the call and the parameter of set_point_x
        setOf(pyArg2.base, pxArg2.base).forEach { base ->
            assertEquals(5, base.prevDFG.size)
            assertEquals(pVar, base.prevFullDFG.singleOrNull())
            assertEquals(
                ppyWrite.base,
                base.prevDFGEdges
                    .singleOrNull {
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "y"
                    }
                    ?.start,
            )
            assertEquals(
                ppxWrite,
                (base.prevDFGEdges.singleOrNull {
                        ((it.granularity as? PartialDataflowGranularity<*>)?.partialTarget
                                as? Field)
                            ?.name
                            ?.localName == "x" &&
                            !it.functionSummary &&
                            (it as? ContextSensitiveDataflow)
                                ?.callingContexts
                                ?.singleOrNull()
                                ?.calls
                                ?.singleOrNull() == setPointXCall
                    } as ContextSensitiveDataflow)
                    .start,
            )
            assertEquals(
                setOf(setPointXCall.arguments[1], setPointXCall),
                base.prevFunctionSummaryDFG.toSet(),
            )
        }
    }

    @Test
    fun testDerefPMVsOfRecursiveFunctions() {
        val file = File("src/test/resources/complex_dfg.c")
        val result =
            analyze(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
            }
        assertNotNull(result)

        // Functions
        val func2 = result.functions("func2").single { it.body != null }
        val func3 = result.functions("func3").single { it.body != null }

        // Params and PMVs
        val func2Param = func2.parameters.single()
        val func2DerefPMV = func2Param.memoryValues.single { it.name.localName == "derefvalue" }

        // actual tests
        assertEquals(2, func2DerefPMV.prevDFG.size)
        assertContains(func2DerefPMV.prevFullDFG, func3.allChildren<UnaryOperator>().single().input)
    }

    @Test
    fun testGlobalStructToArg() {
        val file = File("src/test/resources/pointsToPass/global_to_arg.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // funcs
        val testFunc = tu.functions("main").single()
        val printFunc = tu.functions("printf").single()

        // calls
        val printfCall = testFunc.calls.single()

        // args
        val printfArg = printfCall.arguments[1]
        assertNotNull(printfArg)

        // variables
        val variable = tu.variables("var").single()

        // params and pmvs
        val printfParam1 = printFunc.parameters[1]
        assertNotNull(printfParam1)

        val printfDerefPMV =
            printfParam1.memoryValueEdges
                .singleOrNull {
                    (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                        "derefvalue"
                }
                ?.start
        assertNotNull(printfDerefPMV)

        // We expect a DFG edge to have 2 nextFullDFGs: To the arg and to the derefPMVfrom the
        // global var to the derefPMV
        assertEquals(
            setOf(printfDerefPMV, (printfArg as? PointerReference)?.input),
            variable.nextFullDFG.toSet(),
        )

        // The DerefPMV of printf has one prevDFG to the global var, this one is ContextSensitive
        assertEquals(1, printfDerefPMV.prevDFG.size)
        assertEquals(
            variable,
            printfDerefPMV.prevDFGEdges
                .singleOrNull {
                    (it as? ContextSensitiveDataflow)
                        ?.callingContexts
                        ?.singleOrNull()
                        ?.calls
                        ?.singleOrNull() == printfCall
                }
                ?.start,
        )
    }

    @Test
    fun testFunctionPointer() {
        val file = File("src/test/resources/pointsToPass/function_pointer.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }
        assertNotNull(tu)

        // functions
        val mainFunc = tu.functions("main").single()
        val incpFunc = tu.functions("incp").single()
        val execFuncPtrFunc = tu.functions("exec_func_ptr").single()

        // calls
        val funcPtrCall1 = mainFunc.calls.getOrNull(1)
        assertNotNull(funcPtrCall1)
        val funcPtrCall2 = execFuncPtrFunc.calls.single()

        // params and pmvs
        val incpParam = incpFunc.parameters.single()
        val incpDerefPMV =
            incpParam.memoryValues.single {
                (it as? ParameterMemoryValue)?.name?.localName == "derefvalue"
            }

        // actual tests
        // Check if we were able to correctly resolve the function pointer
        assertInvokes(funcPtrCall1, incpFunc)
        // Also check if we have the expected incoming DFG edges
        // We expect an edge from the arg to the param
        assertContains(incpParam.prevFullDFG, funcPtrCall1.arguments.single())
        // And an edge from i to the deref PMV. Here we only have 1, b/c the PtP managed to
        // only resolve the invokes edge for the call in Line 17, not in Line 8, so it only drew one
        // prevDFG edge
        assertEquals(tu.variables("i").single(), incpDerefPMV.prevFullDFG.single())

        // The second one is trickier b/c the call in Line 8 does not have any usable memory values
        // For this one, we rely on the DynamicInvokesResolver
        assertInvokes(funcPtrCall2, incpFunc)
    }

    @Test
    fun testPMVDeref() {
        val file = File("src/test/resources/pointsToPass/pmv_deref.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val fFunc = tu.functions("f").single()

        // Params and PMVs
        val dataParam = fFunc.parameters.single()
        val dataDerefPMV = dataParam.memoryValues.single { it.name.localName == "derefvalue" }

        // Actual test
        // The PMV should have no prevDFG
        assertTrue(dataDerefPMV.prevDFG.isEmpty())
    }

    @Test
    fun testPMVDerefHandling() {
        val file = File("src/test/resources/pointsToPass/pmvDerefHandling.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // Functions
        val dlfreeFunc = tu.functions("dlfree").single { it.body != null }
        assertNotNull(dlfreeFunc)

        val sgxieFunc = tu.functions("sgx_t_ie").single()
        assertNotNull(sgxieFunc)

        val ieFunc = sgxieFunc.calls("t_ie").last().invokes.single()

        val readFunc = tu.functions("read").single()

        val sgxReadFunc = tu.functions("sgx_read").single()

        // Params and PMVs
        val dlfreeParam = dlfreeFunc.parameters.single()
        val dlfreePMV = dlfreeParam.memoryValues.single { it.name.localName == "derefvalue" }
        assertNotNull(dlfreePMV)

        val initEcallParam2 = ieFunc.parameters[1]
        val initEcallDerefPMV2 =
            initEcallParam2.memoryValues.single { it.name.localName == "derefvalue" }

        val readDerefPMV =
            readFunc.parameters[0].memoryValues.single { it.name.localName == "derefvalue" }

        // Calls
        val memcpyCall = sgxieFunc.calls("memcpy_s").single()
        val printlnCall = readFunc.calls("println").single()
        val readCall = sgxReadFunc.calls("read").single()
        val memcpyCall2 = sgxReadFunc.calls("memcpy_s").single()

        val sgxieParam = sgxieFunc.parameters.singleOrNull()
        val sgxieDerefDerefPMV =
            sgxieParam?.memoryValues?.singleOrNull { it.name.localName == "derefderefvalue" }
        assertNotNull(sgxieDerefDerefPMV)

        // First check: all memcpy_s deref-PMVs should have a prevDFG to the previous PMV
        // TODO: Actually, we should only have one memcpy_s
        tu.functions("memcpy_s").forEach { func ->
            val dstParamDerefPMV =
                func.parameters.first().memoryValues.singleOrNull {
                    it.name.localName == "derefvalue"
                }
            assertNotNull(dstParamDerefPMV)
            val srcParamDerefPMV =
                dstParamDerefPMV.prevDFGEdges
                    .singleOrNull {
                        (it.start as? ParameterMemoryValue)?.name?.localName == "derefvalue"
                    }
                    ?.start
            assertNotNull(srcParamDerefPMV)
            // Ensure they are from the same function
            assertEquals(dstParamDerefPMV.name.parent?.parent, srcParamDerefPMV.name.parent?.parent)
        }

        // We expect the following DF:
        // 1) from sgx_t_global_init_ecall's param_1 derefderefPMV to the derefPMV of the memcpy_s
        // src
        // (the additional dereference comes from `uVar1 = param_1[1];` in Line 22, which
        // dereferences param_1
        // 2) the derefPMV of the memcpy_s src to the derefPMV dst (we already checked that one)
        // 3) from the derefPMV dst to the derefPMV of the 2nd parameter of t_global_init_ecall
        val memcpySrcDerefPMV =
            memcpyCall.invokes.single().parameters[2].memoryValues.single {
                it.name.localName == "derefvalue"
            }
        // 1)
        assertContains(memcpySrcDerefPMV.prevDFG, sgxieDerefDerefPMV)
        // 3)
        assertEquals(
            1,
            initEcallDerefPMV2.prevDFG
                .filter {
                    (it as? ParameterMemoryValue)?.name.toString() == "memcpy_s.u8Ptr0.derefvalue"
                }
                .size,
        )

        // The derefPMV of dlfree should have 2 prevDFG edges, to the 2 memcpy dst deref PMVs
        assertEquals(
            2,
            dlfreePMV.prevDFGEdges
                .filter {
                    ((it as? ContextSensitiveDataflow)?.start as? ParameterMemoryValue)
                        ?.name
                        ?.localName == "derefvalue" &&
                        it.start.name.toString().startsWith("memcpy_s")
                }
                .size,
        )

        // Now let's check the ContextSensitiveDataFlow between the DerefPMV of Path in Line 26 and
        // the derefPMV of the memcpy_s in Line 24
        // This one should be both a CallingContextIn (into the ieFunc) and a CallingContextOut
        // (from the memcpy_s)
        val dfgEdge = readDerefPMV.prevDFGEdges.single()
        assertTrue(dfgEdge is ContextSensitiveDataflow)
        assertEquals(
            readCall,
            dfgEdge.callingContexts.filterIsInstance<CallingContextIn>().single().calls.single(),
        )
        assertEquals(
            memcpyCall2,
            dfgEdge.callingContexts.filterIsInstance<CallingContextOut>().single().calls.single(),
        )

        // Sanity check: There should be no path to the sgxieDerefDerefPMV, so this should be false
        assertTrue(
            printlnCall.arguments
                .single()
                .followDFGEdgesUntilHit(direction = Backward(GraphToFollow.DFG)) {
                    it === sgxieDerefDerefPMV
                }
                .fulfilled
                .isEmpty()
        )
    }

    /**
     * A function whose analysis runs out of time still has to end up with a function summary. If it
     * did not, then every single one of its call sites would analyze it again and run into the same
     * timeout, which is far worse than the incomplete result we settle for.
     *
     * A budget of zero is the one value for which we know that both the fixpoint iteration and the
     * phase which writes its result into the graph run out of it, so the summaries this asserts on
     * are the fallbacks rather than real results.
     */
    @Test
    fun testTimeoutStillYieldsFunctionSummaries() {
        val file = File("src/test/resources/pointsToPass/timeout_summary.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
                it.configurePass<PointsToPass>(
                    PointsToPass.Configuration(addressLength = 64, timeout = Duration.ZERO)
                )
            }
        assertNotNull(tu)

        // With a budget of zero, both the fixpoint iteration and the phase which writes the result
        // into the graph run out of time. The function must still get a (fallback) summary whose
        // keys are the function's parameters or returns, so a later call site recognizes it as
        // already computed and does not re-analyze it.
        val function = tu.functions["sgx_ecall_key_to_out2"]
        assertNotNull(function)
        assertTrue(function.body != null, "The file has to contain a function to analyze")
        assertTrue(
            function.functionSummary.isNotEmpty(),
            "${function.name} has no function summary at all",
        )
        assertTrue(
            function.functionSummary.keys.any {
                it in function.parameters || it in function.returns
            },
            "The function summary of ${function.name} is not one that we would recognize as " +
                "already computed, so we would analyze the function again",
        )
    }

    @Test
    fun testMaybeUninitialized() {
        val file = File("src/test/resources/pointsToPass/uninitialized_declaration.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }
        assertNotNull(tu)

        // `int x; if (c) x = 1; use(x);`
        val xRead = tu.functions["maybe"].calls["use"]?.arguments?.singleOrNull()
        assertNotNull(xRead)
        val literal1 = tu.functions["maybe"].literals.singleOrNull { it.value == 1 }
        assertNotNull(literal1)

        // The unknown value of the declaration survives the join next to the literal of the other
        // path
        assertEquals(2, xRead.fullMemoryValues.size)
        assertTrue(xRead.fullMemoryValues.any { it is UnknownMemoryValue })
        assertTrue(xRead.fullMemoryValues.contains(literal1))
    }

    @Test
    fun testAlwaysUninitialized() {
        val file = File("src/test/resources/pointsToPass/uninitialized_declaration.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }
        assertNotNull(tu)

        // `int y; use(y);`
        val yRead = tu.functions["always"].calls["use"]?.arguments?.singleOrNull()
        assertNotNull(yRead)
        assertTrue(yRead.fullMemoryValues.singleOrNull() is UnknownMemoryValue)
    }

    @Test
    fun testInitializedVariablesAreNotFlagged() {
        val file = File("src/test/resources/pointsToPass/uninitialized_declaration.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }
        assertNotNull(tu)

        // Written on both paths
        val zRead = tu.functions["both"].calls["use"]?.arguments?.singleOrNull()
        assertNotNull(zRead)
        assertTrue(zRead.fullMemoryValues.none { it is UnknownMemoryValue })
        assertTrue(zRead.fullMemoryValues.all { it is Literal<*> })

        // A full write removes the unknown value (strong update)
        val uRead = tu.functions["overwritten"].calls["use"]?.arguments?.singleOrNull()
        assertNotNull(uRead)
        assertTrue(uRead.fullMemoryValues.none { it is UnknownMemoryValue })

        // Initialized at the declaration, so there is never an unknown value
        val wRead = tu.functions["declared"].calls["use"]?.arguments?.singleOrNull()
        assertNotNull(wRead)
        assertTrue(wRead.fullMemoryValues.none { it is UnknownMemoryValue })
    }

    @Test
    fun testSelfAllocatedStructs() {
        val file = File("src/test/resources/pointsToPass/selfallocated_structs.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }
        assertNotNull(tu)

        // functions
        val makeBoxAFunc = tu.functions("make_box_a").single()
        val readBoxAFunc = tu.functions("read_box_a").single()
        val makeDataBFunc = tu.functions("make_data_b").single()
        val readDataBFunc = tu.functions("read_data_b").single()
        val fillBoxCFunc = tu.functions("fill_box_c").single()
        val readBoxCFunc = tu.functions("read_box_c").single()

        // sources
        val makeBoxACall2 = makeBoxAFunc.calls[1]
        val makeDataBCall = makeDataBFunc.calls.single()
        val fillBoxCCall = fillBoxCFunc.calls.single()

        // sinks
        val readBoxAPointerDeref = readBoxAFunc.refs.single { it is PointerDereference }
        val readDataBRef = readDataBFunc.refs.single()
        val readBoxCPointerDeref = readBoxCFunc.refs.single { it is PointerDereference }

        // Start by testing the functionSummaries

        // functionSummary of make_box_a contains two return entries: the struct itself (depth 1)
        // and, at depth 2, the malloc written to `b->data` before `return b`, recorded with the
        // field name so the call site can re-resolve it.
        val makeBoxAReturnEntry =
            makeBoxAFunc.functionSummary.entries.single { it.key is Return }.value
        assertLocalName(
            "malloc",
            makeBoxAReturnEntry.single { it.destValueDepth == 1 }.srcNode as? UnknownMemoryValue,
        )
        val makeBoxAFieldEntry = makeBoxAReturnEntry.single { it.destValueDepth == 2 }
        assertEquals("data", makeBoxAFieldEntry.subAccessName)
        assertLocalName("malloc", makeBoxAFieldEntry.srcNode as? UnknownMemoryValue)

        // functionSummary of make_data_b contains one entry for UMV(malloc)
        assertNotNull(
            makeDataBFunc.functionSummary.entries.singleOrNull {
                it.key is Return &&
                    (it.value.single().srcNode as? UnknownMemoryValue)?.name?.localName == "malloc"
            }
        )
        // functionSummary of fill_box_c contains one non-shortFS entry for UMV(malloc)
        assertLocalName(
            "malloc",
            fillBoxCFunc.functionSummary.entries
                .singleOrNull { it.key is Parameter }
                ?.value
                ?.singleOrNull { it.properties.none { it == true } }
                ?.srcNode as? UnknownMemoryValue,
        )

        // Test flows from sources to sink
        // A
        assertTrue(dataFlow(makeBoxACall2, predicate = { it === readBoxAPointerDeref }).value)
        // B
        assertTrue(dataFlow(makeDataBCall, predicate = { it === readDataBRef }).value)
        // C
        assertTrue(dataFlow(fillBoxCCall, predicate = { it === readBoxCPointerDeref }).value)
    }

    @Test
    fun testCWE457GoodG2BParameterMemoryValues() {
        val file = File("src/test/resources/pointsToPass/cwe457_goodG2B.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
                it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
            }
        assertNotNull(tu)

        // The call to ...63b_goodG2BSink(&data) inside goodG2B
        val innerCall =
            tu.functions["goodG2B"]?.calls?.firstOrNull {
                it.name.localName.endsWith("_goodG2BSink")
            }
        assertNotNull(innerCall, "goodG2BSink call not found")

        // The parameter of the sink: int * * dataPtr
        val sinkFunc = innerCall.invokes.singleOrNull()
        assertNotNull(sinkFunc, "sink function not resolved")
        val param = sinkFunc.parameters.firstOrNull()
        assertNotNull(param, "sink function has no parameters")

        // The parameter memory values (the deref value of the pointer-to-pointer parameter)
        val derefPMV =
            param.memoryValues.filterIsInstance<ParameterMemoryValue>().singleOrNull {
                it.name.localName == "derefvalue"
            }
        assertNotNull(derefPMV)
        val derefderefPMV =
            param.memoryValues.filterIsInstance<ParameterMemoryValue>().singleOrNull {
                it.name.localName == "derefderefvalue"
            }
        assertNotNull(derefderefPMV)

        val arg = innerCall.arguments.firstOrNull()

        // The `data` references on line 7 (data = dataUninitArray) and line 13 (data[i] = i)
        val goodG2B = tu.functions["goodG2B"]
        assertNotNull(goodG2B)
        val dataRefs =
            goodG2B.refs.filter {
                it.name.localName == "data" &&
                    it.location?.region?.startLine?.let { l -> l == 14 || l == 20 } == true
            }

        val line13Sub =
            goodG2B.allChildren<Subscription>().firstOrNull { it.location?.region?.startLine == 20 }

        val printLineArg =
            tu.functions[
                    "CWE457_Use_of_Uninitialized_Variable__int_array_declare_no_init_63b_goodG2BSink"]
                .calls[0]
                .arguments
                .single()

        // The actual tests
        assertEquals(arg, param.prevFullDFG.singleOrNull())
        assertEquals(dataRefs.toSet(), derefPMV.prevFullDFG.toSet())

        // The derefderefvalue (**dataPtr = *data) should resolve to the array element writes.
        // Since data[i] = i (line 13) writes to a field of *data, the lastDerefDerefWrites must
        // fetch the field-addressed writes when the address itself has no direct last write.
        assertNotNull(line13Sub)
        assertEquals(listOf<Node>(line13Sub), derefderefPMV.prevFullDFG)

        // The variable-index read `data[i]` on line 34 (i is a loop variable) overapproximates:
        // it resolves the derefderefvalue (**dataPtr == *data) at the base and draws a forward
        // DFG edge from derefderefPMV to the read. A literal-index read with nothing stored at
        // that offset would draw no such edge.
        val line34Sub =
            sinkFunc.allChildren<Subscription>().firstOrNull {
                it.location?.region?.startLine == 34
            }
        assertNotNull(line34Sub)
        assertEquals(listOf<Node>(line34Sub), derefderefPMV.nextFullDFG)
    }

    @Test
    fun testVariableIndexWriteOverapproximates() {
        // A variable-indexed array write (data[i] = 42) must overapproximate to the base address,
        // because the runtime offset is unknown. Any literal-element read (e.g. data[0]) must find
        // the written value. A literal-indexed write (data[1] = 42) stays precise: it is found by
        // data[1] but does NOT leak into data[0].
        val file = File("src/test/resources/pointsToPass/var_index_write.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }

        // --- var_index_write: data[i] = 42 (variable index), then data[0] read (literal 0) ---
        val varFunc = tu.functions["var_index_write"]
        assertNotNull(varFunc)
        // The write node: data[i] = 42 (subscript is a variable Reference, not a Literal)
        val varWrite =
            varFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.WRITE && it.subscriptExpression !is Literal<*>
                }
                .first()
        // The read node: data[0] (subscript is a literal)
        val data0Read =
            varFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.READ && it.subscriptExpression is Literal<*>
                }
                .first()
        // Overapproximation: the variable-index write stored 42 at the base, so reading data[0]
        // (which resolves to the base) finds the literal.
        assertTrue(
            data0Read.fullMemoryValues.any { it is Literal<*> && it.value == 42 },
            "data[0] read should find the value 42 written via data[i] = 42 (overapproximation)",
        )
        // The last write of data[0] should be the variable-index write node.
        assertContains(data0Read.prevFullDFG, varWrite)

        // --- lit_index_write: data[1] = 42 (literal index), then data[1] and data[0] reads ---
        val litFunc = tu.functions["lit_index_write"]
        assertNotNull(litFunc)
        // The write node: data[1] = 42 (subscript is a literal)
        val litWrite =
            litFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.WRITE && it.subscriptExpression is Literal<*>
                }
                .first()
        // The read nodes: two reads with literal subscripts — data[1] (offset 1) and data[0]
        // (offset 0, the base).
        val litReads =
            litFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.READ && it.subscriptExpression is Literal<*>
                }
                .toList()
        assertEquals(2, litReads.size)
        val data1Read = litReads.first { (it.subscriptExpression as Literal<*>).value == 1 }
        val data0AfterLit = litReads.first { (it.subscriptExpression as Literal<*>).value == 0 }
        // Precise: reading data[1] finds the literal-index write.
        assertTrue(
            data1Read.fullMemoryValues.any { it is Literal<*> && it.value == 42 },
            "data[1] read should find the value 42 written via data[1] = 42 (precise)",
        )
        assertContains(data1Read.prevFullDFG, litWrite)
        // No leak: reading data[0] must NOT find the literal-index write to data[1].
        assertFalse(
            data0AfterLit.fullMemoryValues.any { it is Literal<*> && it.value == 42 },
            "data[0] read should NOT find the value 42 written via data[1] = 42 (no leak)",
        )
        assertFalse(
            litWrite in data0AfterLit.prevFullDFG,
            "data[0] prevFullDFG should NOT contain the data[1] write node (no leak)",
        )
    }

    @Test
    fun testVariableIndexReadOverapproximates() {
        // A variable-indexed read (data[i], i a variable) has an unknown runtime offset, so it
        // overapproximates to the base address and finds a variable-indexed write (data[j] = 42)
        // stored there. A literal-indexed read (data[1]) where nothing was written to offset 1
        // stays precise and does NOT find the variable-indexed write.
        val file = File("src/test/resources/pointsToPass/var_index_read.c")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CLanguage>()
                it.registerPass<PointsToPass>()
            }

        // --- var_index_read_finds_write: data[j] = 42 (variable write), then data[i] (variable
        // read) ---
        val varFunc = tu.functions["var_index_read_finds_write"]
        assertNotNull(varFunc)
        val varWrite =
            varFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.WRITE && it.subscriptExpression !is Literal<*>
                }
                .first()
        val varRead =
            varFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.READ && it.subscriptExpression !is Literal<*>
                }
                .first()
        // Overapproximation: the variable-index read resolves to the base and finds the write.
        assertContains(
            varRead.prevFullDFG,
            varWrite,
            "data[i] read should find the data[j] = 42 write via base overapproximation",
        )

        // --- lit_index_read_no_edge: data[j] = 42 (variable write), then data[1] (literal read,
        // nothing at offset 1) ---
        val litFunc = tu.functions["lit_index_read_no_edge"]
        assertNotNull(litFunc)
        val litVarWrite =
            litFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.WRITE && it.subscriptExpression !is Literal<*>
                }
                .first()
        val litRead =
            litFunc
                .allChildren<Subscription> {
                    it.access == AccessValues.READ && it.subscriptExpression is Literal<*>
                }
                .first()
        // Precise: the literal-index read does NOT overapproximate to the base, so it must not
        // find the variable-index write stored there.
        assertFalse(
            litVarWrite in litRead.prevFullDFG,
            "data[1] read should NOT find the data[j] = 42 write (literal read is precise)",
        )
        // Also confirm no PointsTo Full-DFG edge was drawn (dataFlow may still find a path
        // through the base reference's syntactic DFG edge, but the semantic PointsTo edge
        // from the write to this specific literal-offset read must be absent).
        assertTrue(
            litRead.prevFullDFG.isEmpty(),
            "data[1] read with nothing at offset 1 should have no prevFullDFG edges",
        )
    }

    @Test
    fun testSizeOnlyArrayDeclaration() {
        // A size-only `int n[5];` (no = {...}) is modeled with a dimension-only ArrayConstruction.
        // PointsToPass must not let that initializer displace the element values: reading n[0]
        // still resolves to a memory address and an UnknownMemoryValue, in both C and C++.
        for (file in
            listOf(
                File("src/test/resources/pointsToPass/array_init.c"),
                File("src/test/resources/pointsToPass/array_init.cpp"),
            )) {
            val tu =
                analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                    it.registerLanguage<CLanguage>()
                    it.registerLanguage<CPPLanguage>()
                    it.registerPass<PointsToPass>()
                }
            val nDecl = tu.functions["arrays"]?.variables?.get("n")
            assertNotNull(nDecl, "n declaration in ${file.name}")
            assertTrue(nDecl.initializer is ArrayConstruction, "initializer in ${file.name}")
            val n0 = tu.functions["arrays"]?.returns?.firstOrNull()?.returnValue as? Subscription
            assertNotNull(n0, "n[0] return in ${file.name}")
            assertEquals(1, n0.memoryAddresses.size, "n[0] addresses in ${file.name}")
            assertEquals(
                nDecl.memoryAddresses.single(),
                n0.memoryAddresses.first(),
                "n[0] address is n's declaration in ${file.name}",
            )
            assertTrue(
                n0.fullMemoryValues.first() is UnknownMemoryValue,
                "n[0] reads UnknownMemoryValue in ${file.name}",
            )
        }
    }

    @Test
    fun testGlobalSizeOnlyArray() {
        // The same fix must hold for a global `int n_global[5];`: the dimension-only
        // ArrayConstruction must not displace global/function-summary edges.
        for (file in
            listOf(
                File("src/test/resources/pointsToPass/array_init.c"),
                File("src/test/resources/pointsToPass/array_init.cpp"),
            )) {
            val tu =
                analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                    it.registerLanguage<CLanguage>()
                    it.registerLanguage<CPPLanguage>()
                    it.registerPass<PointsToPass>()
                    it.registerFunctionSummaries(File("src/test/resources/hardcodedDFGedges.yml"))
                }
            val nGlobal = tu.allChildren<Variable>().firstOrNull { it.name.localName == "n_global" }
            assertNotNull(nGlobal, "n_global in ${file.name}")
            assertTrue(nGlobal.initializer is ArrayConstruction, "initializer in ${file.name}")
        }
    }

    @Test
    fun testArrayWithInitializer() {
        // `int n[5] = {1, 2};` has a real initializer; the values must be kept.
        for (file in
            listOf(
                File("src/test/resources/pointsToPass/array_init.c"),
                File("src/test/resources/pointsToPass/array_init.cpp"),
            )) {
            val tu =
                analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                    it.registerLanguage<CLanguage>()
                    it.registerLanguage<CPPLanguage>()
                    it.registerPass<PointsToPass>()
                }
            val n0 =
                tu.functions["arrays_with_init"]?.returns?.firstOrNull()?.returnValue
                    as? Subscription
            assertNotNull(n0, "n[0] return in ${file.name}")
            assertEquals(1, n0.memoryAddresses.size, "n[0] addresses in ${file.name}")
            assertEquals(1, n0.fullMemoryValues.size, "n[0] values in ${file.name}")
            assertTrue(
                n0.fullMemoryValues.first() is Literal<*>,
                "n[0] reads the literal 1 in ${file.name}",
            )
        }
    }

    @Test
    fun testHeapArray() {
        // `int* p = new int[5];` — the ArrayConstruction from `new` is the value of a pointer,
        // not a dimension-only array declaration. It must NOT be skipped: p keeps the allocation.
        val file = File("src/test/resources/pointsToPass/array_init.cpp")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<CPPLanguage>()
                it.registerPass<PointsToPass>()
            }
        val pDecl = tu.functions["heap_array"]?.variables?.get("p")
        assertNotNull(pDecl, "p declaration")
        assertTrue(pDecl.initializer is ArrayConstruction, "p's initializer is the new expression")
        assertEquals(1, pDecl.fullMemoryValues.size, "p keeps the allocation as its value")
        assertTrue(
            pDecl.fullMemoryValues.first() is ArrayConstruction,
            "p's value is the ArrayConstruction, not an UnknownMemoryValue",
        )
    }
}
