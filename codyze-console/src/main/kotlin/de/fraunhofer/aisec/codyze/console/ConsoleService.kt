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

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import de.fraunhofer.aisec.codyze.AnalysisProject
import de.fraunhofer.aisec.codyze.AnalysisResult
import de.fraunhofer.aisec.cpg.TranslationResult.Companion.DEFAULT_APPLICATION_NAME
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgQueryScript
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.analysisSessions
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.registerSession
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.OverlayNode
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.conceptBuildHelper
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.nodes
import de.fraunhofer.aisec.cpg.helpers.mapFlatMapped
import de.fraunhofer.aisec.cpg.passes.concepts.LoadPersistedConcepts
import de.fraunhofer.aisec.cpg.passes.concepts.LoadPersistedConcepts.PersistedConceptEntry
import de.fraunhofer.aisec.cpg.passes.concepts.LoadPersistedConcepts.PersistedConcepts
import de.fraunhofer.aisec.cpg.passes.concepts.config.python.PythonStdLibConfigurationPass
import de.fraunhofer.aisec.cpg.project.Project
import de.fraunhofer.aisec.cpg.query.QueryTree
import de.fraunhofer.aisec.cpg.query.SinglePathResult
import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.DependenceGraph
import de.fraunhofer.aisec.cpg.serialization.GraphNodeKind
import de.fraunhofer.aisec.cpg.serialization.GraphSliceJSON
import de.fraunhofer.aisec.cpg.serialization.NodeJSON
import de.fraunhofer.aisec.cpg.serialization.NodePaths
import de.fraunhofer.aisec.cpg.serialization.SliceCountsJSON
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import de.fraunhofer.aisec.cpg.serialization.enclosingStatement
import de.fraunhofer.aisec.cpg.serialization.pathsGraph
import de.fraunhofer.aisec.cpg.serialization.statementGraph
import de.fraunhofer.aisec.cpg.serialization.toJSON
import java.io.File
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.script.experimental.api.ResultValue
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptDiagnostic
import kotlin.script.experimental.api.constructorArgs
import kotlin.script.experimental.host.toScriptSource
import kotlin.script.experimental.jvmhost.BasicJvmScriptingHost
import kotlin.script.experimental.jvmhost.createJvmCompilationConfigurationFromTemplate
import kotlin.script.experimental.jvmhost.createJvmEvaluationConfigurationFromTemplate
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val AD_HOC_PROJECT_NAME = "ad-hoc"

/**
 * Service class for the console. This class is responsible for managing the translation process and
 * storing the results.
 *
 * @property analysisResult The result of the last translation process
 * @property lastProject The [AnalysisProject] of the last run.
 */
class ConsoleService {
    private var analysisResult: AnalysisResultJSON? = null
    var lastProject: AnalysisProject? = null

    private var newConceptNodes: Set<Concept> = emptySet()
    private var newPersistedConcepts = mutableListOf<PersistedConceptEntry>()

    // Cache for QueryTrees to support lazy loading
    private var queryTreeCache: Map<String, QueryTree<*>> = emptyMap()

    // Cache for parent relationships to support tree expansion
    private var queryTreeParentMap: Map<String, String> = emptyMap()

    // Lookup of nodes (including overlays) by ID, built lazily on the first node request and
    // rebuilt when a node is missing (see getNodeDetails). Requests are handled concurrently, so
    // only complete maps are assigned, and @Volatile makes a new map visible to all of them
    @Volatile private var nodeIndex: Map<Uuid, Node>? = null

    // Cached statement graphs keyed by (enclosingStatement.id, direction, hops, graph,
    // interprocedural); cleared on reanalysis and when concepts are added
    private val sliceCache = ConcurrentHashMap<List<Any>, GraphSliceJSON>()

    /**
     * Analyzes the given source directory and returns the analysis result as [AnalysisResultJSON].
     */
    suspend fun analyze(request: AnalyzeRequestJSON): AnalysisResultJSON =
        withContext(Dispatchers.IO) {
            val path = Path.of(request.sourceDir)
            val project =
                Project.from(path) {
                    // If an explicit top-level is requested, we place the sources in a single
                    // component rooted there instead of relying on auto-detection
                    request.topLevel?.let {
                        component(
                            DEFAULT_APPLICATION_NAME,
                            root = Path.of(it),
                            sources = listOf(path),
                        )
                    }

                    translation {
                        it.loadIncludes(true)
                        it.registerPass<PythonStdLibConfigurationPass>()
                        it.registerPass<LoadPersistedConcepts>()

                        request.includeDir?.let { dir -> it.includePath(dir) }
                        request.conceptsFile?.let { file ->
                            it.configurePass<LoadPersistedConcepts>(
                                LoadPersistedConcepts.Configuration(
                                    conceptFiles = listOf(File(file))
                                )
                            )
                        }
                    }
                }

            // Build an ad-hoc project
            val analysisProject =
                AnalysisProject(
                    name = AD_HOC_PROJECT_NAME,
                    projectDir = null,
                    config = project.config,
                )
            analyzeProject(analysisProject)
        }

    /** Analyzes the given project and returns the analysis result as [AnalysisResultJSON]. */
    fun analyzeProject(project: AnalysisProject): AnalysisResultJSON {
        lastProject = project

        val result = project.analyze()

        // The console only works on one project at a time, so replace any previous session in the
        // MCP server instead of keeping it alongside
        analysisSessions.clear()
        registerSession(project.name, result.translationResult)

        // Populate QueryTree cache for lazy loading
        populateQueryTreeCache(result.requirementsResults)

        val json = result.toJSON()
        this@ConsoleService.analysisResult = json
        nodeIndex = null
        sliceCache.clear()
        return json
    }

    /**
     * Populates the QueryTree cache with all QueryTrees from the analysis results. This enables
     * lazy loading of QueryTree children and builds parent relationships for tree expansion.
     */
    private fun populateQueryTreeCache(requirementsResults: Map<String, QueryTree<Boolean>>?) {
        if (requirementsResults == null) {
            queryTreeCache = emptyMap()
            queryTreeParentMap = emptyMap()
            return
        }

        val cache = mutableMapOf<String, QueryTree<*>>()
        val parentMap = mutableMapOf<String, String>()

        // Recursively collect all QueryTrees and build parent relationships
        fun collectQueryTrees(queryTree: QueryTree<*>) {
            cache[queryTree.id.toString()] = queryTree
            queryTree.children.forEach { child ->
                parentMap[child.id.toString()] = queryTree.id.toString()
                collectQueryTrees(child)
            }
        }

        requirementsResults.values.forEach { collectQueryTrees(it) }
        queryTreeCache = cache
        queryTreeParentMap = parentMap
    }

    /** Returns the translation result of the last analysis as [AnalysisResultJSON]. */
    fun getTranslationResult(): AnalysisResultJSON? {
        return analysisResult
    }

    /** Returns the component with the given name as [ComponentJSON]. */
    fun getComponent(componentName: String): ComponentJSON? {
        return analysisResult?.components?.find { it.name == componentName }
    }

    /**
     * Returns the translation unit with the given ID for the specified component as
     * [TranslationUnitJSON], including its code.
     */
    fun getTranslationUnit(componentName: String, id: String): TranslationUnitJSON? {
        return findTranslationUnit(componentName, id)?.let { it.copy(code = it.cpgTU?.code ?: "") }
    }

    /** Finds the translation unit with the given ID in the specified component. */
    private fun findTranslationUnit(componentName: String, id: String): TranslationUnitJSON? {
        val uuid = Uuid.parseOrNull(id) ?: return null
        return getComponent(componentName)?.translationUnits?.find { it.id == uuid }
    }

    /**
     * Returns the nodes for the given translation unit ID for the specified component as a list of
     * [NodeJSON], or null if there is no such translation unit.
     */
    fun getNodesForTranslationUnit(
        componentName: String,
        id: String,
        overlayNodes: Boolean,
    ): List<NodeJSON>? {
        val translationUnit = findTranslationUnit(componentName, id) ?: return null
        return translationUnit.cpgTU?.let { extractNodes(it, overlayNodes) } ?: emptyList()
    }

    /**
     * Returns the nodes with the given IDs as [NodeJSON] (without DFG edges). IDs of nodes that do
     * not exist (e.g., because an LLM made them up) are omitted.
     */
    fun getNodes(nodeIds: Collection<String>): List<NodeJSON> {
        val wanted = nodeIds.toSet()
        val result = analysisResult?.analysisResult?.translationResult
        if (wanted.isEmpty() || result == null) return emptyList()

        return result.nodes.filter { it.id.toString() in wanted }.map { it.toJSON(noEdges = true) }
    }

    /**
     * Returns the functions of a translation unit with their key figures, or `null` if there is no
     * such unit.
     */
    fun getFunctionCallStats(componentName: String, id: String): List<FunctionCallStatsJSON>? =
        findTranslationUnit(componentName, id)?.cpgTU?.toFunctionCallStatsJSON()

    /**
     * Returns the calls of a translation unit with the status of their targets, or `null` if there
     * is no such unit.
     */
    fun getCallSites(componentName: String, id: String): List<CallSiteJSON>? =
        findTranslationUnit(componentName, id)?.cpgTU?.toCallSitesJSON()

    /**
     * Returns the concepts and operations of a translation unit, or `null` if there is no such
     * unit.
     */
    fun getOverlays(componentName: String, id: String): List<OverlayJSON>? =
        findTranslationUnit(componentName, id)?.cpgTU?.toOverlaysJSON()

    /**
     * Returns the concepts and operations of all translation units of a component, or `null` if
     * there is no such component.
     */
    fun getComponentOverlays(componentName: String): List<OverlayJSON>? {
        return getComponent(componentName)?.translationUnits?.flatMap {
            it.cpgTU?.toOverlaysJSON().orEmpty()
        }
    }

    /**
     * Returns the details of the innermost node of a translation unit that contains the [target]
     * region (e.g. a clicked character), or `null` if there is no such node.
     */
    fun getNodeDetailsAt(componentName: String, id: String, target: Region): NodeDetailsJSON? {
        return findTranslationUnit(componentName, id)?.cpgTU?.nodeAt(target)?.toDetailsJSON()
    }

    /**
     * Returns the details of the node with the given ID (calls, direct dataflows, overlays and
     * analysis warnings), or `null` if there is no such node.
     */
    fun getNodeDetails(nodeId: String): NodeDetailsJSON? {
        return findNode(nodeId)?.toDetailsJSON()
    }

    /**
     * Returns the places where the analysis is uncertain that the nodes with the given IDs rely on
     * (see [evidenceDiagnostics]). IDs of nodes that do not exist are ignored, and only the first
     * [MAX_EVIDENCE_NODES] distinct IDs are considered.
     */
    fun getEvidenceDiagnostics(nodeIds: Collection<String>): List<EvidenceDiagnosticJSON> {
        return evidenceDiagnostics(
            nodeIds
                .asSequence()
                .distinct()
                .take(MAX_EVIDENCE_NODES)
                .mapNotNull { id -> findNode(id)?.let { id to it } }
                .toMap()
        )
    }

    /**
     * Returns the graph of statements of the slice around the node with the given ID (see
     * [statementGraph]), or `null` if there is no such node. Results are cached per enclosing
     * statement, direction, hop count, graph and scope.
     */
    fun getSlice(
        nodeId: String,
        direction: SliceDirection,
        hops: Int,
        graph: DependenceGraph = DependenceGraph.PDG,
        interprocedural: Boolean = true,
    ): GraphSliceJSON? {
        val node = findNode(nodeId) ?: return null
        val statement = node.enclosingStatement()
        return sliceCache.computeIfAbsent(
            listOf(statement.id, direction, hops, graph, interprocedural)
        ) {
            statementGraph(statement, direction, hops, graph, interprocedural)
        }
    }

    /**
     * Returns how many statements are in the slice of the program dependence graph around the node
     * with the given ID in each direction, or `null` if there is no such node. Reuses [sliceCache]
     * so opening the graph right after the context menu does not recompute the slice.
     */
    fun getSliceCounts(
        nodeId: String,
        hops: Int,
        interprocedural: Boolean = true,
    ): SliceCountsJSON? {
        val node = findNode(nodeId) ?: return null
        val statement = node.enclosingStatement()
        fun count(direction: SliceDirection) =
            sliceCache
                .computeIfAbsent(
                    listOf(statement.id, direction, hops, DependenceGraph.PDG, interprocedural)
                ) {
                    statementGraph(statement, direction, hops, DependenceGraph.PDG, interprocedural)
                }
                .nodes
                .count { it.kind != GraphNodeKind.OVERLAY } - 1
        return SliceCountsJSON(
            backward = count(SliceDirection.BACKWARD),
            forward = count(SliceDirection.FORWARD),
        )
    }

    /**
     * Returns the paths a tool found as a graph of their statements, in the format of a PDG slice.
     * Nodes that do not exist (any more) are left out of their path.
     */
    fun getPathsGraph(paths: NodePaths): GraphSliceJSON {
        val nodes = paths.paths.map { path -> path.mapNotNull { findNode(it.nodeId) } }
        return pathsGraph(nodes.filter { it.isNotEmpty() }, paths.kind)
    }

    /**
     * Returns the evidence of a question to the agent as one graph of statements (see
     * [evidenceGraph]).
     */
    fun getEvidenceGraph(request: EvidenceRequestJSON): EvidenceGraphJSON =
        evidenceGraph(request, ::findNode)

    /** Returns the node (or overlay) with the given ID, using [nodeIndex]. */
    private fun findNode(nodeId: String): Node? {
        val id = Uuid.parseOrNull(nodeId) ?: return null
        // Overlays can be added to the graph without the console noticing, e.g. by the MCP tools
        // that apply the concepts of the agent, so a missing node leads to a fresh index. Unknown
        // IDs are not remembered: the ID of a node is derived from its hash code and can change
        // when the node changes, so an ID that is unknown now can belong to a node later
        return nodeIndex?.get(id) ?: buildNodeIndex()?.get(id)
    }

    /** Builds [nodeIndex] from the current analysis result, or returns `null` if there is none. */
    private fun buildNodeIndex(): Map<Uuid, Node>? =
        analysisResult
            ?.analysisResult
            ?.translationResult
            ?.nodes
            ?.flatMap { listOf(it) + it.overlays }
            ?.associateBy { it.id }
            ?.also { nodeIndex = it }

    /** Returns the requirement with the given ID as [RequirementJSON]. */
    fun getRequirement(requirementId: String): RequirementJSON? {
        return analysisResult
            ?.requirementCategories
            ?.flatMap { it.requirements }
            ?.find { it.id == requirementId }
    }

    /** Returns the QueryTree with the given ID as [QueryTreeJSON] for lazy loading. */
    fun getQueryTree(queryTreeId: String): QueryTreeJSON? {
        return queryTreeCache[queryTreeId]?.toJSON()
    }

    /** Returns multiple QueryTrees by their IDs as a list of [QueryTreeJSON] for lazy loading. */
    fun getQueryTrees(queryTreeIds: List<String>): List<QueryTreeJSON> {
        val results =
            queryTreeIds.mapNotNull { id ->
                val result = queryTreeCache[id]?.toJSON()
                result
            }

        return results
    }

    /** Returns a QueryTree with all its parent IDs for tree expansion. */
    fun getQueryTreeWithParents(queryTreeId: String): QueryTreeWithParentsJSON? {
        val queryTree = queryTreeCache[queryTreeId]?.toJSON() ?: return null

        // Build the list of parent IDs by following the parent chain
        val parentIds = mutableListOf<String>()
        var currentId: String? = queryTreeId

        while (currentId != null) {
            val parentId = queryTreeParentMap[currentId]
            if (parentId != null) {
                parentIds.add(parentId)
                currentId = parentId
            } else {
                currentId = null
            }
        }

        return QueryTreeWithParentsJSON(queryTree = queryTree, parentIds = parentIds)
    }

    /**
     * Executes a Kotlin query script against the current [TranslationResult].
     *
     * The [TranslationResult] is available as the `result` variable within the script. All common
     * CPG packages are imported automatically, so the
     * [Shortcut API][de.fraunhofer.aisec.cpg.graph.functions] can be used directly.
     *
     * @param scriptCode The Kotlin script code to evaluate
     * @return The result of the last expression in the script as a string, or an error message
     */
    suspend fun executeQuery(scriptCode: String): ExecuteQueryResponseJSON =
        withContext(Dispatchers.IO) {
            val translationResult =
                analysisResult?.analysisResult?.translationResult
                    ?: return@withContext ExecuteQueryResponseJSON(
                        result = "No analysis result available. Please run an analysis first.",
                        verdict = "error",
                        summary = "No analysis result available.",
                    )

            try {
                val compilationConfiguration =
                    createJvmCompilationConfigurationFromTemplate<CpgQueryScript>()
                val evaluationConfiguration =
                    createJvmEvaluationConfigurationFromTemplate<CpgQueryScript> {
                        constructorArgs(translationResult)
                    }

                val scriptResult =
                    BasicJvmScriptingHost()
                        .eval(
                            scriptCode.toScriptSource(),
                            compilationConfiguration,
                            evaluationConfiguration,
                        )

                when (scriptResult) {
                    is ResultWithDiagnostics.Success -> {
                        when (val returnValue = scriptResult.value.returnValue) {
                            is ResultValue.Value -> summarizeQueryValue(returnValue.value)
                            is ResultValue.Unit ->
                                ExecuteQueryResponseJSON(
                                    result = "Query executed successfully (no return value)",
                                    verdict = "info",
                                    summary = "Query executed (no return value)",
                                )
                            is ResultValue.Error ->
                                ExecuteQueryResponseJSON(
                                    result = "Error: ${returnValue.error}",
                                    verdict = "error",
                                    summary =
                                        "Runtime error: ${returnValue.error.message ?: returnValue.error}",
                                )
                            else ->
                                ExecuteQueryResponseJSON(
                                    result = "Query executed (no result)",
                                    verdict = "info",
                                    summary = "Query executed (no result)",
                                )
                        }
                    }
                    is ResultWithDiagnostics.Failure -> {
                        val errors =
                            scriptResult.reports.filter {
                                it.severity >= ScriptDiagnostic.Severity.ERROR
                            }
                        val msg = errors.joinToString("; ") { it.message }
                        ExecuteQueryResponseJSON(
                            result = "Compilation error: $msg",
                            verdict = "error",
                            summary = "Compilation error",
                        )
                    }
                }
            } catch (e: Exception) {
                ExecuteQueryResponseJSON(
                    result = "Error executing query: ${e.message}",
                    verdict = "error",
                    summary = e.message ?: "Error executing query",
                )
            }
        }

    /**
     * Converts a raw script return value (typically a [QueryTree], a [Node], or a collection of
     * nodes) into a structured [ExecuteQueryResponseJSON] with verdict, clickable nodes, and an
     * optional statement graph of any dataflow/execution paths found.
     */
    private fun summarizeQueryValue(value: Any?): ExecuteQueryResponseJSON {
        val raw = value?.toString() ?: "null"
        if (value == null) {
            return ExecuteQueryResponseJSON(
                result = raw,
                verdict = "info",
                summary = "Returned null",
            )
        }

        if (value is QueryTree<*>) {
            val collectedNodes = linkedMapOf<String, QueryResultNodeJSON>()
            val fulfilledPaths = mutableListOf<Pair<List<Node>, String?>>()
            val failedPaths = mutableListOf<Pair<List<Node>, String?>>()

            fun recordNode(node: Node, passed: Boolean?, detail: String?) {
                val target = (node as? OverlayNode)?.underlyingNode ?: node
                val key = target.id.toString()
                // Prefer failing/more specific entries if the same AST node appears twice
                val existing = collectedNodes[key]
                if (existing == null || (existing.passed != false && passed == false)) {
                    collectedNodes[key] =
                        QueryResultNodeJSON(
                            nodeId = target.id.toString(),
                            name = node.name.localName.ifBlank { target.name.localName },
                            type = node.javaClass.simpleName,
                            fileName = target.location?.artifactLocation?.uri?.path,
                            startLine = target.location?.region?.startLine,
                            code =
                                (target.code ?: target.name.localName)
                                    .trim()
                                    .lines()
                                    .firstOrNull()
                                    ?.take(140),
                            passed = passed,
                            detail = detail?.takeIf { it.isNotBlank() }?.take(140),
                        )
                }
            }

            fun walk(tree: QueryTree<*>) {
                if (tree is SinglePathResult) {
                    val pathNodes =
                        buildList {
                                // FlowQueries stores the path as QueryTree(value = it.nodes) in
                                // children[0] (and edges in children[1]).
                                tree.children.forEach { child ->
                                    when (val v = child.value) {
                                        is Iterable<*> ->
                                            v.filterIsInstance<Node>().forEach { add(it) }
                                        else -> child.node?.let { add(it) }
                                    }
                                }
                                if (isEmpty()) tree.node?.let { add(it) }
                            }
                            .map { (it as? OverlayNode)?.underlyingNode ?: it }
                    val targetList = if (tree.value) fulfilledPaths else failedPaths
                    targetList += pathNodes to tree.stringRepresentation
                    return
                }

                val boolVal = tree.value as? Boolean
                if (tree.children.isEmpty()) {
                    tree.node?.let { recordNode(it, boolVal, tree.stringRepresentation) }
                    when (val inner = tree.value) {
                        is Node -> recordNode(inner, null, tree.stringRepresentation)
                        is Iterable<*> ->
                            inner.filterIsInstance<Node>().forEach {
                                recordNode(it, null, tree.stringRepresentation)
                            }
                    }
                } else {
                    tree.children.forEach { walk(it) }
                    // If children had no concrete nodes, fall back to this node
                    if (
                        collectedNodes.isEmpty() &&
                            fulfilledPaths.isEmpty() &&
                            failedPaths.isEmpty()
                    ) {
                        tree.node?.let { recordNode(it, boolVal, tree.stringRepresentation) }
                    }
                }
            }

            walk(value)

            // When fulfilled paths exist, show only those instead of cluttering the UI with
            // every dead-end failed EOG/DFG branch terminal.
            val pathsToShow = fulfilledPaths.ifEmpty { failedPaths }
            val pathsPassed = fulfilledPaths.isNotEmpty()
            val collectedPaths = mutableListOf<List<Node>>()
            for ((pathNodes, detail) in pathsToShow) {
                if (pathNodes.size >= 2) {
                    collectedPaths += pathNodes
                }
                pathNodes.firstOrNull()?.let { recordNode(it, pathsPassed, detail) }
                if (pathNodes.size > 1) {
                    pathNodes.last().let { recordNode(it, pathsPassed, detail) }
                }
            }

            val nodes = collectedNodes.values.take(50)
            val graph =
                if (collectedPaths.isNotEmpty()) {
                    runCatching { pathsGraph(collectedPaths.take(20), "dataflow") }.getOrNull()
                } else {
                    null
                }
            val boolRoot = value.value as? Boolean
            val verdict =
                when (boolRoot) {
                    true -> "pass"
                    false -> "fail"
                    null -> if (nodes.isNotEmpty()) "findings" else "info"
                }
            val summary =
                when (boolRoot) {
                    true ->
                        if (collectedPaths.isNotEmpty()) {
                            "Result: true (${collectedPaths.size} matching path${if (collectedPaths.size == 1) "" else "s"})"
                        } else if (nodes.isNotEmpty()) {
                            "Result: true (${nodes.size} evaluated node${if (nodes.size == 1) "" else "s"})"
                        } else {
                            "Result: true"
                        }
                    false -> {
                        val failedCount = nodes.count { it.passed == false }
                        if (failedCount > 0) {
                            "Result: false ($failedCount failing node${if (failedCount == 1) "" else "s"})"
                        } else if (nodes.isNotEmpty()) {
                            "Result: false (${nodes.size} evaluated node${if (nodes.size == 1) "" else "s"})"
                        } else {
                            "Result: false"
                        }
                    }
                    null ->
                        if (nodes.isNotEmpty()) {
                            "Found ${nodes.size} matching node${if (nodes.size == 1) "" else "s"}"
                        } else {
                            raw.lines().firstOrNull()?.take(120) ?: "Query executed"
                        }
                }
            return ExecuteQueryResponseJSON(
                result = raw,
                verdict = verdict,
                summary = summary,
                nodes = nodes,
                graph = graph,
                pathCount = collectedPaths.size,
            )
        }

        // Plain Node or Collection<Node> return values
        val plainNodes =
            when (value) {
                is Node -> listOf(value)
                is Iterable<*> -> value.filterIsInstance<Node>()
                else -> emptyList()
            }
        if (plainNodes.isNotEmpty()) {
            val mapped =
                plainNodes
                    .map { node ->
                        val target = (node as? OverlayNode)?.underlyingNode ?: node
                        QueryResultNodeJSON(
                            nodeId = target.id.toString(),
                            name = node.name.localName.ifBlank { target.name.localName },
                            type = node.javaClass.simpleName,
                            fileName = target.location?.artifactLocation?.uri?.path,
                            startLine = target.location?.region?.startLine,
                            code =
                                (target.code ?: target.name.localName)
                                    .trim()
                                    .lines()
                                    .firstOrNull()
                                    ?.take(140),
                        )
                    }
                    .distinctBy { it.nodeId }
                    .take(50)
            return ExecuteQueryResponseJSON(
                result = raw,
                verdict = "findings",
                summary = "Found ${mapped.size} matching node${if (mapped.size == 1) "" else "s"}",
                nodes = mapped,
            )
        }

        if (value is Boolean) {
            return ExecuteQueryResponseJSON(
                result = raw,
                verdict = if (value) "pass" else "fail",
                summary = "Result: $value",
            )
        }

        return ExecuteQueryResponseJSON(
            result = raw,
            verdict = "info",
            summary = raw.lines().firstOrNull()?.take(120) ?: "Query executed",
        )
    }

    /**
     * Adds a new [Concept] node as an [OverlayNode] to an existing node in the analysis result. The
     * DFG edges can be configured to connect the new concept node to the existing node.
     *
     * @param request The request containing node ID, concept name and configuration parameters
     *   (connect DFG)
     * @throws IllegalStateException if no analysis result exists
     * @throws IllegalArgumentException if the target node is not found or the concept name is
     *   invalid
     */
    fun addConcept(request: ConceptRequestJSON) {
        val analysisResult =
            this.analysisResult ?: throw IllegalStateException("No analysis result found.")

        val node =
            analysisResult.components
                .flatMap { it.translationUnits }
                .flatMap { it.cpgTU.nodes }
                .singleOrNull { it.id == request.nodeId }
                ?: throw IllegalArgumentException("Unique target node not found.")

        val concept =
            node
                .conceptBuildHelper(
                    name = request.conceptName,
                    underlyingNode = node,
                    constructorArguments =
                        request.constructorArgs?.associate { it.argumentName to it.argumentValue }
                            ?: emptyMap(),
                    connectDFGUnderlyingNodeToConcept = request.addDFGToConcept,
                    connectDFGConceptToUnderlyingNode = request.addDFGFromConcept,
                )
                .also { newConceptNodes += it }

        // Build the new persisted concept entry and store it, so we can export it later
        newPersistedConcepts += request.buildPersistedConcept(concept)
        sliceCache.clear()
    }

    /**
     * Exports all new [Concept] nodes (added via [addConcept] and thus stored in [newConceptNodes])
     * as a YAML string.
     */
    fun exportPersistedConcepts(): String {
        val concepts = PersistedConcepts(concepts = newPersistedConcepts)
        return ObjectMapper(YAMLFactory())
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(SerializationFeature.WRITE_NULL_MAP_VALUES)
            .writeValueAsString(concepts)
    }

    /**
     * Extracts the nodes from the given translation unit. If [overlayNodes] is true, it extracts
     * the overlay nodes, otherwise it extracts the AST nodes.
     */
    private fun extractNodes(tu: TranslationUnit, overlayNodes: Boolean): List<NodeJSON> {
        return if (overlayNodes) {
            tu.nodes.mapFlatMapped({ it.overlays }) { it.toJSON() }
        } else {
            tu.declarations.map { it.toJSON() } + tu.statements.map { it.toJSON() }
        }
    }

    companion object {
        /** Creates a new [ConsoleService] instance from the given [AnalysisResult]. */
        fun fromAnalysisResult(result: AnalysisResult): ConsoleService {
            val service = ConsoleService()
            service.analysisResult = result.toJSON()
            service.lastProject = result.project
            // Populate QueryTree cache for lazy loading
            service.populateQueryTreeCache(result.requirementsResults)

            return service
        }
    }
}
