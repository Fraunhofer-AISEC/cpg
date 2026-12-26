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
import de.fraunhofer.aisec.cpg.passes.ControlDependenceGraphPass
import de.fraunhofer.aisec.cpg.passes.ProgramDependenceGraphPass
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.DependenceGraph
import de.fraunhofer.aisec.cpg.serialization.NodeInfo
import de.fraunhofer.aisec.cpg.serialization.NodeJSON
import de.fraunhofer.aisec.cpg.serialization.NodePaths
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import de.fraunhofer.aisec.cpg.serialization.StatementDependenceKind
import de.fraunhofer.aisec.cpg.serialization.StatementGraphJSON
import de.fraunhofer.aisec.cpg.serialization.StatementKind
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json

/**
 * Analyzes the workbench demo, a small C project that is also used to try the console by hand (see
 * its README), and checks what the analysis finds and what the endpoints of the agent page return
 * for it.
 */
class WorkbenchDemoIntegrationTest {
    private val demoDir = Path("src/integrationTest/resources/workbench-demo")
    private val projectScript = demoDir.resolve("project.codyze.kts")
    private val mainFile = demoDir.resolve("components/wifi_demo/main/main.c").toFile()

    /** The region of the first character of [text] in main.c, as if it was clicked. */
    private fun clickAt(text: String): Region =
        regionOf(mainFile, text).let {
            Region(it.startLine, it.startColumn, it.startLine, it.startColumn + 1)
        }

    @Test
    fun testWorkbenchDemo() = testApplication {
        val project = assertNotNull(AnalysisProject.fromScript(projectScript))
        val service = ConsoleService()
        val result = service.analyzeProject(project)
        // The project registers the passes for the dependence graphs
        assertTrue(ProgramDependenceGraphPass::class.qualifiedName in result.registeredPasses)
        assertTrue(ControlDependenceGraphPass::class.qualifiedName in result.registeredPasses)

        application { configureWebconsole(service) }
        val api =
            ConsoleApi(
                createClient {
                    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                }
            )

        val component = result.components.single()
        val main = component.translationUnits.first { it.name.endsWith("main.c") }
        suspend fun nodeAt(region: Region) = api.nodeAt(component.name, main.id, region)

        // The key figures of app_main: get_key is external, and so is the call through the function
        // pointer
        val functions = api.functions(component.name, main.id)
        val appMain = functions.first { it.function.name.endsWith("app_main") }
        assertTrue(appMain.externalCalls >= 2, "external calls: ${appMain.externalCalls}")

        // What affects the call of encrypt: the key (data) and the condition (control)
        val encrypt = nodeAt(clickAt("encrypt(key, buf, len)"))
        val backward = api.pdg(encrypt.node.id, SliceDirection.BACKWARD, hops = 2)
        val root = backward.nodes.first { it.node.id == backward.root }
        assertTrue("encrypt" in root.node.code, "root: ${root.node.code}")
        val getKey = backward.nodes.firstOrNull { "get_key" in it.node.code }
        assertNotNull(getKey, "nodes: ${backward.nodes.map { it.node.code }}")
        assertTrue(
            backward.edges.any {
                it.kind == StatementDependenceKind.DATA &&
                    it.from == getKey.node.id &&
                    it.label == "key"
            },
            "edges: ${backward.edges}",
        )
        val condition = backward.nodes.firstOrNull { "cfg.secure" in it.node.code }
        assertNotNull(condition, "nodes: ${backward.nodes.map { it.node.code }}")
        assertEquals(StatementKind.BRANCH, condition.kind)
        assertTrue(
            backward.edges.any {
                it.kind == StatementDependenceKind.CONTROL &&
                    it.from == condition.node.id &&
                    it.label == "true"
            },
            "edges: ${backward.edges}",
        )
        assertTrue(getKey.external, "get_key should be marked as external")
        // encrypt is analyzed, so it is not shown as a place where the slice leaves the function
        val stubs = backward.nodes.filter { it.kind == StatementKind.STUB }
        assertTrue(
            stubs.none { it.node.code.startsWith("void encrypt") || "int encrypt" in it.node.code },
            "stubs: ${stubs.map { it.node.code }}",
        )
        // Concepts belong to the statement they are attached to, and fields say nothing
        assertTrue(
            stubs.none {
                (!it.external && it.node.code.startsWith("get_key(")) || it.node.code == "secure"
            },
            "stubs: ${stubs.map { it.node.code }}",
        )
        // The initializer of a variable is part of its declaration, not a statement of its own
        val keyLine = regionOf(mainFile, "char *key = get_key(&cfg)").startLine
        val atKeyLine =
            backward.nodes.filter {
                it.kind != StatementKind.STUB &&
                    it.kind != StatementKind.OVERLAY &&
                    it.node.startLine == keyLine
            }
        assertEquals(1, atKeyLine.size, "statements at the key: ${atKeyLine.map { it.node.code }}")
        assertTrue(
            "char" in atKeyLine.single().node.code,
            "statement: ${atKeyLine.single().node.code}",
        )

        // What the key affects: the encryption, the plain copy and the log
        val forward = api.pdg(getKey.node.id, SliceDirection.FORWARD, hops = 3)
        val affected = forward.nodes.map { it.node.code }
        assertTrue(affected.any { "encrypt" in it }, "affected: $affected")
        assertTrue(affected.any { "copy_plain" in it }, "affected: $affected")
        assertTrue(affected.any { "report_key" in it }, "affected: $affected")

        // The counts of the context menu
        val counts = api.sliceCounts(encrypt.node.id, hops = 2)
        assertTrue(counts.backward > 0 && counts.forward >= 0, "counts: $counts")

        // Evidence that passes through the external call of get_key relies on code that is not
        // analysed. The whole call is selected, its name alone would be the callee
        val getKeyCall = nodeAt(regionOf(mainFile, "get_key(&cfg)"))
        assertEquals("Call", getKeyCall.node.type, "node: ${getKeyCall.node.code}")
        val issues = api.diagnostics(listOf(getKeyCall.node.id))
        assertTrue(
            issues.any { it.kind == DiagnosticKind.EXTERNAL_CODE },
            "issues: ${issues.map { "${it.kind} ${it.reason}" }}",
        )

        // A selection is resolved to the innermost node that contains all of it
        val callLine = regionOf(mainFile, "encrypt(key, buf, len)").startLine
        val selection = nodeAt(regionOf(mainFile, "encrypt", line = callLine))
        assertTrue("encrypt" in selection.node.code, "selection: ${selection.node.code}")
    }

    /** Paths of nodes become a graph of their statements, like a slice of the dependence graph. */
    @Test
    fun testPathsGraph() = testApplication {
        val project = assertNotNull(AnalysisProject.fromScript(projectScript))
        val service = ConsoleService()
        val result = service.analyzeProject(project)
        application { configureWebconsole(service) }
        val api =
            ConsoleApi(
                createClient {
                    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                }
            )
        val component = result.components.single()
        val main = component.translationUnits.first { it.name.endsWith("main.c") }
        suspend fun node(text: String) =
            api.nodeAt(component.name, main.id, regionOf(mainFile, text)).node
        val getKey = node("get_key(&cfg)")
        val encrypt = node("encrypt(key, buf, len)")
        fun info(node: NodeJSON) =
            NodeInfo(node.id.toString(), node.name, node.code, node.type, null, null, null)

        val graph =
            api.pathsGraph(
                NodePaths(
                    kind = "dataflow",
                    description = "where the key goes to",
                    start = info(getKey),
                    paths = listOf(listOf(info(getKey), info(encrypt))),
                    truncated = true,
                )
            )
        val statements = graph.nodes.filter { it.kind != StatementKind.OVERLAY }
        assertEquals(2, statements.size, "nodes: ${statements.map { it.node.code }}")
        assertTrue(graph.truncated, "the paths are not complete")
        val root = graph.nodes.single { it.node.id == graph.root }
        assertTrue("encrypt" in root.node.code, "root: ${root.node.code}")
        val edge = graph.edges.single { it.kind != StatementDependenceKind.OVERLAY }
        assertEquals(StatementDependenceKind.DATA, edge.kind)
        assertEquals(root.node.id, edge.to)

        // Unknown nodes are left out of their path, and only the end of a too long path is kept
        fun paths(vararg nodes: NodeInfo) =
            NodePaths("dataflow", "test", nodes.first(), listOf(nodes.toList()), truncated = false)
        val unknown = info(getKey).copy(nodeId = Uuid.random().toString())
        val malformed = info(getKey).copy(nodeId = "not-an-id")
        val partial = api.pathsGraph(paths(unknown, info(getKey), malformed, info(encrypt)))
        val kept = partial.nodes.filter { it.kind != StatementKind.OVERLAY }
        assertEquals(2, kept.size, "nodes: ${kept.map { it.node.code }}")
        assertFalse(partial.truncated)
        val long = List(500) { info(getKey) } + info(encrypt)
        val shortened = api.pathsGraph(paths(*long.toTypedArray()))
        assertTrue(shortened.truncated, "the path is longer than what is shown")
        assertTrue(shortened.nodes.any { it.node.id == shortened.root })

        // The data and the control dependences of the call of encrypt, each on their own
        val dfg = api.slice(encrypt.id, DependenceGraph.DFG, SliceDirection.BACKWARD, hops = 2)
        assertTrue(
            dfg.edges.isNotEmpty() &&
                dfg.edges.all {
                    it.kind == StatementDependenceKind.DATA ||
                        it.kind == StatementDependenceKind.OVERLAY
                }
        )
        assertTrue(
            dfg.nodes.any { "get_key" in it.node.code },
            "nodes: ${dfg.nodes.map { it.node.code }}",
        )
        val cdg = api.slice(encrypt.id, DependenceGraph.CDG, SliceDirection.BACKWARD, hops = 1)
        assertTrue(
            cdg.edges.isNotEmpty() &&
                cdg.edges.all {
                    it.kind == StatementDependenceKind.CONTROL ||
                        it.kind == StatementDependenceKind.OVERLAY
                }
        )
        assertTrue(
            cdg.nodes.any { "cfg.secure" in it.node.code },
            "nodes: ${cdg.nodes.map { it.node.code }}",
        )

        // Interprocedural (the default), the key reaches the code of encrypt in crypto.c and only
        // code that is not analysed is a stub; intraprocedural, it stays in app_main
        fun StatementGraphJSON.inCrypto() =
            nodes.filter { it.kind != StatementKind.STUB && it.node.fileName == "crypto.c" }
        val across = api.pdg(getKey.id, SliceDirection.FORWARD, hops = 3)
        assertTrue(across.inCrypto().isNotEmpty(), "nodes: ${across.nodes.map { it.node.code }}")
        val stubs = across.nodes.filter { it.kind == StatementKind.STUB }
        assertTrue(stubs.all { it.external }, "stubs: ${stubs.map { it.node.code }}")
        val local =
            api.slice(
                getKey.id,
                DependenceGraph.PDG,
                SliceDirection.FORWARD,
                hops = 3,
                scope = "intraprocedural",
            )
        assertTrue(local.inCrypto().isEmpty(), "nodes: ${local.nodes.map { it.node.code }}")
    }

    /**
     * Runs the project of the demo with its tagging: concepts are attached to the things (the
     * variable `key`, the function `encrypt`), operations to the calls that use them.
     */
    @Test
    fun testWorkbenchDemoTagging() {
        val project = AnalysisProject.fromScript(projectScript)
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
