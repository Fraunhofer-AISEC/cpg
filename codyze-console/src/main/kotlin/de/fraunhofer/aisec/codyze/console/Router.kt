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

import de.fraunhofer.aisec.cpg.ai.ChatRequestJSON
import de.fraunhofer.aisec.cpg.ai.ChatService
import de.fraunhofer.aisec.cpg.ai.systemone.SystemOneService
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.listOverlayClasses
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.DependenceGraph
import de.fraunhofer.aisec.cpg.serialization.NodePaths
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.ClosedWriteChannelException
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

private val routerLog = LoggerFactory.getLogger("de.fraunhofer.aisec.codyze.console.Router")

/**
 * This function sets up the API routes for the web application. The functionality itself is handled
 * in the [ConsoleService].
 *
 * The routes follow one scheme: collections are plural nouns (`/components`, `/nodes`), an element
 * is addressed by its ID below its collection, and what belongs to an element is nested below it.
 * Reading many elements at once by their IDs is a POST of the IDs to `<collection>/batch`. Every
 * error is answered with a status code and a JSON object `{"error": "..."}`, also for paths below
 * `/api` that do not exist.
 *
 * Analyses and the current result:
 * - POST `/api/analyses`: Analyzes a project based on the provided request.
 * - POST `/api/analyses/rerun`: Analyzes the last project again.
 * - GET `/api/result`: Retrieves the result of the current analysis.
 * - GET `/api/project`: Retrieves the last analyzed project.
 *
 * Components and their translation units:
 * - GET `/api/components/{component}`: Retrieves a component by name.
 * - GET `/api/components/{component}/overlays`: Retrieves the concepts and operations of all
 *   translation units of a component.
 * - GET `/api/components/{component}/translation-units/{unit}`: Retrieves a translation unit with
 *   its code.
 * - GET `/api/components/{component}/translation-units/{unit}/ast-nodes`: Retrieves all AST nodes
 *   of a translation unit.
 * - GET `/api/components/{component}/translation-units/{unit}/overlay-nodes`: Retrieves all overlay
 *   nodes of a translation unit, including their DFG edges.
 * - GET `/api/components/{component}/translation-units/{unit}/functions`: Retrieves the functions
 *   of a translation unit with their key figures (callers, callees, external and unresolved calls).
 * - GET `/api/components/{component}/translation-units/{unit}/calls`: Retrieves the calls of a
 *   translation unit with the status of their targets (resolved, external, unresolved).
 * - GET `/api/components/{component}/translation-units/{unit}/overlays`: Retrieves the concepts and
 *   operations of a translation unit, with the nodes they are attached to and, for operations,
 *   their concept.
 * - GET
 *   `/api/components/{component}/translation-units/{unit}/node-at?line=&column=[&endLine=&endColumn=]`:
 *   Retrieves the details of the innermost node at the given position, or, with an end position, of
 *   the innermost node containing the whole range.
 *
 * Nodes and the graphs around them:
 * - POST `/api/nodes/batch`: Retrieves the nodes with the given IDs (without DFG edges). Unknown
 *   node IDs are omitted.
 * - GET `/api/nodes/{id}`: Retrieves the details of a node (calls, direct dataflows, overlays and
 *   analysis warnings).
 * - GET
 *   `/api/nodes/{id}/pdg|dfg|cdg?direction=backward|forward&hops=1..3&scope=interprocedural|intraprocedural`:
 *   Retrieves the slice of the program dependence graph (or of its data or control dependences)
 *   around the statement of the node, interprocedural (the default) or intraprocedural.
 * - GET `/api/nodes/{id}/slice-counts?hops=1..3&scope=interprocedural|intraprocedural`: Retrieves
 *   the size of the slice in each direction.
 * - POST `/api/diagnostics`: Retrieves the places where the analysis is incomplete or uncertain
 *   (unresolved or external calls, analysis problems) that the nodes with the given IDs rely on.
 * - POST `/api/graphs/paths`: Retrieves the paths a tool found (e.g. dataflows found by the agent)
 *   as a graph of their statements in the format of a PDG slice.
 * - POST `/api/graphs/evidence`: Retrieves the paths and slices of the steps of a question to the
 *   agent as one graph of statements, with the statements its answer cites.
 *
 * Concepts:
 * - POST `/api/concepts`: Adds a concept node to the current analysis result.
 * - GET `/api/concepts/classes`: Retrieves all available [Concept] classes with their constructor
 *   arguments.
 * - GET `/api/concepts/export`: Retrieves the concepts added with POST `/api/concepts` as YAML.
 *
 * Requirements, query trees and queries:
 * - GET `/api/requirements/{id}`: Retrieves a requirement by ID.
 * - GET `/api/query-trees/{id}`: Retrieves a query tree by ID.
 * - POST `/api/query-trees/batch`: Retrieves the query trees with the given IDs.
 * - GET `/api/query-trees/{id}/parents`: Retrieves a query tree with the IDs of its parents.
 * - POST `/api/queries`: Runs a Kotlin query script against the current result.
 */
fun Routing.apiRoutes(service: ConsoleService) {
    route("/api") {
        route("/analyses") {
            post {
                val request = receiveOrRespond<AnalyzeRequestJSON>() ?: return@post
                try {
                    call.respond(service.analyze(request))
                } catch (e: Exception) {
                    call.respondError(HttpStatusCode.InternalServerError, e.message)
                }
            }

            post("/rerun") {
                val lastProject =
                    service.lastProject
                        ?: return@post call.respondError(
                            HttpStatusCode.BadRequest,
                            "No previous configuration to regenerate from",
                        )
                try {
                    call.respond(service.analyzeProject(lastProject))
                } catch (e: Exception) {
                    call.respondError(HttpStatusCode.InternalServerError, e.message)
                }
            }
        }

        get("/result") {
            call.respondOrNotFound(service.getTranslationResult(), "No CPG has been generated yet")
        }

        get("/project") {
            call.respondOrNotFound(
                service.lastProject?.toJSON(),
                "No project has been analyzed yet",
            )
        }

        route("/components/{component}") {
            get {
                val component = requireParameter("component") ?: return@get
                call.respondOrNotFound(service.getComponent(component), "Component not found")
            }

            get("/overlays") {
                val component = requireParameter("component") ?: return@get
                call.respondOrNotFound(
                    service.getComponentOverlays(component),
                    "Component not found",
                )
            }

            route("/translation-units/{unit}") {
                get { respondForTranslationUnit(service::getTranslationUnit) }
                get("/ast-nodes") {
                    respondForTranslationUnit { component, unit ->
                        service.getNodesForTranslationUnit(component, unit, false)
                    }
                }
                get("/overlay-nodes") {
                    respondForTranslationUnit { component, unit ->
                        service.getNodesForTranslationUnit(component, unit, true)
                    }
                }
                get("/functions") { respondForTranslationUnit(service::getFunctionCallStats) }
                get("/calls") { respondForTranslationUnit(service::getCallSites) }
                get("/overlays") { respondForTranslationUnit(service::getOverlays) }

                get("/node-at") {
                    val component = requireParameter("component") ?: return@get
                    val unit = requireParameter("unit") ?: return@get
                    val line = requireIntParameter("line") ?: return@get
                    val column = requireIntParameter("column") ?: return@get

                    // The target is the character at the position, or the range up to the
                    // (exclusive) end
                    val endLine = call.parameters["endLine"]?.toIntOrNull() ?: line
                    val endColumn = call.parameters["endColumn"]?.toIntOrNull() ?: (column + 1)
                    call.respondOrNotFound(
                        service.getNodeDetailsAt(
                            component,
                            unit,
                            Region(line, column, endLine, endColumn),
                        ),
                        "No node at this position",
                    )
                }
            }
        }

        route("/nodes") {
            post("/batch") {
                val ids = receiveOrRespond<List<String>>() ?: return@post
                call.respond(service.getNodes(ids))
            }

            route("/{id}") {
                get {
                    val id = requireParameter("id") ?: return@get
                    call.respondOrNotFound(service.getNodeDetails(id), "Node not found")
                }

                // The slice of the program dependence graph around a node, or of its data or
                // control dependences only
                for (graph in DependenceGraph.entries) {
                    get("/${graph.name.lowercase()}") {
                        val id = requireParameter("id") ?: return@get
                        val direction =
                            when (call.parameters["direction"]?.lowercase()) {
                                null,
                                "backward" -> SliceDirection.BACKWARD
                                "forward" -> SliceDirection.FORWARD
                                else ->
                                    return@get call.respondError(
                                        HttpStatusCode.BadRequest,
                                        "The direction is either backward or forward",
                                    )
                            }
                        val hops = (call.parameters["hops"]?.toIntOrNull() ?: 2).coerceIn(1, 3)
                        val interprocedural = requireScope() ?: return@get
                        call.respondOrNotFound(
                            service.getSlice(id, direction, hops, graph, interprocedural),
                            "Node not found",
                        )
                    }
                }

                get("/slice-counts") {
                    val id = requireParameter("id") ?: return@get
                    val hops = (call.parameters["hops"]?.toIntOrNull() ?: 2).coerceIn(1, 3)
                    val interprocedural = requireScope() ?: return@get
                    call.respondOrNotFound(
                        service.getSliceCounts(id, hops, interprocedural),
                        "Node not found",
                    )
                }
            }
        }

        post("/diagnostics") {
            val ids = receiveOrRespond<List<String>>() ?: return@post
            call.respond(service.getEvidenceDiagnostics(ids))
        }

        route("/graphs") {
            post("/evidence") {
                val request = receiveOrRespond<EvidenceRequestJSON>() ?: return@post
                call.respond(service.getEvidenceGraph(request))
            }

            post("/paths") {
                val request = receiveOrRespond<NodePaths>() ?: return@post
                call.respond(service.getPathsGraph(request))
            }
        }

        route("/concepts") {
            post {
                val request = receiveOrRespond<ConceptRequestJSON>() ?: return@post
                try {
                    call.respond(service.addConcept(request))
                } catch (e: Exception) {
                    call.respondError(HttpStatusCode.InternalServerError, e.message)
                }
            }

            get("/classes") {
                val conceptClasses = listOverlayClasses<Concept>()
                call.respond(
                    mapOf("info" to conceptClasses.map { it.kotlin.getConstructorArguments() })
                )
            }

            get("/export") {
                call.respondText(
                    service.exportPersistedConcepts(),
                    ContentType.parse("application/yaml"),
                )
            }
        }

        get("/requirements/{id}") {
            val id = requireParameter("id") ?: return@get
            call.respondOrNotFound(service.getRequirement(id), "Requirement not found")
        }

        route("/query-trees") {
            post("/batch") {
                val ids = receiveOrRespond<List<String>>() ?: return@post
                call.respond(service.getQueryTrees(ids))
            }

            get("/{id}") {
                val id = requireParameter("id") ?: return@get
                call.respondOrNotFound(service.getQueryTree(id), "Query tree not found")
            }

            get("/{id}/parents") {
                val id = requireParameter("id") ?: return@get
                call.respondOrNotFound(service.getQueryTreeWithParents(id), "Query tree not found")
            }
        }

        post("/queries") {
            val request = receiveOrRespond<ExecuteQueryRequestJSON>() ?: return@post
            try {
                call.respond(service.executeQuery(request.scriptCode))
            } catch (e: Exception) {
                call.respondError(
                    HttpStatusCode.BadRequest,
                    "Failed to execute query: ${e.message}",
                )
            }
        }

        // Paths below /api that do not exist are errors of the API, not pages of the frontend
        route("{...}") { handle { call.respondError(HttpStatusCode.NotFound, "No such endpoint") } }
    }
}

/** Responds with [status] and a JSON object that holds the error [message]. */
private suspend fun ApplicationCall.respondError(status: HttpStatusCode, message: String?) {
    respond(status, mapOf("error" to (message ?: status.description)))
}

/** Responds with [value], or with 404 and [message] if it is null. */
private suspend inline fun <reified T : Any> ApplicationCall.respondOrNotFound(
    value: T?,
    message: String,
) {
    if (value != null) respond(value) else respondError(HttpStatusCode.NotFound, message)
}

/** The path parameter [name], or null after responding with 400 if it is missing. */
private suspend fun RoutingContext.requireParameter(name: String): String? =
    call.parameters[name]
        ?: run {
            call.respondError(HttpStatusCode.BadRequest, "Missing parameter $name")
            null
        }

/** The integer parameter [name], or null after responding with 400 if it is missing or invalid. */
private suspend fun RoutingContext.requireIntParameter(name: String): Int? =
    call.parameters[name]?.toIntOrNull()
        ?: run {
            call.respondError(HttpStatusCode.BadRequest, "The parameter $name must be a number")
            null
        }

/**
 * Whether the `scope` parameter of a slice asks for an interprocedural one, or null after
 * responding with 400 if it is invalid.
 */
private suspend fun RoutingContext.requireScope(): Boolean? =
    when (call.parameters["scope"]?.lowercase()) {
        null,
        "interprocedural" -> true
        "intraprocedural" -> false
        else -> {
            call.respondError(
                HttpStatusCode.BadRequest,
                "The scope is either interprocedural or intraprocedural",
            )
            null
        }
    }

/** The body of the request as [T], or null after responding with 400 if it cannot be read. */
private suspend inline fun <reified T : Any> RoutingContext.receiveOrRespond(): T? =
    try {
        call.receive<T>()
    } catch (e: Exception) {
        call.respondError(HttpStatusCode.BadRequest, "Invalid request format: ${e.message}")
        null
    }

/**
 * Responds with what [get] returns for the `component` and `unit` parameters of the request, or
 * with 404 if there is no such translation unit.
 */
private suspend inline fun <reified T : Any> RoutingContext.respondForTranslationUnit(
    get: (component: String, unit: String) -> T?
) {
    val component = requireParameter("component") ?: return
    val unit = requireParameter("unit") ?: return
    call.respondOrNotFound(get(component, unit), "Translation unit not found")
}

/**
 * The routes of the chat with the agent and of its MCP server, registered when a [ChatService] is
 * configured:
 * - POST `/api/chat/sessions`: Starts a session, whose history the server keeps.
 * - POST `/api/chat/sessions/{id}/messages`: Sends the messages of a question in the session and
 *   streams the answer as server-sent events.
 * - DELETE `/api/chat/sessions/{id}`: Ends a session and drops its history.
 * - GET `/api/chat/providers`, `/api/chat/skills`, `/api/chat/mcp/capabilities`: What the agent can
 *   use.
 * - POST `/api/chat/mcp/prompts/{name}`, `/api/chat/mcp/tools/{toolName}`: Resolves a prompt or
 *   calls a tool of the MCP server directly.
 */
fun Route.chatRoutes(chatService: ChatService) {
    route("/api/chat") {
        post("/sessions/{id}/messages") {
            val id = requireParameter("id") ?: return@post
            val request = receiveOrRespond<ChatRequestJSON>()?.copy(sessionId = id) ?: return@post
            call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                try {
                    chatService.chat(request).collect { chunk ->
                        try {
                            chunk.split("\n").forEach { line -> write("data: $line\n") }
                            write("\n")
                            flush()
                        } catch (e: ClosedWriteChannelException) {
                            throw CancellationException("Client disconnected", e)
                        }
                    }
                } catch (e: CancellationException) {
                    // Expected when client disconnects
                } catch (e: Exception) {
                    e.printStackTrace()
                    try {
                        write("data: ERROR: ${e.message}\n\n")
                        flush()
                    } catch (ignored: Exception) {}
                }
            }
        }

        post("/sessions") { call.respond(mapOf("sessionId" to chatService.createSession())) }

        // The chat histories are kept until evicted, so the frontend ends a session explicitly.
        delete("/sessions/{id}") {
            val id = requireParameter("id") ?: return@delete
            chatService.evictSession(id)
            call.respond(HttpStatusCode.NoContent)
        }

        get("/providers") { call.respond(chatService.listAvailableProviders()) }

        get("/mcp/capabilities") { call.respond(chatService.getMcpCapabilities()) }

        post("/mcp/prompts/{name}") {
            val name = requireParameter("name") ?: return@post
            val arguments = call.receiveNullable<Map<String, String>>() ?: emptyMap()
            call.respond(chatService.getPrompt(name, arguments))
        }

        post("/mcp/tools/{toolName}") {
            val toolName = requireParameter("toolName") ?: return@post
            val body = receiveOrRespond<JsonObject>() ?: return@post
            val result = chatService.callTool(toolName, body)
            call.respond(result)
        }

        get("/skills") { call.respond(chatService.getSkills()) }
    }
}

/**
 * The chat routes while no [ChatService] is configured: every request below `/api/chat` is answered
 * with 503, so that the frontend can tell a missing configuration apart from a missing endpoint.
 */
fun Route.chatUnavailableRoutes() {
    route("/api/chat") {
        route("{...}") {
            handle {
                call.respondError(
                    HttpStatusCode.ServiceUnavailable,
                    "The agent is not configured, see application.conf",
                )
            }
        }
        handle {
            call.respondError(
                HttpStatusCode.ServiceUnavailable,
                "The agent is not configured, see application.conf",
            )
        }
    }
}

/**
 * The routes of the System One decision model ("Autocomplete for Actions" and fast concept
 * tagging):
 * - GET `/api/system1/status`: Whether a System One model is configured and its model name.
 * - POST `/api/system1/intent`: Decides quickly what a question wants, while the user types, see
 *   [SystemOneService.classifyIntent].
 * - GET `/api/system1/catalog`: All ontology classes the user can choose from.
 * - POST `/api/system1/classes`: Ranks the ontology classes by how much a question needs them, see
 *   [SystemOneService.rankClasses].
 * - POST `/api/system1/suggest`: Classifies the nodes of the CPG into the confirmed ontology
 *   classes, see [SystemOneService.suggest].
 *
 * The reviewed suggestions are applied with the MCP tool `cpg_apply_concepts`.
 */
@Serializable data class SystemOneStatusJSON(val configured: Boolean, val model: String? = null)

@Serializable data class SystemOneIntentRequestJSON(val query: String)

@Serializable
data class SystemOneClassesRequestJSON(
    val query: String,
    /** Changes whenever concepts may have been added, see [SystemOneService.rankClasses]. */
    val conceptsRevision: Long = 0,
)

@Serializable
data class SystemOneSuggestRequestJSON(
    val query: String = "",
    /** The fully qualified names of the confirmed ontology classes. */
    val classes: List<String> = emptyList(),
    /**
     * The fully qualified names of other classes System One may choose instead, e.g. the ranked
     * classes the user did not confirm, see [SystemOneService.suggest].
     */
    val alternatives: List<String> = emptyList(),
)

fun Route.systemOneRoutes(service: ConsoleService, systemOneService: SystemOneService?) {
    route("/api/system1") {
        get("/status") {
            call.respond(
                SystemOneStatusJSON(
                    configured = systemOneService != null,
                    model = systemOneService?.modelName,
                )
            )
        }

        post("/intent") {
            val s1 =
                systemOneService
                    ?: return@post call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "System One decision model is not configured, see application.conf",
                    )
            val request = receiveOrRespond<SystemOneIntentRequestJSON>() ?: return@post
            if (request.query.isBlank()) {
                return@post call.respondError(HttpStatusCode.BadRequest, "The question is empty.")
            }
            try {
                call.respond(s1.classifyIntent(request.query))
            } catch (e: Exception) {
                routerLog.error("System One /intent failed", e)
                call.respondError(HttpStatusCode.BadGateway, "System One failed: ${e.message}")
            }
        }

        get("/catalog") {
            val s1 =
                systemOneService
                    ?: return@get call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "System One decision model is not configured, see application.conf",
                    )
            call.respond(s1.catalog)
        }

        post("/classes") {
            val s1 =
                systemOneService
                    ?: return@post call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "System One decision model is not configured, see application.conf",
                    )
            val request = receiveOrRespond<SystemOneClassesRequestJSON>() ?: return@post
            if (request.query.isBlank()) {
                return@post call.respondError(HttpStatusCode.BadRequest, "The question is empty.")
            }
            try {
                call.respond(
                    s1.rankClasses(
                        query = request.query,
                        result = service.getTranslationResult()?.analysisResult?.translationResult,
                        conceptsRevision = request.conceptsRevision,
                    )
                )
            } catch (e: Exception) {
                routerLog.error("System One /classes failed", e)
                call.respondError(HttpStatusCode.BadGateway, "System One failed: ${e.message}")
            }
        }

        post("/suggest") {
            val s1 =
                systemOneService
                    ?: return@post call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "System One decision model is not configured, see application.conf",
                    )
            val translationResult =
                service.getTranslationResult()?.analysisResult?.translationResult
                    ?: return@post call.respondError(
                        HttpStatusCode.BadRequest,
                        "No analysis result available. Run an analysis first.",
                    )
            val request = receiveOrRespond<SystemOneSuggestRequestJSON>() ?: return@post
            if (request.classes.isEmpty()) {
                return@post call.respondError(
                    HttpStatusCode.BadRequest,
                    "Select at least one class to classify.",
                )
            }
            try {
                call.respond(
                    s1.suggest(
                        translationResult,
                        request.query,
                        request.classes,
                        request.alternatives,
                    )
                )
            } catch (e: Exception) {
                routerLog.error("System One /suggest failed", e)
                call.respondError(
                    HttpStatusCode.BadGateway,
                    "System One suggest failed: ${e.message}",
                )
            }
        }
    }
}

/**
 * This function sets up the static resources for the web application. It serves the static files
 * from the "static" directory and sets the default resource to "index.html". This serves our SPA
 * frontend.
 *
 * In order to allow deep-links in our frontend to work, we need to serve the index.html file for
 * all paths that do not really exist so that our SPA can handle the routing.
 */
fun Routing.frontendRoutes() {
    staticResources("/", "static", "index.html") { default("index.html") }
}

/**
 * This function retrieves the constructor arguments of a [KClass]. It returns a list of triples,
 * where each triple contains the name, type, and whether the argument is optional.
 *
 * @return A list of triples containing the constructor argument names, types, and optionality. If
 *   multiple constructors exist, returns an empty list.
 */
fun KClass<*>.getConstructorArguments(): ConceptInfo {
    return ConceptInfo(
        this.java.name,
        this.constructors.singleOrNull()?.parameters?.mapNotNull {
            it.name?.let { name -> ConstructorInfo(name, it.type.toString(), it.isOptional) }
        } ?: listOf(),
    )
}
