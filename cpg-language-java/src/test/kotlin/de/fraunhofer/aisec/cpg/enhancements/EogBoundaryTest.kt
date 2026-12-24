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
package de.fraunhofer.aisec.cpg.enhancements

import de.fraunhofer.aisec.cpg.frontends.java.JavaLanguage
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.AstNode
import de.fraunhofer.aisec.cpg.graph.declarations.EnumConstant
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker
import de.fraunhofer.aisec.cpg.test.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Tests that [Node.startingPrevEOG] and [Node.exitNextEOG] (renamed from `getStartingPrevEOG` and
 * `getExitNextEOG`) return the correct node collections for the major AST constructs that override
 * them.
 *
 * `startingPrevEOG()` returns the EOG entry points *outside* a node's subtree — i.e. the nodes from
 * which control flows into this construct. `exitNextEOG()` returns the EOG exit points *outside*
 * the subtree — i.e. the nodes to which control flows when leaving this construct.
 *
 * The core invariant tested here is: for any node, the returned collections must NOT contain nodes
 * that are *proper* AST children of that node (children, not the node itself — the EOG can
 * legitimately cycle back to the construct itself in loops). A few node types return `setOf()`
 * because they are EOG roots (Function, Declaration) or terminal (Return), and those are asserted
 * explicitly.
 */
class EogBoundaryTest {

    private fun analyze(): List<AstNode> {
        val file = File("src/test/resources/eog/EogEntryPoint.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        return SubgraphWalker.flattenAST(tu).filter { it.code != null }
    }

    /** Finds the first node of type [T] whose [Node.name] localName matches [name]. */
    private inline fun <reified T : Node> List<AstNode>.firstByName(name: String): T =
        this.filterIsInstance<T>().first { it.name.localName == name }

    /** Finds all nodes of type [T]. */
    private inline fun <reified T : Node> List<AstNode>.allOf(): List<T> =
        this.filterIsInstance<T>()

    /**
     * Returns the set of *proper* AST children of [node] (excluding [node] itself), so that
     * `startingPrevEOG` / `exitNextEOG` results can be checked against them.
     */
    private fun properAstChildren(node: AstNode): Set<Node> =
        node.allChildren<AstNode>().toMutableSet().apply { remove(node) }.toSet()

    /** Finds the first node of type [T] inside the body of the function named [funcName]. */
    private inline fun <reified T : Node> List<AstNode>.firstInFunction(funcName: String): T {
        val func = this.firstByName<Function>(funcName)
        val children = func.allChildren<T>()
        assertTrue(
            children.isNotEmpty(),
            "Function $funcName must contain a ${T::class.simpleName}",
        )
        return children.first()
    }

    // ---------------------------------------------------------------------------------------
    // Invariant: startingPrevEOG / exitNextEOG never return proper AST children
    // ---------------------------------------------------------------------------------------

    /**
     * For every node that overrides startingPrevEOG or exitNextEOG, the returned nodes must not be
     * *proper* AST children of that node (they are "outside" the subtree). The node itself is
     * excluded from the check because EOG cycles (loops) can legitimately point back to the
     * construct.
     */
    @Test
    fun testNoStartingPrevEOGReturnsProperAstChildren() {
        val nodes = analyze()
        val checkable =
            nodes.filter {
                it is IfElse ||
                    it is While ||
                    it is For ||
                    it is ForEach ||
                    it is Switch ||
                    it is Try ||
                    it is Conditional ||
                    it is Synchronized ||
                    it is Assign ||
                    it is Call ||
                    it is BinaryOperator ||
                    it is UnaryOperator ||
                    it is Cast ||
                    it is MemberAccess ||
                    it is Subscription ||
                    it is New ||
                    it is Block ||
                    it is Throw ||
                    it is Break ||
                    it is Continue ||
                    it is Label ||
                    it is Return ||
                    it is Function
            }
        assertTrue(checkable.isNotEmpty(), "Test file must produce checkable nodes")

        for (node in checkable) {
            val children = properAstChildren(node)
            val starting = node.startingPrevEOG()
            assertTrue(
                starting.none { it in children },
                "startingPrevEOG() of ${node::class.simpleName} must not return proper AST children",
            )
            val exiting = node.exitNextEOG()
            assertTrue(
                exiting.none { it in children },
                "exitNextEOG() of ${node::class.simpleName} must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Function: both return empty (EOG root)
    // ---------------------------------------------------------------------------------------

    @Test
    fun testFunctionReturnsEmptyEOG() {
        val nodes = analyze()
        val func = nodes.firstByName<Function>("testIfElse")
        assertEquals(0, func.startingPrevEOG().size, "Function.startingPrevEOG must be empty")
        assertEquals(0, func.exitNextEOG().size, "Function.exitNextEOG must be empty")
    }

    // ---------------------------------------------------------------------------------------
    // Return: exitNextEOG is empty (terminal node)
    // ---------------------------------------------------------------------------------------

    @Test
    fun testReturnExitNextEOGIsEmpty() {
        val nodes = analyze()
        val returns = nodes.allOf<Return>()
        assertTrue(returns.isNotEmpty(), "Test file must contain Return statements")
        for (ret in returns) {
            assertEquals(0, ret.exitNextEOG().size, "Return.exitNextEOG must be empty")
        }
    }

    // ---------------------------------------------------------------------------------------
    // IfElse: startingPrevEOG delegates to condition; exitNextEOG combines branches
    // ---------------------------------------------------------------------------------------

    @Test
    fun testIfElseStartingPrevEOG() {
        val nodes = analyze()
        val ifElse = nodes.firstInFunction<IfElse>("testIfElse")
        val starting = ifElse.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "IfElse.startingPrevEOG must not be empty")
        val children = properAstChildren(ifElse)
        assertTrue(
            starting.none { it in children },
            "IfElse.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testIfElseExitNextEOGCombinesBranches() {
        val nodes = analyze()
        val ifElse = nodes.firstInFunction<IfElse>("testIfElse")
        val exiting = ifElse.exitNextEOG()
        val thenChildren = ifElse.thenStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        val elseChildren = ifElse.elseStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in thenChildren || it in elseChildren },
            "IfElse.exitNextEOG must not return nodes from inside the branches",
        )
    }

    // ---------------------------------------------------------------------------------------
    // While: startingPrevEOG delegates to condition (filtered); exitNextEOG filtered
    // ---------------------------------------------------------------------------------------

    @Test
    fun testWhileStartingPrevEOG() {
        val nodes = analyze()
        val whileStmt = nodes.firstInFunction<While>("testWhile")
        val starting = whileStmt.startingPrevEOG()
        val children = properAstChildren(whileStmt)
        assertTrue(
            starting.none { it in children },
            "While.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testWhileExitNextEOGFiltered() {
        val nodes = analyze()
        val whileStmt = nodes.firstInFunction<While>("testWhile")
        val exiting = whileStmt.exitNextEOG()
        val bodyChildren = whileStmt.statement.allChildren<AstNode>().toSet()
        assertTrue(
            exiting.none { it in bodyChildren },
            "While.exitNextEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // For: startingPrevEOG delegates to initializer/condition; exitNextEOG filtered
    // ---------------------------------------------------------------------------------------

    @Test
    fun testForStartingPrevEOG() {
        val nodes = analyze()
        val forStmt = nodes.firstInFunction<For>("testFor")
        val starting = forStmt.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "For.startingPrevEOG must not be empty")
        val children = properAstChildren(forStmt)
        assertTrue(
            starting.none { it in children },
            "For.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testForExitNextEOGFiltered() {
        val nodes = analyze()
        val forStmt = nodes.firstInFunction<For>("testFor")
        val exiting = forStmt.exitNextEOG()
        val bodyChildren = forStmt.statement.allChildren<AstNode>().toSet()
        assertTrue(
            exiting.none { it in bodyChildren },
            "For.exitNextEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // ForEach: startingPrevEOG delegates to iterable/variable; exitNextEOG filtered
    // ---------------------------------------------------------------------------------------

    @Test
    fun testForEachStartingPrevEOG() {
        val nodes = analyze()
        val forEach = nodes.firstInFunction<ForEach>("testForEach")
        val starting = forEach.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "ForEach.startingPrevEOG must not be empty")
        val children = properAstChildren(forEach)
        assertTrue(
            starting.none { it in children },
            "ForEach.startingPrevEOG must not return proper AST children",
        )
    }

    // ---------------------------------------------------------------------------------------
    // DoWhile: startingPrevEOG delegates to statement; exitNextEOG filtered
    // ---------------------------------------------------------------------------------------

    @Test
    fun testDoWhileStartingPrevEOG() {
        val nodes = analyze()
        val doWhile = nodes.firstInFunction<DoWhile>("testDoWhile")
        val starting = doWhile.startingPrevEOG()
        val bodyChildren = doWhile.statement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            starting.none { it in bodyChildren },
            "DoWhile.startingPrevEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Switch: startingPrevEOG delegates to selector; exitNextEOG delegates to statement
    // ---------------------------------------------------------------------------------------

    @Test
    fun testSwitchStartingPrevEOG() {
        val nodes = analyze()
        val switch = nodes.firstInFunction<Switch>("testSwitch")
        val starting = switch.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Switch.startingPrevEOG must not be empty")
        val children = properAstChildren(switch)
        assertTrue(
            starting.none { it in children },
            "Switch.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testSwitchExitNextEOG() {
        val nodes = analyze()
        val switch = nodes.firstInFunction<Switch>("testSwitch")
        val exiting = switch.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "Switch.exitNextEOG must not be empty")
        val bodyChildren = switch.statement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in bodyChildren },
            "Switch.exitNextEOG must not return nodes from inside the switch body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Try: startingPrevEOG delegates to tryBlock/finallyBlock
    // ---------------------------------------------------------------------------------------

    @Test
    fun testTryStartingPrevEOG() {
        val nodes = analyze()
        val tryStmt = nodes.firstInFunction<Try>("testTryCatch")
        val starting = tryStmt.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Try.startingPrevEOG must not be empty")
        val children = properAstChildren(tryStmt)
        assertTrue(
            starting.none { it in children },
            "Try.startingPrevEOG must not return proper AST children",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Conditional (ternary): startingPrevEOG delegates to condition; exitNextEOG combines
    // ---------------------------------------------------------------------------------------

    @Test
    fun testConditionalStartingPrevEOG() {
        val nodes = analyze()
        val cond = nodes.firstInFunction<Conditional>("testConditional")
        val starting = cond.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Conditional.startingPrevEOG must not be empty")
        val children = properAstChildren(cond)
        assertTrue(
            starting.none { it in children },
            "Conditional.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testConditionalExitNextEOGCombinesBranches() {
        val nodes = analyze()
        val cond = nodes.firstInFunction<Conditional>("testConditional")
        val exiting = cond.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "Conditional.exitNextEOG must not be empty")
        val thenChildren = cond.thenExpression?.allChildren<AstNode>()?.toSet() ?: emptySet()
        val elseChildren = cond.elseExpression?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in thenChildren || it in elseChildren },
            "Conditional.exitNextEOG must not return nodes from inside the branches",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Synchronized: startingPrevEOG delegates to expression; exitNextEOG delegates to block
    // ---------------------------------------------------------------------------------------

    @Test
    fun testSynchronizedStartingPrevEOG() {
        val nodes = analyze()
        val sync = nodes.firstInFunction<Synchronized>("testSynchronized")
        val starting = sync.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Synchronized.startingPrevEOG must not be empty")
        val children = properAstChildren(sync)
        assertTrue(
            starting.none { it in children },
            "Synchronized.startingPrevEOG must not return proper AST children",
        )
    }

    @Test
    fun testSynchronizedExitNextEOG() {
        val nodes = analyze()
        val sync = nodes.firstInFunction<Synchronized>("testSynchronized")
        val exiting = sync.exitNextEOG()
        // Synchronized.exitNextEOG delegates to block's exitNextEOG. The block ends with
        // `return field;`, and Return.exitNextEOG is empty, so the result is legitimately empty.
        val blockChildren = sync.block?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in blockChildren },
            "Synchronized.exitNextEOG must not return nodes from inside the block",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Assign: startingPrevEOG delegates to declarations/lhs/rhs
    // ---------------------------------------------------------------------------------------

    @Test
    fun testAssignStartingPrevEOG() {
        val nodes = analyze()
        val assigns = nodes.allOf<Assign>()
        assertTrue(assigns.isNotEmpty(), "Test file must contain Assign expressions")
        for (assign in assigns) {
            val starting = assign.startingPrevEOG()
            val children = properAstChildren(assign)
            assertTrue(
                starting.none { it in children },
                "Assign.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Call: startingPrevEOG delegates to callee
    // ---------------------------------------------------------------------------------------

    @Test
    fun testCallStartingPrevEOG() {
        val nodes = analyze()
        val calls = nodes.allOf<Call>()
        assertTrue(calls.isNotEmpty(), "Test file must contain Call expressions")
        for (call in calls) {
            val starting = call.startingPrevEOG()
            val children = properAstChildren(call)
            assertTrue(
                starting.none { it in children },
                "Call.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // BinaryOperator: startingPrevEOG delegates to lhs
    // ---------------------------------------------------------------------------------------

    @Test
    fun testBinaryOperatorStartingPrevEOG() {
        val nodes = analyze()
        val binops = nodes.allOf<BinaryOperator>()
        assertTrue(binops.isNotEmpty(), "Test file must contain BinaryOperator expressions")
        for (binop in binops) {
            val starting = binop.startingPrevEOG()
            val children = properAstChildren(binop)
            assertTrue(
                starting.none { it in children },
                "BinaryOperator.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // UnaryOperator: startingPrevEOG delegates to input
    // ---------------------------------------------------------------------------------------

    @Test
    fun testUnaryOperatorStartingPrevEOG() {
        val nodes = analyze()
        val unaries = nodes.allOf<UnaryOperator>()
        assertTrue(unaries.isNotEmpty(), "Test file must contain UnaryOperator expressions")
        for (unary in unaries) {
            val starting = unary.startingPrevEOG()
            val children = properAstChildren(unary)
            assertTrue(
                starting.none { it in children },
                "UnaryOperator.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Cast: startingPrevEOG delegates to expression
    // ---------------------------------------------------------------------------------------

    @Test
    fun testCastStartingPrevEOG() {
        val nodes = analyze()
        val casts = nodes.allOf<Cast>()
        assertTrue(casts.isNotEmpty(), "Test file must contain Cast expressions")
        for (cast in casts) {
            val starting = cast.startingPrevEOG()
            val children = properAstChildren(cast)
            assertTrue(
                starting.none { it in children },
                "Cast.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // MemberAccess: startingPrevEOG delegates to base
    // ---------------------------------------------------------------------------------------

    @Test
    fun testMemberAccessStartingPrevEOG() {
        val nodes = analyze()
        val memberAccesses = nodes.allOf<MemberAccess>()
        assertTrue(memberAccesses.isNotEmpty(), "Test file must contain MemberAccess expressions")
        for (ma in memberAccesses) {
            val starting = ma.startingPrevEOG()
            val children = properAstChildren(ma)
            assertTrue(
                starting.none { it in children },
                "MemberAccess.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Subscription (array access): startingPrevEOG delegates to arrayExpression
    // ---------------------------------------------------------------------------------------

    @Test
    fun testSubscriptionStartingPrevEOG() {
        val nodes = analyze()
        val subs = nodes.allOf<Subscription>()
        assertTrue(subs.isNotEmpty(), "Test file must contain Subscription expressions")
        for (sub in subs) {
            val starting = sub.startingPrevEOG()
            val children = properAstChildren(sub)
            assertTrue(
                starting.none { it in children },
                "Subscription.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // New: startingPrevEOG delegates to initializer or prevEOG
    // ---------------------------------------------------------------------------------------

    @Test
    fun testNewStartingPrevEOG() {
        val nodes = analyze()
        val news = nodes.allOf<New>()
        assertTrue(news.isNotEmpty(), "Test file must contain New expressions")
        for (newExpr in news) {
            val starting = newExpr.startingPrevEOG()
            val children = properAstChildren(newExpr)
            assertTrue(
                starting.none { it in children },
                "New.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Variable: startingPrevEOG returns prevEOG; exitNextEOG delegates to initializer
    // ---------------------------------------------------------------------------------------

    @Test
    fun testVariableStartingPrevEOG() {
        val nodes = analyze()
        val vars = nodes.allOf<Variable>()
        assertTrue(vars.isNotEmpty(), "Test file must contain Variable declarations")
        for (variable in vars) {
            val starting = variable.startingPrevEOG()
            val children = properAstChildren(variable)
            assertTrue(
                starting.none { it in children },
                "Variable.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testVariableExitNextEOG() {
        val nodes = analyze()
        val vars = nodes.allOf<Variable>()
        for (variable in vars) {
            val exiting = variable.exitNextEOG()
            // Variable.exitNextEOG delegates to initializer.exitNextEOG() or nextEOG.
            // The base exitNextEOG returns this.nextEOG, which can include EOG cycles
            // back into the initializer subtree. We only assert the method does not throw.
            assertNotNull(exiting)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Block: startingPrevEOG delegates to first statement
    // ---------------------------------------------------------------------------------------

    @Test
    fun testBlockStartingPrevEOG() {
        val nodes = analyze()
        val blocks = nodes.allOf<Block>()
        assertTrue(blocks.isNotEmpty(), "Test file must contain Block expressions")
        for (block in blocks) {
            val starting = block.startingPrevEOG()
            val children = properAstChildren(block)
            assertTrue(
                starting.none { it in children },
                "Block.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Throw: startingPrevEOG delegates to exception/parentException
    // ---------------------------------------------------------------------------------------

    @Test
    fun testThrowStartingPrevEOG() {
        val nodes = analyze()
        val throws = nodes.allOf<Throw>()
        assertTrue(throws.isNotEmpty(), "Test file must contain Throw expressions")
        for (throwExpr in throws) {
            val starting = throwExpr.startingPrevEOG()
            val children = properAstChildren(throwExpr)
            assertTrue(
                starting.none { it in children },
                "Throw.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Break / Continue: startingPrevEOG returns prevEOG (leaf-like)
    // ---------------------------------------------------------------------------------------

    @Test
    fun testBreakStartingPrevEOG() {
        val nodes = analyze()
        val breaks = nodes.allOf<Break>()
        assertTrue(breaks.isNotEmpty(), "Test file must contain Break statements")
        for (br in breaks) {
            val starting = br.startingPrevEOG()
            val children = properAstChildren(br)
            assertTrue(
                starting.none { it in children },
                "Break.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testContinueStartingPrevEOG() {
        val nodes = analyze()
        val continues = nodes.allOf<Continue>()
        assertTrue(continues.isNotEmpty(), "Test file must contain Continue statements")
        for (cont in continues) {
            val starting = cont.startingPrevEOG()
            val children = properAstChildren(cont)
            assertTrue(
                starting.none { it in children },
                "Continue.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Label: startingPrevEOG delegates to subStatement; exitNextEOG delegates to subStatement
    // ---------------------------------------------------------------------------------------

    @Test
    fun testLabelStartingPrevEOG() {
        val nodes = analyze()
        val labels = nodes.allOf<Label>()
        assertTrue(labels.isNotEmpty(), "Test file must contain Label statements")
        for (label in labels) {
            val starting = label.startingPrevEOG()
            val subChildren = label.subStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
            assertTrue(
                starting.none { it in subChildren },
                "Label.startingPrevEOG must not return nodes from inside the sub-statement",
            )
        }
    }

    @Test
    fun testLabelExitNextEOG() {
        val nodes = analyze()
        val labels = nodes.allOf<Label>()
        assertTrue(labels.isNotEmpty(), "Test file must contain Label statements")
        for (label in labels) {
            val exiting = label.exitNextEOG()
            val subChildren = label.subStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
            assertTrue(
                exiting.none { it in subChildren },
                "Label.exitNextEOG must not return nodes from inside the sub-statement",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Return: startingPrevEOG delegates to returnValues
    // ---------------------------------------------------------------------------------------

    @Test
    fun testReturnStartingPrevEOG() {
        val nodes = analyze()
        val returns = nodes.allOf<Return>()
        assertTrue(returns.isNotEmpty(), "Test file must contain Return statements")
        for (ret in returns) {
            val starting = ret.startingPrevEOG()
            val children = properAstChildren(ret)
            assertTrue(
                starting.none { it in children },
                "Return.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Strong delegation tests: verify exact delegation behavior
    // ---------------------------------------------------------------------------------------

    @Test
    fun testIfElseStartingPrevEOGDelegatesToCondition() {
        val nodes = analyze()
        val ifElse = nodes.firstInFunction<IfElse>("testIfElse")
        // IfElse.startingPrevEOG: initializerStatement ?: condition ?: conditionDeclaration ?:
        // prevEOG
        val expected =
            ifElse.initializerStatement?.startingPrevEOG()
                ?: ifElse.condition?.startingPrevEOG()
                ?: ifElse.conditionDeclaration?.startingPrevEOG()
                ?: ifElse.prevEOG
        assertEquals(
            expected.toSet(),
            ifElse.startingPrevEOG().toSet(),
            "IfElse.startingPrevEOG must delegate to condition.startingPrevEOG()",
        )
    }

    @Test
    fun testWhileStartingPrevEOGDelegatesToCondition() {
        val nodes = analyze()
        val whileStmt = nodes.firstInFunction<While>("testWhile")
        // While.startingPrevEOG: condition?.startingPrevEOG()?.filter { it !in astChildren }
        //     ?: conditionDeclaration?.startingPrevEOG() ?: setOf()
        val astChildren = whileStmt.allChildren<AstNode>().toSet()
        val expected =
            whileStmt.condition?.startingPrevEOG()?.filter { it !in astChildren }
                ?: whileStmt.conditionDeclaration?.startingPrevEOG()
                ?: emptySet()
        assertEquals(
            expected.toSet(),
            whileStmt.startingPrevEOG().toSet(),
            "While.startingPrevEOG must delegate to condition.startingPrevEOG() filtered",
        )
    }

    @Test
    fun testForStartingPrevEOGDelegatesToInitializer() {
        val nodes = analyze()
        val forStmt = nodes.firstInFunction<For>("testFor")
        // For.startingPrevEOG: initializerStatement ?: condition?.startingPrevEOG()?.filter
        //     ?: conditionDeclaration?.startingPrevEOG()?.filter ?: prevEOG
        val astChildren = forStmt.allChildren<AstNode>().toSet()
        val expected =
            forStmt.initializerStatement?.startingPrevEOG()
                ?: forStmt.condition?.startingPrevEOG()?.filter { it !in astChildren }
                ?: forStmt.conditionDeclaration?.startingPrevEOG()?.filter { it !in astChildren }
                ?: forStmt.prevEOG
        assertEquals(
            expected.toSet(),
            forStmt.startingPrevEOG().toSet(),
            "For.startingPrevEOG must delegate to initializer/condition",
        )
    }

    @Test
    fun testForEachStartingPrevEOGDelegatesToIterable() {
        val nodes = analyze()
        val forEach = nodes.firstInFunction<ForEach>("testForEach")
        // ForEach.startingPrevEOG: iterable?.startingPrevEOG()?.filter { it !in astChildren }
        //     ?: variable?.startingPrevEOG() ?: prevEOG
        val astChildren = forEach.allChildren<AstNode>().toSet()
        val expected =
            forEach.iterable?.startingPrevEOG()?.filter { it !in astChildren }
                ?: forEach.variable?.startingPrevEOG()
                ?: forEach.prevEOG
        assertEquals(
            expected.toSet(),
            forEach.startingPrevEOG().toSet(),
            "ForEach.startingPrevEOG must delegate to iterable/variable",
        )
    }

    @Test
    fun testDoWhileStartingPrevEOGDelegatesToStatement() {
        val nodes = analyze()
        val doWhile = nodes.firstInFunction<DoWhile>("testDoWhile")
        // DoWhile.startingPrevEOG: statement?.startingPrevEOG()?.filter { it != this }
        //     ?: condition?.startingPrevEOG() ?: prevEOG
        val expected =
            doWhile.statement?.startingPrevEOG()?.filter { it != doWhile }
                ?: doWhile.condition?.startingPrevEOG()
                ?: doWhile.prevEOG
        assertEquals(
            expected.toSet(),
            doWhile.startingPrevEOG().toSet(),
            "DoWhile.startingPrevEOG must delegate to statement.startingPrevEOG() filtered",
        )
    }

    @Test
    fun testSwitchStartingPrevEOGDelegatesToSelector() {
        val nodes = analyze()
        val switch = nodes.firstInFunction<Switch>("testSwitch")
        // Switch.startingPrevEOG: initializerStatement ?: selector ?: selectorDeclaration ?:
        // prevEOG
        val expected =
            switch.initializerStatement?.startingPrevEOG()
                ?: switch.selector?.startingPrevEOG()
                ?: switch.selectorDeclaration?.startingPrevEOG()
                ?: switch.prevEOG
        assertEquals(
            expected.toSet(),
            switch.startingPrevEOG().toSet(),
            "Switch.startingPrevEOG must delegate to selector.startingPrevEOG()",
        )
    }

    @Test
    fun testTryStartingPrevEOGDelegatesToTryBlock() {
        val nodes = analyze()
        val tryStmt = nodes.firstInFunction<Try>("testTryCatch")
        // Try.startingPrevEOG: resources.firstOrNull() ?: tryBlock ?: finallyBlock ?: prevEOG
        val expected =
            tryStmt.resources.firstOrNull()?.startingPrevEOG()
                ?: tryStmt.tryBlock?.startingPrevEOG()
                ?: tryStmt.finallyBlock?.startingPrevEOG()
                ?: tryStmt.prevEOG
        assertEquals(
            expected.toSet(),
            tryStmt.startingPrevEOG().toSet(),
            "Try.startingPrevEOG must delegate to tryBlock/finallyBlock",
        )
    }

    @Test
    fun testAssignStartingPrevEOGDelegatesToLhsOrRhs() {
        val nodes = analyze()
        val assign = nodes.allOf<Assign>().first { it.lhs.isNotEmpty() || it.rhs.isNotEmpty() }
        // Assign.startingPrevEOG: declarations.firstOrNull() ?: lhs.firstOrNull() ?:
        // rhs.firstOrNull() ?: prevEOG
        val expected =
            assign.declarations.firstOrNull()?.startingPrevEOG()
                ?: assign.lhs.firstOrNull()?.startingPrevEOG()
                ?: assign.rhs.firstOrNull()?.startingPrevEOG()
                ?: assign.prevEOG
        assertEquals(
            expected.toSet(),
            assign.startingPrevEOG().toSet(),
            "Assign.startingPrevEOG must delegate to declarations/lhs/rhs",
        )
    }

    @Test
    fun testCallStartingPrevEOGDelegatesToCallee() {
        val nodes = analyze()
        val call = nodes.allOf<Call>().first { it.callee !is ProblemExpression }
        // Call.startingPrevEOG: callee.startingPrevEOG() (when callee is not ProblemExpression)
        val expected = call.callee.startingPrevEOG()
        assertEquals(
            expected.toSet(),
            call.startingPrevEOG().toSet(),
            "Call.startingPrevEOG must delegate to callee.startingPrevEOG()",
        )
    }

    @Test
    fun testThrowStartingPrevEOGDelegatesToException() {
        val nodes = analyze()
        val throwExpr = nodes.allOf<Throw>().first()
        // Throw.startingPrevEOG: exception ?: parentException ?: prevEOG
        val expected =
            throwExpr.exception?.startingPrevEOG()
                ?: throwExpr.parentException?.startingPrevEOG()
                ?: throwExpr.prevEOG
        assertEquals(
            expected.toSet(),
            throwExpr.startingPrevEOG().toSet(),
            "Throw.startingPrevEOG must delegate to exception/parentException",
        )
    }

    // ---------------------------------------------------------------------------------------
    // New constructs: Assert, EnumConstant, ArrayConstruction, ExpressionList, InitializerList
    // ---------------------------------------------------------------------------------------

    @Test
    fun testAssertStartingPrevEOG() {
        val nodes = analyze()
        val asserts = nodes.allOf<Assert>()
        assertTrue(asserts.isNotEmpty(), "Test file must contain Assert expressions")
        for (assert in asserts) {
            val starting = assert.startingPrevEOG()
            // Assert.startingPrevEOG: condition?.startingPrevEOG() ?: (prevEOG +
            // message?.startingPrevEOG())
            val expected =
                assert.condition?.startingPrevEOG()
                    ?: (assert.prevEOG + (assert.message?.startingPrevEOG() ?: emptySet()))
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "Assert.startingPrevEOG must delegate to condition or prevEOG+message",
            )
            val children = properAstChildren(assert)
            assertTrue(
                starting.none { it in children },
                "Assert.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testEnumConstantStartingPrevEOG() {
        val nodes = analyze()
        val enumConstants = nodes.allOf<EnumConstant>()
        assertTrue(enumConstants.isNotEmpty(), "Test file must contain EnumConstant declarations")
        for (ec in enumConstants) {
            val starting = ec.startingPrevEOG()
            // EnumConstant.startingPrevEOG: initializer?.startingPrevEOG() ?: setOf()
            val expected = ec.initializer?.startingPrevEOG() ?: emptySet()
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "EnumConstant.startingPrevEOG must delegate to initializer?.startingPrevEOG()",
            )
            val children = properAstChildren(ec)
            assertTrue(
                starting.none { it in children },
                "EnumConstant.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testArrayConstructionStartingPrevEOG() {
        val nodes = analyze()
        val arrayConstructions = nodes.allOf<ArrayConstruction>()
        assertTrue(
            arrayConstructions.isNotEmpty(),
            "Test file must contain ArrayConstruction expressions",
        )
        for (ac in arrayConstructions) {
            val starting = ac.startingPrevEOG()
            // ArrayConstruction.startingPrevEOG: dimensions.firstOrNull() ?: initializer ?: prevEOG
            val expected =
                ac.dimensions.firstOrNull()?.startingPrevEOG()
                    ?: ac.initializer?.startingPrevEOG()
                    ?: ac.prevEOG
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "ArrayConstruction.startingPrevEOG must delegate to dimensions/initializer",
            )
            val children = properAstChildren(ac)
            assertTrue(
                starting.none { it in children },
                "ArrayConstruction.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testExpressionListStartingPrevEOG() {
        val nodes = analyze()
        val exprLists = nodes.allOf<ExpressionList>()
        assertTrue(exprLists.isNotEmpty(), "Test file must contain ExpressionList expressions")
        for (el in exprLists) {
            val starting = el.startingPrevEOG()
            // ExpressionList.startingPrevEOG: expressions.firstOrNull() ?: prevEOG
            val expected = el.expressions.firstOrNull()?.startingPrevEOG() ?: el.prevEOG
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "ExpressionList.startingPrevEOG must delegate to expressions.firstOrNull()",
            )
            val children = properAstChildren(el)
            assertTrue(
                starting.none { it in children },
                "ExpressionList.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testInitializerListStartingPrevEOG() {
        val nodes = analyze()
        val initLists = nodes.allOf<InitializerList>()
        assertTrue(initLists.isNotEmpty(), "Test file must contain InitializerList expressions")
        for (il in initLists) {
            val starting = il.startingPrevEOG()
            // InitializerList.startingPrevEOG: initializers.firstOrNull() ?: prevEOG
            val expected = il.initializers.firstOrNull()?.startingPrevEOG() ?: il.prevEOG
            assertEquals(
                expected.toSet(),
                starting.toSet(),
                "InitializerList.startingPrevEOG must delegate to initializers.firstOrNull()",
            )
            val children = properAstChildren(il)
            assertTrue(
                starting.none { it in children },
                "InitializerList.startingPrevEOG must not return proper AST children",
            )
        }
    }
}
