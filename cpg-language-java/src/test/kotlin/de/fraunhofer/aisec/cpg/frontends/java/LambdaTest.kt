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
package de.fraunhofer.aisec.cpg.frontends.java

import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.graph.allChildren
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Construction
import de.fraunhofer.aisec.cpg.graph.expressions.Lambda
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.expressions.New
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Return
import de.fraunhofer.aisec.cpg.graph.get
import de.fraunhofer.aisec.cpg.graph.invoke
import de.fraunhofer.aisec.cpg.graph.types.UnknownType
import de.fraunhofer.aisec.cpg.graph.variables
import de.fraunhofer.aisec.cpg.test.analyzeAndGetFirstTU
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class JavaLambdaTest {
    @Test
    fun testFieldAccessInDiamondConstructorLambda(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Min.java"),
                """
                import java.util.TreeSet;

                class TempEdge {
                    double distance;
                }

                class Min {
                    void run() {
                        TreeSet<TempEdge> queue = new TreeSet<>((a, b) -> (int) (a.distance - b.distance));
                        System.out.println(queue.size());
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, true) {
                it.registerLanguage<JavaLanguage>()
            }

        val construction = assertIs<New>(tu.variables["queue"]?.initializer).initializer
        val lambda = assertIs<Lambda>(assertIs<Construction>(construction).arguments.single())
        val accesses = lambda.allChildren<MemberAccess>()
        assertEquals(
            setOf("a.distance", "b.distance"),
            accesses.map { assertNotNull(it.code) }.toSet(),
        )
        assertEquals(
            setOf("a", "b"),
            accesses.map { assertIs<Reference>(it.base).name.localName }.toSet(),
        )
        // JavaParser cannot infer the parameter types of this lambda
        accesses.forEach { assertIs<UnknownType>(it.type) }
    }

    @Test
    fun testArrayLengthInDiamondConstructorLambda(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Min.java"),
                """
                import java.util.TreeSet;

                class Min {
                    void run() {
                        TreeSet<int[]> queue = new TreeSet<>((a, b) -> a.length - b.length);
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, true) {
                it.registerLanguage<JavaLanguage>()
            }

        val construction = assertIs<New>(tu.variables["queue"]?.initializer).initializer
        val lambda = assertIs<Lambda>(assertIs<Construction>(construction).arguments.single())
        assertEquals(
            setOf("a.length", "b.length"),
            lambda.allChildren<MemberAccess>().map { assertNotNull(it.code) }.toSet(),
        )
    }

    @Test
    fun testArrayLengthOfLambdaParameter(@TempDir directory: Path) {
        val file =
            Files.writeString(
                directory.resolve("Min.java"),
                """
                import java.util.List;

                class Min {
                    void run(List<int[]> arrays) {
                        arrays.stream().map(a -> a.length);
                    }
                }
                """
                    .trimIndent(),
            )
        val tu =
            analyzeAndGetFirstTU(listOf(file.toFile()), directory, true) {
                it.registerLanguage<JavaLanguage>()
            }

        // JavaParser types the lambda parameter as `? super int[]`, so its bound is the array type
        val access = tu.allChildren<MemberAccess>().single { it.name.localName == "length" }
        assertEquals("int", access.type.name.toString())
    }

    @Test
    fun testLambda() {
        val config =
            TranslationConfiguration.builder()
                .sourceLocations(File("src/test/resources/Lambda.java"))
                .defaultPasses()
                .registerLanguage<JavaLanguage>()
                .build()
        val analyzer = TranslationManager.builder().config(config).build()
        val result = analyzer.analyze().get()

        assertNotNull(result)

        val foreachArg = result.calls["forEach"]?.arguments?.first()
        assertTrue(foreachArg is Lambda)
        assertNotNull(foreachArg.function)

        val replaceAllArg = result.calls["replaceAll"]?.arguments?.first()
        assertTrue(replaceAllArg is Lambda)
        assertNotNull(replaceAllArg.function)

        val mapArg = result.calls["map"]?.arguments?.first()
        assertTrue(mapArg is Lambda)
        assertNotNull(mapArg.function)

        val mapBody = mapArg.function?.body as? BinaryOperator
        assertNotNull(mapBody)
        val outerVar = result.variables["outerVar"]
        assertNotNull(outerVar)
        assertEquals(outerVar, (mapBody.lhs as? Reference)?.refersTo)

        val testfunctionArg =
            result.calls { it.name.localName == "testFunction" }[0].arguments.first()
        assertTrue(testfunctionArg is Reference)
        assertTrue((testfunctionArg.refersTo as? Variable)?.initializer is Lambda)

        val testfunctionBody = mapArg.function?.body as? BinaryOperator
        assertNotNull(testfunctionBody)
        assertEquals(outerVar, (testfunctionBody.lhs as? Reference)?.refersTo)

        val lambdaVar = result.variables["lambdaVar"]
        assertNotNull(lambdaVar)
        val constructExpr = (lambdaVar.initializer as? New)?.initializer as? Construction
        assertNotNull(constructExpr)
        val anonymousRecord = constructExpr.instantiates as? Record
        assertNotNull(anonymousRecord)
        assertTrue(anonymousRecord.isImplicit)
        assertEquals(1, anonymousRecord.superClasses.size)
        // TODO: We only get "BiFunction" here.
        // assertEquals("java.util.function.BiFunction",
        // anonymousRecord.superClasses.first().name.toString() )

        val applyMethod = anonymousRecord.methods["apply"]
        assertNotNull(applyMethod)
        val returnStatement = (applyMethod.body as? Block)?.statements?.firstOrNull() as? Return
        assertNotNull(returnStatement)
        assertEquals(
            outerVar,
            (((returnStatement.returnValue as? BinaryOperator)?.lhs as? BinaryOperator)?.lhs
                    as? Reference)
                ?.refersTo,
        )
    }
}
