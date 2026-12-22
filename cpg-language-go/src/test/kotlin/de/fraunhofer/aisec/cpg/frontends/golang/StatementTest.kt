/*
 * Copyright (c) 2023, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.frontends.golang

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.test.*
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StatementTest {

    @Test
    fun testBranchStatement() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("branch.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }

        assertNotNull(tu)

        val p = tu.namespaces["p"]
        assertNotNull(p)

        val main = p.functions["main"]
        assertNotNull(main)

        val start = main.allChildren<Label>().firstOrNull { it.label == "start" }
        assertNotNull(start)

        val cases = start.allChildren<Case>()
        assertEquals(4, cases.size)

        val case0 = cases.firstOrNull { (it.caseExpression as? Literal<*>)?.value == 0 }
        assertNotNull(case0)

        var stmt = case0.nextEOG.firstOrNull()
        assertIs<Continue>(stmt)

        val case1 = cases.firstOrNull { (it.caseExpression as? Literal<*>)?.value == 1 }
        assertNotNull(case1)

        stmt = case1.nextEOG.firstOrNull()
        val breakStatement = assertIs<Break>(stmt)
        assertEquals("start", breakStatement.label)

        // `fallthrough` lowers to an Empty statement and relies on the default EOG behavior (just
        // proceed to the next statement) to fall into case 3's body, rather than an explicit jump.
        val case2 = cases.firstOrNull { (it.caseExpression as? Literal<*>)?.value == 2 }
        assertNotNull(case2)

        stmt = case2.nextEOG.firstOrNull()
        assertIs<Empty>(stmt, "case 2's fallthrough should lower to an Empty statement")

        val case3 = cases.firstOrNull { (it.caseExpression as? Literal<*>)?.value == 3 }
        assertNotNull(case3)
        // The next EOG step after the Empty statement evaluates case 3's own case expression
        // (the literal `3`) before entering the Case node itself.
        val caseExprLiteral = stmt.nextEOG.firstOrNull()
        assertIs<Literal<*>>(
            caseExprLiteral,
            "fallthrough must proceed into case 3's case expression, not skip or stop at it",
        )
        assertSame(case3, caseExprLiteral.nextEOG.firstOrNull())

        // case 3's own body (the fmt.Printf call) must be part of its EOG, confirming the
        // fallthrough did not skip over it entirely.
        assertTrue(
            case3.nextEOG.any { it is Reference && it.name.localName == "Printf" },
            "case 3's body (fmt.Printf) must be reachable after the fallthrough",
        )

        // Default is not a Case, so handleBlockStmt's "do not re-add case statements, they add
        // themselves" guard must also recognize it -- otherwise a `default:` arm would appear
        // twice in the switch's statement list.
        val defaults = start.allChildren<Default>()
        assertEquals(1, defaults.size)

        val end = main.allChildren<Label>().firstOrNull { it.label == "end" }
        assertNotNull(end)
    }

    @Test
    fun testSelectStatement() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("select.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val p = tu.namespaces["p"]
        assertNotNull(p)

        val main = p.functions["main"]
        assertNotNull(main)

        val select = main.allChildren<Switch>().firstOrNull()
        assertNotNull(select, "expected the select statement to lower to a Switch")

        // One comm clause with a receive guard, one default -- and, like the switch/default
        // case above, the default arm must not be duplicated by handleBlockStmt.
        val cases = select.allChildren<Case>()
        assertEquals(1, cases.size)

        val defaults = select.allChildren<Default>()
        assertEquals(1, defaults.size)
    }

    @Test
    fun testDeferStatement() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("defer.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val p = tu.namespaces["p"]
        assertNotNull(p)

        val `do` = p.methods["Do"]
        assertNotNull(`do`)

        val op = `do`.allChildren<UnaryOperator> { it.name.localName == "defer" }.firstOrNull()
        assertNotNull(op)

        // The EOG for the defer statement itself should be in the regular EOG path
        op.prevEOG.any { it is Call && it.name.localName == "do" }
        op.nextEOG.any { it is Reference && it.name.localName == "that" }

        // It should NOT connect to the call expression
        op.nextEOG.none { it is Call }

        // Its call expression should connect to the return statement
        op.input.prevEOG.all { it is Return }
    }

    @Test
    fun testTypeSwitch() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("type_assert.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val main = tu.functions["main"]
        assertNotNull(main)

        val body = main.body
        assertIs<Block>(body)
        assertNotNull(body)

        val switch = body.statements<Switch>(6)
        assertNotNull(switch)

        val block = switch.statement
        assertIs<Block>(block)
        assertNotNull(block)

        val vs = main.variables("v")
        assertNotNull(vs)
        assertEquals(
            listOf("main.MyStruct", "main.MyStruct*", "main.MyInterface"),
            vs.map { it.type.name.toString() },
        )
        vs.forEach {
            assertLocalName("v", it)
            assertLocalName("f", it.initializer)
        }
    }

    @Test
    fun testTypeSwitchWithoutBinding() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("type_assert.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val fn = tu.functions["typeSwitchNoBinding"]
        assertNotNull(fn, "expected a function covering `switch f.(type)` without a `:=` binding")

        val switch = fn.allChildren<Switch>().firstOrNull()
        assertNotNull(switch, "switch f.(type) should still lower to a Switch")

        // Without a binding there is no synthetic declaration to introduce, and nothing named
        // after the (nonexistent) bound variable.
        assertTrue(
            fn.variables.none { it.name.localName == "v" },
            "a binding-less type switch must not declare a bound variable",
        )

        // The guard itself must still be reachable as the switch's selector, not dropped from the
        // graph entirely just because it binds nothing.
        val selector = assertIs<UnaryOperator>(switch.selector)
        assertEquals(".(type)", selector.operatorCode)

        val cases = switch.allChildren<Case>()
        assertEquals(1, cases.size)
        val defaults = switch.allChildren<Default>()
        assertEquals(1, defaults.size)
    }

    @Test
    fun testMultipleReturnValues() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("declare.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val test = tu.functions["test"]
        assertNotNull(test)

        // return 0, nil
        val ret = test.returns.singleOrNull()
        assertNotNull(ret)
        assertEquals(listOf<Any?>(0, null), ret.returnValues.map { (it as? Literal<*>)?.value })

        // The return values are evaluated from left to right before the return itself
        val (zero, nil) = ret.returnValues
        assertEquals(listOf<Node>(nil), zero.nextEOG)
        assertEquals(listOf<Node>(ret), nil.nextEOG)
    }
}
