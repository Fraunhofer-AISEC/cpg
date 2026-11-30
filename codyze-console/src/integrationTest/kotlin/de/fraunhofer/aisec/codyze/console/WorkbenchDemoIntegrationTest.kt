/*
 * Copyright (c) 2025, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.codyze.console

import de.fraunhofer.aisec.codyze.AnalysisProject
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Cipher
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Encrypt
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.GetSecret
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Secret
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.functions
import de.fraunhofer.aisec.cpg.graph.get
import de.fraunhofer.aisec.cpg.serialization.GraphEdgeKind
import de.fraunhofer.aisec.cpg.serialization.GraphNodeKind
import de.fraunhofer.aisec.cpg.serialization.GraphSliceJSON
import de.fraunhofer.aisec.cpg.serialization.NodeInfo
import de.fraunhofer.aisec.cpg.serialization.NodePaths
import de.fraunhofer.aisec.cpg.serialization.SliceCountsJSON
import io.ktor.client.HttpClient
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import java.io.File
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/**
 * Analyzes the workbench demo, a small C project that is also used to try the console by hand (see
 * its README), and checks what the analysis finds and what the endpoints of the agent page return
 * for it.
 */
class WorkbenchDemoIntegrationTest {
    private val demoDir = "src/integrationTest/resources/workbench-demo/components/wifi_demo"
    private val mainLines = File("$demoDir/main/main.c").readLines()

    /** The 1-based line and column of the first occurrence of [text] in main.c. */
    private fun positionOf(text: String): Pair<Int, Int> {
        val index = mainLines.indexOfFirst { text in it }
        assertTrue(index >= 0, "main.c has no '$text'")
        return index + 1 to mainLines[index].indexOf(text) + 1
    }

    private suspend fun HttpClient.nodeAt(base: String, text: String): NodeDetailsJSON {
        val (line, column) = positionOf(text)
        val response = get("$base/node-at?line=$line&column=$column")
        assertEquals(HttpStatusCode.OK, response.status, "no node at '$text'")
        return response.body()
    }

    @Test
    fun testWorkbenchDemo() = testApplication {
        application { configureWebconsole(ConsoleService()) }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

        val response =
            client.post("/api/analyses") {
                contentType(ContentType.Application.Json)
                setBody(AnalyzeRequestJSON(sourceDir = demoDir, topLevel = demoDir))
            }
        assertEquals(HttpStatusCode.OK, response.status)
        val result = response.body<AnalysisResultJSON>()
        val component = result.components.single()
        val main = component.translationUnits.first { it.name.endsWith("main.c") }
        val base = "/api/components/${component.name}/translation-units/${main.id}"

        // The key figures of app_main: get_key is external, and so is the call through the function
        // pointer
        val functions = client.get("$base/functions").body<List<FunctionCallStatsJSON>>()
        val appMain = functions.first { it.function.name.endsWith("app_main") }
        assertTrue(appMain.externalCalls >= 2, "external calls: ${appMain.externalCalls}")

        // What affects the call of encrypt: the key (data) and the condition (control)
        val encrypt = client.nodeAt(base, "encrypt(key, buf, len)")
        val backward =
            client
                .get("/api/nodes/${encrypt.node.id}/pdg?direction=backward&hops=2")
                .body<GraphSliceJSON>()
        val root = backward.nodes.first { it.id == backward.root }
        assertTrue("encrypt" in root.code, "root: ${root.code}")
        val getKey = backward.nodes.firstOrNull { "get_key" in it.code }
        assertNotNull(getKey, "nodes: ${backward.nodes.map { it.code }}")
        assertTrue(
            backward.edges.any {
                it.kind == GraphEdgeKind.DATA && it.from == getKey.id && it.label == "key"
            },
            "edges: ${backward.edges}",
        )
        val condition = backward.nodes.firstOrNull { "cfg.secure" in it.code }
        assertNotNull(condition, "nodes: ${backward.nodes.map { it.code }}")
        assertEquals(GraphNodeKind.BRANCH, condition.kind)
        assertTrue(
            backward.edges.any {
                it.kind == GraphEdgeKind.CONTROL && it.from == condition.id && it.label == "true"
            },
            "edges: ${backward.edges}",
        )
        assertTrue(getKey.external, "get_key should be marked as external")
        // The initializer of a variable is part of its declaration, not a statement of its own
        val keyLine = positionOf("char *key = get_key(&cfg)").first
        val atKeyLine =
            backward.nodes.filter { it.kind != GraphNodeKind.STUB && it.startLine == keyLine }
        assertEquals(1, atKeyLine.size, "statements at the key: ${atKeyLine.map { it.code }}")
        assertTrue("char" in atKeyLine.single().code, "statement: ${atKeyLine.single().code}")

        // What the key affects: the encryption, the plain copy and the log
        val forward =
            client
                .get("/api/nodes/${getKey.id}/pdg?direction=forward&hops=3")
                .body<GraphSliceJSON>()
        val affected = forward.nodes.map { it.code }
        assertTrue(affected.any { "encrypt" in it }, "affected: $affected")
        assertTrue(affected.any { "copy_plain" in it }, "affected: $affected")
        assertTrue(affected.any { "report_key" in it }, "affected: $affected")

        // The counts of the context menu
        val counts =
            client.get("/api/nodes/${encrypt.node.id}/slice-counts?hops=2").body<SliceCountsJSON>()
        assertTrue(counts.backward > 0 && counts.forward >= 0, "counts: $counts")

        // Evidence that passes through the external call of get_key relies on code that is not
        // analysed. The call is the node at its opening parenthesis, its name is the callee
        val (callLine, callColumn) = positionOf("get_key(&cfg)")
        val getKeyCall =
            client
                .get("$base/node-at?line=$callLine&column=${callColumn + "get_key".length}")
                .body<NodeDetailsJSON>()
        assertEquals("Call", getKeyCall.node.type, "node: ${getKeyCall.node.code}")
        val issues =
            client
                .post("/api/diagnostics") {
                    contentType(ContentType.Application.Json)
                    setBody(listOf(getKeyCall.node.id.toString()))
                }
                .body<List<EvidenceDiagnosticJSON>>()
        assertTrue(
            issues.any { it.kind == DiagnosticKind.EXTERNAL_CODE },
            "issues: ${issues.map { "${it.kind} ${it.reason}" }}",
        )

        // A selection is resolved to the innermost node that contains all of it
        val (line, column) = positionOf("encrypt(key, buf, len)")
        val selection =
            client
                .get(
                    "$base/node-at?line=$line&column=$column&endLine=$line&endColumn=${column + 7}"
                )
                .body<NodeDetailsJSON>()
        assertTrue("encrypt" in selection.node.code, "selection: ${selection.node.code}")
    }

    /** Paths of nodes become a graph of their statements, like a slice of the dependence graph. */
    @Test
    fun testPathsGraph() = testApplication {
        application { configureWebconsole(ConsoleService()) }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val result =
            client
                .post("/api/analyses") {
                    contentType(ContentType.Application.Json)
                    setBody(AnalyzeRequestJSON(sourceDir = demoDir, topLevel = demoDir))
                }
                .body<AnalysisResultJSON>()
        val component = result.components.single()
        val main = component.translationUnits.first { it.name.endsWith("main.c") }
        val base = "/api/components/${component.name}/translation-units/${main.id}"

        val getKey = client.nodeAt(base, "get_key(&cfg)")
        val encrypt = client.nodeAt(base, "encrypt(key, buf, len)")
        val graph =
            client
                .post("/api/graphs/paths") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        NodePaths(
                            kind = "dataflow",
                            description = "where the key goes to",
                            start =
                                NodeInfo(
                                    getKey.node.id.toString(),
                                    "get_key",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                ),
                            paths =
                                listOf(
                                    listOf(getKey.node, encrypt.node).map {
                                        NodeInfo(
                                            it.id.toString(),
                                            it.name,
                                            it.code,
                                            it.type,
                                            null,
                                            null,
                                            null,
                                        )
                                    }
                                ),
                            truncated = false,
                        )
                    )
                }
                .body<GraphSliceJSON>()
        assertEquals(2, graph.nodes.size, "nodes: ${graph.nodes.map { it.code }}")
        val root = graph.nodes.single { it.id == graph.root }
        assertTrue("encrypt" in root.code, "root: ${root.code}")
        val edge = graph.edges.single()
        assertEquals(GraphEdgeKind.DATA, edge.kind)
        assertEquals(root.id, edge.to)

        // The data and the control dependences of the call of encrypt, each on their own
        val dfg =
            client
                .get("/api/nodes/${encrypt.node.id}/dfg?direction=backward&hops=2")
                .body<GraphSliceJSON>()
        assertTrue(dfg.edges.isNotEmpty() && dfg.edges.all { it.kind == GraphEdgeKind.DATA })
        assertTrue(dfg.nodes.any { "get_key" in it.code }, "nodes: ${dfg.nodes.map { it.code }}")
        val cdg =
            client
                .get("/api/nodes/${encrypt.node.id}/cdg?direction=backward&hops=1")
                .body<GraphSliceJSON>()
        assertTrue(cdg.edges.isNotEmpty() && cdg.edges.all { it.kind == GraphEdgeKind.CONTROL })
        assertTrue(cdg.nodes.any { "cfg.secure" in it.code }, "nodes: ${cdg.nodes.map { it.code }}")

        // Interprocedural (the default), the key reaches the code of encrypt in crypto.c and only
        // code that is not analysed is a stub; intraprocedural, it stays in app_main
        fun GraphSliceJSON.inCrypto() =
            nodes.filter { it.kind != GraphNodeKind.STUB && it.node.fileName == "crypto.c" }
        val across =
            client
                .get("/api/nodes/${getKey.node.id}/pdg?direction=forward&hops=3")
                .body<GraphSliceJSON>()
        assertTrue(across.inCrypto().isNotEmpty(), "nodes: ${across.nodes.map { it.code }}")
        assertTrue(
            across.nodes.filter { it.kind == GraphNodeKind.STUB }.all { it.external },
            "stubs: ${across.nodes.filter { it.kind == GraphNodeKind.STUB }.map { it.code }}",
        )
        val local =
            client
                .get(
                    "/api/nodes/${getKey.node.id}/pdg?direction=forward&hops=3&scope=intraprocedural"
                )
                .body<GraphSliceJSON>()
        assertTrue(local.inCrypto().isEmpty(), "nodes: ${local.nodes.map { it.code }}")
    }

    /**
     * Runs the project of the demo with its tagging: concepts are attached to the things (the
     * variable `key`, the function `encrypt`), operations to the calls that use them.
     */
    @Test
    fun testWorkbenchDemoTagging() {
        val project =
            AnalysisProject.fromScript(
                Path("src/integrationTest/resources/workbench-demo/project.codyze.kts")
            )
        val result = assertNotNull(project).analyze().translationResult

        // The variable the key from get_key is stored in
        val getKey = assertNotNull(result.calls["get_key"])
        val key = assertIs<Variable>(getKey.astParent)
        val secret = assertNotNull(key.overlays.filterIsInstance<Secret>().singleOrNull())
        val getSecret = assertNotNull(getKey.overlays.filterIsInstance<GetSecret>().singleOrNull())
        assertEquals(secret, getSecret.concept)
        assertTrue(getKey.overlays.none { it is Secret }, "the call is not the secret")

        // The definition in crypto.c, not the declaration in crypto.h
        val encryptFunction =
            result.functions.first { it.name.localName == "encrypt" && it.body != null }
        val cipher =
            assertNotNull(encryptFunction.overlays.filterIsInstance<Cipher>().singleOrNull())
        val encryptCall = assertNotNull(result.calls["encrypt"])
        val encrypt = assertNotNull(encryptCall.overlays.filterIsInstance<Encrypt>().singleOrNull())
        assertEquals(cipher, encrypt.concept)
        assertEquals(secret, encrypt.key)
        assertTrue(encryptCall.overlays.none { it is Cipher }, "the call is not the cipher")
    }
}
