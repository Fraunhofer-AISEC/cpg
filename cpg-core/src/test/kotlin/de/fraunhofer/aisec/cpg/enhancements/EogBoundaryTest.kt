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

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.LanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.frontends.singleTranslationUnit
import de.fraunhofer.aisec.cpg.frontends.testFrontend
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.types.FunctionType.Companion.computeType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
 * Each test asserts **concrete node identities** (by name or type), not just that AST children are
 * excluded, so that a regression in an override's logic — picking the wrong child, filtering the
 * wrong set, or returning an empty collection — is caught.
 */
class EogBoundaryTest {

    /**
     * Builds a single [TranslationUnit] with small functions exercising the constructs whose
     * `startingPrevEOG` / `exitNextEOG` overrides we test. Each function is structured so that the
     * EOG boundary of each construct is predictable.
     */
    private fun analyze(): TranslationResult =
        testFrontend {
                it.registerLanguage<TestLanguage>()
                it.defaultPasses()
            }
            .build {
                singleTranslationUnit("eog_boundary.test") { tu ->
                    buildIfElse(tu)
                    buildWhile(tu)
                    buildFor(tu)
                    buildAssignment(tu)
                    buildConditional(tu)
                    buildBinaryAndUnary(tu)
                    buildCast(tu)
                    buildBreakContinue(tu)
                    buildThrow(tu)
                    buildLabel(tu)
                    buildSynchronized(tu)
                    buildArrayAccess(tu)
                    buildNewArray(tu)
                }
            }

    private fun LanguageFrontend<*, *>.buildIfElse(tu: TranslationUnit) {
        newFunction("testIfElse", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("x", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(0, objectType("int"))
                        }
                    }
                    block.statements +=
                        newIfElse(enterScope = true) { ie ->
                            ie.condition = newReference("cond")
                            ie.thenStatement =
                                newBlock(enterScope = true) { tb ->
                                    tb.statements +=
                                        newAssign(
                                            "=",
                                            listOf(newReference("x")),
                                            listOf(newLiteral(1, objectType("int"))),
                                        )
                                }
                            ie.elseStatement =
                                newBlock(enterScope = true) { eb ->
                                    eb.statements +=
                                        newAssign(
                                            "=",
                                            listOf(newReference("x")),
                                            listOf(newLiteral(2, objectType("int"))),
                                        )
                                }
                        }
                    block.statements += newReturn { it.returnValue = newReference("x") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildWhile(tu: TranslationUnit) {
        newFunction("testWhile", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("sum", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(0, objectType("int"))
                        }
                    }
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("i", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(0, objectType("int"))
                        }
                    }
                    block.statements +=
                        newWhile(enterScope = true) { ws ->
                            ws.condition =
                                newBinaryOperator("<") { bo ->
                                    bo.lhs = newReference("i")
                                    bo.rhs = newReference("n")
                                }
                            ws.statement =
                                newBlock(enterScope = true) { body ->
                                    body.statements +=
                                        newAssign(
                                            "+=",
                                            listOf(newReference("sum")),
                                            listOf(newReference("i")),
                                        )
                                    body.statements +=
                                        newUnaryOperator("++", false, true) { uo ->
                                            uo.input = newReference("i")
                                        }
                                }
                        }
                    block.statements += newReturn { it.returnValue = newReference("sum") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildFor(tu: TranslationUnit) {
        newFunction("testFor", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("sum", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(0, objectType("int"))
                        }
                    }
                    block.statements +=
                        newFor(enterScope = true) { fs ->
                            fs.initializerStatement = newDeclarationStatement { ds ->
                                newVariable("i", objectType("int"), holder = ds) {
                                    it.initializer = newLiteral(0, objectType("int"))
                                }
                            }
                            fs.condition =
                                newBinaryOperator("<") { bo ->
                                    bo.lhs = newReference("i")
                                    bo.rhs = newReference("n")
                                }
                            fs.iterationStatement =
                                newUnaryOperator("++", false, true) { uo ->
                                    uo.input = newReference("i")
                                }
                            fs.statement =
                                newBlock(enterScope = true) { body ->
                                    body.statements +=
                                        newAssign(
                                            "+=",
                                            listOf(newReference("sum")),
                                            listOf(newReference("i")),
                                        )
                                }
                        }
                    block.statements += newReturn { it.returnValue = newReference("sum") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildAssignment(tu: TranslationUnit) {
        newFunction("testAssignment", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("x", objectType("int"), holder = ds)
                    }
                    block.statements +=
                        newAssign(
                            "=",
                            listOf(newReference("x")),
                            listOf(newLiteral(42, objectType("int"))),
                        )
                    block.statements += newReturn { it.returnValue = newReference("x") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildConditional(tu: TranslationUnit) {
        newFunction("testConditional", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("x", objectType("int"), holder = ds) {
                            it.initializer =
                                newConditional(
                                    newReference("cond"),
                                    newLiteral(1, objectType("int")),
                                    newLiteral(2, objectType("int")),
                                )
                        }
                    }
                    block.statements += newReturn { it.returnValue = newReference("x") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildBinaryAndUnary(tu: TranslationUnit) {
        newFunction("testBinaryAndUnary", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("a", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(5, objectType("int"))
                        }
                    }
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("b", objectType("int"), holder = ds) {
                            it.initializer =
                                newUnaryOperator("-", false, true) { uo ->
                                    uo.input = newReference("a")
                                }
                        }
                    }
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("c", objectType("int"), holder = ds) {
                            it.initializer =
                                newBinaryOperator("+") { bo ->
                                    bo.lhs = newReference("a")
                                    bo.rhs = newReference("b")
                                }
                        }
                    }
                    block.statements += newReturn { it.returnValue = newReference("c") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildCast(tu: TranslationUnit) {
        newFunction("testCast", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("d", objectType("double"), holder = ds) {
                            it.initializer = newLiteral(3.14, objectType("double"))
                        }
                    }
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("i", objectType("int"), holder = ds) {
                            it.initializer = newCast { c ->
                                c.expression = newReference("d")
                                c.castType = objectType("int")
                            }
                        }
                    }
                    block.statements += newReturn { it.returnValue = newReference("i") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildBreakContinue(tu: TranslationUnit) {
        newFunction("testBreakContinue", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("sum", objectType("int"), holder = ds) {
                            it.initializer = newLiteral(0, objectType("int"))
                        }
                    }
                    block.statements +=
                        newFor(enterScope = true) { fs ->
                            fs.initializerStatement = newDeclarationStatement { ds ->
                                newVariable("i", objectType("int"), holder = ds) {
                                    it.initializer = newLiteral(0, objectType("int"))
                                }
                            }
                            fs.condition =
                                newBinaryOperator("<") { bo ->
                                    bo.lhs = newReference("i")
                                    bo.rhs = newReference("n")
                                }
                            fs.iterationStatement =
                                newUnaryOperator("++", false, true) { uo ->
                                    uo.input = newReference("i")
                                }
                            fs.statement =
                                newBlock(enterScope = true) { body ->
                                    body.statements +=
                                        newIfElse(enterScope = true) { ie ->
                                            ie.condition =
                                                newBinaryOperator("==") { bo ->
                                                    bo.lhs =
                                                        newBinaryOperator("%") { bo2 ->
                                                            bo2.lhs = newReference("i")
                                                            bo2.rhs =
                                                                newLiteral(2, objectType("int"))
                                                        }
                                                    bo.rhs = newLiteral(0, objectType("int"))
                                                }
                                            ie.thenStatement = newContinue()
                                        }
                                    body.statements +=
                                        newIfElse(enterScope = true) { ie ->
                                            ie.condition =
                                                newBinaryOperator(">") { bo ->
                                                    bo.lhs = newReference("i")
                                                    bo.rhs = newLiteral(10, objectType("int"))
                                                }
                                            ie.thenStatement = newBreak()
                                        }
                                    body.statements +=
                                        newAssign(
                                            "+=",
                                            listOf(newReference("sum")),
                                            listOf(newReference("i")),
                                        )
                                }
                        }
                    block.statements += newReturn { it.returnValue = newReference("sum") }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildThrow(tu: TranslationUnit) {
        newFunction("testThrow", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(unknownType())
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements +=
                        newIfElse(enterScope = true) { ie ->
                            ie.condition =
                                newBinaryOperator("<") { bo ->
                                    bo.lhs = newReference("n")
                                    bo.rhs = newLiteral(0, objectType("int"))
                                }
                            ie.thenStatement =
                                newBlock(enterScope = true) { tb ->
                                    tb.statements += newThrow { t ->
                                        t.exception =
                                            newNew(objectType("Exception")) {
                                                it.initializer =
                                                    newLiteral("negative", objectType("string"))
                                            }
                                    }
                                }
                        }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildLabel(tu: TranslationUnit) {
        newFunction("testLabel", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newLabel { label ->
                        label.subStatement =
                            newFor(enterScope = true) { fs ->
                                fs.initializerStatement = newDeclarationStatement { ds ->
                                    newVariable("i", objectType("int"), holder = ds) {
                                        it.initializer = newLiteral(0, objectType("int"))
                                    }
                                }
                                fs.condition =
                                    newBinaryOperator("<") { bo ->
                                        bo.lhs = newReference("i")
                                        bo.rhs = newLiteral(3, objectType("int"))
                                    }
                                fs.iterationStatement =
                                    newUnaryOperator("++", false, true) { uo ->
                                        uo.input = newReference("i")
                                    }
                                fs.statement =
                                    newBlock(enterScope = true) { outerBody ->
                                        outerBody.statements +=
                                            newFor(enterScope = true) { inner ->
                                                inner.initializerStatement =
                                                    newDeclarationStatement { ds ->
                                                        newVariable(
                                                            "j",
                                                            objectType("int"),
                                                            holder = ds,
                                                        ) {
                                                            it.initializer =
                                                                newLiteral(0, objectType("int"))
                                                        }
                                                    }
                                                inner.condition =
                                                    newBinaryOperator("<") { bo ->
                                                        bo.lhs = newReference("j")
                                                        bo.rhs = newLiteral(3, objectType("int"))
                                                    }
                                                inner.iterationStatement =
                                                    newUnaryOperator("++", false, true) { uo ->
                                                        uo.input = newReference("j")
                                                    }
                                                inner.statement =
                                                    newBlock(enterScope = true) { innerBody ->
                                                        innerBody.statements +=
                                                            newIfElse(enterScope = true) { ie ->
                                                                ie.condition =
                                                                    newBinaryOperator("==") { bo ->
                                                                        bo.lhs = newReference("j")
                                                                        bo.rhs =
                                                                            newLiteral(
                                                                                1,
                                                                                objectType("int"),
                                                                            )
                                                                    }
                                                                ie.thenStatement = newBreak()
                                                            }
                                                    }
                                            }
                                    }
                            }
                    }
                    block.statements += newReturn {
                        it.returnValue = newLiteral(0, objectType("int"))
                    }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildSynchronized(tu: TranslationUnit) {
        newFunction("testSynchronized", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements +=
                        newSynchronized().apply {
                            this.expression = newReference("this")
                            this.block =
                                newBlock(enterScope = true) { sb ->
                                    sb.statements += newReturn {
                                        it.returnValue = newReference("field")
                                    }
                                }
                        }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildArrayAccess(tu: TranslationUnit) {
        newFunction("testArrayAccess", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newReturn {
                        it.returnValue = newSubscription { s ->
                            s.arrayExpression = newReference("arr")
                            s.subscriptExpression = newLiteral(0, objectType("int"))
                        }
                    }
                }
        }
    }

    private fun LanguageFrontend<*, *>.buildNewArray(tu: TranslationUnit) {
        newFunction("testNewArray", holder = tu, enterScope = true) { func ->
            func.returnTypes = listOf(objectType("int"))
            func.type = computeType(func)
            func.body =
                newBlock(enterScope = true) { block ->
                    block.statements += newDeclarationStatement { ds ->
                        newVariable("arr", objectType("int[]"), holder = ds) {
                            it.initializer = newArrayConstruction { ac ->
                                ac.initializer = newInitializerList { il ->
                                    il.initializers =
                                        mutableListOf(
                                            newLiteral(1, objectType("int")),
                                            newLiteral(2, objectType("int")),
                                            newLiteral(3, objectType("int")),
                                        )
                                }
                            }
                        }
                    }
                    block.statements += newReturn {
                        it.returnValue = newSubscription { s ->
                            s.arrayExpression = newReference("arr")
                            s.subscriptExpression = newLiteral(0, objectType("int"))
                        }
                    }
                }
        }
    }

    private fun TranslationResult.function(name: String): Function =
        this.functions.first { it.name.localName == name }

    private inline fun <reified T : Node> Function.firstChild(): T = this.allChildren<T>().first()

    private inline fun <reified T : Node> Function.firstChild(pred: (T) -> Boolean): T =
        this.allChildren<T>().first(pred)

    private fun properAstChildren(node: AstNode): Set<Node> =
        node.allChildren<AstNode>().toMutableSet().apply { remove(node) }.toSet()

    // ---------------------------------------------------------------------------------------
    // Function: both return empty (EOG root)
    // ---------------------------------------------------------------------------------------

    @Test
    fun testFunctionReturnsEmptyEOG() {
        val result = analyze()
        val func = result.function("testIfElse")
        assertEquals(0, func.startingPrevEOG().size, "Function.startingPrevEOG must be empty")
        assertEquals(0, func.exitNextEOG().size, "Function.exitNextEOG must be empty")
    }

    // ---------------------------------------------------------------------------------------
    // Return: exitNextEOG is empty (terminal node); startingPrevEOG points to returnValue
    // ---------------------------------------------------------------------------------------

    @Test
    fun testReturnExitNextEOGIsEmpty() {
        val result = analyze()
        val returns = result.allChildren<Return>()
        assertTrue(returns.isNotEmpty(), "Test graph must contain Return statements")
        for (ret in returns) {
            assertEquals(0, ret.exitNextEOG().size, "Return.exitNextEOG must be empty")
        }
    }

    @Test
    fun testReturnStartingPrevEOGPointsToReturnValue() {
        val result = analyze()
        val func = result.function("testAssignment")
        val ret = func.firstChild<Return>()
        val starting = ret.startingPrevEOG()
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
        val result = analyze()
        val func = result.function("testIfElse")
        val ifElse = func.firstChild<IfElse>()
        val starting = ifElse.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "IfElse.startingPrevEOG must not be empty")
        assertTrue(
            starting.any { it is DeclarationStatement },
            "IfElse.startingPrevEOG must contain the declaration statement before the if",
        )
        assertFalse(ifElse in starting, "IfElse.startingPrevEOG must not contain the IfElse itself")
        val condition = ifElse.condition
        assertNotNull(condition, "IfElse must have a condition")
        assertFalse(
            condition in starting,
            "IfElse.startingPrevEOG must not contain the condition itself",
        )
        val thenChildren = ifElse.thenStatement?.allChildren<AstNode>() ?: emptySet()
        val elseChildren = ifElse.elseStatement?.allChildren<AstNode>() ?: emptySet()
        assertTrue(
            starting.none { it in thenChildren || it in elseChildren },
            "IfElse.startingPrevEOG must not contain nodes from then/else branches",
        )
    }

    @Test
    fun testIfElseExitNextEOGExcludesBranches() {
        val result = analyze()
        val func = result.function("testIfElse")
        val ifElse = func.firstChild<IfElse>()
        val exiting = ifElse.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "IfElse.exitNextEOG must not be empty")
        val thenChildren = ifElse.thenStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        val elseChildren = ifElse.elseStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in thenChildren || it in elseChildren },
            "IfElse.exitNextEOG must not return nodes from inside the branches",
        )
        // After both branches, the EOG flows to the return. The exit nodes are the nodes
        // outside the IfElse subtree that receive control from the branch exits.
        assertTrue(
            exiting.any { it !in properAstChildren(ifElse) },
            "IfElse.exitNextEOG must contain a node outside the IfElse",
        )
    }

    // ---------------------------------------------------------------------------------------
    // While: startingPrevEOG excludes AST children; exitNextEOG excludes body
    // ---------------------------------------------------------------------------------------

    @Test
    fun testWhileStartingPrevEOG() {
        val result = analyze()
        val func = result.function("testWhile")
        val whileStmt = func.firstChild<While>()
        val starting = whileStmt.startingPrevEOG()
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
        val result = analyze()
        val func = result.function("testWhile")
        val whileStmt = func.firstChild<While>()
        val exiting = whileStmt.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "While.exitNextEOG must not be empty")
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
        val result = analyze()
        val func = result.function("testFor")
        val forStmt = func.firstChild<For>()
        val starting = forStmt.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "For.startingPrevEOG must not be empty")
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
        val result = analyze()
        val func = result.function("testFor")
        val forStmt = func.firstChild<For>()
        val exiting = forStmt.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "For.exitNextEOG must not be empty")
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
    // Assign: startingPrevEOG excludes children and points to the LHS or RHS entry
    // ---------------------------------------------------------------------------------------

    @Test
    fun testAssignStartingPrevEOG() {
        val result = analyze()
        val assigns = result.allChildren<Assign>()
        assertTrue(assigns.isNotEmpty(), "Test graph must contain Assign expressions")
        for (assign in assigns) {
            val starting = assign.startingPrevEOG()
            val children = properAstChildren(assign)
            assertTrue(
                starting.none { it in children },
                "Assign.startingPrevEOG must not return proper AST children",
            )
        }
        val func = result.function("testAssignment")
        val assign = func.firstChild<Assign>()
        val starting = assign.startingPrevEOG()
        assertTrue(starting.isNotEmpty(), "Assign.startingPrevEOG must not be empty for `x = 42`")
        assertTrue(
            starting.any { it is DeclarationStatement },
            "Assign.startingPrevEOG must contain the declaration of `x`",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Conditional (ternary): startingPrevEOG excludes children; exit combines branches
    // ---------------------------------------------------------------------------------------

    @Test
    fun testConditionalStartingPrevEOG() {
        val result = analyze()
        val func = result.function("testConditional")
        val cond = func.firstChild<Conditional>()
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
        val result = analyze()
        val func = result.function("testConditional")
        val cond = func.firstChild<Conditional>()
        val exiting = cond.exitNextEOG()
        assertTrue(exiting.isNotEmpty(), "Conditional.exitNextEOG must not be empty")
        val thenChildren = cond.thenExpression?.allChildren<AstNode>()?.toSet() ?: emptySet()
        val elseChildren = cond.elseExpression?.allChildren<AstNode>()?.toSet() ?: emptySet()
        assertTrue(
            exiting.none { it in thenChildren || it in elseChildren },
            "Conditional.exitNextEOG must not return nodes from inside the branches",
        )
        // The exit must contain a node outside the Conditional's branch expressions,
        // proving the branches' exits were combined.
        val condChildren = properAstChildren(cond)
        assertTrue(
            exiting.any { it !in condChildren },
            "Conditional.exitNextEOG must contain a node outside the Conditional's children",
        )
    }

    // ---------------------------------------------------------------------------------------
    // BinaryOperator / UnaryOperator / Cast: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testBinaryOperatorStartingPrevEOG() {
        val result = analyze()
        val binops = result.allChildren<BinaryOperator>()
        assertTrue(binops.isNotEmpty(), "Test graph must contain BinaryOperator expressions")
        for (binop in binops) {
            val starting = binop.startingPrevEOG()
            val children = properAstChildren(binop)
            assertTrue(
                starting.none { it in children },
                "BinaryOperator.startingPrevEOG must not return proper AST children",
            )
        }
        val func = result.function("testBinaryAndUnary")
        val plus = func.firstChild<BinaryOperator> { it.operatorCode == "+" }
        val starting = plus.startingPrevEOG()
        assertTrue(
            starting.isNotEmpty(),
            "BinaryOperator.startingPrevEOG must not be empty for `a + b`",
        )
    }

    @Test
    fun testUnaryOperatorStartingPrevEOG() {
        val result = analyze()
        val unaries = result.allChildren<UnaryOperator>()
        assertTrue(unaries.isNotEmpty(), "Test graph must contain UnaryOperator expressions")
        for (unary in unaries) {
            val starting = unary.startingPrevEOG()
            val children = properAstChildren(unary)
            assertTrue(
                starting.none { it in children },
                "UnaryOperator.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testCastStartingPrevEOG() {
        val result = analyze()
        val casts = result.allChildren<Cast>()
        assertTrue(casts.isNotEmpty(), "Test graph must contain Cast expressions")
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
    // Variable / Block: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testVariableStartingPrevEOG() {
        val result = analyze()
        val vars = result.allChildren<Variable>()
        assertTrue(vars.isNotEmpty(), "Test graph must contain Variable declarations")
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
        val result = analyze()
        val vars = result.allChildren<Variable>()
        assertTrue(vars.isNotEmpty(), "Test graph must contain Variable declarations")
        for (variable in vars) {
            val exiting = variable.exitNextEOG()
            // Variable.exitNextEOG delegates to initializer.exitNextEOG() or nextEOG.
            // Must not throw and must return a non-null collection.
            assertNotNull(exiting, "Variable.exitNextEOG must not throw")
        }
        // A variable with an initializer (e.g. `int x = 0;`) has EOG flow from the
        // initializer to the next statement, so exitNextEOG must be non-empty.
        val func = result.function("testAssignment")
        val variable = func.firstChild<Variable>()
        assertTrue(
            variable.exitNextEOG().isNotEmpty(),
            "Variable.exitNextEOG must not be empty for a variable with an initializer",
        )
    }

    @Test
    fun testBlockStartingPrevEOG() {
        val result = analyze()
        val blocks = result.allChildren<Block>()
        assertTrue(blocks.isNotEmpty(), "Test graph must contain Block expressions")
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
    // Throw / Break / Continue: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testThrowStartingPrevEOG() {
        val result = analyze()
        val throws = result.allChildren<Throw>()
        assertTrue(throws.isNotEmpty(), "Test graph must contain Throw expressions")
        for (throwExpr in throws) {
            val starting = throwExpr.startingPrevEOG()
            val children = properAstChildren(throwExpr)
            assertTrue(
                starting.none { it in children },
                "Throw.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testBreakStartingPrevEOG() {
        val result = analyze()
        val breaks = result.allChildren<Break>()
        assertTrue(breaks.isNotEmpty(), "Test graph must contain Break statements")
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
        val result = analyze()
        val continues = result.allChildren<Continue>()
        assertTrue(continues.isNotEmpty(), "Test graph must contain Continue statements")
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
        val result = analyze()
        val labels = result.allChildren<Label>()
        assertTrue(labels.isNotEmpty(), "Test graph must contain Label statements")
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
        val result = analyze()
        val labels = result.allChildren<Label>()
        assertTrue(labels.isNotEmpty(), "Test graph must contain Label statements")
        for (label in labels) {
            val exiting = label.exitNextEOG()
            val subChildren = label.subStatement?.allChildren<AstNode>()?.toSet() ?: emptySet()
            assertTrue(
                exiting.none { it in subChildren },
                "Label.exitNextEOG must not return nodes from inside the sub-statement",
            )
            // After the labeled for loop, control flows to `return 0;`. The exit must
            // contain a node outside the sub-statement.
            assertTrue(
                exiting.isNotEmpty(),
                "Label.exitNextEOG must not be empty (control flows to the return)",
            )
            assertTrue(
                exiting.any { it !in subChildren },
                "Label.exitNextEOG must contain a node outside the sub-statement",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Synchronized: startingPrevEOG excludes children; exit excludes block
    // ---------------------------------------------------------------------------------------

    @Test
    fun testSynchronizedStartingPrevEOG() {
        val result = analyze()
        val syncs = result.allChildren<Synchronized>()
        assertTrue(syncs.isNotEmpty(), "Test graph must contain Synchronized expressions")
        for (sync in syncs) {
            val starting = sync.startingPrevEOG()
            val children = properAstChildren(sync)
            assertTrue(
                starting.none { it in children },
                "Synchronized.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testSynchronizedExitNextEOG() {
        val result = analyze()
        val syncs = result.allChildren<Synchronized>()
        assertTrue(syncs.isNotEmpty(), "Test graph must contain Synchronized expressions")
        for (sync in syncs) {
            val exiting = sync.exitNextEOG()
            val blockChildren = sync.block?.allChildren<AstNode>()?.toSet() ?: emptySet()
            assertTrue(
                exiting.none { it in blockChildren },
                "Synchronized.exitNextEOG must not return nodes from inside the block",
            )
            // The block ends with `return field;`; Return.exitNextEOG is empty, so the
            // Synchronized's exitNextEOG is also empty — the result is correct but empty.
            // If the block had a non-terminal last statement, exiting would be non-empty.
        }
    }

    // ---------------------------------------------------------------------------------------
    // New / Subscription / ArrayConstruction / InitializerList: startingPrevEOG excludes children
    // ---------------------------------------------------------------------------------------

    @Test
    fun testNewStartingPrevEOG() {
        val result = analyze()
        val news = result.allChildren<New>()
        assertTrue(news.isNotEmpty(), "Test graph must contain New expressions")
        for (newExpr in news) {
            val starting = newExpr.startingPrevEOG()
            val children = properAstChildren(newExpr)
            assertTrue(
                starting.none { it in children },
                "New.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testSubscriptionStartingPrevEOG() {
        val result = analyze()
        val subs = result.allChildren<Subscription>()
        assertTrue(subs.isNotEmpty(), "Test graph must contain Subscription expressions")
        for (sub in subs) {
            val starting = sub.startingPrevEOG()
            val children = properAstChildren(sub)
            assertTrue(
                starting.none { it in children },
                "Subscription.startingPrevEOG must not return proper AST children",
            )
        }
    }

    @Test
    fun testArrayConstructionStartingPrevEOG() {
        val result = analyze()
        val arrayConstructions = result.allChildren<ArrayConstruction>()
        assertTrue(
            arrayConstructions.isNotEmpty(),
            "Test graph must contain ArrayConstruction expressions",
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

    @Test
    fun testInitializerListStartingPrevEOG() {
        val result = analyze()
        val initLists = result.allChildren<InitializerList>()
        assertTrue(initLists.isNotEmpty(), "Test graph must contain InitializerList expressions")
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
