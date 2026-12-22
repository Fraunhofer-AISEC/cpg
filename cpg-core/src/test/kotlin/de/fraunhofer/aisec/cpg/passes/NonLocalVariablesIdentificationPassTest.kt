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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Parameter
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.DeclarationStatement
import de.fraunhofer.aisec.cpg.graph.expressions.Lambda
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NonLocalVariablesIdentificationPassTest {
    @Test
    fun testCapturedVariablesAndParameters() {
        val capturedVariable = Variable()
        val capturedParameter = Parameter()
        val localParameter = Parameter()
        val variableCapture = Reference().apply { refersTo = capturedVariable }
        val parameterCapture = Reference().apply { refersTo = capturedParameter }
        val localUse = Reference().apply { refersTo = localParameter }
        val lambda =
            Lambda().apply {
                function =
                    Function().apply {
                        body =
                            Block().apply {
                                statements += listOf(variableCapture, parameterCapture)
                            }
                    }
            }
        val declaration = DeclarationStatement().apply { declarations += capturedVariable }
        val outer =
            Function().apply {
                parameters += listOf(capturedParameter, localParameter)
                body = Block().apply { statements += listOf(declaration, localUse, lambda) }
                nextEOG += capturedVariable
            }

        NonLocalVariablesIdentificationPass(TranslationContext()).accept(outer)

        assertTrue(capturedVariable.isNonLocal)
        assertTrue(capturedParameter.isNonLocal)
        assertFalse(localParameter.isNonLocal)
        assertTrue(isGlobal(variableCapture))
        assertTrue(isGlobal(capturedParameter))
        assertTrue(isGlobal(parameterCapture))
        assertFalse(isGlobal(localUse))
    }
}
