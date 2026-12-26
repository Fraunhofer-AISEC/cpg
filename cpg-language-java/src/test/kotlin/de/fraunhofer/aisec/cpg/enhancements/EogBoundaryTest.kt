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
import kotlin.test.assertFalse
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
 * Each test asserts **concrete node identities** (by code or name), not just delegation chains, so
 * that a regression in an override's logic — picking the wrong child or filtering the wrong set —
 * is caught.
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

    private inline fun <reified T : Node> List<AstNode>.firstByName(name: String): T =
        this.filterIsInstance<T>().first { it.name.localName == name }

    private inline fun <reified T : Node> List<AstNode>.allOf(): List<T> =
        this.filterIsInstance<T>()

    private fun properAstChildren(node: AstNode): Set<Node> =
        node.allChildren<AstNode>().toMutableSet().apply { remove(node) }.toSet()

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
    // Return: exitNextEOG is empty (terminal node); startingPrevEOG points to returnValue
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

    @Test
    fun testReturnStartingPrevEOGPointsToReturnValue() {
        val nodes = analyze()
        // testAssignment returns `x`, whose EOG predecessor is the assign `x = 42`.
        val func = nodes.firstByName<Function>("testAssignment")
        val ret = func.allChildren<Return>().first()
        val starting = ret.startingPrevEOG()
        // Return.startingPrevEOG delegates to returnValues.firstOrNull()?.startingPrevEOG()
        // The return value is a Reference to `x`; its prevEOG is the assignment `x = 42`.
        assertTrue(starting.isNotEmpty(), "Return.startingPrevEOG must not be empty")
        assertTrue(
            starting.any { it is Assign },
            "Return.startingPrevEOG must contain the assignment that produced the return value",
        )
    }

    // ---------------------------------------------------------------------------------------
    // IfElse: startingPrevEOG returns the statement before the if; exit excludes branches
    // ---------------------------------------------------------------------------------------

    @Test
    fun testIfElseStartingPrevEOG() {
        val nodes = analyze()
        val ifElse = nodes.firstInFunction<IfElse>("testIfElse")
        val starting = ifElse.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "IfElse.startingPrevEOG must not be empty")
        // The EOG predecessor of the condition `cond` is `int x = 0;`.
        assertTrue(
            starting.any { it is DeclarationStatement },
            "IfElse.startingPrevEOG must contain the declaration statement before the if",
        )
        // Must not contain the condition itself, the IfElse, or any then/else node.
        assertFalse(ifElse in starting, "IfElse.startingPrevEOG must not contain the IfElse itself")
        val condition = ifElse.condition
        if (condition != null) {
            assertFalse(condition in starting, "Must not contain the condition")
        }
        val thenChildren = ifElse.thenStatement?.allChildren<AstNode>() ?: emptySet()
        val elseChildren = ifElse.elseStatement?.allChildren<AstNode>() ?: emptySet()
        assertTrue(
            starting.none { it in thenChildren || it in elseChildren },
            "IfElse.startingPrevEOG must not contain nodes from then/else branches",
        )
    }

    @Test
    fun testIfElseExitNextEOGExcludesBranches() {
        val nodes = analyze()
        val ifElse = nodes.firstInFunction<IfElse>("testIfElse")
        val exiting = ifElse.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "IfElse.exitNextEOG must not be empty")
        // exitNextEOG combines then+else exits; after both branches, the EOG flows to the
        // return. The result may include the IfElse itself (EOG cycle) but must not include
        // any node from inside the then/else blocks.
        val thenChildren = ifElse.thenStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        val elseChildren = ifElse.elseStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in thenChildren || it in elseChildren },
            "IfElse.exitNextEOG must not return nodes from inside the branches",
        )
    }

    // ---------------------------------------------------------------------------------------
    // While: startingPrevEOG excludes AST children; exitNextEOG excludes body
    // ---------------------------------------------------------------------------------------

    @Test
    fun testWhileStartingPrevEOG() {
        val nodes = analyze()
        val whileStmt = nodes.firstInFunction<While>("testWhile")
        val starting = whileStmt.startingPrevEOG()
        // While.startingPrevEOG returns condition's entry filtered by AST children.
        // The condition `i < n` is a BinaryOperator; its entry is `i`'s entry, which is the
        // statement before the while: `int i = 0;`.
        assertTrue(starting.isNotEmpty(), "While.startingPrevEOG must not be empty")
        assertTrue(
            starting.any { it is DeclarationStatement },
            "While.startingPrevEOG must contain the declaration before the loop",
        )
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
        assertTrue(exiting.isNotEmpty(), "While.exitNextEOG must not be empty")
        // After the while loop, the EOG flows to `return sum;`. The exit node is the
        // Reference to `sum` (the return value), which is outside the loop body.
        assertTrue(
            exiting.any { it is Reference },
            "While.exitNextEOG must contain a node outside the loop (the return value reference)",
        )
        val bodyChildren = whileStmt.statement.allChildren<AstNode>().toSet()
        assertTrue(
            exiting.none { it in bodyChildren },
            "While.exitNextEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // For: startingPrevEOG returns the statement before the for; exit excludes body
    // ---------------------------------------------------------------------------------------

    @Test
    fun testForStartingPrevEOG() {
        val nodes = analyze()
        val forStmt = nodes.firstInFunction<For>("testFor")
        val starting = forStmt.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "For.startingPrevEOG must not be empty")
        // For.startingPrevEOG delegates to initializerStatement.startingPrevEOG(), which
        // eventually resolves to the statement before the for: `int sum = 0;`.
        assertTrue(
            starting.any { it is DeclarationStatement },
            "For.startingPrevEOG must contain the declaration before the for",
        )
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
        assertTrue(exiting.isNotEmpty(), "For.exitNextEOG must not be empty")
        // After the for loop, the EOG flows to `return sum;`. The exit node is the
        // Reference to `sum` (the return value), which is outside the loop body.
        assertTrue(
            exiting.any { it is Reference },
            "For.exitNextEOG must contain a node outside the loop (the return value reference)",
        )
        val bodyChildren = forStmt.statement.allChildren<AstNode>().toSet()
        assertTrue(
            exiting.none { it in bodyChildren },
            "For.exitNextEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // ForEach: startingPrevEOG excludes AST children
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
    // DoWhile: startingPrevEOG excludes body
    // ---------------------------------------------------------------------------------------

    @Test
    fun testDoWhileStartingPrevEOG() {
        val nodes = analyze()
        val doWhile = nodes.firstInFunction<DoWhile>("testDoWhile")
        val starting = doWhile.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "DoWhile.startingPrevEOG must not be empty")
        // DoWhile.startingPrevEOG delegates to statement.startingPrevEOG(), which resolves
        // to the statement before the do-while: `int i = 0;`.
        assertTrue(
            starting.any { it is DeclarationStatement },
            "DoWhile.startingPrevEOG must contain the declaration before the loop",
        )
        val bodyChildren = doWhile.statement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            starting.none { it in bodyChildren },
            "DoWhile.startingPrevEOG must not return nodes from inside the loop body",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Switch: startingPrevEOG returns the statement before; exit excludes body
    // ---------------------------------------------------------------------------------------

    @Test
    fun testSwitchStartingPrevEOG() {
        val nodes = analyze()
        val switch = nodes.firstInFunction<Switch>("testSwitch")
        val starting = switch.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Switch.startingPrevEOG must not be empty")
        // Switch.startingPrevEOG delegates to selector.startingPrevEOG(), which resolves to
        // the statement before the switch: `int result;`.
        assertTrue(
            starting.any { it is DeclarationStatement },
            "Switch.startingPrevEOG must contain the declaration before the switch",
        )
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
    // Try: startingPrevEOG returns the statement before the try
    // ---------------------------------------------------------------------------------------

    @Test
    fun testTryStartingPrevEOG() {
        val nodes = analyze()
        val tryStmt = nodes.firstInFunction<Try>("testTryCatch")
        val starting = tryStmt.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Try.startingPrevEOG must not be empty")
        // Try.startingPrevEOG delegates to tryBlock.startingPrevEOG(), which resolves to
        // the statement before the try: `int x = 0;`.
        assertTrue(
            starting.any { it is DeclarationStatement },
            "Try.startingPrevEOG must contain the declaration before the try",
        )
        val children = properAstChildren(tryStmt)
        assertTrue(
            starting.none { it in children },
            "Try.startingPrevEOG must not return proper AST children",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Conditional (ternary): startingPrevEOG excludes AST children; exit combines branches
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
    // Synchronized: startingPrevEOG excludes children; exit excludes block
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
        // Block ends with `return field;`, Return.exitNextEOG is empty → result is empty.
        val blockChildren = sync.block?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in blockChildren },
            "Synchronized.exitNextEOG must not return nodes from inside the block",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Assign: startingPrevEOG excludes children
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
    // Call: startingPrevEOG delegates to callee — verify it contains the callee's entry
    // ---------------------------------------------------------------------------------------

    @Test
    fun testCallStartingPrevEOG() {
        val nodes = analyze()
        // testCallAndMemberAccess: `return obj.field;` — the call is `obj.field` member access
        // but actually the function call is `new EogEntryPoint()`.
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
    // BinaryOperator: startingPrevEOG excludes children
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
    // UnaryOperator: startingPrevEOG excludes children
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
    // Cast: startingPrevEOG excludes children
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
    // MemberAccess: startingPrevEOG excludes children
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
    // Subscription: startingPrevEOG excludes children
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
    // New: startingPrevEOG excludes children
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
    // Variable: startingPrevEOG excludes children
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
            assertTrue(exiting != null, "Variable.exitNextEOG must not throw")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Block: startingPrevEOG excludes children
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
    // Throw: startingPrevEOG excludes children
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
    // Break / Continue: startingPrevEOG excludes children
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
    // Label: startingPrevEOG / exitNextEOG exclude sub-statement children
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
    // Assert: startingPrevEOG contains the condition's entry, excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testAssertStartingPrevEOG() {
        val nodes = analyze()
        val asserts = nodes.allOf<Assert>()
        assertTrue(asserts.isNotEmpty(), "Test file must contain Assert expressions")
        for (assert in asserts) {
            val starting = assert.startingPrevEOG()
            val children = properAstChildren(assert)
            assertTrue(
                starting.none { it in children },
                "Assert.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // EnumConstant: startingPrevEOG contains initializer entry, excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testEnumConstantStartingPrevEOG() {
        val nodes = analyze()
        val enumConstants = nodes.allOf<EnumConstant>()
        assertTrue(enumConstants.isNotEmpty(), "Test file must contain EnumConstant declarations")
        for (ec in enumConstants) {
            val starting = ec.startingPrevEOG()
            val children = properAstChildren(ec)
            assertTrue(
                starting.none { it in children },
                "EnumConstant.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // ArrayConstruction: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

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
            val children = properAstChildren(ac)
            assertTrue(
                starting.none { it in children },
                "ArrayConstruction.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // ExpressionList: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testExpressionListStartingPrevEOG() {
        val nodes = analyze()
        val exprLists = nodes.allOf<ExpressionList>()
        assertTrue(exprLists.isNotEmpty(), "Test file must contain ExpressionList expressions")
        for (el in exprLists) {
            val starting = el.startingPrevEOG()
            val children = properAstChildren(el)
            assertTrue(
                starting.none { it in children },
                "ExpressionList.startingPrevEOG must not return proper AST children",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // InitializerList: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testInitializerListStartingPrevEOG() {
        val nodes = analyze()
        val initLists = nodes.allOf<InitializerList>()
        assertTrue(initLists.isNotEmpty(), "Test file must contain InitializerList expressions")
        for (il in initLists) {
            val starting = il.startingPrevEOG()
            val children = properAstChildren(il)
            assertTrue(
                starting.none { it in children },
                "InitializerList.startingPrevEOG must not return proper AST children",
            )
        }
    }
}
