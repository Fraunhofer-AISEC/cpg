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
package de.fraunhofer.aisec.cpg.serialization

import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.frontends.TestLanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.singleTranslationUnit
import de.fraunhofer.aisec.cpg.frontends.testFrontend
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.OverlayNode
import de.fraunhofer.aisec.cpg.graph.edges.flows.CallingContextIn
import de.fraunhofer.aisec.cpg.graph.edges.flows.CallingContextOut
import de.fraunhofer.aisec.cpg.graph.edges.flows.ContextSensitiveDataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.ControlDependence
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Return
import de.fraunhofer.aisec.cpg.passes.ControlDependenceGraphPass
import de.fraunhofer.aisec.cpg.passes.ProgramDependenceGraphPass
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import de.fraunhofer.aisec.cpg.sarif.Region
import java.net.URI
import kotlin.test.*
import kotlin.test.assertFalse

class SlicingTest {
    private val frontend = TestLanguageFrontend()

    private fun dataFlow(from: Node, to: Node) {
        from.nextPDGEdges += Dataflow(from, to)
    }

    private fun controlFlow(from: Node, to: Node, vararg branches: Boolean) {
        from.nextPDGEdges += ControlDependence(from, to, branches.toSet())
    }

    /**
     * A backward slice follows data and control dependences to what a node depends on, a forward
     * slice to what depends on it. The PDG edges are added by hand:
     * ```
     * fun f() {
     *   var x            // source
     *   if (flag) {      // controls target (then branch)
     *     x              // target: data from source
     *   }
     *   y                // downstream: data from target
     * }
     * ```
     */
    @Test
    fun testBackwardAndForwardSliceWithDataAndControlDependences(): Unit =
        with(frontend) {
            val cond = newReference("flag")
            val source = newVariable("x")
            val target = newReference("x")
            val downstream = newReference("y")
            val ifStmt =
                newIfElse().apply {
                    condition = cond
                    thenStatement = newBlock().apply { statements += target }
                }
            val fn =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += ifStmt
                            statements += downstream
                        }
                }
            newTranslationUnit("test").apply { declarations += fn }
            fn.body?.let { (it as Block).statements.add(0, newReference("init")) }
            source.astParent = fn.body

            dataFlow(source, target)
            controlFlow(ifStmt, target, true)
            dataFlow(target, downstream)

            val backward = target.slice(SliceDirection.BACKWARD)
            assertSame(fn, backward.function)
            assertEquals(setOf(target, source, ifStmt), backward.nodes)
            assertFalse(backward.truncated)

            val dataDep = backward.dependences.single { it.type == DependenceType.DATA }
            assertSame(source, dataDep.from)
            assertSame(target, dataDep.to)
            assertEquals("x", dataDep.variable?.localName)
            assertNull(dataDep.branch)
            assertNull(dataDep.through)

            val ctrlDep = backward.dependences.single { it.type == DependenceType.CONTROL }
            assertSame(ifStmt, ctrlDep.from)
            assertSame(target, ctrlDep.to)
            assertNull(ctrlDep.variable)
            assertEquals(true, ctrlDep.branch)

            val forward = target.slice(SliceDirection.FORWARD)
            assertEquals(setOf(target, downstream), forward.nodes)
            val fwdDep = forward.dependences.single()
            assertSame(target, fwdDep.from)
            assertSame(downstream, fwdDep.to)
            assertEquals("y", fwdDep.variable?.localName)
        }

    /**
     * The same as above, but with the dependences that the passes of the CPG compute instead of
     * hand-made edges.
     *
     * ```
     * int main() {
     *   int i = rand();
     *   if (i < 0) {
     *     i = 0;         // data from the literal, control from the if (then branch)
     *   }
     *   return i;        // slice backward from here
     * }
     * ```
     */
    @Test
    fun testSliceWithTheDependencesOfThePasses() {
        val result =
            testFrontend {
                    it.registerLanguage<TestLanguage>()
                    it.defaultPasses()
                    it.registerPass<ControlDependenceGraphPass>()
                    it.registerPass<ProgramDependenceGraphPass>()
                }
                .build {
                    singleTranslationUnit("if.cpp") { tu ->
                        newFunction("main", holder = tu, enterScope = true) { func ->
                            func.body =
                                newBlock(enterScope = true) { block ->
                                    block.statements += newDeclarationStatement { declStmt ->
                                        newVariable("i", objectType("int"), holder = declStmt) {
                                            it.initializer = newCall(newReference("rand"))
                                        }
                                    }
                                    block.statements += newIfElse { ifElse ->
                                        ifElse.condition =
                                            newBinaryOperator("<") {
                                                it.lhs = newReference("i")
                                                it.rhs = newLiteral(0, objectType("int"))
                                            }
                                        ifElse.thenStatement =
                                            newBlock(enterScope = true) { thenBlock ->
                                                thenBlock.statements +=
                                                    newAssign(
                                                        operatorCode = "=",
                                                        lhs = listOf(newReference("i")),
                                                        rhs =
                                                            listOf(newLiteral(0, objectType("int"))),
                                                    )
                                            }
                                    }
                                    block.statements += newReturn {
                                        it.returnValue = newReference("i")
                                    }
                                }
                        }
                    }
                }

        val main = assertNotNull(result.functions["main"])
        val ret = main.allChildren<Return>().single()
        val slice = ret.slice(SliceDirection.BACKWARD)
        val ifElse = main.allChildren<IfElse>().single()
        val assigned = ifElse.thenStatement.allChildren<Reference>().single()
        val variable = assertNotNull(main.variables["i"])
        assertSame(main, slice.function)
        assertFalse(slice.truncated)
        assertTrue(variable in slice.nodes)
        assertTrue(assigned in slice.nodes)
        // The assignment in the then branch is control dependent on the condition
        assertTrue(
            slice.dependences.any {
                it.from === ifElse.condition &&
                    it.to === assigned &&
                    it.type == DependenceType.CONTROL &&
                    it.branch == true
            }
        )
        // The returned value comes from the declaration of i (if the branch is not taken)
        assertTrue(
            slice.dependences.any {
                it.from === variable &&
                    it.type == DependenceType.DATA &&
                    it.variable?.localName == "i"
            }
        )
    }

    /**
     * The criterion is the node with its AST children: the name of a call stands for the whole
     * call, and the bodies of statements are left out.
     *
     * ```
     * fun f() {
     *   foo(x)                     // slice from `foo`
     *   if (c) { inner }           // slice from the if
     *   synchronized (lock) { syncInner }
     *   done: labeledInner
     * }
     * ```
     */
    @Test
    fun testCriterionExpandsCalleeToCallAndStopsAtBodies(): Unit =
        with(frontend) {
            val calleeRef = newReference("foo")
            val arg = newReference("x")
            val call =
                newCall().apply {
                    name = Name("foo")
                    callee = calleeRef
                    arguments += arg
                }
            val cond = newReference("c")
            val insideThen = newReference("inner")
            val ifStmt =
                newIfElse().apply {
                    condition = cond
                    thenStatement = newBlock().apply { statements += insideThen }
                }
            val lock = newReference("lock")
            val syncBody = newReference("syncInner")
            val syncStmt =
                newSynchronized().apply {
                    expression = lock
                    block = newBlock().apply { statements += syncBody }
                }
            val labeledInner = newReference("labeledInner")
            val labelStmt =
                newLabel().apply {
                    label = "done"
                    subStatement = labeledInner
                }
            val fn =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += call
                            statements += ifStmt
                            statements += syncStmt
                            statements += labelStmt
                        }
                }
            newTranslationUnit("test").apply { declarations += fn }

            // Clicking on a call's callee expands the criterion to the whole call and its arguments
            val callSlice = calleeRef.slice(SliceDirection.BACKWARD)
            assertEquals(setOf(call, calleeRef, arg), callSlice.criterion)

            // Slicing from an if-statement includes its condition, not statements inside its body
            val ifSlice = ifStmt.slice(SliceDirection.BACKWARD)
            assertTrue(ifStmt in ifSlice.criterion)
            assertTrue(cond in ifSlice.criterion)
            assertFalse(insideThen in ifSlice.criterion)

            // Synchronized and Label stop before their bodies too
            val syncSlice = syncStmt.slice(SliceDirection.BACKWARD)
            assertTrue(lock in syncSlice.criterion)
            assertFalse(syncBody in syncSlice.criterion)

            val labelSlice = labelStmt.slice(SliceDirection.BACKWARD)
            assertTrue(labelStmt in labelSlice.criterion)
            assertFalse(labeledInner in labelSlice.criterion)
        }

    /**
     * The function of a lambda is part of the criterion as a value, without its parameters. A
     * backward slice does not follow what flows into it (its return values), a forward slice
     * follows its uses but not into its body. A slice from inside of it is limited to it.
     *
     * ```
     * fun f() {
     *   run(lambda (p) {   // slice from the call
     *     return p         // slice backward from p
     *   })
     * }
     * ```
     */
    @Test
    fun testLambdaIsPartOfTheCriterionWithoutItsParameters(): Unit =
        with(frontend) {
            val param = newParameter("p")
            val paramUse = newReference("p")
            val ret = newReturn().apply { returnValue = paramUse }
            val inner =
                newFunction("lambda").apply {
                    parameters += param
                    body = newBlock().apply { statements += ret }
                }
            val lambda = newLambda().apply { function = inner }
            val callee = newReference("run")
            val call =
                newCall().apply {
                    name = Name("run")
                    this.callee = callee
                    arguments += lambda
                }
            val outer = newFunction("f").apply { body = newBlock().apply { statements += call } }
            newTranslationUnit("test").apply { declarations += outer }

            dataFlow(inner, lambda)
            dataFlow(lambda, call)
            dataFlow(param, paramUse)
            dataFlow(paramUse, ret)
            dataFlow(ret, inner)
            controlFlow(inner, ret)

            val backward = call.slice(SliceDirection.BACKWARD)
            assertSame(outer, backward.function)
            assertEquals(setOf(call, callee, lambda, inner), backward.criterion)
            assertEquals(setOf(call, callee, lambda, inner), backward.nodes)
            assertTrue(
                backward.boundary.isEmpty(),
                "The return values of the lambda are not followed",
            )

            val forward = call.slice(SliceDirection.FORWARD)
            assertTrue(forward.boundary.isEmpty(), "The body of the lambda is not followed")
            assertTrue(ret !in forward.nodes)

            val innerSlice = paramUse.slice(SliceDirection.BACKWARD)
            assertSame(inner, innerSlice.function)
            assertEquals(setOf(paramUse, param), innerSlice.nodes)
        }

    /**
     * A named nested function is defined by a declaration statement, e.g. a `def` in a `def` in
     * Python. Slicing that statement forward finds the uses of the function; backward, the
     * definition depends on nothing.
     *
     * ```
     * def f():
     *   def inner(p):      // slice from the definition
     *     return p
     *   inner              // a use of inner
     * ```
     */
    @Test
    fun testNamedNestedFunctionIsSlicedAsAValue(): Unit =
        with(frontend) {
            val param = newParameter("p")
            val paramUse = newReference("p")
            val ret = newReturn().apply { returnValue = paramUse }
            val inner =
                newFunction("inner").apply {
                    parameters += param
                    body = newBlock().apply { statements += ret }
                }
            val definition = newDeclarationStatement().apply { addDeclaration(inner) }
            val use = newReference("inner")
            val outer =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += definition
                            statements += use
                        }
                }
            newTranslationUnit("test").apply { declarations += outer }

            dataFlow(inner, use)
            dataFlow(param, paramUse)
            dataFlow(paramUse, ret)
            dataFlow(ret, inner)
            controlFlow(inner, ret)

            val forward = definition.slice(SliceDirection.FORWARD)
            assertSame(outer, forward.function)
            assertEquals(setOf(definition, inner), forward.criterion)
            assertEquals(setOf(definition, inner, use), forward.nodes)
            assertTrue(forward.boundary.isEmpty(), "The body of inner is not followed")
            val dependence = forward.dependences.single()
            assertSame(inner, dependence.from)
            assertSame(use, dependence.to)

            val backward = definition.slice(SliceDirection.BACKWARD)
            assertEquals(setOf(definition, inner), backward.nodes)
            assertTrue(backward.boundary.isEmpty(), "The return values of inner are not followed")
            assertTrue(backward.dependences.isEmpty())
        }

    /**
     * A call is followed into the called function and back; the nodes in the callee become callee
     * nodes, and the argument is connected to the call by a summary dependence.
     *
     * ```
     * fun helper(p) { return p }
     * fun main() {
     *   var x
     *   helper(x)        // x flows into p, the return value back to the call
     *   y                // data from the call; slice backward from here
     * }
     * ```
     */
    @Test
    fun testFollowsCallIntoCalleeAndCreatesSummaryDependence(): Unit =
        with(frontend) {
            val param = newParameter("p")
            val paramUse = newReference("p")
            val ret = newReturn().apply { returnValue = paramUse }
            val helper =
                newFunction("helper").apply {
                    parameters += param
                    body = newBlock().apply { statements += ret }
                }

            val arg = newReference("x")
            val call =
                newCall().apply {
                    name = Name("helper")
                    arguments += arg
                }
            val src = newVariable("x")
            val dst = newReference("y")
            val caller =
                newFunction("main").apply {
                    body =
                        newBlock().apply {
                            statements += call
                            statements += dst
                        }
                }
            src.astParent = caller.body
            newTranslationUnit("test").apply {
                declarations += helper
                declarations += caller
            }

            // src -> arg --(CallingContextIn)--> param -> paramUse -> ret --(CallingContextOut)-->
            // call
            // -> dst
            dataFlow(src, arg)
            arg.nextPDGEdges +=
                ContextSensitiveDataflow(
                    arg,
                    param,
                    callingContexts = listOf(CallingContextIn(mutableListOf(call))),
                )
            dataFlow(param, paramUse)
            dataFlow(paramUse, ret)
            ret.nextPDGEdges +=
                ContextSensitiveDataflow(
                    ret,
                    call,
                    callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                )
            dataFlow(call, dst)

            val backward = dst.slice(SliceDirection.BACKWARD)
            assertEquals(setOf(dst, call, arg, src), backward.nodes)
            assertEquals(setOf(ret, paramUse, param), backward.calleeNodes)
            assertTrue(backward.boundary.isEmpty())

            val summary = backward.dependences.single { it.through != null }
            assertSame(arg, summary.from)
            assertSame(call, summary.to)
            assertSame(call, summary.through)
            assertEquals(DependenceType.DATA, summary.type)

            // With a call depth of 0, the call is not followed into helper
            val shallow = dst.slice(SliceDirection.BACKWARD, maxCallDepth = 0)
            assertTrue(shallow.calleeNodes.isEmpty())
            assertTrue(param !in shallow.nodes)
        }

    /**
     * Dependences that leave the function without going through a call end in the boundary and are
     * not followed further.
     *
     * ```
     * fun caller() { orig; arg }   // orig -> arg -> p
     * fun callee(p) { p }          // slice backward from the use of p
     * ```
     */
    @Test
    fun testStopsAtBoundaryNodesOutsideFunction(): Unit =
        with(frontend) {
            val outerSrc = newReference("orig")
            val callerArg = newReference("arg")
            val caller =
                newFunction("caller").apply {
                    body =
                        newBlock().apply {
                            statements += outerSrc
                            statements += callerArg
                        }
                }
            val param = newParameter("p")
            val use = newReference("p")
            val callee =
                newFunction("callee").apply {
                    parameters += param
                    body = newBlock().apply { statements += use }
                }
            newTranslationUnit("test").apply {
                declarations += caller
                declarations += callee
            }

            dataFlow(outerSrc, callerArg)
            dataFlow(callerArg, param)
            dataFlow(param, use)

            val backward = use.slice(SliceDirection.BACKWARD)
            assertEquals(setOf(use, param), backward.nodes)
            assertEquals(setOf(callerArg), backward.boundary)
            assertFalse(outerSrc in backward.nodes)
            assertFalse(outerSrc in backward.boundary)
        }

    /**
     * The function is the entry of the control dependences; the slice includes it, but does not
     * follow what the function itself depends on, e.g. its return values.
     *
     * ```
     * fun f() {          // controls s; res flows into f
     *   s                // slice backward from here
     *   res
     * }
     * ```
     */
    @Test
    fun testFunctionEntryNodeIsNotExpandedBackward(): Unit =
        with(frontend) {
            val retVal = newReference("res")
            val stmt = newReference("s")
            val fn =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += stmt
                            statements += retVal
                        }
                }
            newTranslationUnit("test").apply { declarations += fn }

            // Function entry controls stmt, and retVal flows into fn (return value of function)
            controlFlow(fn, stmt)
            dataFlow(retVal, fn)

            val backward = stmt.slice(SliceDirection.BACKWARD)
            assertEquals(setOf(stmt, fn), backward.nodes)
            assertFalse(
                retVal in backward.nodes,
                "Dependences of the function entry should not be followed",
            )
        }

    /**
     * The dependence of a call on the function it invokes is left out if that function is analyzed,
     * and kept if it has no body.
     *
     * ```
     * fun analyzed() {}
     * fun external()               // no body
     * fun main() {
     *   analyzed()                 // slice backward from each call
     *   external()
     * }
     * ```
     */
    @Test
    fun testBackwardSliceOnlyKeepsCalledFunctionsWithoutBody(): Unit =
        with(frontend) {
            val analyzed = newFunction("analyzed").apply { body = newBlock() }
            val external = newFunction("external")
            val analyzedCall = newCall(newReference("analyzed")).apply { invokeEdges += analyzed }
            val externalCall = newCall(newReference("external")).apply { invokeEdges += external }
            val main =
                newFunction("main").apply {
                    body =
                        newBlock().apply {
                            statements += analyzedCall
                            statements += externalCall
                        }
                }
            newTranslationUnit("test").apply {
                declarations += analyzed
                declarations += external
                declarations += main
            }
            dataFlow(analyzed, analyzedCall.callee)
            dataFlow(analyzedCall.callee, analyzedCall)
            dataFlow(external, externalCall.callee)
            dataFlow(externalCall.callee, externalCall)

            val analyzedSlice = analyzedCall.slice(SliceDirection.BACKWARD)
            assertTrue(analyzedSlice.boundary.isEmpty())
            assertTrue(analyzed !in analyzedSlice.nodes)

            val externalSlice = externalCall.slice(SliceDirection.BACKWARD)
            assertEquals(setOf<Node>(external), externalSlice.boundary)
        }

    /**
     * An overlay is part of the function of its underlying node, and a function is not affected by
     * what it returns.
     *
     * ```
     * fun f() {
     *   val x = 1        // an overlay of x affects the use of x
     *   return x
     * }
     * ```
     */
    @Test
    fun testSliceWithOverlayAndReturn(): Unit =
        with(frontend) {
            val x = newVariable("x")
            val use = newReference("x").apply { refersTo = x }
            val returnStatement = newReturn().apply { returnValues = mutableListOf(use) }
            val f =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += newDeclarationStatement().apply { declarations += x }
                            statements += returnStatement
                        }
                }
            newTranslationUnit("test").apply { declarations += f }
            val overlay = TestOverlay().apply { underlyingNode = x }
            dataFlow(overlay, use)
            dataFlow(use, returnStatement)
            dataFlow(returnStatement, f)

            val backward = use.slice(SliceDirection.BACKWARD)
            assertTrue(overlay in backward.nodes)
            assertTrue(backward.boundary.isEmpty())

            val forward = use.slice(SliceDirection.FORWARD)
            assertTrue(returnStatement in forward.nodes)
            assertTrue(f !in forward.nodes)
        }

    /**
     * A field without an initial value is left out if it is accessed on a variable, which the slice
     * depends on anyway.
     *
     * ```
     * struct S { int plain; int initialized = 1; };
     * fun f(S s) {
     *   s.plain            // slice backward from each access
     *   s.initialized
     * }
     * ```
     */
    @Test
    fun testBackwardSliceSkipsFieldsWithoutInitialValue(): Unit =
        with(frontend) {
            val plain = newField("plain")
            val initialized = newField("initialized").apply { initializer = newLiteral(1) }
            val s = newParameter("s")
            fun access(name: String) =
                newMemberAccess(name, newReference("s").apply { refersTo = s })
            val plainAccess = access("plain")
            val initializedAccess = access("initialized")
            val f =
                newFunction("f").apply {
                    parameters += s
                    body =
                        newBlock().apply {
                            statements += plainAccess
                            statements += initializedAccess
                        }
                }
            newTranslationUnit("test").apply {
                declarations +=
                    newRecord("S", "struct").apply {
                        fields += plain
                        fields += initialized
                    }
                declarations += f
            }
            dataFlow(plain, plainAccess)
            dataFlow(initialized, initializedAccess)

            assertTrue(plainAccess.slice(SliceDirection.BACKWARD).boundary.isEmpty())
            assertEquals(
                setOf<Node>(initialized),
                initializedAccess.slice(SliceDirection.BACKWARD).boundary,
            )
        }

    /**
     * Across functions, the slice keeps what an intraprocedural one leaves out: a field without an
     * initial value leads to its writes, and the return values of a function to its callers.
     *
     * ```
     * struct S { int plain; };
     * fun f(S s) {
     *   return s.plain
     * }
     * ```
     */
    @Test
    fun testInterproceduralSliceKeepsFieldsAndReturnTarget(): Unit =
        with(frontend) {
            val plain = newField("plain")
            val s = newParameter("s")
            val access = newMemberAccess("plain", newReference("s").apply { refersTo = s })
            val returnStatement = newReturn().apply { returnValues = mutableListOf(access) }
            val f =
                newFunction("f").apply {
                    parameters += s
                    body = newBlock().apply { statements += returnStatement }
                }
            newTranslationUnit("test").apply {
                declarations += newRecord("S", "struct").apply { fields += plain }
                declarations += f
            }
            dataFlow(plain, access)
            dataFlow(access, returnStatement)
            dataFlow(returnStatement, f)
            // A node without a location counts as outside of the analyzed code
            listOf(plain, access, returnStatement, f).forEach {
                it.location = PhysicalLocation(URI("test.c"), Region(1, 1, 1, 2))
            }

            val backward = access.slice(SliceDirection.BACKWARD, interprocedural = true)
            assertTrue(plain in backward.nodes)

            val forward = access.slice(SliceDirection.FORWARD, interprocedural = true)
            assertTrue(f in forward.nodes)
        }

    /**
     * A function whose value flows from a call of itself does not lead to ever deeper call stacks:
     * ```
     * fun f() {
     *   return f()
     * }
     * ```
     */
    @Test
    fun testInterproceduralSliceBoundsTheCallStack(): Unit =
        with(frontend) {
            val callee = newReference("f")
            val call = newCall(callee)
            val returnStatement = newReturn().apply { returnValues = mutableListOf(call) }
            val f =
                newFunction("f").apply { body = newBlock().apply { statements += returnStatement } }
            callee.refersTo = f
            newTranslationUnit("test").apply { declarations += f }
            dataFlow(f, callee)
            dataFlow(callee, call)
            dataFlow(call, returnStatement)
            dataFlow(returnStatement, f)
            // A node without a location counts as outside of the analyzed code
            listOf(callee, call, returnStatement, f).forEach {
                it.location = PhysicalLocation(URI("test.c"), Region(1, 1, 1, 2))
            }

            val slice =
                call.slice(SliceDirection.BACKWARD, interprocedural = true, maxStates = 1_000)
            assertTrue(f in slice.nodes)
            assertFalse(slice.truncated)
        }

    /**
     * The slice stops and is truncated when the traversal has used up its budget of states.
     *
     * ```
     * fun f() { a; b; c; d }   // a -> b -> c -> d, slice backward from d
     * ```
     */
    @Test
    fun testSliceIsTruncatedWhenTheBudgetIsUsedUp(): Unit =
        with(frontend) {
            val chain =
                listOf(newReference("a"), newReference("b"), newReference("c"), newReference("d"))
            val fn =
                newFunction("f").apply {
                    body = newBlock().apply { chain.forEach { statements += it } }
                }
            newTranslationUnit("test").apply { declarations += fn }
            chain.zipWithNext().forEach { (from, to) -> dataFlow(from, to) }

            val full = chain.last().slice(SliceDirection.BACKWARD)
            assertFalse(full.truncated)
            assertEquals(chain.toSet(), full.nodes)

            val limited = chain.last().slice(SliceDirection.BACKWARD, maxStates = 2)
            assertTrue(limited.truncated)
            assertTrue(chain.first() !in limited.nodes)
        }

    /**
     * [Slice.toJSON] keeps the IDs, the direction, the function and the dependences.
     *
     * ```
     * fun f() { a; b }   // a -> b, slice backward from b
     * ```
     */
    @Test
    fun testSliceToJsonSerializesFields(): Unit =
        with(frontend) {
            val src = newReference("a")
            val dst = newReference("b")
            val fn =
                newFunction("f").apply {
                    body =
                        newBlock().apply {
                            statements += src
                            statements += dst
                        }
                }
            newTranslationUnit("test").apply { declarations += fn }
            dst.name = Name("b", Name("ns"))
            dataFlow(src, dst)

            val slice = dst.slice(SliceDirection.BACKWARD)
            // The slice keeps the full name of the variable, the JSON only its local name
            assertEquals(dst.name, slice.dependences.single().variable)
            val json = slice.toJSON()
            assertEquals(dst.id, json.root)
            assertEquals(listOf(dst.id), json.criterion)
            assertEquals(SliceDirection.BACKWARD, json.direction)
            assertEquals(fn.id, json.function?.id)
            assertEquals(setOf(dst.id, src.id), json.nodes.map { it.id }.toSet())
            val dep = json.dependences.single()
            assertEquals(src.id, dep.from)
            assertEquals(dst.id, dep.to)
            assertEquals(DependenceType.DATA, dep.type)
            assertEquals("b", dep.variable)
            assertFalse(json.truncated)
        }
}

/** An overlay without a meaning of its own. */
private class TestOverlay : OverlayNode()
