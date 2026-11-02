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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.InferenceConfiguration
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.frontends.TestLanguageWithOverloading
import de.fraunhofer.aisec.cpg.frontends.singleTranslationUnit
import de.fraunhofer.aisec.cpg.frontends.testFrontend
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.expressions.Construction
import de.fraunhofer.aisec.cpg.graph.expressions.MemberCall
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.ReferenceTag
import de.fraunhofer.aisec.cpg.test.GraphExamples
import de.fraunhofer.aisec.cpg.test.assertInvokes
import de.fraunhofer.aisec.cpg.test.assertRefersTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SymbolResolverTest {
    @Test
    fun testCombinedVariableAndCallResolution() {
        val result = GraphExamples.getCombinedVariableAndCallTest()

        with(result) {
            val type = result.records["TestClass"]?.toType()
            assertNotNull(type)

            val method1 = result.methods["method1"]
            assertNotNull(method1)

            val method2 = result.methods["method2"]
            assertNotNull(method2)

            val constructor = result.methods["TestClass"]
            assertNotNull(constructor)

            val variable = method2.variables["variable"]
            assertEquals(type, variable?.type)

            val ref = method2.refs["variable"]
            assertEquals(type, ref?.type)

            val callmethod1 = method2.calls["method1"]
            assertIs<MemberCall>(callmethod1)
            assertRefersTo(callmethod1.base, method2.receiver)
            assertInvokes(callmethod1, method1)

            val callmethod2 = method2.calls["method2"]
            assertInvokes(callmethod2, method2)

            val construct = method1.calls { it is Construction }.firstOrNull()
            assertNotNull(construct)
            assertInvokes(construct, constructor)
        }
    }

    @Test
    fun testUniqueTags() {
        val result = GraphExamples.getConditional()

        val map = mutableMapOf<ReferenceTag, MutableList<Reference>>()

        val refs = result.refs
        refs.forEach {
            // Build a unique tag based on the scope of the reference is in (since this is usually
            // the start scope)
            val list = map.computeIfAbsent(it.referenceTag) { mutableListOf() }
            list += it

            // All elements in the list must have the same scope and name
            assertEquals(1, list.map { ref -> ref.scope }.toSet().size)
            assertEquals(1, list.map { ref -> ref.name }.toSet().size)
        }
    }

    @Test
    fun testOnlyCandidateIsTheTargetWithoutOverloading() {
        val result = callWithUnfittingArguments(overloading = false)

        // The name alone determines the function, so no other one is inferred
        val target = result.functions["target"]
        assertNotNull(target)
        assertInvokes(result.calls["target"], target)
        assertEquals(1, result.functions.count { it.name.localName == "target" })
    }

    @Test
    fun testUnfittingArgumentsInferAnOverloadWithOverloading() {
        val result = callWithUnfittingArguments(overloading = true)

        // The arguments choose the function, so they denote another, unknown one
        val invoked = result.calls["target"]?.invokes?.singleOrNull()
        assertNotNull(invoked)
        assertTrue(invoked.isInferred)
        assertEquals(2, result.functions.count { it.name.localName == "target" })
    }

    /** A call of `target(int)` with two arguments, i.e. with arguments that do not fit. */
    private fun callWithUnfittingArguments(overloading: Boolean): TranslationResult {
        val builder = TranslationConfiguration.builder().defaultPasses()
        if (overloading) {
            builder.registerLanguage<TestLanguageWithOverloading>()
        } else {
            builder.registerLanguage<TestLanguage>()
        }
        val config =
            builder
                .inferenceConfiguration(
                    InferenceConfiguration.builder().inferFunctions(true).build()
                )
                .build()

        return testFrontend(config).build {
            singleTranslationUnit("calls.test") { tu ->
                newFunction("target", holder = tu, enterScope = true) { func ->
                    newParameter("a", objectType("int"), holder = func)
                    func.body = newBlock(enterScope = true) {}
                }
                newFunction("main", holder = tu, enterScope = true) { func ->
                    func.body =
                        newBlock(enterScope = true) { block ->
                            block.statements +=
                                newCall(newReference("target")) {
                                    it.arguments += newLiteral("x", objectType("string"))
                                    it.arguments += newLiteral(1, objectType("int"))
                                }
                        }
                }
            }
        }
    }
}
