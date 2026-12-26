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
package de.fraunhofer.aisec.codyze.console

import de.fraunhofer.aisec.cpg.frontends.TestLanguageFrontend
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.Slice
import de.fraunhofer.aisec.cpg.serialization.SliceDependence
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import de.fraunhofer.aisec.cpg.serialization.StatementKind
import de.fraunhofer.aisec.cpg.serialization.enclosingStatement
import de.fraunhofer.aisec.cpg.serialization.sliceCounts
import de.fraunhofer.aisec.cpg.serialization.statementGraph
import de.fraunhofer.aisec.cpg.serialization.toStatementGraph
import java.net.URI
import kotlin.test.*

class StatementGraphTest {
    private val uri = URI("file:/test.c")

    private fun lines(startLine: Int, endLine: Int = startLine) =
        PhysicalLocation(uri, Region(startLine, 1, endLine, 20))

    private val frontend = TestLanguageFrontend()

    private fun ref(name: String, line: Int) =
        frontend.newReference(name).apply {
            code = name
            location = lines(line)
        }

    private fun addDataDependence(from: Node, to: Node) {
        from.nextPDGEdges += Dataflow(from, to)
    }

    @Test
    fun testEnclosingStatementForCompoundAndLabeledNodes(): Unit =
        with(frontend) {
            val param = newParameter("p")
            val cond = ref("cond", 2)
            val thenStmt = ref("a", 3)
            val ifStmt =
                newIfElse().apply {
                    condition = cond
                    thenStatement = thenStmt
                }
            val lock = ref("lock", 5)
            val syncInner = ref("inside", 6)
            val syncStmt =
                newSynchronized().apply {
                    expression = lock
                    block = newBlock().apply { statements += syncInner }
                }
            val loopCond = ref("running", 8)
            val loopBody = ref("step", 9)
            val whileStmt =
                newWhile().apply {
                    condition = loopCond
                    statement = loopBody
                }
            val labeled =
                newLabel().apply {
                    label = "outer"
                    subStatement = whileStmt
                }
            val fn =
                newFunction("f").apply {
                    parameters += param
                    body =
                        newBlock().apply {
                            statements += ifStmt
                            statements += syncStmt
                            statements += labeled
                        }
                }
            newTranslationUnit("test.c").apply { declarations += fn }

            assertSame(fn, param.enclosingStatement())
            assertSame(ifStmt, cond.enclosingStatement())
            assertSame(thenStmt, thenStmt.enclosingStatement())
            assertSame(syncStmt, lock.enclosingStatement())
            assertSame(syncInner, syncInner.enclosingStatement())
            assertSame(whileStmt, loopCond.enclosingStatement())
            assertSame(loopBody, loopBody.enclosingStatement())
        }

    @Test
    fun testHeaderEndLinesAndSynchronizedBadges(): Unit =
        with(frontend) {
            val param = newParameter("p").apply { location = lines(1) }
            val ifCond = ref("c", 5).apply { location = lines(5, 6) }
            val ifStmt =
                newIfElse().apply {
                    location = lines(5, 15)
                    condition = ifCond
                }
            val doCond = ref("again", 25)
            val doStmt =
                newDoWhile().apply {
                    location = lines(20, 25)
                    condition = doCond
                }
            val tryStmt =
                newTry().apply {
                    location = lines(30, 40)
                    tryBlock = newBlock().apply { location = lines(30, 35) }
                }
            val syncLock = ref("lock", 45).apply { location = lines(45, 46) }
            val syncStmt =
                newSynchronized().apply {
                    location = lines(45, 55)
                    expression = syncLock
                    block =
                        newBlock().apply {
                            statements += newProblemExpression().apply { location = lines(47) }
                        }
                }
            val ternaryStmt =
                newConditional(ref("ready", 56), ref("yes", 57), ref("no", 58)).apply {
                    location = lines(56, 58)
                }
            val fn =
                newFunction("f").apply {
                    location = lines(1, 60)
                    parameters += param
                    body =
                        newBlock().apply {
                            statements += ifStmt
                            statements += doStmt
                            statements += tryStmt
                            statements += syncStmt
                            statements += ternaryStmt
                        }
                }
            newTranslationUnit("test.c").apply { declarations += fn }

            val slice =
                Slice(
                    root = param,
                    criterion = setOf(param),
                    direction = SliceDirection.FORWARD,
                    function = fn,
                    nodes = setOf(param, ifCond, doCond, tryStmt, syncLock, ternaryStmt),
                    calleeNodes = emptySet(),
                    boundary = emptySet(),
                    dependences =
                        listOf(
                            SliceDependence(
                                param,
                                ifCond,
                                DependenceType.DATA,
                                Name("p"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                param,
                                doCond,
                                DependenceType.DATA,
                                Name("p"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                param,
                                tryStmt,
                                DependenceType.DATA,
                                Name("p"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                param,
                                syncLock,
                                DependenceType.DATA,
                                Name("p"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                param,
                                ternaryStmt,
                                DependenceType.DATA,
                                Name("p"),
                                null,
                                null,
                            ),
                        ),
                    truncated = false,
                )

            val graph = slice.toStatementGraph(hops = 2)
            val byId = graph.nodes.associateBy { it.node.id }

            assertEquals(1, byId.getValue(fn.id).endLine)
            assertEquals(6, byId.getValue(ifStmt.id).endLine)
            assertEquals(StatementKind.BRANCH, byId.getValue(ifStmt.id).kind)
            assertEquals(20, byId.getValue(doStmt.id).endLine)
            assertEquals(30, byId.getValue(tryStmt.id).endLine)
            assertEquals(46, byId.getValue(syncStmt.id).endLine)
            assertEquals(58, byId.getValue(ternaryStmt.id).endLine)
            assertFalse(
                byId.getValue(syncStmt.id).warning,
                "Synchronized card should not inherit ProblemNode warnings from its body",
            )
        }

    @Test
    fun testStatementGraphSlicesEnclosingStatementAndSetsEdgeParts(): Unit =
        with(frontend) {
            val varX = newVariable("x").apply { location = lines(2) }
            val declX =
                newDeclarationStatement().apply {
                    declarations += varX
                    location = lines(2)
                }
            val varY = newVariable("y").apply { location = lines(3) }
            val declY =
                newDeclarationStatement().apply {
                    declarations += varY
                    location = lines(3)
                }
            val argX = ref("x", 4)
            val argY = ref("y", 4)
            val call =
                newCall().apply {
                    name = Name("foo")
                    code = "foo(x, y)"
                    location = lines(4)
                    arguments += argX
                    arguments += argY
                }
            val fn =
                newFunction("main").apply {
                    location = lines(1, 5)
                    body =
                        newBlock().apply {
                            statements += declX
                            statements += declY
                            statements += call
                        }
                }
            newTranslationUnit("test.c").apply { declarations += fn }

            addDataDependence(varX, argX)
            addDataDependence(varY, argY)

            // Slicing from argX slices its enclosing statement `foo(x, y)`, so both x and y appear
            val graph =
                statementGraph(argX, SliceDirection.BACKWARD, hops = 2, interprocedural = false)

            assertEquals(call.id, graph.root)
            assertEquals(setOf(call.id, declX.id, declY.id), graph.nodes.map { it.node.id }.toSet())

            val edgeX = graph.edges.single { it.from == declX.id && it.to == call.id }
            assertEquals(varX.id, edgeX.fromPart?.id)
            assertEquals(argX.id, edgeX.toPart?.id)

            val edgeY = graph.edges.single { it.from == declY.id && it.to == call.id }
            assertEquals(varY.id, edgeY.fromPart?.id)
            assertEquals(argY.id, edgeY.toPart?.id)
        }

    @Test
    fun testBridgesDependencesThroughExpressionBlock(): Unit =
        with(frontend) {
            val innerVal = ref("a", 2)
            val exprBlock =
                newBlock().apply {
                    location = lines(2, 3)
                    statements += innerVal
                }
            val target = ref("x", 4)
            val fn =
                newFunction("f").apply {
                    location = lines(1, 5)
                    body =
                        newBlock().apply {
                            statements += exprBlock
                            statements += target
                        }
                }
            newTranslationUnit("test.c").apply { declarations += fn }

            val slice =
                Slice(
                    root = target,
                    criterion = setOf(target),
                    direction = SliceDirection.BACKWARD,
                    function = fn,
                    nodes = setOf(innerVal, exprBlock, target),
                    calleeNodes = emptySet(),
                    boundary = emptySet(),
                    dependences =
                        listOf(
                            SliceDependence(
                                innerVal,
                                exprBlock,
                                DependenceType.DATA,
                                Name("a"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                exprBlock,
                                target,
                                DependenceType.DATA,
                                Name("x"),
                                null,
                                null,
                            ),
                        ),
                    truncated = false,
                )

            val graph = slice.toStatementGraph(hops = 2)

            assertEquals(setOf(target.id, innerVal.id), graph.nodes.map { it.node.id }.toSet())
            val edge = graph.edges.single()
            assertEquals(innerVal.id, edge.from)
            assertEquals(target.id, edge.to)
            assertEquals("x", edge.label)
        }

    @Test
    fun testMoreDeduplicatesSharedHiddenStatements(): Unit =
        with(frontend) {
            val hidden = ref("h", 2)
            val mid1 = ref("m1", 3)
            val mid2 = ref("m2", 4)
            val root = ref("r", 5)
            val fn =
                newFunction("f").apply {
                    location = lines(1, 6)
                    body =
                        newBlock().apply {
                            statements += hidden
                            statements += mid1
                            statements += mid2
                            statements += root
                        }
                }
            newTranslationUnit("test.c").apply { declarations += fn }

            val slice =
                Slice(
                    root = root,
                    criterion = setOf(root),
                    direction = SliceDirection.BACKWARD,
                    function = fn,
                    nodes = setOf(hidden, mid1, mid2, root),
                    calleeNodes = emptySet(),
                    boundary = emptySet(),
                    dependences =
                        listOf(
                            SliceDependence(
                                hidden,
                                mid1,
                                DependenceType.DATA,
                                Name("h"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                hidden,
                                mid2,
                                DependenceType.DATA,
                                Name("h"),
                                null,
                                null,
                            ),
                            SliceDependence(
                                mid1,
                                root,
                                DependenceType.DATA,
                                Name("m1"),
                                null,
                                null,
                            ),
                            SliceDependence(mid2, root, DependenceType.DATA, Name("m2"), null, null),
                        ),
                    truncated = false,
                )

            val graph = slice.toStatementGraph(hops = 1)
            val byId = graph.nodes.associateBy { it.node.id }

            assertEquals(1, byId.getValue(mid1.id).hiddenStatements)
            assertEquals(1, byId.getValue(mid2.id).hiddenStatements)
            assertEquals(
                1,
                graph.hiddenStatements,
                "Shared hidden statement should be counted once",
            )
        }

    @Test
    fun testSliceCountsSeparateStubsFromStatements(): Unit =
        with(frontend) {
            val param = newParameter("p").apply { location = lines(5) }
            val callee =
                newFunction("callee").apply {
                    location = lines(5, 7)
                    parameters += param
                    body = newBlock()
                }
            val callerArg = ref("arg", 2)
            val callerCall =
                newCall().apply {
                    name = Name("callee")
                    location = lines(2)
                    arguments += callerArg
                }
            val caller =
                newFunction("caller").apply {
                    location = lines(1, 3)
                    body = newBlock().apply { statements += callerCall }
                }
            newTranslationUnit("test.c").apply {
                declarations += caller
                declarations += callee
            }

            addDataDependence(callerArg, param)

            val counts = sliceCounts {
                statementGraph(param, it, hops = 2, interprocedural = false)
            }
            assertEquals(0, counts.backward)
            assertEquals(1, counts.backwardOutside)
            assertEquals(0, counts.forward)
            assertEquals(0, counts.forwardOutside)
        }
}
