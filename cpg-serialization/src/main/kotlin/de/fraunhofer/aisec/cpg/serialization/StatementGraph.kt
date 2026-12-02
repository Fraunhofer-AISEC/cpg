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
package de.fraunhofer.aisec.cpg.serialization

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Namespace
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.CatchClause
import de.fraunhofer.aisec.cpg.graph.expressions.DoWhile
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Label
import de.fraunhofer.aisec.cpg.graph.expressions.Loop
import de.fraunhofer.aisec.cpg.graph.expressions.MemoryAddress
import de.fraunhofer.aisec.cpg.graph.expressions.OperatorCall
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Switch
import de.fraunhofer.aisec.cpg.graph.expressions.Synchronized
import de.fraunhofer.aisec.cpg.graph.expressions.Try
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import java.util.IdentityHashMap
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/*
 * The graph of statements the console shows next to the code, for slices (see Slicing.kt) and for
 * the paths the tools of the agent find: the JSON models and how nodes are aggregated to statements.
 */

/** Upper bound for the statements of a graph, so that hub statements do not blow up the view. */
private const val MAX_STATEMENTS = 80

enum class GraphNodeKind {
    /** A plain statement. */
    STATEMENT,
    /** A statement that branches, i.e. an if, a loop, a switch or a catch clause. */
    BRANCH,
    /** Code outside of the function of the slice, in another file or not analysed at all. */
    STUB,
    /**
     * A concept or operation that the dependences pass through. Its node is labelled like the
     * overlays of a node ([toRefJSON]), its code and lines are those of the node it is attached to.
     */
    OVERLAY,
}

enum class GraphEdgeKind {
    DATA,
    CONTROL,
    /** From the statement of the node an overlay is attached to, to the overlay. */
    OVERLAY,
}

/**
 * A statement of a graph of statements, e.g. a slice. The nodes of the graph (references, literals,
 * calls, ...) are aggregated to the statement that contains them.
 */
@Serializable
data class GraphNodeJSON(
    val id: String,
    val kind: GraphNodeKind,
    val node: NodeJSON,
    val startLine: Int,
    val endLine: Int,
    val code: String,
    val depth: Int,
    val more: Int,
    val overlays: List<NodeJSON>,
    val unresolved: Boolean,
    val external: Boolean,
    val warning: Boolean,
)

/**
 * A dependence between two statements, from the statement that is depended on to the one that
 * depends on it.
 */
@Serializable
data class GraphEdgeJSON(
    val from: String,
    val to: String,
    val kind: GraphEdgeKind,
    val label: String?,
    val fromPart: NodeJSON? = null,
    val toPart: NodeJSON? = null,
)

/**
 * A graph of statements: a slice (the statements that affect a statement or are affected by it) or
 * the statements of paths a tool found.
 */
@Serializable
data class GraphSliceJSON(
    val root: String,
    val direction: SliceDirection,
    val hops: Int,
    /** The function the slice is limited to */
    val function: NodeJSON?,
    val nodes: List<GraphNodeJSON>,
    val edges: List<GraphEdgeJSON>,
    /** The number of distinct statements one hop further away that are not shown */
    val more: Int = 0,
    /** Whether statements are missing because the slice reached the upper bound of nodes */
    val truncated: Boolean,
)

/** How many statements around a statement are affected by it or affect it, without itself. */
@Serializable data class SliceCountsJSON(val backward: Int, val forward: Int)

@Serializable
data class SliceStatement(
    val nodeId: String,
    val code: String,
    val fileName: String?,
    val startLine: Int,
    val depth: Int,
    val kind: GraphNodeKind,
    val more: Int,
    val concepts: List<String>,
    val external: Boolean,
    val unresolved: Boolean,
)

@Serializable
data class NodeSliceDependence(
    val from: String,
    val to: String,
    val kind: GraphEdgeKind,
    val label: String?,
)

@Serializable
data class NodeSlice(
    val kind: String,
    val description: String,
    val start: NodeInfo,
    val graph: DependenceGraph,
    val direction: SliceDirection,
    val hops: Int,
    val interprocedural: Boolean,
    val statements: List<SliceStatement>,
    val dependences: List<NodeSliceDependence>,
    val truncated: Boolean,
)

/**
 * Whether this node is the body of [parent], e.g. the then branch of an if, the body of a loop, of
 * a catch clause, of a synchronized block, of a label or of a function.
 */
private fun Node.isBodyOf(parent: Node): Boolean =
    when (parent) {
        is IfElse -> this === parent.thenStatement || this === parent.elseStatement
        is Loop -> this === parent.statement || this === parent.elseStatement
        is Switch -> this === parent.statement
        is CatchClause -> this === parent.body
        is Function -> this === parent.body
        is Synchronized -> this === parent.block
        is Label -> this === parent.subStatement
        else -> false
    }

/**
 * Whether this node stands in the position of a statement in [parent]: as an element of the
 * statements or declarations of a block, a translation unit, a namespace or a record, as a body
 * (see [isBodyOf]), or as a clause or block of a try statement.
 */
private fun Node.isStatementIn(parent: Node): Boolean =
    when (parent) {
        is Block,
        is TranslationUnit,
        is Namespace,
        is Record -> true
        is Try -> this is CatchClause || this is Block
        else -> isBodyOf(parent)
    }

/**
 * The statement a node belongs to: the node itself or the ancestor that stands in the position of a
 * statement (see [isStatementIn]).
 */
fun Node.enclosingStatement(): Node {
    var current: Node = this
    while (true) {
        val parent = current.astParent ?: return current
        when {
            current.isStatementIn(parent) -> return current
            // The parameters of a function, and everything in them, belong to its header
            parent is Function -> return parent
        }
        current = parent
    }
}

/** The nodes of a statement, without the statements nested in it, e.g. in its body. */
fun Node.statementMembers(): List<Node> =
    (this as? AstNode)?.allChildren<Node>(
        stopAtNode = { it !== this && it.astParent?.let(it::isStatementIn) == true }
    ) ?: listOf(this)

val Node.isBranching: Boolean
    get() = this is IfElse || this is Loop || this is Switch || this is CatchClause

/** This node as a part of [statement], or `null` if it is the statement itself. */
fun Node.asPartOf(statement: Node): NodeJSON? = if (this === statement) null else toRefJSON()

/** Whether this is a concept or an operation, which a graph shows as an overlay. */
val Node.isConceptOverlay: Boolean
    get() = this is Concept || this is Operation

/**
 * The concepts and operations attached to the nodes of [statements] that are not part of them, each
 * with its statement.
 */
fun overlaysOf(statements: Collection<Node>): Map<Node, Node> {
    val known = statements.map { it.id }.toSet()
    val overlays = LinkedHashMap<Node, Node>()
    for (statement in statements) {
        if (statement.isConceptOverlay) continue
        for (member in statement.statementMembers()) {
            member.overlays
                .filter { it.isConceptOverlay && it.id !in known }
                .forEach { overlays.putIfAbsent(it, statement) }
        }
    }
    return overlays
}

/**
 * The [edges] of a graph with its overlays linked to the statement of the node they are attached
 * to, if the statement is part of the graph.
 */
fun attachOverlays(nodes: Collection<Node>, edges: List<GraphEdgeJSON>): List<GraphEdgeJSON> {
    val ids = nodes.map { it.id.toString() }.toSet()
    val links =
        nodes
            .filter { it.isConceptOverlay }
            .mapNotNull { overlay ->
                val statement =
                    (overlay as OverlayNode).underlyingNode?.enclosingStatement()
                        ?: return@mapNotNull null
                val from = statement.id.toString()
                if (from in ids) from to overlay.id.toString() else null
            }
    val linked = links.flatMap { (a, b) -> listOf(a to b, b to a) }.toSet()
    return edges.filter { (it.from to it.to) !in linked } +
        links.map { (from, to) -> GraphEdgeJSON(from, to, GraphEdgeKind.OVERLAY, null) }
}

fun Node.toGraphNode(kind: GraphNodeKind, depth: Int, more: Int): GraphNodeJSON {
    // Stubs are shown as they are, without everything they contain
    val members = if (kind == GraphNodeKind.STUB) listOf(this) else statementMembers()
    val statuses = members.filterIsInstance<Call>().filter { it !is OperatorCall }.map { it.status }
    val ref = toRefJSON()
    val startLine = ref.startLine
    // Compound headers (branches, functions, try, synchronized) highlight only their header
    // line(s),
    // not the entire body
    val endLine =
        when {
            this is DoWhile || this is Function || this is Try -> startLine
            this is Synchronized -> expression?.location?.region?.endLine
            isBranching -> (this as? BranchingNode)?.branchedBy?.location?.region?.endLine
            else -> location?.region?.endLine
        }
    val overlay = kind == GraphNodeKind.OVERLAY
    return GraphNodeJSON(
        id = id.toString(),
        kind = kind,
        node = ref,
        startLine = startLine,
        endLine = maxOf(endLine ?: startLine, startLine),
        code = ref.code.ifEmpty { name.localName },
        depth = depth,
        more = more,
        overlays =
            if (overlay) emptyList()
            else
                members
                    .flatMap { it.overlays }
                    .filter { it.isConceptOverlay }
                    .map { it.toRefJSON() },
        unresolved = statuses.any { it == CallStatus.UNRESOLVED },
        external =
            if (kind == GraphNodeKind.STUB) isInferred || location == null
            else statuses.any { it == CallStatus.EXTERNAL },
        warning = members.any { it is ProblemNode },
    )
}

private fun DependenceType.toEdgeKind(): GraphEdgeKind =
    when (this) {
        DependenceType.DATA -> GraphEdgeKind.DATA
        DependenceType.CONTROL -> GraphEdgeKind.CONTROL
    }

private fun SliceDependence.edgeLabel(): String? =
    when (type) {
        DependenceType.CONTROL -> branch?.toString()
        DependenceType.DATA -> variable
    }

/**
 * Groups the nodes of this slice by their statements (see [enclosingStatement]) and keeps the
 * statements up to [hops] dependences away from the statement of [Slice.root].
 */
fun Slice.toStatementGraph(hops: Int): GraphSliceJSON {
    val statementOf = IdentityHashMap<Node, Node>()
    fun statementOf(node: Node): Node = statementOf.getOrPut(node) { node.enclosingStatement() }
    val rootStatement = statementOf(root)
    val stubIds = boundary.mapTo(HashSet()) { statementOf(it).id }

    val shownNodes =
        identitySetOf<Node>().apply {
            addAll(nodes)
            addAll(boundary)
            removeIf { it is MemoryAddress }
        }
    val visibleDependences =
        this.dependences.filter { it.from in shownNodes && it.to in shownNodes }
    val blockOut = HashMap<Uuid, MutableList<SliceDependence>>()
    for (dependence in visibleDependences) {
        val from = statementOf(dependence.from)
        if (from is Block && from !== statementOf(dependence.to)) {
            blockOut.getOrPut(from.id) { mutableListOf() } += dependence
        }
    }

    val dependences = LinkedHashMap<List<Any?>, StatementDependence>()
    fun recordDependence(
        from: Node,
        to: Node,
        kind: GraphEdgeKind,
        label: String?,
        fromPart: Node,
        toPart: Node,
    ) {
        if (from === to) return
        dependences.putIfAbsent(
            listOf(from.id, to.id, kind, label),
            StatementDependence(from, to, kind, label, fromPart, toPart),
        )
    }

    for (dependence in visibleDependences) {
        val from = statementOf(dependence.from)
        val to = statementOf(dependence.to)
        if (from is Block) continue
        if (to !is Block) {
            recordDependence(
                from,
                to,
                dependence.type.toEdgeKind(),
                dependence.edgeLabel(),
                dependence.from,
                dependence.to,
            )
            continue
        }
        // Bridge dependences that pass through an expression block (e.g. Rust/Kotlin blocks)
        val visitedBlocks = hashSetOf(to.id)
        val blockQueue = ArrayDeque(listOf(to))
        while (blockQueue.isNotEmpty()) {
            val block = blockQueue.removeFirst()
            for (outDep in blockOut[block.id].orEmpty()) {
                val target = statementOf(outDep.to)
                if (target is Block) {
                    if (visitedBlocks.add(target.id)) blockQueue.addLast(target)
                } else {
                    val kind =
                        if (
                            dependence.type == DependenceType.DATA ||
                                outDep.type == DependenceType.DATA
                        )
                            GraphEdgeKind.DATA
                        else GraphEdgeKind.CONTROL
                    val label = outDep.edgeLabel() ?: dependence.edgeLabel()
                    recordDependence(from, target, kind, label, dependence.from, outDep.to)
                }
            }
        }
    }

    val next = HashMap<Uuid, MutableList<Node>>()
    for (dependence in dependences.values) {
        val (here, there) =
            if (direction == SliceDirection.BACKWARD) dependence.to to dependence.from
            else dependence.from to dependence.to
        next.getOrPut(here.id) { mutableListOf() } += there
    }

    val depths = LinkedHashMap<Uuid, Int>()
    val statements = LinkedHashMap<Uuid, Node>()
    depths[rootStatement.id] = 0
    statements[rootStatement.id] = rootStatement
    var truncated = this.truncated
    val queue = ArrayDeque(listOf(rootStatement))
    while (queue.isNotEmpty()) {
        val statement = queue.removeFirst()
        val depth = depths.getValue(statement.id)
        if (depth == hops) continue
        for (other in next[statement.id].orEmpty()) {
            if (other.id in depths || other.id in stubIds) continue
            if (depths.size >= MAX_STATEMENTS) {
                truncated = true
                continue
            }
            depths[other.id] = depth + 1
            statements[other.id] = other
            queue.addLast(other)
        }
    }
    val stubs = LinkedHashMap<Uuid, Node>()
    for (id in depths.keys) {
        next[id].orEmpty().filter { it.id in stubIds }.forEach { stubs[it.id] = it }
    }

    val shown = { node: Node -> node.id in depths || node.id in stubs }
    val hiddenStatements =
        depths.keys
            .asSequence()
            .flatMap { next[it].orEmpty().asSequence() }
            .filter { !shown(it) && it.id !in stubIds }
            .mapTo(HashSet()) { it.id }
            .size
    val overlays = overlaysOf(statements.values)
    val graphNodes =
        depths.map { (id, depth) ->
            val statement = statements.getValue(id)
            val more =
                next[id].orEmpty().distinctBy { it.id }.count { !shown(it) && it.id !in stubIds }
            statement.toGraphNode(
                when {
                    statement.isConceptOverlay -> GraphNodeKind.OVERLAY
                    statement.isBranching -> GraphNodeKind.BRANCH
                    else -> GraphNodeKind.STATEMENT
                },
                depth,
                more,
            )
        } +
            stubs.values.map { it.toGraphNode(GraphNodeKind.STUB, hops + 1, 0) } +
            overlays.map { (overlay, statement) ->
                overlay.toGraphNode(GraphNodeKind.OVERLAY, depths.getValue(statement.id), 0)
            }
    val rawEdges =
        dependences.values
            .filter { shown(it.from) && shown(it.to) }
            .map {
                GraphEdgeJSON(
                    from = it.from.id.toString(),
                    to = it.to.id.toString(),
                    kind = it.kind,
                    label = it.label,
                    fromPart = it.fromPart.asPartOf(it.from),
                    toPart = it.toPart.asPartOf(it.to),
                )
            }
    return GraphSliceJSON(
        root = rootStatement.id.toString(),
        direction = direction,
        hops = hops,
        function = function?.toRefJSON(),
        nodes = graphNodes,
        edges = attachOverlays(statements.values + stubs.values + overlays.keys, rawEdges),
        more = hiddenStatements,
        truncated = truncated,
    )
}

/** A dependence between two statements, before it is turned into JSON. */
private class StatementDependence(
    val from: Node,
    val to: Node,
    val kind: GraphEdgeKind,
    val label: String?,
    val fromPart: Node,
    val toPart: Node,
)

/**
 * The graph of statements of the slice of [root]'s enclosing statement in [direction], see
 * [toStatementGraph].
 */
fun statementGraph(
    root: Node,
    direction: SliceDirection,
    hops: Int,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = true,
): GraphSliceJSON =
    root.enclosingStatement().slice(direction, graph, interprocedural).toStatementGraph(hops)

/** Alias for [statementGraph] used by the console and evidence graph endpoints. */
fun slice(
    root: Node,
    direction: SliceDirection,
    hops: Int,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = true,
): GraphSliceJSON = statementGraph(root, direction, hops, graph, interprocedural)

/** The number of statements in the graphs of [root] in each direction, without its own. */
fun sliceCounts(root: Node, hops: Int, interprocedural: Boolean = true): SliceCountsJSON {
    fun count(direction: SliceDirection) =
        statementGraph(root, direction, hops, DependenceGraph.PDG, interprocedural).nodes.count {
            it.kind != GraphNodeKind.OVERLAY
        } - 1
    return SliceCountsJSON(
        backward = count(SliceDirection.BACKWARD),
        forward = count(SliceDirection.FORWARD),
    )
}

/**
 * The slice around [root] (see [slice]) as a [NodeSlice]. The concepts and operations are named at
 * their statements instead of being statements of their own.
 */
fun nodeSlice(
    root: Node,
    direction: SliceDirection,
    hops: Int,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = true,
): NodeSlice {
    val json = slice(root, direction, hops, graph, interprocedural)
    val overlays = json.nodes.filter { it.kind == GraphNodeKind.OVERLAY }.map { it.id }.toSet()
    val code = root.code?.lineSequence()?.firstOrNull()?.trim() ?: root.name.localName
    val backward = direction == SliceDirection.BACKWARD
    val description =
        when (graph) {
            DependenceGraph.PDG -> if (backward) "what affects `$code`" else "what `$code` affects"
            DependenceGraph.DFG ->
                if (backward) "where the data of `$code` comes from"
                else "where the data of `$code` goes to"
            DependenceGraph.CDG ->
                if (backward) "which conditions decide whether `$code` runs"
                else "what runs depending on `$code`"
        }
    return NodeSlice(
        kind = "slice",
        description = description,
        start = NodeInfo(root),
        graph = graph,
        direction = direction,
        hops = hops,
        interprocedural = interprocedural,
        statements =
            json.nodes
                .filter { it.id !in overlays }
                .map {
                    SliceStatement(
                        nodeId = it.id,
                        code = it.code,
                        fileName = it.node.fileName,
                        startLine = it.startLine,
                        depth = it.depth,
                        kind = it.kind,
                        more = it.more,
                        concepts = it.overlays.map { overlay -> overlay.type }.distinct(),
                        external = it.external,
                        unresolved = it.unresolved,
                    )
                },
        dependences =
            json.edges
                .filter { it.from !in overlays && it.to !in overlays }
                .map { NodeSliceDependence(it.from, it.to, it.kind, it.label) },
        truncated = json.truncated,
    )
}

/** The name a value has when it reaches [node], to label the edge to its statement. */
private fun valueName(node: Node): String? =
    when (node) {
        is Reference,
        is ValueDeclaration -> node.name.localName.ifEmpty { null }
        else -> null
    }

/**
 * The statements of [paths] and the steps between them, in the format of a slice so that the
 * console shows them like one.
 */
fun pathsGraph(paths: List<List<Node>>, kind: String): GraphSliceJSON {
    val statements = linkedMapOf<Uuid, Node>()
    val depths = mutableMapOf<Uuid, Int>()
    val edges = linkedMapOf<Pair<Uuid, Uuid>, GraphEdgeJSON>()
    val edgeKind = if (kind == "dataflow") GraphEdgeKind.DATA else GraphEdgeKind.CONTROL
    class Step(val statement: Node, val entry: Node, var exit: Node)
    for (path in paths) {
        val steps = mutableListOf<Step>()
        for (node in path) {
            val statement = if (node.location == null) node else node.enclosingStatement()
            val last = steps.lastOrNull()
            if (last?.statement === statement) last.exit = node
            else steps += Step(statement, node, node)
        }
        steps.forEachIndexed { i, step ->
            statements.putIfAbsent(step.statement.id, step.statement)
            val depth = steps.size - 1 - i
            depths[step.statement.id] = minOf(depths[step.statement.id] ?: depth, depth)
        }
        steps.zipWithNext().forEach { (from, to) ->
            val key = from.statement.id to to.statement.id
            edges.putIfAbsent(
                key,
                GraphEdgeJSON(
                    from = from.statement.id.toString(),
                    to = to.statement.id.toString(),
                    kind = edgeKind,
                    label = if (edgeKind == GraphEdgeKind.DATA) valueName(to.entry) else null,
                    fromPart = from.exit.asPartOf(from.statement),
                    toPart = to.entry.asPartOf(to.statement),
                ),
            )
        }
    }
    val root = paths.firstOrNull()?.lastOrNull()
    val rootStatement = root?.let { if (it.location == null) it else it.enclosingStatement() }
    val overlays = overlaysOf(statements.values)
    return GraphSliceJSON(
        root = rootStatement?.id?.toString() ?: "",
        direction = SliceDirection.BACKWARD,
        hops = paths.maxOfOrNull { it.size } ?: 0,
        function = null,
        nodes =
            statements.values.map {
                val nodeKind =
                    when {
                        it.isConceptOverlay -> GraphNodeKind.OVERLAY
                        it.location == null || it.isInferred -> GraphNodeKind.STUB
                        it.isBranching -> GraphNodeKind.BRANCH
                        else -> GraphNodeKind.STATEMENT
                    }
                it.toGraphNode(nodeKind, depths.getValue(it.id), 0)
            } +
                overlays.map { (overlay, statement) ->
                    overlay.toGraphNode(GraphNodeKind.OVERLAY, depths.getValue(statement.id), 0)
                },
        edges = attachOverlays(statements.values + overlays.keys, edges.values.toList()),
        truncated = false,
    )
}

/**
 * The union of [graphs] of statements, e.g. of the slices and paths a question to the agent led to.
 */
fun mergeGraphs(graphs: List<GraphSliceJSON>): GraphSliceJSON {
    val nodes = LinkedHashMap<String, GraphNodeJSON>()
    val edges = LinkedHashMap<List<Any?>, GraphEdgeJSON>()
    for (graph in graphs) {
        for (node in graph.nodes) {
            nodes.merge(node.id, node) { known, other ->
                known.copy(more = minOf(known.more, other.more))
            }
        }
        for (edge in graph.edges) {
            edges.putIfAbsent(listOf(edge.from, edge.to, edge.kind, edge.label), edge)
        }
    }
    val first = graphs.firstOrNull()
    return GraphSliceJSON(
        root = first?.root ?: "",
        direction = first?.direction ?: SliceDirection.BACKWARD,
        hops = graphs.maxOfOrNull { it.hops } ?: 0,
        function = null,
        nodes = nodes.values.toList(),
        edges = edges.values.toList(),
        truncated = graphs.any { it.truncated },
    )
}
