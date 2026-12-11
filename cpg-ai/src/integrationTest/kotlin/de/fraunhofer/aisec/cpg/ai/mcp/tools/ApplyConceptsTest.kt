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
package de.fraunhofer.aisec.cpg.ai.mcp.tools

import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.addApplyConceptsTool
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.addListConceptsAndOperationsTool
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.runCpgAnalyze
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgAnalyzePayload
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.analysisSessions
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.getSession
import de.fraunhofer.aisec.cpg.ai.mcp.utils.withClient
import de.fraunhofer.aisec.cpg.graph.Forward
import de.fraunhofer.aisec.cpg.graph.GraphToFollow
import de.fraunhofer.aisec.cpg.graph.Interprocedural
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.conceptNodes
import de.fraunhofer.aisec.cpg.graph.concepts.ontology.LogWrite
import de.fraunhofer.aisec.cpg.graph.concepts.ontology.Secret
import de.fraunhofer.aisec.cpg.graph.followDFGEdgesUntilHit
import de.fraunhofer.aisec.cpg.graph.literals
import de.fraunhofer.aisec.cpg.graph.variables
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach

class ApplyConceptsTest {
    @BeforeEach
    fun setAnalysisResult() {
        // The sessions are global, so drop the ones previous tests left behind
        analysisSessions.clear()
        val payload =
            CpgAnalyzePayload(
                content =
                    "class Foo:\n    secretKey = '0000'\ndef hello():\n    print('Hello World')",
                extension = "py",
            )
        val analysisResult = runCpgAnalyze(payload, runPasses = true, cleanup = true)
        assertNotNull(getSession(), "Result should be set after tool execution")
        assertEquals(2, analysisResult.functions)
        assertEquals(1, analysisResult.callExpressions)
    }

    @Test
    fun applyConceptAndListAgain() =
        withClient(
            registerTools = {
                addListConceptsAndOperationsTool()
                addApplyConceptsTool()
            }
        ) { client ->
            val secretInitializer =
                getSession()?.translationResult?.literals?.singleOrNull { it.value == "0000" }
            assertNotNull(secretInitializer)

            val applyResult =
                client.callTool(
                    name = "cpg_apply_concepts",
                    arguments =
                        mapOf(
                            "assignments" to
                                listOf(
                                    mapOf(
                                        "nodeId" to secretInitializer.id.toString(),
                                        "overlay" to
                                            "de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Secret",
                                        "overlayType" to "Concept",
                                    )
                                )
                        ),
                )
            assertNotNull(applyResult)
            assertTrue(applyResult.content.isNotEmpty(), "We did apply a concept")
            assertTrue(
                "Applied 1 concept(s):" in
                    (applyResult.content.singleOrNull() as? TextContent)?.text.orEmpty()
            )

            val listResult =
                client.callTool(name = "cpg_list_concepts_and_operations", arguments = emptyMap())
            assertNotNull(listResult)
            assertTrue(
                listResult.content.isNotEmpty(),
                "We did apply a concept, so it should not be empty",
            )
        }

    @Test
    fun appliedSecretFlowsToAppliedLogWrite() {
        analysisSessions.clear()
        runCpgAnalyze(
            CpgAnalyzePayload(
                content = "def leak():\n    api_key = 'super-secret'\n    print(api_key)\n",
                extension = "py",
            ),
            runPasses = true,
            cleanup = true,
        )
        withClient(registerTools = { addApplyConceptsTool() }) { client ->
            val result = assertNotNull(getSession()?.translationResult)
            val apiKey =
                assertNotNull(result.variables.singleOrNull { it.name.localName == "api_key" })
            val printCall =
                assertNotNull(result.calls.singleOrNull { it.name.localName == "print" })
            val argIds = printCall.arguments.joinToString(",") { it.id.toString() }

            val applyResult =
                client.callTool(
                    name = "cpg_apply_concepts",
                    arguments =
                        mapOf(
                            "assignments" to
                                listOf(
                                    mapOf(
                                        "nodeId" to apiKey.id.toString(),
                                        "overlay" to
                                            "de.fraunhofer.aisec.cpg.graph.concepts.ontology.Secret",
                                        "overlayType" to "concept",
                                    ),
                                    mapOf(
                                        "nodeId" to printCall.id.toString(),
                                        "overlay" to
                                            "de.fraunhofer.aisec.cpg.graph.concepts.ontology.Logging",
                                        "overlayType" to "concept",
                                    ),
                                    mapOf(
                                        "nodeId" to printCall.id.toString(),
                                        "overlay" to
                                            "de.fraunhofer.aisec.cpg.graph.concepts.ontology.LogWrite",
                                        "overlayType" to "operation",
                                        "conceptNodeId" to printCall.id.toString(),
                                        "arguments" to
                                            listOf(
                                                mapOf("key" to "logArguments", "value" to argIds)
                                            ),
                                    ),
                                )
                        ),
                )
            val applyText = (applyResult.content.singleOrNull() as? TextContent)?.text.orEmpty()
            assertTrue("Failed" !in applyText, "Unexpected failure applying overlays:\n$applyText")

            val secret =
                assertNotNull(result.conceptNodes.filterIsInstance<Secret>().singleOrNull())
            val paths =
                secret.followDFGEdgesUntilHit(
                    direction = Forward(GraphToFollow.DFG),
                    scope = Interprocedural(),
                ) {
                    it is LogWrite
                }
            assertTrue(
                paths.fulfilled.isNotEmpty(),
                "Applied Secret should have a forward dataflow path to applied LogWrite. " +
                    "applyText=$applyText, secret.nextDFG=${secret.nextDFG}, apiKey.nextDFG=${apiKey.nextDFG}",
            )
        }
    }
}
