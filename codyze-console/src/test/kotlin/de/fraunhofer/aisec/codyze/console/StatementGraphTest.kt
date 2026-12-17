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

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Parameter
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.DeclarationStatement
import de.fraunhofer.aisec.cpg.graph.expressions.DoWhile
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Label
import de.fraunhofer.aisec.cpg.graph.expressions.ProblemExpression
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Synchronized
import de.fraunhofer.aisec.cpg.graph.expressions.Try
import de.fraunhofer.aisec.cpg.graph.expressions.While
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.Slice
import de.fraunhofer.aisec.cpg.serialization.SliceDependence
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import java.net.URI
import kotlin.test.*

class StatementGraphTest {
    private val uri = URI("file:/test.c")

    private fun lines(startLine: Int, endLine: Int = startLine) =
        PhysicalLocation(uri, Region(startLine, 1, endLine, 20))

    private fun ref(name: String, line: Int) =
        Reference().apply {
            this.name = Name(name)
            code = name
            location = lines(line)
        }

    private fun addDataDependence(from: Node, to: Node) {
        from.nextPDGEdges += Dataflow(from, to)
    }

    @Test
    fun testEnclosingStatementForCompoundAndLabeledNodes() {
        val param = Parameter().apply { name = Name("p") }
        val cond = ref("cond", 2)
        val thenStmt = ref("a", 3)
        val ifStmt =
            IfElse().apply {
                condition = cond
                thenStatement = thenStmt
            }
        val lock = ref("lock", 5)
        val syncInner = ref("inside", 6)
        val syncStmt =
            Synchronized().apply {
                expression = lock
                block = Block().apply { statements += syncInner }
            }
        val loopCond = ref("running", 8)
        val loopBody = ref("step", 9)
        val whileStmt =
            While().apply {
                condition = loopCond
                statement = loopBody
            }
        val labeled =
            Label().apply {
                label = "outer"
                subStatement = whileStmt
            }
        val fn =
            Function().apply {
                name = Name("f")
                parameters += param
                body =
                    Block().apply {
                        statements += ifStmt
                        statements += syncStmt
                        statements += labeled
                    }
            }
        TranslationUnit().apply { declarations += fn }

        assertSame(fn, param.enclosingStatement())
        assertSame(ifStmt, cond.enclosingStatement())
        assertSame(thenStmt, thenStmt.enclosingStatement())
        assertSame(syncStmt, lock.enclosingStatement())
        assertSame(syncInner, syncInner.enclosingStatement())
        assertSame(whileStmt, loopCond.enclosingStatement())
        assertSame(loopBody, loopBody.enclosingStatement())
    }

    @Test
    fun testHeaderEndLinesAndSynchronizedBadges() {
        val param =
            Parameter().apply {
                name = Name("p")
                location = lines(1)
            }
        val ifCond = ref("c", 5).apply { location = lines(5, 6) }
        val ifStmt =
            IfElse().apply {
                location = lines(5, 15)
                condition = ifCond
            }
        val doCond = ref("again", 25)
        val doStmt =
            DoWhile().apply {
                location = lines(20, 25)
                condition = doCond
            }
        val tryStmt =
            Try().apply {
                location = lines(30, 40)
                tryBlock = Block().apply { location = lines(30, 35) }
            }
        val syncLock = ref("lock", 45).apply { location = lines(45, 46) }
        val syncStmt =
            Synchronized().apply {
                location = lines(45, 55)
                expression = syncLock
                block =
                    Block().apply {
                        statements += ProblemExpression().apply { location = lines(47) }
                    }
            }
        val fn =
            Function().apply {
                name = Name("f")
                location = lines(1, 60)
                parameters += param
                body =
                    Block().apply {
                        statements += ifStmt
                        statements += doStmt
                        statements += tryStmt
                        statements += syncStmt
                    }
            }
        TranslationUnit().apply { declarations += fn }

        val slice =
            Slice(
                root = param,
                criterion = setOf(param),
                direction = SliceDirection.FORWARD,
                function = fn,
                nodes = setOf(param, ifCond, doCond, tryStmt, syncLock),
                calleeNodes = emptySet(),
                boundary = emptySet(),
                dependences =
                    listOf(
                        SliceDependence(param, ifCond, DependenceType.DATA, Name("p"), null, null),
                        SliceDependence(param, doCond, DependenceType.DATA, Name("p"), null, null),
                        SliceDependence(param, tryStmt, DependenceType.DATA, Name("p"), null, null),
                        SliceDependence(param, syncLock, DependenceType.DATA, Name("p"), null, null),
                    ),
                truncated = false,
            )

        val graph = slice.toStatementGraph(hops = 2)
        val byId = graph.nodes.associateBy { it.node.id }

        assertEquals(1, byId.getValue(fn.id).endLine)
        assertEquals(6, byId.getValue(ifStmt.id).endLine)
        assertEquals(StatementKind.BRANCH, byId.getValue(ifStmt.id).kind)
        assertEquals(20, byId.getValue(doStmt.id).endLine)
        assertEquals(StatementKind.BRANCH, byId.getValue(doStmt.id).kind)
        assertEquals(30, byId.getValue(tryStmt.id).endLine)
        assertEquals(46, byId.getValue(syncStmt.id).endLine)
        assertFalse(
            byId.getValue(syncStmt.id).warning,
            "Synchronized card should not inherit ProblemNode warnings from its body",
        )
    }

    @Test
    fun testStatementGraphSlicesEnclosingStatementAndSetsEdgeParts() {
        val varX =
            Variable().apply {
                name = Name("x")
                location = lines(2)
            }
        val declX =
            DeclarationStatement().apply {
                declarations += varX
                location = lines(2)
            }
        val varY =
            Variable().apply {
                name = Name("y")
                location = lines(3)
            }
        val declY =
            DeclarationStatement().apply {
                declarations += varY
                location = lines(3)
            }
        val argX = ref("x", 4)
        val argY = ref("y", 4)
        val call =
            Call().apply {
                name = Name("foo")
                code = "foo(x, y)"
                location = lines(4)
                arguments += argX
                arguments += argY
            }
        val fn =
            Function().apply {
                name = Name("main")
                location = lines(1, 5)
                body =
                    Block().apply {
                        statements += declX
                        statements += declY
                        statements += call
                    }
            }
        TranslationUnit().apply { declarations += fn }

        addDataDependence(varX, argX)
        addDataDependence(varY, argY)

        // Slicing from argX slices its enclosing statement `foo(x, y)`, so both x and y appear
        val graph = statementGraph(argX, SliceDirection.BACKWARD, hops = 2)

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
    fun testBridgesDependencesThroughExpressionBlock() {
        val innerVal = ref("a", 2)
        val exprBlock =
            Block().apply {
                location = lines(2, 3)
                statements += innerVal
            }
        val target = ref("x", 4)
        val fn =
            Function().apply {
                name = Name("f")
                location = lines(1, 5)
                body =
                    Block().apply {
                        statements += exprBlock
                        statements += target
                    }
            }
        TranslationUnit().apply { declarations += fn }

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
    fun testMoreDeduplicatesSharedHiddenStatements() {
        val hidden = ref("h", 2)
        val mid1 = ref("m1", 3)
        val mid2 = ref("m2", 4)
        val root = ref("r", 5)
        val fn =
            Function().apply {
                name = Name("f")
                location = lines(1, 6)
                body =
                    Block().apply {
                        statements += hidden
                        statements += mid1
                        statements += mid2
                        statements += root
                    }
            }
        TranslationUnit().apply { declarations += fn }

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
                        SliceDependence(hidden, mid1, DependenceType.DATA, Name("h"), null, null),
                        SliceDependence(hidden, mid2, DependenceType.DATA, Name("h"), null, null),
                        SliceDependence(mid1, root, DependenceType.DATA, Name("m1"), null, null),
                        SliceDependence(mid2, root, DependenceType.DATA, Name("m2"), null, null),
                    ),
                truncated = false,
            )

        val graph = slice.toStatementGraph(hops = 1)
        val byId = graph.nodes.associateBy { it.node.id }

        assertEquals(1, byId.getValue(mid1.id).hiddenStatements)
        assertEquals(1, byId.getValue(mid2.id).hiddenStatements)
        assertEquals(1, graph.hiddenStatements, "Shared hidden statement should be counted once")
    }

    @Test
    fun testSliceCountsIncludesBoundaryStubs() {
        val param =
            Parameter().apply {
                name = Name("p")
                location = lines(5)
            }
        val callee =
            Function().apply {
                name = Name("callee")
                location = lines(5, 7)
                parameters += param
                body = Block()
            }
        val callerArg = ref("arg", 2)
        val callerCall =
            Call().apply {
                name = Name("callee")
                location = lines(2)
                arguments += callerArg
            }
        val caller =
            Function().apply {
                name = Name("caller")
                location = lines(1, 3)
                body = Block().apply { statements += callerCall }
            }
        TranslationUnit().apply {
            declarations += caller
            declarations += callee
        }

        addDataDependence(callerArg, param)

        val counts = sliceCounts(param, hops = 2)
        assertEquals(1, counts.backward)
        assertEquals(0, counts.forward)
    }
}
