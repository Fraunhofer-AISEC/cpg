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
import de.fraunhofer.aisec.codyze.AnalysisResult
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.ai.ChatService
import de.fraunhofer.aisec.cpg.ai.clients.LlmProviderConfig
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.arch.Agnostic
import de.fraunhofer.aisec.cpg.graph.concepts.file.File
import de.fraunhofer.aisec.cpg.graph.concepts.flows.Main
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.passes.ProgramDependenceGraphPass
import de.fraunhofer.aisec.cpg.serialization.NodeJSON
import de.fraunhofer.aisec.cpg.serialization.SliceCountsJSON
import de.fraunhofer.aisec.cpg.serialization.StatementGraphJSON
import io.github.detekt.sarif4k.*
import io.ktor.client.HttpClient
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import kotlin.test.*

/** A mock configuration for the translation manager. */
val mockConfig =
    TranslationConfiguration.builder().sourceLocations(java.io.File("some/path")).build()

/** A mock translation unit. */
val mockTu =
    TranslationUnit().apply {
        name = Name("tu1")
        code = "int main() { open(); }"
        var func =
            Function().apply {
                name = Name("main")
                Main(this, os = Agnostic(this))
                body =
                    Block().apply {
                        statements +=
                            Call().apply { callee = Reference().apply { name = Name("open") } }
                    }
            }
        declarations += func
        statements +=
            Call().apply {
                name = Name("main")
                prevDFG += func
            }
    }

/** A [ConsoleService] with a mock analysis result containing the given [units]. */
fun mockServiceFor(vararg units: TranslationUnit) =
    ConsoleService.fromAnalysisResult(
        AnalysisResult(
            translationResult =
                TranslationResult(
                        translationManager =
                            TranslationManager.builder().config(mockConfig).build(),
                        finalCtx = TranslationContext(config = mockConfig),
                    )
                    .apply {
                        components +=
                            Component().apply {
                                name = Name("mock")
                                translationUnits += units
                            }
                    },
            project = AnalysisProject(name = "mock", projectDir = null, config = mockConfig),
            sarif =
                SarifSchema210(
                    version = Version.The210,
                    runs =
                        listOf(
                            Run(
                                tool = Tool(driver = ToolComponent(name = "mock")),
                                results =
                                    listOf(
                                        Result(
                                            ruleID = "mock",
                                            message = Message(text = "mock"),
                                            locations =
                                                listOf(
                                                    Location(
                                                        physicalLocation =
                                                            PhysicalLocation(
                                                                artifactLocation =
                                                                    ArtifactLocation(
                                                                        uri = "file:/mock.cpp"
                                                                    ),
                                                                region =
                                                                    Region(
                                                                        startLine = 1,
                                                                        startColumn = 1,
                                                                        endLine = 2,
                                                                        endColumn = 2,
                                                                    ),
                                                            )
                                                    )
                                                ),
                                        )
                                    ),
                            )
                        ),
                ),
        )
    )

/**
 * A mock version of the [ConsoleService] that returns a mock analysis result containing of a few
 * nodes.
 */
val mockService = mockServiceFor(mockTu)

/** A mock version of the [ConsoleService] that returns an empty analysis result. */
val emptyService = ConsoleService()

class ApplicationTest {

    @Test
    fun testRoot() = testApplication {
        application { configureWebconsole() }
        val response = client.get("/")
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "<title>Codyze Console</title>")
    }

    @Test
    fun testGetResult() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/result")
        assertEquals(HttpStatusCode.OK, response.status)

        val result = response.body<AnalysisResultJSON>()
        assertEquals(1, result.components.size)

        val component = result.components.firstOrNull()
        assertNotNull(component)
        assertEquals("mock", component.name)
        // The code is only included when requesting a single translation unit
        assertNull(component.translationUnits.single().code)

        val findings = result.findings
        assertEquals(1, findings.size)
        // The mock configuration does not register the passes of the dependence graphs
        assertTrue(ProgramDependenceGraphPass::class.qualifiedName !in result.registeredPasses)
    }

    @Test
    fun testChatSessionCanBeDeleted() = testApplication {
        val httpClient = HttpClient()
        val chatService =
            ChatService(httpClient, LlmProviderConfig(httpClient, emptyList()), "http://localhost")
        application { configureWebconsole(mockService, chatService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        val sessionId = client.post("/api/chat/sessions").body<Map<String, String>>()["sessionId"]
        assertNotNull(sessionId)

        // A question without messages is rejected before it reaches a model
        assertEquals(
            HttpStatusCode.BadRequest,
            client.post("/api/chat/sessions/$sessionId/messages").status,
        )

        val response = client.delete("/api/chat/sessions/$sessionId")
        assertEquals(HttpStatusCode.NoContent, response.status)
        chatService.close()
    }

    @Test
    fun testUnknownEndpoint() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        // An unknown path below /api is an error of the API, not the page of the frontend
        val response = client.get("/api/does-not-exist")
        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
        assertNotNull(response.body<Map<String, String>>()["error"])
    }

    @Test
    fun testChatWithoutConfiguration() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/chat/providers").status)
        assertEquals(
            HttpStatusCode.ServiceUnavailable,
            client.post("/api/chat/sessions/s1/messages").status,
        )
    }

    @Test
    fun testGetResultNotFound() = testApplication {
        application { configureWebconsole(emptyService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/result")
        assertEquals(
            HttpStatusCode.NotFound,
            response.status,
            "Expected 404 Not Found because no result is available",
        )
    }

    @Test
    fun testReAnalyzeFailed() = testApplication {
        application { configureWebconsole(emptyService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.post("/api/analyses/rerun")
        assertEquals(
            HttpStatusCode.BadRequest,
            response.status,
            "Expected 400 Bad Request because to previous analysis is there",
        )
    }

    @Test
    fun testGetComponent() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/components/mock")
        assertEquals(HttpStatusCode.OK, response.status)

        val component = response.body<ComponentJSON>()
        assertNotNull(component)
        assertEquals("mock", component.name)
    }

    @Test
    fun testGetComponentNotFound() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/components/unknown")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun testGetTranslationUnit() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/components/mock/translation-units/${mockTu.id}")
        assertEquals(HttpStatusCode.OK, response.status)

        val translationUnit = response.body<TranslationUnitJSON>()
        assertEquals("tu1", translationUnit.name)
        assertEquals(mockTu.code, translationUnit.code)
    }

    @Test
    fun testGetTranslationUnitNotFound() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response =
            client.get(
                "/api/components/mock/translation-units/00000000-0000-0000-0000-000000000002"
            )
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun testGetAstNodes() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response = client.get("/api/components/mock/translation-units/${mockTu.id}/ast-nodes")
        assertEquals(HttpStatusCode.OK, response.status)

        val nodes = response.body<List<NodeJSON>>()
        assertEquals(2, nodes.size)
    }

    @Test
    fun testGetOverlayNodes() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response =
            client.get("/api/components/mock/translation-units/${mockTu.id}/overlay-nodes")
        assertEquals(HttpStatusCode.OK, response.status)

        val nodes = response.body<List<NodeJSON>>()
        assertEquals(2, nodes.size)
    }

    @Test
    fun testGetTranslationUnitOverview() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val unit = "/api/components/mock/translation-units/${mockTu.id}"

        // Only the status codes, as the mock nodes have no locations. The contents are tested in
        // CodeOverviewTest
        for (path in listOf("ast-nodes", "overlay-nodes", "functions", "calls", "overlays")) {
            assertEquals(HttpStatusCode.OK, client.get("$unit/$path").status, path)
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("/api/components/mock/translation-units/unknown/$path").status,
                path,
            )
        }

        assertEquals(HttpStatusCode.OK, client.get("/api/components/mock/overlays").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/components/unknown/overlays").status)
    }

    @Test
    fun testNodeDetailsOfOverlayAddedLater() {
        val call = Call().apply { name = Name("open") }
        val service = mockServiceFor(TranslationUnit().apply { statements += call })
        // The first request builds the node index
        assertNotNull(service.getNodeDetails(call.id.toString()))

        // Like the MCP tools that apply the concepts of the agent, attach a concept directly
        val file = File(underlyingNode = call, fileName = "data.txt")
        val details = assertNotNull(service.getNodeDetails(file.id.toString()))
        assertEquals(file.id, details.node.id)
        assertEquals(
            file.id,
            service.getNodeDetails(call.id.toString())?.overlays?.single()?.overlay?.id,
        )
    }

    @Test
    fun testGetNodeDetails() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        val open = assertNotNull(mockTu.calls["open"])
        val response = client.get("/api/nodes/${open.id}")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(open.id, response.body<NodeDetailsJSON>().node.id)

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/nodes/00000000-0000-0000-0000-000000000000").status,
        )
        assertEquals(HttpStatusCode.NotFound, client.get("/api/nodes/not-a-uuid").status)
    }

    @Test
    fun testGetNodeAt() = testApplication {
        val uri = java.net.URI("file:/node-at.c")
        val call =
            Call().apply {
                name = Name("open")
                location =
                    de.fraunhofer.aisec.cpg.sarif.PhysicalLocation(
                        uri,
                        de.fraunhofer.aisec.cpg.sarif.Region(1, 1, 1, 7),
                    )
            }
        val tu = TranslationUnit().apply { statements += call }
        // Created before the URL, as adding the unit to a component changes its ID (which is
        // derived from its AST parent)
        val service = mockServiceFor(tu)
        application { configureWebconsole(service) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val unit = "/api/components/mock/translation-units/${tu.id}"

        val response = client.get("$unit/node-at?line=1&column=3")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(call.id, response.body<NodeDetailsJSON>().node.id)

        // The range has to be contained in the node: its end column is exclusive
        val range = client.get("$unit/node-at?line=1&column=1&endLine=1&endColumn=7")
        assertEquals(HttpStatusCode.OK, range.status)
        assertEquals(call.id, range.body<NodeDetailsJSON>().node.id)
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("$unit/node-at?line=1&column=1&endLine=1&endColumn=8").status,
        )

        assertEquals(HttpStatusCode.NotFound, client.get("$unit/node-at?line=5&column=1").status)
        assertEquals(
            HttpStatusCode.NotFound,
            client
                .get("/api/components/mock/translation-units/unknown/node-at?line=1&column=3")
                .status,
        )
        assertEquals(HttpStatusCode.BadRequest, client.get("$unit/node-at?line=1").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("$unit/node-at?line=1&column=x").status)
    }

    @Test
    fun testGetNodes() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        // A node nested in a function body, which is not part of the ast-nodes of its unit
        val open = assertNotNull(mockTu.calls["open"])
        val unknownId = "00000000-0000-0000-0000-000000000000"
        val response =
            client.post("/api/nodes/batch") {
                contentType(ContentType.Application.Json)
                setBody(listOf(open.id.toString(), unknownId))
            }
        assertEquals(HttpStatusCode.OK, response.status)

        val node = response.body<List<NodeJSON>>().singleOrNull()
        assertNotNull(node)
        assertEquals(open.id, node.id)
        assertEquals(mockTu.id, node.translationUnitId)
    }

    @Test
    fun testGetDiagnostics() = testApplication {
        // A call without a target, which the analysis cannot follow
        val call =
            Call().apply {
                name = Name("unknown")
                location =
                    de.fraunhofer.aisec.cpg.sarif.PhysicalLocation(
                        java.net.URI("file:/diagnostics.c"),
                        de.fraunhofer.aisec.cpg.sarif.Region(1, 1, 1, 10),
                    )
            }
        val tu = TranslationUnit().apply { statements += call }
        val service = mockServiceFor(tu)
        application { configureWebconsole(service) }
        val client = createClient { install(ContentNegotiation) { json() } }

        val unknownId = "00000000-0000-0000-0000-000000000000"
        val response =
            client.post("/api/diagnostics") {
                contentType(ContentType.Application.Json)
                setBody(listOf(call.id.toString(), unknownId))
            }
        assertEquals(HttpStatusCode.OK, response.status)

        val diagnostic = response.body<List<EvidenceDiagnosticJSON>>().single()
        assertEquals(DiagnosticKind.UNRESOLVED_CALL, diagnostic.kind)
        assertEquals(call.id, diagnostic.location.id)
        assertEquals(listOf(call.id.toString()), diagnostic.evidence)

        assertEquals(
            emptyList(),
            client
                .post("/api/diagnostics") {
                    contentType(ContentType.Application.Json)
                    setBody(emptyList<String>())
                }
                .body<List<EvidenceDiagnosticJSON>>(),
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            client
                .post("/api/diagnostics") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"not": "a list"}""")
                }
                .status,
        )
    }

    @Test
    fun testGetNodesEmpty() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response =
            client.post("/api/nodes/batch") {
                contentType(ContentType.Application.Json)
                setBody(emptyList<String>())
            }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(emptyList(), response.body<List<NodeJSON>>())
    }

    @Test
    fun testGetNodesInvalidRequest() = testApplication {
        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response =
            client.post("/api/nodes/batch") {
                contentType(ContentType.Application.Json)
                setBody("""{"not": "a list"}""")
            }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun testGetNodesWithoutAnalysisResult() {
        assertEquals(emptyList(), ConsoleService().getNodes(listOf(mockTu.id.toString())))
    }

    @Test
    fun testGetTranslationUnitUnknownComponent() {
        assertNull(mockService.getTranslationUnit("unknown", mockTu.id.toString()))
    }

    @Test
    fun testGetTranslationUnitWithoutCode() {
        val tu = TranslationUnit().apply { name = Name("no-code") }
        val service =
            ConsoleService.fromAnalysisResult(
                AnalysisResult(
                    translationResult =
                        TranslationResult(
                                translationManager =
                                    TranslationManager.builder().config(mockConfig).build(),
                                finalCtx = TranslationContext(config = mockConfig),
                            )
                            .apply {
                                components +=
                                    Component().apply {
                                        name = Name("mock")
                                        translationUnits += tu
                                    }
                            },
                    project = AnalysisProject(name = "mock", projectDir = null, config = mockConfig),
                )
            )

        val translationUnit = assertNotNull(service.getTranslationUnit("mock", tu.id.toString()))
        assertEquals("", translationUnit.code)
    }

    @Test
    fun testAddConcept() = testApplication {
        val open = assertNotNull(mockTu.calls["open"])

        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        var response =
            client.post("/api/concepts") {
                contentType(ContentType.Application.Json)
                setBody(
                    ConceptRequestJSON(
                        nodeId = open.id,
                        conceptName = File::class.java.name,
                        addDFGToConcept = false,
                        addDFGFromConcept = false,
                        constructorArgs =
                            listOf(
                                ConstructorArguments(
                                    argumentName = "fileName",
                                    argumentValue = "path/to/file",
                                )
                            ),
                    )
                )
            }
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(open.conceptNodes.any { it is File })

        response = client.get("/api/concepts/export")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(
            ContentType.parse("application/yaml"),
            response.contentType()?.withoutParameters(),
        )

        val yaml = response.bodyAsText()
        assertTrue(File::class.java.name in yaml, yaml)
    }

    @Test
    fun testAddConceptWrongConstructorKey() = testApplication {
        val open = assertNotNull(mockTu.calls["open"])

        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }
        val response =
            client.post("/api/concepts") {
                contentType(ContentType.Application.Json)
                setBody(
                    ConceptRequestJSON(
                        nodeId = open.id,
                        conceptName = File::class.java.name,
                        addDFGToConcept = false,
                        addDFGFromConcept = false,
                        constructorArgs =
                            listOf(
                                ConstructorArguments(
                                    argumentName = "path",
                                    argumentValue = "path/to/file",
                                )
                            ),
                    )
                )
            }
        assertEquals(HttpStatusCode.InternalServerError, response.status)
        val body = response.bodyAsText()
        assertEquals(
            "{\n" +
                "    \"error\": \"There is no argument with name \\\"path\\\" which is specified to generate the concept File\"\n" +
                "}",
            body,
        )
    }

    @Test
    fun testSliceEndpointsValidationAndClamping() = testApplication {
        val open = assertNotNull(mockTu.calls["open"])

        application { configureWebconsole(mockService) }
        val client = createClient { install(ContentNegotiation) { json() } }

        // Invalid direction -> 400
        val sideways = client.get("/api/nodes/${open.id}/pdg?direction=sideways")
        assertEquals(HttpStatusCode.BadRequest, sideways.status)
        assertContains(sideways.bodyAsText(), "backward or forward")

        // Unknown node ID -> 404 for both /pdg and /slice-counts
        val missingId = "00000000-0000-0000-0000-000000000000"
        assertEquals(HttpStatusCode.NotFound, client.get("/api/nodes/$missingId/pdg").status)
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/nodes/$missingId/slice-counts").status,
        )

        // Hops are clamped to 1..3
        val lowHops = client.get("/api/nodes/${open.id}/pdg?direction=backward&hops=0")
        assertEquals(HttpStatusCode.OK, lowHops.status)
        assertEquals(1, lowHops.body<StatementGraphJSON>().hops)

        val highHops = client.get("/api/nodes/${open.id}/pdg?direction=forward&hops=99")
        assertEquals(HttpStatusCode.OK, highHops.status)
        assertEquals(3, highHops.body<StatementGraphJSON>().hops)

        // An unknown scope is rejected with the reason
        val badScope = client.get("/api/nodes/${open.id}/pdg?direction=backward&scope=x")
        assertEquals(HttpStatusCode.BadRequest, badScope.status)
        assertTrue("scope" in badScope.bodyAsText())

        // Slice counts succeed for a known node
        val counts = client.get("/api/nodes/${open.id}/slice-counts?hops=2")
        assertEquals(HttpStatusCode.OK, counts.status)
        assertEquals(SliceCountsJSON(0, 0, 0, 0), counts.body<SliceCountsJSON>())
    }
}
