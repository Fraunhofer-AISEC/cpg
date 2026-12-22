/*
 * Copyright (c) 2022, Fraunhofer AISEC. All rights reserved.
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
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Cast
import de.fraunhofer.aisec.cpg.graph.expressions.InitializerList
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.expressions.PointerDereference
import de.fraunhofer.aisec.cpg.graph.expressions.PointerReference
import de.fraunhofer.aisec.cpg.graph.expressions.Range
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Subscription
import de.fraunhofer.aisec.cpg.graph.expressions.UnaryOperator
import de.fraunhofer.aisec.cpg.graph.types.PointerType
import de.fraunhofer.aisec.cpg.test.*
import java.nio.file.Path
import kotlin.test.*

class ExpressionTest {

    @Test
    fun testCast() {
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

        val main = tu.namespaces["main"]
        assertNotNull(main)

        val mainFunc = main.functions["main"]
        assertNotNull(mainFunc)

        val f = mainFunc.variables["f"]
        assertNotNull(f)

        val s = mainFunc.variables["s"]
        assertNotNull(s)

        val cast = s.initializer as? Cast
        assertNotNull(cast)
        assertFullName("main.MyStruct", cast.castType)
        assertSame(f, (cast.expression as? Reference)?.refersTo)

        val ignored = main.variables("_")
        ignored.forEach { assertIs<Cast>(it.initializer) }
    }

    @Test
    fun testCastToPointerToArray() {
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

        // `(*[4]byte)(nil)`: syntactically indistinguishable from dereferencing a value and
        // calling it, so this only parses as a conversion because the operand (`*[4]byte`) is
        // recognized as a type literal. If that recognition regresses, this would instead become
        // a dereference-and-call on a nonexistent function `*[4]byte`.
        val arrTest = tu.variables["arrTest"]
        assertNotNull(arrTest)

        val cast = assertIs<Cast>(arrTest.initializer)
        // `*[4]byte` is a pointer *to* an array, not an array of pointers: the outer PointerType
        // is a plain pointer, and it's the element type one level in that is the array.
        val pointerType = assertIs<PointerType>(cast.castType)
        assertFalse(pointerType.isArray, "expected the outer type to be a plain pointer")
        val arrayType = assertIs<PointerType>(pointerType.elementType)
        assertTrue(arrayType.isArray, "expected the pointer's element type to be an array")
        assertLocalName("uint8", arrayType.elementType)
    }

    @Test
    fun testSliceExpression() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("slices.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val a = tu.variables["a"]
        assertNotNull(a)
        assertLocalName("int[]", a.type)

        val b = tu.variables["b"]
        assertNotNull(b)
        assertLocalName("int[]", b.type)

        // [:1]
        var slice = assertIs<Range>(assertIs<Subscription>(b.firstAssignment).subscriptExpression)
        assertNull(slice.floor)
        assertLiteralValue(1, slice.ceiling)
        assertNull(slice.third)

        val c = tu.variables["c"]
        assertNotNull(c)
        assertLocalName("int[]", c.type)

        // [1:]
        slice = assertIs(assertIs<Subscription>(c.firstAssignment).subscriptExpression)
        assertLiteralValue(1, slice.floor)
        assertNull(slice.ceiling)
        assertNull(slice.third)

        val d = tu.variables["d"]
        assertNotNull(d)
        assertLocalName("int[]", d.type)

        // [0:1]
        slice = assertIs(assertIs<Subscription>(d.firstAssignment).subscriptExpression)
        assertLiteralValue(0, slice.floor)
        assertLiteralValue(1, slice.ceiling)
        assertNull(slice.third)

        val e = tu.variables["e"]
        assertNotNull(e)
        assertLocalName("int[]", e.type)

        // [0:1:1]
        slice = assertIs(assertIs<Subscription>(e.firstAssignment).subscriptExpression)
        assertLiteralValue(0, slice.floor)
        assertLiteralValue(1, slice.ceiling)
        assertLiteralValue(1, slice.third)
    }

    @Test
    fun testSendStmt() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("chan.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        with(tu) {
            val main = tu.functions["main"]
            assertNotNull(main)

            val v = main.variables["v"]
            assertNotNull(v)
            assertEquals(primitiveType("int"), v.type)

            val ch = main.variables["ch"]
            assertNotNull(ch)
            assertEquals(objectType("chan", generics = listOf(primitiveType("int"))), ch.type)

            val binOp = main.bodyOrNull<BinaryOperator>(2)
            assertNotNull(binOp)
            assertRefersTo(binOp.lhs, ch)
            assertRefersTo(binOp.rhs, v)

            val unaryOp = main.bodyOrNull<UnaryOperator>(3)
            assertNotNull(unaryOp)
            assertRefersTo(unaryOp.input, ch)
        }
    }

    @Test
    fun testShortAssign() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("short_assign.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val lit5 = tu.literals.firstOrNull()
        assertNotNull(lit5)
        println(lit5.printDFG())

        val x = tu.refs("x").lastOrNull()
        assertNotNull(x)

        val paths = x.followPrevFullDFGEdgesUntilHit { it == lit5 }
        assertEquals(3, paths.fulfilled.firstOrNull()?.nodes?.size)

        assertEquals(5, x.evaluate())
    }

    @Test
    fun testPointerDerefAssignTypePropagation() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("pointer_deref_assign.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val main = tu.functions["p.main"]
        assertNotNull(main)

        val x = main.variables["x"]
        assertNotNull(x)
        assertLocalName("string*", x.type)

        val y = main.variables["y"]
        assertNotNull(y)
        assertLocalName("string", y.type)

        val derefX = main.allChildren<PointerDereference>().firstOrNull()
        assertNotNull(derefX)
        val input = derefX.input
        assertRefersTo(input, x)

        assertEquals(y.type, derefX.type)
        assertContains(derefX.assignedTypes, y.type)
        assertEquals(y.type.pointer(), x.type)
        assertEquals(setOf(y.type.pointer()), input.assignedTypes)
    }

    @Test
    fun testLinkedListCircularTypeWithPointerDerefAssign() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("linked_list_deref_assign.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val node = tu.records["p.Node"]
        assertNotNull(node)

        val next = node.fields["next"]
        assertNotNull(next)
        assertLocalName("Node*", next.type)

        val main = tu.functions["p.main"]
        assertNotNull(main)

        val y = main.variables["y"]
        assertNotNull(y)
        assertLocalName("Node*", y.type)

        val x = main.variables["x"]
        assertNotNull(x)
        assertLocalName("Node**", x.type)

        val derefXAsPointer =
            main.allChildren<PointerDereference>().firstOrNull {
                val input = it.input as? Reference
                input?.refersTo == x
            }
        val derefXAsUnary =
            main.allChildren<UnaryOperator>().firstOrNull {
                it.operatorCode == "*" && (it.input as? Reference)?.refersTo == x
            }
        val derefX = derefXAsPointer ?: derefXAsUnary
        assertNotNull(derefX)

        assertEquals(y.type, derefX.type)
        assertContains(derefX.assignedTypes, y.type)
    }

    @Test
    fun testLinkedListCircularTypeWithPointerDerefAssignFromField() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(
                listOf(topLevel.resolve("linked_list_deref_assign_field.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val node = tu.records["p.Node"]
        assertNotNull(node)
        val next = node.fields["next"]
        assertNotNull(next)
        assertLocalName("Node*", next.type)

        val main = tu.functions["p.main"]
        assertNotNull(main)

        val x = main.variables["x"]
        assertNotNull(x)
        assertLocalName("Node**", x.type)

        val derefXAsPointer =
            main.allChildren<PointerDereference>().firstOrNull {
                val input = it.input as? Reference
                input?.refersTo == x
            }
        val derefXAsUnary =
            main.allChildren<UnaryOperator>().firstOrNull {
                it.operatorCode == "*" && (it.input as? Reference)?.refersTo == x
            }
        val derefX = derefXAsPointer ?: derefXAsUnary
        assertNotNull(derefX)

        val rhsNext = main.allChildren<MemberAccess>().firstOrNull { it.name.localName == "next" }
        assertNotNull(rhsNext)
        assertEquals(rhsNext.type, derefX.type)
        assertContains(derefX.assignedTypes, rhsNext.type)
    }

    @Test
    fun testPointerReference() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val tu =
            analyzeAndGetFirstTU(listOf(topLevel.resolve("pointer.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(tu)

        val main = tu.functions["main"]
        assertNotNull(main)

        val x = main.variables["x"]
        assertNotNull(x)

        // &x takes the address of x
        val p = main.variables["p"]
        assertNotNull(p)
        val ref = assertIs<PointerReference>(p.initializer)
        assertSame(x, (ref.input as? Reference)?.refersTo)
        assertEquals(tu.primitiveType("int").pointer(), ref.type)

        // *p dereferences p
        val deref = main.allChildren<PointerDereference>().singleOrNull()
        assertNotNull(deref)
        assertSame(p, (deref.input as? Reference)?.refersTo)

        // &T{...} takes the address of a composite literal
        val t = main.variables["t"]
        assertNotNull(t)
        val literalRef = assertIs<PointerReference>(t.initializer)
        assertIs<InitializerList>(literalRef.input)
        assertLocalName("T*", literalRef.type)
    }
}
