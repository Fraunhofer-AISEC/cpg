/*
 * Copyright (c) 2019, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.frontends.java

import com.github.javaparser.ast.body.TypeDeclaration
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationManager.Companion.builder
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.Annotation
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.types.FunctionType
import de.fraunhofer.aisec.cpg.graph.types.UnknownType
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.test.*
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.stream.Collectors
import kotlin.test.*
import org.junit.jupiter.api.io.TempDir

internal class JavaLanguageFrontendTest : BaseTest() {
    @Test
    fun testLargeNegativeNumber() {
        val file = File("src/test/resources/LargeNegativeNumber.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val declaration = tu.records["LargeNegativeNumber"]
        assertNotNull(declaration)

        val main = declaration.methods["main"]
        assertNotNull(main)

        val a = main.variables["a"]
        assertNotNull(a)
        assertEquals(1, ((a.initializer as? UnaryOperator)?.input as? Literal<*>)?.value)

        val b = main.variables["b"]
        assertNotNull(b)
        assertEquals(2147483648L, ((b.initializer as? UnaryOperator)?.input as? Literal<*>)?.value)

        val c = main.variables["c"]
        assertNotNull(c)
        assertEquals(
            BigInteger("9223372036854775808"),
            ((c.initializer as? UnaryOperator)?.input as? Literal<*>)?.value,
        )

        val d = main.variables["d"]
        assertNotNull(d)
        assertEquals(
            9223372036854775807L,
            ((d.initializer as? UnaryOperator)?.input as? Literal<*>)?.value,
        )
    }

    @Test
    fun testFor() {
        val file = File("src/test/resources/components/ForStmt.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val declaration = tu.declarations[0] as? Record
        assertNotNull(declaration)

        val main = declaration.methods[0]
        val ls = main.variables["ls"]
        assertNotNull(ls)

        val forStatement = main.forLoops.firstOrNull()
        assertNotNull(forStatement)

        // initializer is an expression list
        val list = forStatement.initializerStatement as? ExpressionList
        assertNotNull(list)

        // check calculated location of sub-expression
        val location = list.location
        assertNotNull(location)
        assertEquals(Region(9, 10, 9, 22), location.region)
    }

    @Test
    fun testForeach() {
        val file = File("src/test/resources/components/ForEachStmt.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val declaration = tu.declarations[0] as? Record
        assertNotNull(declaration)

        val main = declaration.methods[0]
        val ls = main.variables["ls"]
        assertNotNull(ls)

        val forEachStatement = main.forEachLoops.firstOrNull()
        assertNotNull(forEachStatement)

        // should loop over ls
        assertRefersTo(forEachStatement.iterable as Expression?, ls)

        // should declare String s
        val s = forEachStatement.variable
        assertNotNull(s)
        assertTrue(s is DeclarationStatement)
        assertTrue(s.isSingleDeclaration())

        val sDecl = s.singleDeclaration as? Variable
        assertNotNull(sDecl)
        assertLocalName("s", sDecl)
        assertEquals(tu.primitiveType("java.lang.String"), sDecl.type)

        // should contain a single statement
        val sce = forEachStatement.statement as? MemberCall
        assertNotNull(sce)

        assertLocalName("println", sce)
        assertFullName("java.io.PrintStream.println", sce)

        // Check the flow from the iterable to the variable s
        assertEquals(1, sDecl.prevDFG.size)
        assertTrue(forEachStatement.iterable as Reference in sDecl.prevDFG)
        // Check the flow from the variable s to the print
        assertTrue(sDecl in sce.arguments.first().prevDFG)
    }

    @Test
    fun testTryCatch() {
        val file = File("src/test/resources/components/TryStmt.java")
        val result =
            analyze(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val tu = result.components.firstOrNull()?.translationUnits?.firstOrNull()
        assertNotNull(tu)

        val declaration = tu.declarations[0] as? Record
        assertNotNull(declaration)

        val main = declaration.methods[0]

        // lets get our try statement
        val tryStatement = main.bodyOrNull<Try>(0)
        assertNotNull(tryStatement)

        var scope = tryStatement.scope
        assertNotNull(scope)

        // should have 3 catch clauses
        val catchClauses = tryStatement.catchClauses
        assertEquals(3, catchClauses.size)

        val firstCatch = catchClauses.firstOrNull()
        assertNotNull(firstCatch)

        scope = firstCatch.scope
        assertNotNull(scope)

        with(result) {
            // first exception type was? resolved, so we can expect a FQN
            assertEquals(
                assertResolvedType("java.lang.NumberFormatException"),
                firstCatch.parameter?.type,
            )
            // second one could not be resolved so we do not have an FQN
            assertEquals(
                assertResolvedType("NotResolvableTypeException"),
                catchClauses[1].parameter?.type,
            )
            // third type should have been resolved through the import
            assertEquals(
                assertResolvedType("some.ImportedException"),
                (catchClauses[2].parameter)?.type,
            )
        }

        // and 1 finally
        val finallyBlock = tryStatement.finallyBlock
        assertNotNull(finallyBlock)

        scope = finallyBlock.scope
        assertNotNull(scope)
    }

    @Test
    fun testLiteral() {
        val file = File("src/test/resources/components/LiteralExpr.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val declaration = tu.declarations[0] as? Record
        assertNotNull(declaration)

        val main = declaration.methods[0]

        // int i = 1;
        val i = main.variables["i"]
        assertNotNull(i)
        var literal = i.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals(1, literal.value)

        // String s = "string";
        val s = main.variables["s"]
        assertNotNull(s)
        literal = s.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals("string", literal.value)

        // boolean b = true;
        val b = main.variables["b"]
        assertNotNull(b)
        literal = b.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals(true, literal.value)

        // char c = '0';
        val c = main.variables["c"]
        assertNotNull(c)
        literal = c.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals('0', literal.value)

        // double d = 1.0;
        val d = main.variables["d"]
        assertNotNull(d)
        literal = d.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals(1.0, literal.value)

        // long l = 1L;
        val l = main.variables["l"]
        assertNotNull(l)
        literal = l.initializer as? Literal<*>
        assertNotNull(literal)
        assertEquals(1L, literal.value)

        // Object o = null;
        val o = main.variables["o"]
        assertNotNull(o)
        literal = o.initializer as? Literal<*>
        assertNotNull(literal)
        assertNull(literal.value)
    }

    @Test
    fun testRecordDeclaration() {
        val file = File("src/test/resources/compiling/Record.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        val namespaceDeclaration = tu.declarations<Namespace>(0)
        assertNotNull(namespaceDeclaration)

        val recordDeclaration = namespaceDeclaration.records["SimpleClass"]
        assertNotNull(recordDeclaration)

        val fields = recordDeclaration.fields.map { it.name.localName }.toSet()
        assertTrue(fields.containsAll(setOf("field", "field1", "field2")))

        assertLiteralValue(1, recordDeclaration.fields["field1"]?.initializer)
        assertLiteralValue(2, recordDeclaration.fields["field2"]?.initializer)

        // Check visibility modifiers for fields
        val field = recordDeclaration.fields["field"]
        assertNotNull(field)
        assertContains(field.modifiers, "private")
        val field1 = recordDeclaration.fields["field1"]
        assertNotNull(field1)
        assertContains(field1.modifiers, "private")

        val method = recordDeclaration.methods[0]
        assertNotNull(method)
        assertEquals(recordDeclaration, method.recordDeclaration)
        assertLocalName("method", method)
        assertEquals(tu.primitiveType("java.lang.Integer"), method.returnTypes.firstOrNull())

        // Method has no visibility modifier, so it should have package-private (no modifier in set)
        // In Java, package-private means no access modifier keyword is present
        assertFalse(method.modifiers.contains("private"))
        assertFalse(method.modifiers.contains("public"))
        assertFalse(method.modifiers.contains("protected"))

        val functionType = method.type as? FunctionType
        assertNotNull(functionType)
        assertLocalName("method()java.lang.Integer", functionType)

        val constructor = recordDeclaration.constructors[0]
        assertEquals(recordDeclaration, constructor.recordDeclaration)
        assertLocalName("SimpleClass", constructor)
    }

    @Test
    fun testRecord() {
        val file = File("src/test/resources/compiling/RecordExample.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        val recordDeclaration = tu.records["Record"]
        assertNotNull(recordDeclaration)

        // Check the implicit fields
        assertEquals(2, recordDeclaration.fields.size)
        val fieldP1 = recordDeclaration.fields["p1"]
        assertNotNull(fieldP1)
        val fieldP2 = recordDeclaration.fields["p2"]
        assertNotNull(fieldP2)

        val method = recordDeclaration.methods[0]
        assertNotNull(method)
        assertEquals(recordDeclaration, method.recordDeclaration)
        assertLocalName("recordFunction", method)
        assertEquals(tu.primitiveType("java.lang.String"), method.returnTypes.firstOrNull())

        // Method has no visibility modifier, so it should have package-private (no modifier in set)
        // In Java, package-private means no access modifier keyword is present
        assertFalse(method.modifiers.contains("private"))
        assertTrue(method.modifiers.contains("public"))
        assertFalse(method.modifiers.contains("protected"))

        val functionType = method.type as? FunctionType
        assertNotNull(functionType)
        assertLocalName("recordFunction()java.lang.String", functionType)

        // Check the constructor
        val constructor = recordDeclaration.constructors[0]
        assertEquals(recordDeclaration, constructor.recordDeclaration)
        assertLocalName("Record", constructor)
        // The constructor's parameters should match the record's field names but not as an FQN
        assertEquals(2, constructor.parameters.size)
        val param1 = constructor.parameters.first()
        val param2 = constructor.parameters.last()
        assertFullName("p1", param1)
        assertFullName("p2", param2)
        // The first statements should be implicit assignments to the fields.
        val body = constructor.body
        assertIs<Block>(body)

        // The first statement is assignment to field p2
        val firstStatement = body.statements[0]
        assertIs<Assign>(firstStatement)
        val firstLhs = firstStatement.lhs.singleOrNull()
        assertIs<MemberAccess>(firstLhs)
        assertRefersTo(firstLhs, fieldP2)
        assertLocalName("p2", firstLhs)
        val firstRhs = firstStatement.rhs.singleOrNull()
        assertIs<Reference>(firstRhs)
        assertFullName("p2", firstRhs)
        assertRefersTo(firstRhs, param2)

        // The second statement is assignment to field p1
        val secondStatement = body.statements[1]
        assertIs<Assign>(secondStatement)
        val secondLhs = secondStatement.lhs.singleOrNull()
        assertIs<MemberAccess>(secondLhs)
        assertRefersTo(secondLhs, fieldP1)
        assertLocalName("p1", secondLhs)
        val secondRhs = secondStatement.rhs.singleOrNull()
        assertIs<Reference>(secondRhs)
        assertFullName("p1", secondRhs)
        assertRefersTo(secondRhs, param1)
    }

    @Test
    fun testNameExpressions() {
        val file = File("src/test/resources/compiling/NameExpression.java")
        val declaration =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(declaration)
    }

    @Test
    fun testSwitch() {
        val file = File("src/test/resources/cfg/Switch.java")
        val declaration =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val graphNodes = SubgraphWalker.flattenAST(declaration)

        assertTrue(graphNodes.isNotEmpty())

        val switchStatements = graphNodes.filterIsInstance<Switch>()
        assertEquals(3, switchStatements.size)

        val switchStatement = switchStatements[0]
        assertEquals(11, (switchStatement.statement as? Block)?.statements?.size)

        val caseStatements = switchStatement.allChildren<Case>()
        assertEquals(4, caseStatements.size)

        val defaultStatements = switchStatement.allChildren<Default>()
        assertEquals(1, defaultStatements.size)
    }

    @Test
    fun testSwitchExpressions() {
        val file = File("src/test/resources/cfg/SwitchExpressions.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertSwitchExpression(assertNotNull(tu.methods["decode"]))
        assertArrowSwitchStatement(assertNotNull(tu.methods["run"]))
        assertSwitchExpressionWithExplicitYield(assertNotNull(tu.methods["decodeWithYield"]))
    }

    @Test
    fun testExhaustiveSwitchExpressionWithoutDefault() {
        val file = File("src/test/resources/cfg/SwitchExpressions.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val method = assertNotNull(tu.methods["exhaustiveEnum"])
        val switch = method.switches.single()
        assertTrue(switch.usedAsExpression)
        assertTrue(switch.allChildren<Default>().isEmpty())

        // The selector only leads to the cases, there is no edge for "no case matched"
        val cases = switch.allChildren<Case>().toList()
        assertEquals(2, cases.size)
        val selectorNext = assertNotNull(switch.selector).nextEOG.toSet<Node>()
        assertEquals<Set<Node?>>(cases.map { it.caseExpression }.toSet(), selectorNext)
        assertFalse(switch in selectorNext)

        // Every arm yields and thereby reaches the switch, which continues with the next statement
        val yields = switch.allChildren<Break>().toList()
        assertEquals(2, yields.size)
        assertTrue(yields.all { it.nextEOG == listOf<Node>(switch) })
        assertTrue(switch.nextEOG.isNotEmpty())
    }

    private fun assertSwitchExpression(method: Method) {
        val switch = assertIs<Switch>(method.allChildren<Return>().single().returnValue)
        assertTrue(switch.usedAsExpression)
        assertEquals(method.primitiveType("int"), switch.type)
        assertLocalName("operation", assertIs<Reference>(switch.selector))
        assertEquals(Region(28, 16, 33, 10), switch.location?.region)
        assertEquals(
            listOf(1, 2, 3),
            switch.allChildren<Case>().map { assertIs<Literal<*>>(it.caseExpression).value },
        )
        assertEquals(Region(29, 13, 29, 22), switch.allChildren<Case>().first().location?.region)
        assertEquals(
            Region(32, 13, 32, 23),
            switch.allChildren<Default>().single().location?.region,
        )
        val yields = switch.allChildren<Break>()
        assertEquals(4, yields.size)
        assertTrue(yields.all { it.isYield && it.isImplicit })
        assertEquals(
            setOf("rotateLeft", "reverse", "bitCount"),
            yields.mapNotNull { it.expr as? Call }.map { it.name.localName }.toSet(),
        )
        assertLocalName("value", assertIs<Reference>(yields.last().expr))
    }

    private fun assertArrowSwitchStatement(method: Method) {
        val switch = method.switches.single()
        assertFalse(switch.usedAsExpression)
        val statements = assertIs<Block>(switch.statement).statements
        val call = statements.filterIsInstance<Call>().single()
        val block = statements.filterIsInstance<Block>().single()
        for (arm in listOf(call, block)) {
            val exit = assertIs<Break>(statements.getOrNull(statements.indexOf(arm) + 1))
            assertTrue(exit.isImplicit)
            assertFalse(exit.isYield)
            assertNull(exit.expr)
        }
        assertEquals(3, statements.filterIsInstance<Case>().size)
        assertEquals(1, statements.filterIsInstance<Default>().size)
        val throwingArm = statements.filterIsInstance<Throw>().single()
        assertFalse(statements.getOrNull(statements.indexOf(throwingArm) + 1) is Break)
    }

    private fun assertSwitchExpressionWithExplicitYield(method: Method) {
        val switch = assertIs<Switch>(method.allChildren<Return>().single().returnValue)
        assertEquals(2, switch.allChildren<Case>().size)
        val yield = switch.allChildren<While>().single().allChildren<Break>().single()
        assertTrue(yield.isYield)
        assertFalse(yield.isImplicit)
        assertEquals("yield Integer.reverse(value);", yield.code)
        assertLocalName("reverse", assertIs<Call>(yield.expr))
        assertEquals(1, switch.allChildren<Throw>().size)
    }

    @Test
    fun testUnresolvableExpressionTypes(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Unresolved.java"),
                """
                import a.Missing;
                class Unresolved {
                    void run(boolean flag, int x) {
                        var imported = flag ? new Missing() : new Missing();
                        var unknown = flag ? unknownName : unknownName;
                        var importedSwitch = switch (x) {
                            case 1 -> new Missing();
                            default -> new Missing();
                        };
                        var unknownSwitch = switch (x) {
                            case 1 -> unknownName;
                            default -> unknownName;
                        };
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, false) {
                it.registerLanguage<JavaLanguage>()
            }

        val (imported, unknown) = tu.allChildren<Conditional>()
        val (importedSwitch, unknownSwitch) = tu.switches
        assertEquals("a.Missing", imported.type.name.toString())
        assertEquals("a.Missing", importedSwitch.type.name.toString())
        assertIs<UnknownType>(unknown.type)
        assertIs<UnknownType>(unknownSwitch.type)
    }

    @Test
    fun testCast() {
        val file = File("src/test/resources/components/CastExpr.java")
        val declaration =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(declaration)

        val namespaceDeclaration = declaration.declarations<Namespace>(0)
        assertNotNull(namespaceDeclaration)

        val record = namespaceDeclaration.records["Cast"]
        assertNotNull(record)
        val main = record.methods[0]
        assertNotNull(main)

        // e = new ExtendedClass()
        val e = main.variables["e"]
        assertNotNull(e)
        // This test can be simplified once we solved the issue with inconsistently used simple
        // names
        // vs. fully qualified names.
        assertTrue(
            e.type.name.localName == "ExtendedClass" ||
                e.type.name.toString() == "cast.ExtendedClass"
        )

        // b = (BaseClass) e
        val b = main.variables["b"]
        assertNotNull(b)
        assertTrue(
            b.type.name.localName == "BaseClass" || b.type.name.toString() == "cast.BaseClass"
        )

        // initializer
        val cast = b.initializer as? Cast
        assertNotNull(cast)
        assertTrue(
            cast.type.name.localName == "BaseClass" || cast.type.name.toString() == "cast.BaseClass"
        )

        // expression itself should be a reference
        val ref = cast.expression as? Reference
        assertNotNull(ref)
        assertEquals(e, ref.refersTo)
    }

    @Test
    fun testArrays() {
        val file = File("src/test/resources/compiling/Arrays.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        val namespaceDeclaration = tu.declarations<Namespace>(0)
        assertNotNull(namespaceDeclaration)

        val record = namespaceDeclaration.records["Arrays"]
        assertNotNull(record)

        val main = record.methods[0]
        assertNotNull(main)

        val statements = (main.body as? Block)?.statements
        assertNotNull(statements)

        val a = (statements[0] as? DeclarationStatement)?.singleDeclaration as? Variable
        assertNotNull(a)

        with(tu) {
            // type should be Integer[]
            assertEquals(primitiveType("int").array(), a.type)
        }

        // it has an array creation initializer
        val ace = a.initializer as? ArrayConstruction
        assertNotNull(ace)

        // which has a initializer list (1 entry)
        val ile = ace.initializer as? InitializerList
        assertNotNull(ile)
        assertEquals(1, ile.initializers.size)

        // first one is an int literal
        val literal = ile.initializers[0] as? Literal<*>
        assertEquals(1, literal?.value)

        // next one is a declaration with array subscription
        val b = (statements[1] as? DeclarationStatement)?.singleDeclaration as? Variable

        // initializer is array subscription
        val ase = b?.initializer as? Subscription
        assertNotNull(ase)
        assertEquals(a, (ase.arrayExpression as? Reference)?.refersTo)
        assertEquals(0, (ase.subscriptExpression as? Literal<*>)?.value)
    }

    @Test
    fun testFieldAccessExpressions() {
        val file = File("src/test/resources/compiling/FieldAccess.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        val namespaceDeclaration = tu.declarations<Namespace>(0)
        assertNotNull(namespaceDeclaration)

        val record = namespaceDeclaration.records["FieldAccess"]
        assertNotNull(record)

        val main = record.methods[0]
        assertNotNull(main)

        val statements = (main.body as? Block)?.statements
        assertNotNull(statements)

        val l = (statements[1] as? DeclarationStatement)?.singleDeclaration as? Variable
        assertLocalName("l", l)

        val length = l?.initializer as? MemberAccess
        assertNotNull(length)
        assertLocalName("length", length)
        assertLocalName("int", length.type)
    }

    @Test
    fun testFieldNamedLength(@TempDir directory: Path) {
        // The type solver knows this class, but it is not analyzed, so that only the frontend can
        // provide the type of its field
        Files.writeString(
            directory.resolve("Rope.java"),
            "public class Rope { public long length; }",
        )
        val file =
            Files.writeString(
                directory.resolve("Min.java"),
                """
                class Min {
                    void run(Rope rope) {
                        long length = rope.length;
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, true) {
                it.registerLanguage<JavaLanguage>()
            }

        val access = tu.allChildren<MemberAccess>().single()
        assertEquals("long", access.type.name.toString())
    }

    @Test
    fun testEnumConstantAccessThroughInstance(@TempDir directory: Path) {
        // As above, the enum is only known to the type solver
        Files.writeString(directory.resolve("Color.java"), "public enum Color { RED, GREEN }")
        val file =
            Files.writeString(
                directory.resolve("Min.java"),
                """
                class Min {
                    void run(Color color) {
                        Object green = color.GREEN;
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, true) {
                it.registerLanguage<JavaLanguage>()
            }

        val access = tu.allChildren<MemberAccess>().single()
        assertEquals("Color", access.type.name.toString())
    }

    @Test
    fun testMemberCalls() {
        val file = File("src/test/resources/compiling/MemberCall.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        assertEquals(7, tu.mcalls.size)
        assertTrue(tu.mcalls.all { !it.isStatic })
    }

    @Test
    fun testLocation() {
        val file = File("src/test/resources/compiling/FieldAccess.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        assertNotNull(tu)

        val namespaceDeclaration = tu.declarations<Namespace>(0)
        assertNotNull(namespaceDeclaration)

        val record = namespaceDeclaration.declarations<Record>(0)
        assertNotNull(record)

        val main = record.methods[0]
        assertNotNull(main)

        val location = main.location
        assertNotNull(location)

        val path = Path.of(location.artifactLocation.uri)
        assertEquals("FieldAccess.java", path.fileName.toString())
        assertEquals(Region(7, 3, 10, 4), location.region)
    }

    @Test
    fun testExplicitConstructorInvocationLocations(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Square.java"),
                """
                class Shape {
                    Shape(int width, int height) {}
                }
                class Square extends Shape {
                    Square(int size) {
                        super(size, size);
                    }
                    Square() {
                        this(1);
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, false) {
                it.registerLanguage<JavaLanguage>()
            }

        val calls = tu.allChildren<Construction>()
        assertEquals(2, calls.size)
        assertEquals(
            mapOf("super(size, size);" to Region(6, 9, 6, 27), "this(1);" to Region(9, 9, 9, 17)),
            calls.associate { assertNotNull(it.code) to assertNotNull(it.location).region },
        )
        assertTrue(calls.all { it.location?.artifactLocation?.uri == file.toUri() })
    }

    @Test
    fun testEnumConstantConstructorLocations(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Enums.java"),
                """
                import java.util.function.IntUnaryOperator;
                enum Direction {
                    UP(0, -1), DOWN(0, /* down */ (1));
                    Direction(int dx, int dy) {}
                }
                enum Operation {
                    NEGATE(value -> {
                        return -value;
                    });
                    Operation(IntUnaryOperator function) {}
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, false) {
                it.registerLanguage<JavaLanguage>()
            }

        val calls = tu.allChildren<EnumConstant>().map { assertIs<Construction>(it.initializer) }
        assertEquals(3, calls.size)
        assertEquals(
            mapOf(
                "(0, -1)" to Region(3, 7, 3, 14),
                "(0, /* down */ (1))" to Region(3, 20, 3, 39),
                "(value -> {\n        return -value;\n    })" to Region(7, 11, 9, 7),
            ),
            calls.associate { assertNotNull(it.code) to assertNotNull(it.location).region },
        )
        assertTrue(calls.all { it.location?.artifactLocation?.uri == file.toUri() })
    }

    @Test
    fun testConstructorLocationsWithoutCodeInNodes(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Direction.java"),
                """
                enum Direction {
                    UP(1);
                    Direction(int dy) {}
                    Direction() {
                        this(1);
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, false) {
                it.registerLanguage<JavaLanguage>()
                it.codeInNodes(false)
            }

        val calls = tu.allChildren<Construction>()
        assertEquals(
            setOf(Region(2, 7, 2, 10), Region(5, 9, 5, 17)),
            calls.map { assertNotNull(it.location).region }.toSet(),
        )
        calls.forEach { assertNull(it.code) }
    }

    @Test
    fun testEnumConstantLocationIgnoresParenthesesInComments(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Direction.java"),
                """
                enum Direction {
                    UP /* ( */ (1 /* ) */);
                    Direction(int dy) {}
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, false) {
                it.registerLanguage<JavaLanguage>()
            }

        val call = assertNotNull(tu.allChildren<Construction>().singleOrNull())
        assertEquals("(1 /* ) */)", call.code)
        assertEquals(Region(2, 16, 2, 27), call.location?.region)
    }

    @Test
    fun testAnnotations() {
        val file = File("src/test/resources/Annotation.java")
        val declarations =
            analyzeWithBuilder(
                TranslationConfiguration.builder()
                    .sourceLocations(listOf(file))
                    .topLevel(file.parentFile)
                    .defaultPasses()
                    .registerLanguage<JavaLanguage>()
                    .processAnnotations(true)
            )
        assertFalse(declarations.isEmpty())

        val tu = declarations[0]
        assertNotNull(tu)

        val record = tu.declarations<Record>(0)
        assertNotNull(record)

        var annotations: List<Annotation> = record.annotations
        assertEquals(1, annotations.size)

        val forClass = annotations[0]
        assertLocalName("AnnotationForClass", forClass)

        var value = forClass.members[0]
        assertLocalName("value", value)
        assertEquals(2, (value.value as? Literal<*>)?.value)

        var field = record.fields["field"]
        assertNotNull(field)
        annotations = field.annotations
        assertEquals(1, annotations.size)

        var forField = annotations[0]
        assertLocalName("AnnotatedField", forField)

        field = record.fields["anotherField"]
        assertNotNull(field)

        annotations = field.annotations
        assertEquals(1, annotations.size)

        forField = annotations[0]
        assertLocalName("AnnotatedField", forField)

        value = forField.members[0]
        assertLocalName(JavaLanguageFrontend.ANNOTATION_MEMBER_VALUE, value)
        assertEquals("myString", (value.value as? Literal<*>)?.value)
    }

    @Test
    fun testChainedCalls() {
        val file = File("src/test/resources/Issue285.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val record = tu.declarations<Record>(0)
        assertNotNull(record)

        val func = record.methods.stream().findFirst().orElse(null)
        assertNotNull(func)
        assertNotNull(func.receiver)

        val nodes = SubgraphWalker.flattenAST(record)
        val request =
            nodes
                .stream()
                .filter { node: Node -> (node is Variable && "request" == node.name.localName) }
                .map { node: Node? -> node as? Variable? }
                .findFirst()
                .orElse(null)
        assertNotNull(request)

        val initializer = request.initializer
        assertNotNull(initializer)
        assertTrue(initializer is MemberCall)

        val call = initializer
        assertLocalName("get", call)
        val staticCall = nodes.filterIsInstance<MemberCall>().firstOrNull { it.isStatic }
        assertNotNull(staticCall)
        assertLocalName("doSomethingStatic", staticCall)
    }

    @Test
    fun testSuperFieldUsage() {
        val file1 = File("src/test/resources/fix-328/Cat.java")
        val file2 = File("src/test/resources/fix-328/Animal.java")
        val result =
            analyze(listOf(file1, file2), file1.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        // Now that JavaLanguageFrontend implements SupportsNewParse, TranslationManager parses
        // this file via parse(content, path) with an absolutized path, and newTranslationUnit
        // relativizes that against the configured topLevel (fix-328/) -- so the TU's name is just
        // "Cat.java", not the original (possibly relative) File.toString(). Matching by file name
        // works either way, since findByUniqueName matches on trailing name parts.
        val tu = findByUniqueName(result.components.flatMap { it.translationUnits }, file1.name)

        with(result) {
            val namespace = tu.declarations<Namespace>(0)
            assertNotNull(namespace)

            val record = namespace.declarations<Record>(0)
            assertNotNull(record)

            val constructor = record.constructors[0]
            val op = constructor.bodyOrNull<Assign>(0)
            assertNotNull(op)

            val lhs = op.lhs<MemberAccess>()
            val receiver = (lhs?.base as? Reference)?.refersTo as? Variable?
            assertNotNull(receiver)
            assertLocalName("this", receiver)
            assertEquals(assertResolvedType("my.Animal"), receiver.type)
        }
    }

    @Test
    fun testOverrideHandler() {
        /** A simple extension of the [JavaLanguageFrontend] to demonstrate handler overriding. */
        class MyJavaLanguageFrontend(ctx: TranslationContext, language: JavaLanguage) :
            JavaLanguageFrontend(ctx, language) {
            init {
                this.declarationHandler =
                    object : DeclarationHandler(this@MyJavaLanguageFrontend) {
                        override fun <T : TypeDeclaration<T>> handleClassOrInterfaceDeclaration(
                            classInterDecl: T
                        ): Record {
                            // take the original class and replace the name
                            val declaration =
                                super.handleClassOrInterfaceDeclaration(classInterDecl)
                            declaration.name =
                                Name(
                                    "MySimpleClass",
                                    declaration.name.parent,
                                    declaration.name.delimiter,
                                )

                            return declaration
                        }
                    }
            }
        }

        class MyJavaLanguage : JavaLanguage() {
            override val frontend = MyJavaLanguageFrontend::class
        }

        val file = File("src/test/resources/compiling/Record.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<MyJavaLanguage>()
            }

        assertNotNull(tu)

        val compiling = tu.namespaces["compiling"]
        assertNotNull(compiling)

        val recordDeclaration = compiling.records["MySimpleClass"]
        assertNotNull(recordDeclaration)
    }

    @Test
    @Throws(Exception::class)
    fun testHierarchy() {
        val topLevel = Paths.get("src/test/resources/compiling/hierarchy")
        val files =
            Files.walk(topLevel, Int.MAX_VALUE)
                .map { obj: Path -> obj.toFile() }
                .filter { obj: File -> obj.isFile }
                .filter { f: File -> f.name.endsWith(".java") }
                .collect(Collectors.toList())
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(*files.toTypedArray())
                .topLevel(topLevel.toFile())
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
                .debugParser(true)
                .failOnError(true)
                .build()
        val analyzer = builder().config(config).build()
        val result = analyzer.analyze().get()
        assertNotNull(result)
    }

    @Test
    @Throws(Exception::class)
    fun testPartial() {
        val topLevel = Paths.get("src/test/resources/partial")
        val files =
            Files.walk(topLevel, Int.MAX_VALUE)
                .map { obj: Path -> obj.toFile() }
                .filter { obj: File -> obj.isFile }
                .filter { f: File -> f.name.endsWith(".java") }
                .collect(Collectors.toList())
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(*files.toTypedArray())
                .topLevel(topLevel.toFile())
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
                .debugParser(true)
                .failOnError(true)
                .build()
        val analyzer = builder().config(config).build()
        val result = analyzer.analyze().get()
        for (node in result.components.flatMap { it.translationUnits }) {
            assertNotNull(node)
        }
    }

    @Test
    fun testQualifiedThis() {
        val file = File("src/test/resources/compiling/OuterClass.java")
        val result =
            analyze(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val tu = result.components.flatMap { it.translationUnits }.firstOrNull()
        assertNotNull(tu)

        val outerClass = tu.records["compiling.OuterClass"]
        assertNotNull(outerClass)

        val innerClass = outerClass.records["InnerClass"]
        assertNotNull(innerClass)

        val thisOuterClass = innerClass.fields["this\$OuterClass"]
        assertNotNull(thisOuterClass)

        val evenMoreInnerClass = innerClass.records["EvenMoreInnerClass"]
        assertNotNull(evenMoreInnerClass)

        val thisInnerClass = evenMoreInnerClass.fields["this\$InnerClass"]
        assertNotNull(thisInnerClass)

        val doSomething = evenMoreInnerClass.methods["doSomething"]
        assertNotNull(doSomething)

        val assign = doSomething.bodyOrNull<Assign>()
        assertNotNull(assign)

        val ref = ((assign.rhs<MemberAccess>())?.base as Reference).refersTo
        assertNotNull(ref)
        assertSame(ref, thisOuterClass)
    }

    @Test
    fun testForEach() {
        val file = File("src/test/resources/compiling/ForEach.java")
        val tu =
            analyzeAndGetFirstTU(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val p = tu.namespaces["compiling"]
        val forEachClass = p.records["compiling.ForEach"]
        val forIterator = forEachClass.methods["forIterator"]
        assertNotNull(forIterator)

        val forEach = forIterator.forEachLoops.firstOrNull()
        assertNotNull(forEach)

        val loopVariable = (forEach.variable as? DeclarationStatement)?.singleDeclaration
        assertNotNull(loopVariable)
        assertNotNull(forEach.iterable)
        assertContains(loopVariable.prevDFG, forEach.iterable!!)

        val jArg = forIterator.calls["println"]?.arguments?.firstOrNull()
        assertNotNull(jArg)
        assertContains(jArg.prevDFG, loopVariable)
    }

    @Test
    fun testArithmeticOperators() {
        val file = File("src/test/resources/Issue1444.java")

        val result =
            analyze(listOf(file), file.parentFile.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }
        val record = result.records["Operators"]
        assertNotNull(record)
        assertFalse { record.methods.isEmpty() }

        val mainMethod = record.methods["main"]

        val expressionLists = mainMethod.mcalls
        assertEquals(6, expressionLists.size)

        assertNotNull(mainMethod)

        with(mainMethod) {
            val intOperationsList = expressionLists[0]
            assertEquals(14, intOperationsList.arguments.size)
            assertTrue { intOperationsList.arguments.all { it.type == primitiveType("int") } }

            val longOperationsList = expressionLists[1]
            assertEquals(14, longOperationsList.arguments.size)
            assertTrue { longOperationsList.arguments.all { it.type == primitiveType("long") } }

            val floatOperationsList = expressionLists[2]
            assertEquals(7, floatOperationsList.arguments.size)
            assertTrue { floatOperationsList.arguments.all { it.type == primitiveType("float") } }

            val doubleOperationsList = expressionLists[3]
            assertEquals(7, doubleOperationsList.arguments.size)
            assertTrue { doubleOperationsList.arguments.all { it.type == primitiveType("double") } }

            val booleanOperationsList = expressionLists[4]
            assertEquals(6, booleanOperationsList.arguments.size)
            assertTrue {
                booleanOperationsList.arguments.all { it.type == primitiveType("boolean") }
            }

            val stringOperationsList = expressionLists[5]
            assertEquals(6, stringOperationsList.arguments.size)
            assertTrue { stringOperationsList.arguments.all { it.type == primitiveType("String") } }
        }
    }

    @Test
    fun testEnums() {
        val parentFile = File("src/test/resources/compiling/enums/")
        val result =
            analyze(".java", parentFile.toPath(), true) { it.registerLanguage<JavaLanguage>() }

        val enum = result.records["Enums"] as Enumeration
        assertNotNull(enum)

        // The imports (and static imports) of the file are resolved by the import resolver
        val imports = enum.translationUnit?.imports
        assertNotNull(imports)
        val enumsImport = result.records["compiling.enums.EnumsImport"]
        assertNotNull(enumsImport)
        assertEquals(
            enumsImport,
            imports.single { it.symbol == "EnumsImport" }.importedSymbols["EnumsImport"]?.single(),
        )
        val constant = result.fields["compiling.enums.EnumsImport.CONSTANT"]
        assertNotNull(constant)
        assertEquals(
            constant,
            imports.single { it.symbol == "CONSTANT" }.importedSymbols["CONSTANT"]?.single(),
        )
        assertEquals(
            result.methods["compiling.enums.EnumsImport.getConstant"],
            imports.single { it.symbol == "getConstant" }.importedSymbols["getConstant"]?.single(),
        )

        assertEquals(2, enum.entries.size)

        val valueField = enum.fields["value"]
        assertTrue { valueField?.modifiers?.contains("private") ?: false }

        val nameField = enum.fields["NAME"]
        assertTrue { nameField?.modifiers?.containsAll(listOf("public", "static")) ?: false }

        assertEquals(1, enum.constructors.size)
        val constructor = enum.constructors.first()
        assertNotNull(constructor.parameters["value"])
        assertNotNull(constructor.bodyOrNull<Assign>(0))

        val entryOne = enum.entries.singleOrNull { it.name.localName == "VALUE_ONE" }
        assertEquals(
            1,
            ((entryOne?.initializer as? Construction)?.arguments?.singleOrNull() as? Literal<*>)
                ?.value,
        )
        assertEquals(constructor, (entryOne?.initializer as? Construction)?.constructor)
        val entryTwo = enum.entries.singleOrNull { it.name.localName == "VALUE_TWO" }
        assertEquals(
            2,
            ((entryTwo?.initializer as? Construction)?.arguments?.singleOrNull() as? Literal<*>)
                ?.value,
        )
        assertEquals(constructor, (entryTwo?.initializer as? Construction)?.constructor)

        val mainMethod = enum.methods["main"]
        assertNotNull(mainMethod)
        assertNotNull(mainMethod.parameters["args"])
        assertNotNull(mainMethod.bodyOrNull<DeclarationStatement>(0))
        assertNotNull(mainMethod.bodyOrNull<DeclarationStatement>(1))
    }

    @Test
    fun testDecrementInConditionAccess() {
        val tempDir =
            Files.createTempDirectory("cpg-java-unary-access").toFile().apply { deleteOnExit() }
        val file = File(tempDir, "A.java")
        file.writeText("class A { void f(int t) { while (t-- > 0) {} } }")

        val tu =
            analyzeAndGetFirstTU(listOf(file), tempDir.toPath(), true) {
                it.registerLanguage<JavaLanguage>()
            }

        val method = tu.records["A"]?.methods["f"]
        assertNotNull(method)

        val whileStmt = method.whileLoops.firstOrNull()
        assertNotNull(whileStmt)

        val ref = whileStmt.condition?.refs["t"]
        assertNotNull(ref)
        assertEquals(AccessValues.READWRITE, ref.access)
    }
}
