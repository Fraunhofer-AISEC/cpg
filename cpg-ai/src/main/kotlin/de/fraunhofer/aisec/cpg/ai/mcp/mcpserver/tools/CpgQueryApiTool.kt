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
package de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgProjectPayload
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgQueryScript
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgSearchNodesPayload
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgSession
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.addTool
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.analysisSessions
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.toJson
import de.fraunhofer.aisec.cpg.graph.conceptNodes
import de.fraunhofer.aisec.cpg.graph.concepts.GenericLLMConcept
import de.fraunhofer.aisec.cpg.graph.concepts.GenericLLMOperation
import de.fraunhofer.aisec.cpg.graph.nodes
import de.fraunhofer.aisec.cpg.graph.operationNodes
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlin.script.experimental.api.ResultValue
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.ScriptDiagnostic
import kotlin.script.experimental.api.constructorArgs
import kotlin.script.experimental.host.toScriptSource
import kotlin.script.experimental.jvmhost.BasicJvmScriptingHost
import kotlin.script.experimental.jvmhost.JvmScriptCompiler
import kotlin.script.experimental.jvmhost.createJvmCompilationConfigurationFromTemplate
import kotlin.script.experimental.jvmhost.createJvmEvaluationConfigurationFromTemplate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

fun Server.addQueryTools() {
    this.addCpgQueryContextTool()
    this.addCpgQueryApiTool()
    this.addCpgNodeTypesTool()
    this.addCpgValidateQueryTool()
    this.addCpgSearchNodesTool()
}

/**
 * Inspects the active [de.fraunhofer.aisec.cpg.TranslationResult] and returns a compact,
 * query-ready summary of all annotated concepts and operations (both catalog classes from passes /
 * `tagging.codyze.kts` and `GenericLLMConcept` / `GenericLLMOperation` overlays), including the
 * exact Kotlin imports and selectors needed to query them without guessing.
 */
fun Server.addCpgQueryContextTool() {
    val toolDescription =
        """
        Inspects the currently loaded CPG and lists ALL annotated concepts and operations (from
        catalog passes, tagging scripts, System One, or previous agent runs) together with the
        exact Kotlin import lines and selector expressions needed to query them in a CPG Kotlin
        query script. Call this FIRST before writing any concept/operation query.
        """
            .trimIndent()

    this.addTool<CpgProjectPayload>(
        name = "cpg_query_context",
        readOnly = true,
        description = toolDescription,
    ) { session: CpgSession, _ ->
        val result =
            session.translationResult
                ?: return@addTool CallToolResult(
                    content = listOf(TextContent("No CPG available yet."))
                )

        val concepts = result.conceptNodes
        val operations = result.operationNodes

        if (concepts.isEmpty() && operations.isEmpty()) {
            return@addTool CallToolResult(
                content =
                    listOf(
                        TextContent(
                            "No concepts or operations are annotated in the CPG yet. " +
                                "You can query AST/call nodes directly via result.calls / result.functions, " +
                                "or tag concepts first."
                        )
                    )
            )
        }

        val requiredImports = linkedSetOf<String>()
        val conceptLines =
            concepts
                .groupBy { concept ->
                    if (concept is GenericLLMConcept) {
                        "GenericLLMConcept:${concept.name.localName}"
                    } else {
                        concept::class.qualifiedName
                            ?: concept::class.simpleName
                            ?: concept.name.localName
                    }
                }
                .map { (_, group) ->
                    val sample = group.first()
                    val opNames = group.flatMap { it.ops }.map { it.name.localName }.distinct()
                    val locations =
                        group
                            .mapNotNull { c ->
                                val u = c.underlyingNode ?: return@mapNotNull null
                                val file =
                                    u.location?.artifactLocation?.uri?.path?.substringAfterLast('/')
                                val line = u.location?.region?.startLine
                                val code = (u.code ?: u.name.localName).trim().take(60)
                                "${file ?: "?"}:${line ?: "?"} (`$code`)"
                            }
                            .distinct()
                            .take(3)
                    if (sample is GenericLLMConcept) {
                        val name = sample.name.localName
                        "- GenericLLMConcept \"$name\" (${group.size} node(s), ops: ${opNames.ifEmpty { listOf("none") }})\n" +
                            "  Selector: `result.conceptNodes.filter { it.name.localName.equals(\"$name\", ignoreCase = true) }`\n" +
                            "  Examples: ${locations.joinToString("; ")}"
                    } else {
                        val fqn = sample::class.qualifiedName
                        val simple = sample::class.simpleName ?: sample.name.localName
                        if (
                            fqn != null &&
                                !fqn.startsWith("de.fraunhofer.aisec.cpg.graph.concepts.$simple")
                        ) {
                            requiredImports += "import $fqn"
                        }
                        "- Catalog Concept `$simple` (${group.size} node(s), ops: ${opNames.ifEmpty { listOf("none") }})\n" +
                            "  Selector: `result.conceptNodes.filterIsInstance<$simple>()`\n" +
                            "  Examples: ${locations.joinToString("; ")}"
                    }
                }

        val operationLines =
            operations
                .groupBy { op ->
                    if (op is GenericLLMOperation) {
                        "GenericLLMOperation:${op.concept.name.localName}.${op.name.localName}"
                    } else {
                        op::class.qualifiedName ?: op::class.simpleName ?: op.name.localName
                    }
                }
                .map { (_, group) ->
                    val sample = group.first()
                    if (sample is GenericLLMOperation) {
                        val opName = sample.name.localName
                        val conceptName = sample.concept.name.localName
                        "- GenericLLMOperation \"$opName\" on concept \"$conceptName\" (${group.size} node(s))\n" +
                            "  Selector: `result.operationNodes.filter { it.name.localName.equals(\"$opName\", ignoreCase = true) }`"
                    } else {
                        val fqn = sample::class.qualifiedName
                        val simple = sample::class.simpleName ?: sample.name.localName
                        if (
                            fqn != null &&
                                !fqn.startsWith("de.fraunhofer.aisec.cpg.graph.concepts.$simple")
                        ) {
                            requiredImports += "import $fqn"
                        }
                        "- Catalog Operation `$simple` (${group.size} node(s))\n" +
                            "  Selector: `result.operationNodes.filterIsInstance<$simple>()`"
                    }
                }

        val report = buildString {
            appendLine("# CPG Query Context (Annotated Concepts & Operations)")
            appendLine()
            if (requiredImports.isNotEmpty()) {
                appendLine("## Required Kotlin Imports (subpackages are NOT auto-imported)")
                appendLine("```kotlin")
                requiredImports.forEach { appendLine(it) }
                appendLine("```")
                appendLine()
            }
            appendLine("## Concepts (${concepts.size} total)")
            conceptLines.forEach { appendLine(it) }
            appendLine()
            appendLine("## Operations (${operations.size} total)")
            operationLines.forEach { appendLine(it) }
            appendLine()
            appendLine(
                "Tip: Use `concept.underlyingNode` / `op.underlyingNode` when running `dataFlow(startNode = ..., predicate = ...)` on code nodes."
            )
        }

        CallToolResult(content = listOf(TextContent(report.trim())))
    }
}

fun Server.addCpgSearchNodesTool() {
    val toolDescription =
        """
        Finds graph nodes by source-code substring and/or exact node type, for constructs not
        covered by cpg_node_types, e.g. a language keyword modeled as its own node type instead
        of a Call (C++'s `delete`, `new`). Each result reports the node's real type (the same
        name used throughout cpg_node_types), its code, and its location, so a selector guess
        can be checked against the actual graph instead of assumed. Use cpg_get_node with the
        returned id for full node details (edges included).

        At least one of codeContains/typeName must be given. Once a codeContains search shows a
        construct's real type, pass that as typeName to find every other node of that type.
        """
            .trimIndent()

    this.addTool<CpgSearchNodesPayload>(
        name = "cpg_search_nodes",
        readOnly = true,
        description = toolDescription,
    ) { session: CpgSession, payload: CpgSearchNodesPayload ->
        if (payload.codeContains.isNullOrBlank() && payload.typeName.isNullOrBlank()) {
            return@addTool CallToolResult(
                content =
                    listOf(TextContent("At least one of codeContains/typeName must be given."))
            )
        }
        val matches =
            session.translationResult?.nodes?.filter { node ->
                (payload.codeContains == null ||
                    node.code?.contains(payload.codeContains, ignoreCase = true) == true) &&
                    (payload.typeName == null ||
                        node.javaClass.simpleName.equals(payload.typeName, ignoreCase = true))
            } ?: emptyList()
        if (matches.isEmpty()) {
            return@addTool CallToolResult(
                content = listOf(TextContent("(no matching nodes found)"))
            )
        }
        val limit = 50
        val content = matches.take(limit).map { TextContent(it.toJson()) }
        val truncationNote =
            if (matches.size > limit) {
                listOf(
                    TextContent(
                        "${matches.size - limit} more matches truncated; narrow codeContains/typeName to see them."
                    )
                )
            } else {
                emptyList()
            }
        CallToolResult(content = content + truncationNote)
    }
}

fun Server.addCpgValidateQueryTool() {
    this.addTool(
        name = "cpg_validate_query",
        description =
            """
            Compiles a CPG query to check for syntax, import, and type errors, and by default
            (dryRun = true) also evaluates it against the loaded CPG so you can immediately verify
            whether your selectors match real nodes instead of returning empty results.
            """
                .trimIndent(),
        inputSchema =
            ToolSchema(
                properties =
                    buildJsonObject {
                        putJsonObject("queryCode") {
                            put("type", "string")
                            put(
                                "description",
                                "The Kotlin CPG query script to compile and optionally dry-run. " +
                                    "The analyzed source code is available as `result: TranslationResult`.",
                            )
                        }
                        putJsonObject("dryRun") {
                            put("type", "boolean")
                            put(
                                "description",
                                "If true (default), also executes the compiled query against the " +
                                    "loaded CPG and returns a compact result preview.",
                            )
                        }
                        putJsonObject("projectName") {
                            put("type", "string")
                            put(
                                "description",
                                "Optional project name when multiple CPG sessions are loaded.",
                            )
                        }
                    },
                required = listOf("queryCode"),
            ),
    ) { request ->
        val queryCode = (request.arguments?.get("queryCode") as? JsonPrimitive)?.contentOrNull
        if (queryCode.isNullOrBlank()) {
            return@addTool CallToolResult(
                content = listOf(TextContent("Missing parameter queryCode."))
            )
        }
        val dryRun = (request.arguments?.get("dryRun") as? JsonPrimitive)?.booleanOrNull ?: true
        val projectName = (request.arguments?.get("projectName") as? JsonPrimitive)?.contentOrNull

        val compilationConfiguration =
            createJvmCompilationConfigurationFromTemplate<CpgQueryScript>()

        val translationResult =
            if (dryRun) {
                val session =
                    if (projectName != null) analysisSessions[projectName]
                    else analysisSessions.values.firstOrNull()
                session?.translationResult
            } else {
                null
            }

        val validation =
            if (translationResult == null) {
                compileOnly(queryCode, compilationConfiguration)
            } else {
                dryRun(queryCode, compilationConfiguration, translationResult)
            }
        CallToolResult(
            content =
                listOf(
                    TextContent(Json.encodeToString(QueryValidationJSON.serializer(), validation))
                )
        )
    }
}

/** The outcome of `cpg_validate_query`, see [QueryValidationJSON]. */
@Serializable
enum class QueryValidationStatus {
    /** The dry-run returned a non-empty value. */
    @SerialName("passed") PASSED,
    /** The dry-run returned an empty collection (or `null`). */
    @SerialName("empty") EMPTY,
    /** The dry-run returned no value, i.e., the last expression is not the result. */
    @SerialName("no_value") NO_VALUE,
    /** The query compiles; there was no dry-run (no CPG loaded or `dryRun = false`). */
    @SerialName("compiled") COMPILED,
    @SerialName("compile_error") COMPILE_ERROR,
    @SerialName("runtime_error") RUNTIME_ERROR,
    /** The dry-run did not finish within [DRY_RUN_TIMEOUT_MILLIS]. */
    @SerialName("timeout") TIMEOUT,
}

/**
 * The result of `cpg_validate_query`. The console matches it with the query code of the call to
 * show whether exactly that code was validated, so [status] is a fixed value and [message] is the
 * explanation for the model.
 */
@Serializable
data class QueryValidationJSON(
    val status: QueryValidationStatus,
    val message: String,
    /** The beginning of the value the dry-run returned. */
    val preview: String? = null,
    /** The exact validated Kotlin query code, echoed on success so the agent can present it. */
    val query: String? = null,
)

private const val DRY_RUN_TIMEOUT_MILLIS = 10_000L

private fun errorsOf(reports: List<ScriptDiagnostic>): String =
    reports
        .filter { it.severity >= ScriptDiagnostic.Severity.ERROR }
        .joinToString("; ") { it.message }

private suspend fun compileOnly(
    queryCode: String,
    compilationConfiguration: ScriptCompilationConfiguration,
): QueryValidationJSON =
    when (
        val compileResult =
            JvmScriptCompiler().invoke(queryCode.toScriptSource(), compilationConfiguration)
    ) {
        is ResultWithDiagnostics.Success ->
            QueryValidationJSON(
                QueryValidationStatus.COMPILED,
                "Query compiles successfully. It was not dry-run, because no CPG is loaded or dryRun is false.",
                query = queryCode,
            )
        is ResultWithDiagnostics.Failure ->
            QueryValidationJSON(
                QueryValidationStatus.COMPILE_ERROR,
                "Compilation error: ${errorsOf(compileResult.reports)}",
            )
    }

private suspend fun dryRun(
    queryCode: String,
    compilationConfiguration: ScriptCompilationConfiguration,
    translationResult: TranslationResult,
): QueryValidationJSON {
    val evalConfig =
        createJvmEvaluationConfigurationFromTemplate<CpgQueryScript> {
            constructorArgs(translationResult)
        }
    val scriptResult =
        try {
            withTimeout(DRY_RUN_TIMEOUT_MILLIS) {
                // The evaluation blocks its thread, so only interrupting the thread stops it
                runInterruptible(Dispatchers.IO) {
                    BasicJvmScriptingHost()
                        .eval(queryCode.toScriptSource(), compilationConfiguration, evalConfig)
                }
            }
        } catch (_: TimeoutCancellationException) {
            return QueryValidationJSON(
                QueryValidationStatus.TIMEOUT,
                "The dry-run did not finish within ${DRY_RUN_TIMEOUT_MILLIS / 1000} s. Restrict the query, e.g. to fewer nodes or a smaller dataflow scope.",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return QueryValidationJSON(
                QueryValidationStatus.RUNTIME_ERROR,
                "The dry-run failed: ${e.message}",
            )
        }

    return when (scriptResult) {
        is ResultWithDiagnostics.Failure ->
            QueryValidationJSON(
                QueryValidationStatus.COMPILE_ERROR,
                "Compilation error: ${errorsOf(scriptResult.reports)}",
            )
        is ResultWithDiagnostics.Success ->
            when (val ret = scriptResult.value.returnValue) {
                is ResultValue.Value -> {
                    val value = ret.value
                    val preview = value?.toString()?.take(600) ?: "null"
                    if (value == null || (value is Collection<*> && value.isEmpty())) {
                        QueryValidationJSON(
                            QueryValidationStatus.EMPTY,
                            "Query compiles, but the dry-run returned an empty result. Double-check your concept/operation selectors via cpg_query_context.",
                            preview,
                        )
                    } else {
                        QueryValidationJSON(
                            QueryValidationStatus.PASSED,
                            "Validation and dry-run succeeded. Do NOT call cpg_validate_query again — present exactly this query to the user in a ```kotlin code block now.",
                            preview,
                            query = queryCode,
                        )
                    }
                }
                is ResultValue.Unit ->
                    QueryValidationJSON(
                        QueryValidationStatus.NO_VALUE,
                        "Query compiles, but returned no value. Make sure the last expression is the result.",
                    )
                is ResultValue.Error ->
                    QueryValidationJSON(
                        QueryValidationStatus.RUNTIME_ERROR,
                        "Query compiles, but threw a runtime error during the dry-run: ${ret.error}",
                    )
                is ResultValue.NotEvaluated ->
                    QueryValidationJSON(
                        QueryValidationStatus.RUNTIME_ERROR,
                        "Query compiles, but was not evaluated.",
                    )
            }
    }
}

fun Server.addCpgQueryApiTool() {
    this.addTool(
        name = "cpg_query_api",
        description =
            """
            Serves as the api syntax provider of the CPG query dsl.

            Call this before writing a query so you use the correct function names and parameters
            instead of guessing. Use cpg_node_types for the node types and members usable inside a
            predicate, and the source code browsing tools (cpg_list_*) to find the start nodes.
            Once you've written a query, call cpg_validate_query to catch compile errors before
            running it.
            """
                .trimIndent(),
        inputSchema = ToolSchema(properties = buildJsonObject {}, required = listOf()),
    ) { _ ->
        CallToolResult(
            content =
                listOf(
                    TextContent(
                        """
    # CPG Query DSL
    
    The queries are written in Kotlin. The analyzed source code is available as `result: TranslationResult`.
    All query functions return a `QueryTree<Boolean>`.

    A query is typically built in three steps:
    1. Starting point: quantify over the nodes to check with `allExtended` / `existsExtended`,
       or pick concrete start nodes from the shortcut collections (see cpg_node_types).
    2. Inside `mustSatisfy`, state the property using the flow functions (`dataFlow`,
       `executionPath`, `alwaysFlowsTo`) or the value functions (`min`, `max`, `size`).
    3. Combine sub-results with `and` / `or` / `not(...)` into one `QueryTree<Boolean>`.

    ## Starting point: allExtended / existsExtended — "does this hold for all / for at least one?"

    ```kotlin
    inline fun <reified T> Node.allExtended/existsExtended(
        noinline sel: ((T) -> Boolean)? = null,
        noinline mustSatisfy: (T) -> QueryTree<Boolean>,
    ): QueryTree<Boolean>
    ```

    `allExtended`: `mustSatisfy` must hold for all nodes of type `T` below the receiver (use `sel`
    to filter). `existsExtended`: it must hold for at least one.

    Example: no value returned by a call to "sourceFunc" ever reaches a call to "sinkFunc":
    ```kotlin
    result.allExtended<Call>({ it.name.localName == "sourceFunc" }) { call ->
        not(dataFlow(startNode = call) { it is Call && it.name.localName == "sinkFunc" })
    }
    ```

    ## dataFlow: "does this value ever reach X?"

    ```kotlin
    fun dataFlow(
        startNode: Node,
        direction: AnalysisDirection = Forward(GraphToFollow.DFG),
        type: AnalysisType = May,
        vararg sensitivities: AnalysisSensitivity = FieldSensitive + ContextSensitive,
        scope: AnalysisScope = Interprocedural(),
        ctx: Context = Context(steps = 0),
        earlyTermination: ((Node) -> Boolean)? = null,
        predicate: (Node) -> Boolean,
    ): QueryTree<Boolean>
    ```

    Follows data-flow (DFG) edges from `startNode` until a node matches `predicate`. It only
    reasons about existing DFG paths. For the guarantee that data always reaches something,
    use alwaysFlowsTo. To check that a flow can never happen, wrap it in `not(...)`.

    A DFG edge means that the value of one node flows into another: from a write into the
    reads of that value, from an argument into the parameter, from a return value into the
    call site. dataFlow follows these edges and thus answers where a value comes from
    or where it goes. Whether two nodes access the same variable or storage is a question of
    identity (`refersTo`, `memoryAddresses`, see cpg_node_types), whether one node executes
    before another is a question of the execution order (executionPath).

    Example: does the value of `call` ever reach a reference named "sink":
    ```kotlin
    dataFlow(startNode = call) { it is Reference && it.name.localName == "sink" }
    ```

    ## executionPath: "is Y ever/always executed after X?"

    ```kotlin
    fun executionPath(
        startNode: Node,
        direction: AnalysisDirection = Forward(GraphToFollow.EOG),
        type: AnalysisType = May,
        scope: AnalysisScope = Interprocedural(),
        earlyTermination: ((Node) -> Boolean)? = null,
        predicate: (Node) -> Boolean,
    ): QueryTree<Boolean>
    ```

    Follows execution-order (EOG) edges until a node matches `predicate`. Use for
    control-flow questions.

    Example: is a call to "someFunc" ever executed after `call`:
    ```kotlin
    executionPath(startNode = call) { it is Call && it.name.localName == "someFunc" }
    ```

    ## alwaysFlowsTo: "does this data reach X on ALL paths?"

    ```kotlin
    fun Node.alwaysFlowsTo(
        allowOverwritingValue: Boolean = false,
        earlyTermination: ((Node) -> Boolean)? = null,
        identifyCopies: Boolean = true,
        stopIfImpossible: Boolean = true,
        scope: AnalysisScope, // required, no default
        vararg sensitivities: AnalysisSensitivity =
            ContextSensitive + FieldSensitive + FilterUnreachableEOG,
        predicate: (Node) -> Boolean,
    ): QueryTree<Boolean>
    ```

    True if the data in the receiver node flows through a node matching `predicate` on every
    execution path (a "must" guarantee).

    Example: the value of `variable` always reaches a call to "someFunction":
    ```kotlin
    variable.alwaysFlowsTo(scope = Interprocedural()) { 
        it is Call && it.name.localName == "someFunction"
    }
    ```

    ## follow*UntilHit: "which paths lead from X to Y?"

    All follow functions are wrappers around the same generic graph walker: they walk the
    edges of one subgraph from the receiver node until a node which matches `predicate`, and return the
    paths instead of a QueryTree:

    ```kotlin
    class FulfilledAndFailedPaths(
        val fulfilled: List<NodePath>,                   // paths that reached a matching node
        val failed: List<Pair<FailureReason, NodePath>>, // paths that did not
    )
    ```

    Each NodePath has `nodes: List<Node>` and `edges: List<Edge<Node>>`.

    The DFG and EOG variants take the same direction/sensitivities/scope parameters as dataFlow
    and executionPath:

    ```kotlin
    fun Node.followDFGEdgesUntilHit(
        collectFailedPaths: Boolean = true,
        findAllPossiblePaths: Boolean = true,
        direction: AnalysisDirection = Forward(GraphToFollow.DFG),
        vararg sensitivities: AnalysisSensitivity = FieldSensitive + ContextSensitive,
        scope: AnalysisScope = Interprocedural(),
        ctx: Context = Context(steps = 0),
        earlyTermination: (Node, Context) -> Boolean = { _, _ -> false },
        predicate: (Node) -> Boolean,
    ): FulfilledAndFailedPaths
    ```

    `followEOGEdgesUntilHit`: same shape, defaults `Forward(GraphToFollow.EOG)` and
    `FilterUnreachableEOG + ContextSensitive`.
    `followPrevFullDFGEdgesUntilHit` / `followNextFullDFGEdgesUntilHit`: shortcuts fixed to
    `Backward`/`Forward` with `OnlyFullDFG + ContextSensitive`.

    The CDG and PDG variants (prevCDG = the branch conditions this node's execution depends on.
    The PDG combines DFG and CDG):

    ```kotlin
    fun Node.followPrevCDGUntilHit(
        collectFailedPaths: Boolean = true,
        findAllPossiblePaths: Boolean = true,
        interproceduralAnalysis: Boolean = false,
        interproceduralMaxDepth: Int? = null,
        earlyTermination: (Node, Context) -> Boolean = { _, _ -> false },
        predicate: (Node) -> Boolean,
    ): FulfilledAndFailedPaths
    ```

    `followNextCDGUntilHit`, `followPrevPDGUntilHit` and `followNextPDGUntilHit` share this
    signature.

    Example: is `node` on every path guarded by a call to "someCheck":
    ```kotlin
    val paths = node.followPrevCDGUntilHit { it is Call && it.name.localName == "someCheck" }
    val guardedOnAllPaths = paths.failed.isEmpty()
    ```

    ## min / max / size: "what values can this expression have at runtime?"

    ```kotlin
    fun min(n: Node?, eval: ValueEvaluator = IntegerIntervalEvaluator()): QueryTree<Number>
    fun max(n: Node?, eval: ValueEvaluator = IntegerIntervalEvaluator()): QueryTree<Number>
    val Expression.size: QueryTree<Int>
    ```

    `min`/`max` evaluate the smallest/largest possible runtime value of an expression (both also
    accept a `List<Node>`), `size` the allocated size of an array or buffer. Compare with the
    infix operators `lt`, `le`, `gt`, `ge` (numbers) and `eq`, `ne` (any value). They accept
    plain values as well as QueryTrees and return a `QueryTree<Boolean>`:

    Example: the first argument of "someFunction" is never negative:
    ```kotlin
    result.allExtended<Call>({ it.name.localName == "someFunction" }) { call ->
        min(call.arguments[0]) ge 0
    }
    ```

    ## Combining results

    `QueryTree<Boolean>` results combine with `not(q)`, `q1 and q2`, `q1 or q2`, `q1 xor q2`.
    A `List<QueryTree<Boolean>>` merges into one result with `.mergeWithAll()` (true if all
    elements are true) or `.mergeWithAny()` (true if at least one is true). If a step yields a
    plain Boolean (e.g. after aggregating with Kotlin's `map`/`any`), wrap it with
    `QueryTree(value)` to use it as a result.

    ## Parameter values

    AnalysisType `type`:
      `Must`: property must hold on all paths. 
      `May`: property holds on at least one path.

    AnalysisDirection `direction`:
      `Forward(GraphToFollow.DFG)` / `Backward(GraphToFollow.DFG)`: data flow.
      `Forward(GraphToFollow.EOG)` / `Backward(GraphToFollow.EOG)`: execution order.

    AnalysisScope `scope`:
      `Interprocedural(maxCallDepth: Int? = null, maxSteps: Int? = null)`: cross function boundaries. 
      `Intraprocedural(maxSteps: Int? = null)`: within one function. 

    AnalysisSensitivity `sensitivities`:
      `FieldSensitive`: treat `obj.a` and `obj.b` (or `arr[0]` and `arr[1]`) as separate values.
      `ContextSensitive`: a flow leaving a function returns only to the call site it came from.
      `FilterUnreachableEOG`: skip EOG edges marked unreachable.
      `OnlyFullDFG`: only follow flows of the whole value, not flows into a part of it (e.g. one field).
      `Implicit`: also count a branch condition depending on the value as a flow (control-flow leaks).

    ## Function summaries (only for functions without body)

    For a function whose body isn't part of the analyzed code (e.g. `free` from the C
    standard library), the graph doesn't know what it actually does to its arguments, so a
    `dataFlow`/`alwaysFlowsTo`/`executionPath` check just treats the call as if nothing
    happened, even when the function invalidates a pointer or changes what it points to. A
    query meant to catch a bug pattern in general, not just one example of it, needs these
    effects registered, not only the functions the query happens to name.

    Example: without a summary for `free`, a fresh allocation still looks reachable from an
    earlier one that was already freed and replaced:
    ```
    p = malloc(10);   // firstMalloc
    free(p);
    p = malloc(10);   // a new, unrelated allocation
    use(p);
    ```
    ```kotlin
    dataFlow(startNode = firstMalloc) { it == useOfP }  // true, even though p was reassigned
    ```
    Registering free's summary (`from: freedMemory, to: param0.deref`, see
    cpg_add_function_summary) tells the graph that free() changes what the pointer points
    to, so this becomes `false`.

    Call cpg_list_unmodeled_functions before writing such a query, and register a summary
    with cpg_add_function_summary for every function whose real effect, allocating, freeing,
    copying, or otherwise changing what a pointer points to, your check needs to reflect.

    A summary can introduce a synthetic value (an UnknownMemoryValue node, see cpg_node_types).
    To retrieve it as a start node for a dataFlow query:
    ```kotlin
    val startNode = result.functions
        .filter { it.name.localName == "someFunction" }
        .flatMap { it.functionSummary.values.flatten() }
        .mapNotNull { it.srcNode as? UnknownMemoryValue }
    ```

    ## Result: QueryTree<Boolean>
    `.value`:  Boolean. A check states the property that must hold, so a violation is `false`.
    `.children`: sub-results, including the node paths found.
    `.stringRepresentation`: human-readable description to reason about the result.
    """
                            .trimIndent()
                    )
                )
        )
    }
}

fun Server.addCpgNodeTypesTool() {
    this.addTool(
        name = "cpg_node_types",
        description =
            """
            Returns the CPG node types (Call, Reference, Function, Literal, etc.) and their members
            that can be used inside a query predicate.
            Call this together with cpg_query_api before writing a query.
            """
                .trimIndent(),
        inputSchema = ToolSchema(properties = buildJsonObject {}, required = listOf()),
    ) { _ ->
        CallToolResult(
            content =
                listOf(
                    TextContent(
                        """
    # CPG node types

    ## Node: the base of all nodes

    ```kotlin
    name: Name                  // name.localName = unqualified name; name.toString() = qualified
    code: String?               // the original source code snippet of this node
    location: PhysicalLocation? // file and line
    astParent: AstNode?         // parent in the syntax tree
    prevDFG: List<Node>         // data flows into this node
    nextDFG: List<Node>         // data flows out of this node
    prevFullDFG: List<Node>     // same as prevDFG, but only flows of the whole value
    nextFullDFG: List<Node>
    prevEOG: List<Node>         // executed directly before this node
    nextEOG: List<Node>         // executed directly after this node
    prevEOGEdges / nextEOGEdges // the EOG edges themselves; edge.unreachable == true marks
                                // an edge that can never be executed
    ```

    ## Expressions

    Every expression additionally has `type: Type` (compare via `type.name.localName`) and
    `access: AccessValues` (READ, WRITE or READWRITE). Expressions that mark memory also have
    `memoryAddresses: Set<MemoryAddress>`.

    For a `Reference` (and `PointerDereference`, which extends it), this is the address of the
    *declaration's storage slot* it refers to (`refersTo.memoryAddresses`) -- not the value/pointee
    currently stored there. It is fixed for the life of the declaration, so reassigning the variable
    to a new allocation does not change it: `a.memoryAddresses.any { it in b.memoryAddresses }`
    across two References to the same variable answers "same variable?", not "same allocation?" --
    it stays true even across an intervening `free` and reassignment to a fresh allocation.

    To check whether a pointer still holds a specific allocation (e.g. one freed earlier), follow
    `dataFlow`/`prevFullDFG` from the allocation site instead of comparing `memoryAddresses` on
    References.

    Not every operation is a `Call`: something the source language treats as an operator or
    keyword (an assignment, a cast, array indexing, C++'s `delete`, ...) gets its own node type
    below instead of showing up as a call named after it. If a selector like `it is Call &&
    it.name.localName == "x"` matches nothing, check whether the operation already has a
    dedicated type in this list -- or use cpg_search_nodes to find the real node and its type.

    ### Call: a function call

    ```kotlin
    callee: Expression          // the expression being called
    arguments: List<Expression> // the call arguments
    invokes: List<Function>     // the resolved call target(s)
    ```

    Example predicate: `it is Call && it.name.localName == "malloc"`

    ### MemberCall: a call on an object, e.g. `obj.method()` (extends Call)

    ```kotlin
    base: Expression?           // the object the method is called on
    ```

    ### Reference: a usage of a variable or other symbols

    ```kotlin
    refersTo: Declaration?      // the declaration this reference points to;
    ```

    Two nodes access the same variable when their `refersTo` points to the same declaration.
    This is per declaration: a value passed on to another function refers to that function's own
    parameter, so the comparison fails across the call even with an interprocedural
    scope.

    Example predicate: `(it as? Reference)?.refersTo == (call.arguments[0] as? Reference)?.refersTo`

    ### Literal<T>: a value in the code

    ```kotlin
    value: T?                   // e.g. (it as? Literal<*>)?.value == 0
    ```

    ### Assign: an assignment, e.g. `a = b` or `a += b`

    ```kotlin
    lhs: List<Expression>       // assignment target(s)
    rhs: List<Expression>       // assigned value(s)
    operatorCode: String        // "=", "+=", etc.
    ```

    ### BinaryOperator: e.g. `a + b`, `a == b`

    ```kotlin
    lhs: Expression
    rhs: Expression
    operatorCode: String        // "+", "==", "<", etc.
    ```

    ### UnaryOperator: e.g. `i++`

    ```kotlin
    input: Expression
    operatorCode: String        // "*", "&", "++", etc.
    ```

    ### Subscription: an array access, e.g. `a[i]`

    ```kotlin
    arrayExpression: Expression     // the array, e.g. `a`
    subscriptExpression: Expression // the index, e.g. `i`
    ```

    ### PointerDereference: e.g. `*p` (extends Reference)

    ```kotlin
    input: Expression           // the pointer being dereferenced
    ```

    ### Cast: a cast, e.g. `(char *) p`

    ```kotlin
    expression: Expression      // the value being cast
    ```

    ### Delete: a C++ `delete` expression

    ```kotlin
    operands: List<Expression>  // what is deleted
    ```

    ### New: a C++ `new` expression (not a Call)

    ```kotlin
    initializer: Expression?    // the constructor call, if any
    ```

    ## Synthetic memory nodes (created by the points-to analysis)

    These represent memory without a syntactic representation in the code:

    ### MemoryAddress: a memory cell

    ```kotlin
    usages: List<Node>          // all expressions reading or writing this cell
    ```

    ### ParameterMemoryValue: the (dereferenced) value of a parameter at function entry

    ### UnknownMemoryValue: a placeholder for a value that has no source in the analyzed code

    The synthetic values introduced by function summaries (see cpg_function_summaries) appear
    in the graph as these nodes. Identify them by their name, e.g.
    `it is UnknownMemoryValue && it.name.localName == "someValue"`.

    ## Declarations

    ### Function: a function declaration

    ```kotlin
    parameters: List<Parameter> // the declared parameters, in order
    body: Expression?           // the function body
    ```

    ### Method: a function belonging to a Record (extends Function)

    ### Variable: a variable declaration

    ```kotlin
    initializer: Expression?    // the initial value, if any
    ```

    ### Parameter: a declared function parameter

    ### Record: a class/struct/type declaration

    ## Creating leaf QueryTree values (`toQueryTree`)

    `QueryTree` records the `operator: QueryTreeOperators` that produced each tree node (e.g.
    `GenericQueryOperators.EVALUATE`, `ALL`, `ANY`, `UnaryOperators.NOT`, `BinaryOperators.AND`),
    so its raw constructor requires `operator`. To wrap a plain value (such as `true`, `false`, or
    a `Node`) into a `QueryTree<T>`, use the built-in extension:

    ```kotlin
    true.toQueryTree()   // returns QueryTree(value = true, operator = GenericQueryOperators.EVALUATE)
    false.toQueryTree()
    ```

    ## Finding nodes shortcut collections

    ```kotlin
    result.records: List<Record>
    result.functions: List<Function>
    result.calls: List<Call>
    result.variables: List<Variable>
    result.refs: List<Reference>
    result.literals: List<Literal<*>>
    result.conceptNodes: Set<Concept>      // all Concept overlays in the graph
    result.operationNodes: Set<Operation>  // all Operation overlays in the graph
    ```

    Filter with plain Kotlin: `result.calls.filter { it.name.localName == "foo" }`.

    ## Concepts and Operations (Overlay Nodes)

    Semantic concepts and operations (both built-in catalog classes and LLM/System-1-applied
    `GenericLLMConcept` / `GenericLLMOperation`) are `OverlayNode`s attached to CPG AST nodes.
    `de.fraunhofer.aisec.cpg.graph.concepts.*` is imported by default.

    ### Concept (extends OverlayNode)

    ```kotlin
    name: Name                    // concept name, e.g. it.name.localName == "Secret" or "Logging"
    underlyingNode: Node?         // the CPG AST node this concept is attached to
    ops: MutableSet<Operation>    // operations belonging to this concept
    ```

    ### Operation (extends OverlayNode)

    ```kotlin
    name: Name                    // operation name, e.g. it.name.localName == "Log" or "Encrypt"
    underlyingNode: Node?         // the CPG AST node (usually a Call) realizing this operation
    concept: Concept              // the owning concept
    ```

    ### Querying Concepts and Operations

    Always match concepts/operations by `it.name.localName` (or `it::class.simpleName` for catalog
    types like `Secret`, `Cipher`, `Encrypt`), and run `dataFlow(...)` on `underlyingNode` when
    checking data flows between AST/code nodes:

    ```kotlin
    // Example: check whether any Secret concept flows into a Logging operation
    val secrets = result.conceptNodes.filter {
        it.name.localName.equals("Secret", ignoreCase = true) ||
            it::class.simpleName.equals("Secret", ignoreCase = true)
    }
    val logOps = result.operationNodes.filter {
        it.name.localName.equals("Log", ignoreCase = true) ||
            it.concept.name.localName.equals("Logging", ignoreCase = true)
    }
    secrets.mapNotNull { it.underlyingNode }.map { src ->
        dataFlow(
            startNode = src,
            predicate = { node -> logOps.any { it.underlyingNode == node } }
        )
    }
    ```
    """
                            .trimIndent()
                    )
                )
        )
    }
}
