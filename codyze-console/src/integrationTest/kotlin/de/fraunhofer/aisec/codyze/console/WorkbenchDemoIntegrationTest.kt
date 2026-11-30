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
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.functions
import de.fraunhofer.aisec.cpg.graph.get
import de.fraunhofer.aisec.cpg.serialization.GraphNodeKind
import de.fraunhofer.aisec.cpg.serialization.GraphSliceJSON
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
            client.post("/api/analyze") {
                contentType(ContentType.Application.Json)
                setBody(AnalyzeRequestJSON(sourceDir = demoDir, topLevel = demoDir))
            }
        assertEquals(HttpStatusCode.OK, response.status)
        val result = response.body<AnalysisResultJSON>()
        val component = result.components.single()
        val main = component.translationUnits.first { it.name.endsWith("main.c") }
        val base = "/api/component/${component.name}/translation-unit/${main.id}"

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
        val root = backward.nodes.first { it.node.id == backward.root }
        assertTrue("encrypt" in root.node.code, "root: ${root.node.code}")
        val getKey = backward.nodes.firstOrNull { "get_key" in it.node.code }
        assertNotNull(getKey, "nodes: ${backward.nodes.map { it.node.code }}")
        assertTrue(
            backward.edges.any {
                it.kind == DependenceType.DATA && it.from == getKey.node.id && it.label == "key"
            },
            "edges: ${backward.edges}",
        )
        val condition = backward.nodes.firstOrNull { "cfg.secure" in it.node.code }
        assertNotNull(condition, "nodes: ${backward.nodes.map { it.node.code }}")
        assertEquals(GraphNodeKind.BRANCH, condition.kind)
        assertTrue(
            backward.edges.any {
                it.kind == DependenceType.CONTROL &&
                    it.from == condition.node.id &&
                    it.label == "true"
            },
            "edges: ${backward.edges}",
        )
        assertTrue(getKey.external, "get_key should be marked as external")
        // The initializer of a variable is part of its declaration, not a statement of its own
        val keyLine = positionOf("char *key = get_key(&cfg)").first
        val atKeyLine =
            backward.nodes.filter { it.kind != GraphNodeKind.STUB && it.node.startLine == keyLine }
        assertEquals(1, atKeyLine.size, "statements at the key: ${atKeyLine.map { it.node.code }}")
        assertTrue(
            "char" in atKeyLine.single().node.code,
            "statement: ${atKeyLine.single().node.code}",
        )

        // What the key affects: the encryption, the plain copy and the log
        val forward =
            client
                .get("/api/nodes/${getKey.node.id}/pdg?direction=forward&hops=3")
                .body<GraphSliceJSON>()
        val affected = forward.nodes.map { it.node.code }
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
