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

import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.frontends.singleTranslationUnit
import de.fraunhofer.aisec.cpg.frontends.testFrontend
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.expressions.Case
import de.fraunhofer.aisec.cpg.graph.expressions.CollectionComprehension
import de.fraunhofer.aisec.cpg.helpers.Util
import de.fraunhofer.aisec.cpg.test.GraphExamples
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EvaluationOrderGraphPassTest {

    @Test
    fun testSwitchExpressionWithoutDefault() {
        val result =
            testFrontend {
                    it.registerLanguage<TestLanguage>()
                    it.defaultPasses()
                }
                .build {
                    singleTranslationUnit("switchExpression") { tu ->
                        newFunction("run", holder = tu, enterScope = true) { function ->
                            val switch = newSwitch {
                                it.usedAsExpression = true
                                it.selector = newLiteral(1, primitiveType("int"))
                                it.statement = newBlock { body ->
                                    body.statements += newCase { case ->
                                        case.caseExpression = newLiteral(1, primitiveType("int"))
                                    }
                                    body.statements += newBreak { exit ->
                                        exit.isYield = true
                                        exit.usedAsExpression = true
                                        exit.expr = newLiteral(7, primitiveType("int"))
                                    }
                                }
                            }
                            function.body = newBlock {
                                it.statements += newReturn { ret -> ret.returnValue = switch }
                            }
                        }
                    }
                }
        val switch = result.switches.single()
        val selector = assertNotNull(switch.selector)
        val case = switch.allChildren<Case>().single()
        assertSame(assertNotNull(case.caseExpression), selector.nextEOG.single())
        // The case is not a dead end: its yield leads to the switch and on to the return
        assertSame(switch, switch.breaks.single().nextEOG.single())
        assertContains(switch.nextEOG, result.returns.single())
    }

    @Test
    fun testYieldReachesSwitchFromInsideLoop() {
        val switch = GraphExamples.getSwitchWithNestedYield().switches.single()
        assertContains(switch.breaks.single().nextEOG, switch)
    }

    @Test
    fun testWhile() {
        val whileTest = GraphExamples.getWhileWithElseAndBreak()

        val whileStmt = whileTest.whileLoops.firstOrNull()
        assertNotNull(whileStmt)

        val breakStmt = whileStmt.breaks.firstOrNull()
        assertNotNull(breakStmt)

        val elseCall = whileTest.calls["elseCall"]
        assertNotNull(elseCall)

        val postWhile = whileTest.calls["postWhile"]
        assertNotNull(postWhile)

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = elseCall,
                endNodes = listOf(whileStmt.condition, whileStmt.conditionDeclaration),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = postWhile,
                endNodes = listOf(whileStmt, breakStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = whileStmt.elseStatement,
                endNodes = listOf(whileStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = breakStmt,
                endNodes = listOf(whileStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
    }

    @Test
    fun testDo() {
        val doTest = GraphExamples.getDoWithElseAndBreak()

        val doStmt = doTest.doLoops.firstOrNull()
        assertNotNull(doStmt)

        val breakStmt = doStmt.breaks.firstOrNull()
        assertNotNull(breakStmt)

        val elseCall = doTest.calls["elseCall"]
        assertNotNull(elseCall)

        val postWhile = doTest.calls["postDo"]
        assertNotNull(postWhile)

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = elseCall,
                endNodes = listOf(doStmt.condition),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                connectStart = Util.Connect.NODE,
                startNode = doStmt,
                endNodes = listOf(doStmt.elseStatement, breakStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = doStmt.elseStatement,
                endNodes = listOf(doStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = breakStmt,
                endNodes = listOf(doStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = doStmt,
                endNodes = listOf(postWhile),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
    }

    @Test
    fun testFor() {
        val forTest = GraphExamples.getForWithElseAndBreak()

        val forStmt = forTest.forLoops.firstOrNull()
        assertNotNull(forStmt)

        val breakStmt = forStmt.breaks.firstOrNull()
        assertNotNull(breakStmt)

        val elseCall = forTest.calls["elseCall"]
        assertNotNull(elseCall)

        val postFor = forTest.calls["postFor"]
        assertNotNull(postFor)

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = elseCall,
                endNodes = listOf(forStmt.condition, forStmt.conditionDeclaration),
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = postFor,
                endNodes = listOf(forStmt, breakStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = forStmt.elseStatement,
                endNodes = listOf(forStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = breakStmt,
                endNodes = listOf(forStmt),
                connectEnd = Util.Connect.NODE,
            )
        )

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = forStmt,
                endNodes = listOf(postFor),
            )
        )
    }

    @Test
    fun testForEachStatement() {
        val forTest = GraphExamples.getForEachWithElseAndBreak()

        val forEachStmt = forTest.forEachLoops.firstOrNull()
        assertNotNull(forEachStmt)

        val breakStmt = forTest.breaks.firstOrNull()
        assertNotNull(breakStmt)

        val elseCall = forTest.calls["elseCall"]
        assertNotNull(elseCall)

        val postForEach = forTest.calls["postForEach"]
        assertNotNull(postForEach)

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = elseCall,
                endNodes = listOf(forEachStmt.variable),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.ENTRIES,
                startNode = postForEach,
                endNodes = listOf(forEachStmt),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                connectStart = Util.Connect.NODE,
                startNode = forEachStmt,
                endNodes = listOf(postForEach),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = breakStmt,
                endNodes = listOf(forEachStmt),
                connectEnd = Util.Connect.NODE,
            )
        )
    }

    @Test
    fun testCollectionComprehensionStatement() {
        val compExample = GraphExamples.getNestedComprehensions()

        val listComp = compExample.allChildren<CollectionComprehension>().first()
        assertNotNull(listComp)

        val preCall = compExample.calls["preComprehensions"]
        assertNotNull(preCall)

        val postCall = compExample.calls["postComprehensions"]
        assertNotNull(postCall)

        assertTrue { listComp.comprehensionExpressions.size == 2 }

        val outerComprehension = listComp.comprehensionExpressions.first()
        assertNotNull(outerComprehension)

        val innerComprehension = listComp.comprehensionExpressions.last()
        assertNotNull(innerComprehension)

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = preCall,
                endNodes = listOf(listComp),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = listComp,
                endNodes = listOf(postCall),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = outerComprehension,
                endNodes = listOf(innerComprehension, listComp, outerComprehension.variable),
                connectEnd = Util.Connect.SUBTREE,
            )
        )
        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = outerComprehension,
                endNodes = listOf(innerComprehension),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == true },
            )
        )

        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = outerComprehension,
                endNodes = listOf(listComp),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == false },
            )
        )

        assertTrue(
            Util.eogConnect(
                edgeDirection = Util.Edge.EXITS,
                startNode = innerComprehension,
                endNodes = listOf(outerComprehension, listComp.statement),
                connectEnd = Util.Connect.SUBTREE,
            )
        )

        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = innerComprehension,
                endNodes = listOf(listComp.statement),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == true },
            )
        )

        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = innerComprehension,
                endNodes = listOf(outerComprehension),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == false },
            )
        )

        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = outerComprehension.iterable,
                endNodes = listOf(outerComprehension.variable),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == true },
            )
        )

        assertTrue(
            Util.eogConnect(
                quantifier = Util.Quantifier.ANY,
                edgeDirection = Util.Edge.EXITS,
                startNode = innerComprehension.iterable,
                endNodes = listOf(innerComprehension.variable),
                connectEnd = Util.Connect.SUBTREE,
                predicate = { it.branch == true },
            )
        )
    }
}
