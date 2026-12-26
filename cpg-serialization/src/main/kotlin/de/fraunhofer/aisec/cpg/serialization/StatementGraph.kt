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
package de.fraunhofer.aisec.cpg.serialization

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.BranchingNode
import de.fraunhofer.aisec.cpg.graph.OverlayNode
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
import de.fraunhofer.aisec.cpg.graph.expressions.Conditional
import de.fraunhofer.aisec.cpg.graph.expressions.DoWhile
import de.fraunhofer.aisec.cpg.graph.expressions.MemoryAddress
import de.fraunhofer.aisec.cpg.graph.expressions.OperatorCall
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.ShortCircuitOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Synchronized
import de.fraunhofer.aisec.cpg.graph.expressions.Try
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import java.util.IdentityHashMap
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/*
 * The graph of statements the console shows for a slice: the nodes of the slice grouped by their
 * statements, limited to the statements a number of hops away from the statement of its root.
 */

/** Upper bound for the statements of a graph, so that hub statements do not blow up the view. */
private const val MAX_STATEMENTS = 80

/** The kind of a statement of a [StatementGraphJSON]. */
enum class StatementKind {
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

/** The kind of a [StatementDependenceJSON]. */
enum class StatementDependenceKind {
    DATA,
    CONTROL,
    /** From the statement of the node an overlay is attached to, to the overlay. */
    OVERLAY,
}

/**
 * A statement of a [StatementGraphJSON]: the nodes of a slice grouped by the statement that
 * contains them (see [enclosingStatement]). Its ID, code and start line are those of [node].
 *
 * @property endLine The last line of the statement. For an if, a loop, a switch or a catch clause:
 *   the last line of its header, without its body.
 * @property depth The number of hops from the statement of the root of the slice.
 * @property hiddenStatements The number of statements further away that are not shown because of
 *   the hop limit, so that the UI can offer to expand it.
 * @property overlays The concepts and operations attached to the nodes of the statement.
 * @property unresolved Whether the statement has a call whose target is unknown.
 * @property external Whether the statement has a call to code that is not analysed. For a stub: the
 *   code is not part of the analysis at all.
 * @property warning Whether the analysis could not handle the code of the statement.
 */
@Serializable
data class StatementJSON(
    val kind: StatementKind,
    val node: NodeJSON,
    val endLine: Int,
    val depth: Int,
    val hiddenStatements: Int,
    val overlays: List<NodeJSON>,
    val unresolved: Boolean,
    val external: Boolean,
    val warning: Boolean,
)

/**
 * A dependence between two statements of a [StatementGraphJSON], from the statement that is
 * depended on to the one that depends on it. [from] and [to] are the IDs of their nodes.
 *
 * @property label For data dependences the name of the variable, for control dependences `true` or
 *   `false` for the branch of the condition.
 * @property fromPart The node of the [from] statement the dependence starts at, if it is not the
 *   statement itself.
 * @property toPart The node of the [to] statement the dependence ends at, if it is not the
 *   statement itself.
 */
@Serializable
data class StatementDependenceJSON(
    @Serializable(with = UuidSerializer::class) val from: Uuid,
    @Serializable(with = UuidSerializer::class) val to: Uuid,
    val kind: StatementDependenceKind,
    val label: String?,
    val fromPart: NodeJSON? = null,
    val toPart: NodeJSON? = null,
)

/**
 * The graph of statements the console shows for a slice (see [toStatementGraph]).
 *
 * @property root The ID of the node of the statement the slice starts from.
 * @property function The function the slice is limited to.
 * @property hiddenStatements The number of distinct statements one hop further away that are not
 *   shown.
 * @property truncated Whether statements are missing because of an upper bound.
 */
@Serializable
data class StatementGraphJSON(
    @Serializable(with = UuidSerializer::class) val root: Uuid,
    val direction: SliceDirection,
    val hops: Int,
    val function: NodeJSON?,
    val nodes: List<StatementJSON>,
    val edges: List<StatementDependenceJSON>,
    val hiddenStatements: Int = 0,
    val truncated: Boolean,
)

/**
 * How many statements around a statement affect it ([backward]) or are affected by it ([forward]),
 * without itself, and how many places outside of its function the slice leads to in each direction.
 */
@Serializable
data class SliceCountsJSON(
    val backward: Int,
    val forward: Int,
    val backwardOutside: Int,
    val forwardOutside: Int,
)

@Serializable
data class SliceStatement(
    val nodeId: String,
    val code: String,
    val fileName: String?,
    val startLine: Int,
    val depth: Int,
    val kind: StatementKind,
    val hiddenStatements: Int,
    val concepts: List<String>,
    val external: Boolean,
    val unresolved: Boolean,
)

@Serializable
data class NodeSliceDependence(
    val from: String,
    val to: String,
    val kind: StatementDependenceKind,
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
 *
 * The CPG has no type for statements, they are expressions as well; a statement is an expression in
 * the position of a statement, e.g. an element of [Block.statements]. A node belongs to the
 * statement whose subtree contains it without a statement in between: the condition of an if or a
 * loop (and the initializer and iteration of a for loop) belongs to it, while its body consists of
 * statements of their own. Likewise, a variable and its initializer belong to the statement that
 * declares it, and the parameters of a function to the function, its header. An overlay, e.g. a
 * concept, belongs to the statement of its underlying node.
 */
fun Node.enclosingStatement(): Node {
    var current: Node = (this as? OverlayNode)?.underlyingNode ?: this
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

/** Whether this statement is shown as a branch. */
val Node.isBranching: Boolean
    get() = this is BranchingNode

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
fun attachOverlays(
    nodes: Collection<Node>,
    edges: List<StatementDependenceJSON>,
): List<StatementDependenceJSON> {
    val ids = nodes.map { it.id }.toSet()
    val links =
        nodes
            .filter { it.isConceptOverlay }
            .mapNotNull { overlay ->
                val statement =
                    (overlay as OverlayNode).underlyingNode?.enclosingStatement()
                        ?: return@mapNotNull null
                val from = statement.id
                if (from in ids) from to overlay.id else null
            }
    val linked = links.flatMap { (a, b) -> listOf(a to b, b to a) }.toSet()
    return edges.filter { (it.from to it.to) !in linked } +
        links.map { (from, to) ->
            StatementDependenceJSON(from, to, StatementDependenceKind.OVERLAY, null)
        }
}

fun Node.toStatementJSON(kind: StatementKind, depth: Int, hiddenStatements: Int): StatementJSON {
    // Stubs are shown as they are, without everything they contain
    val members = if (kind == StatementKind.STUB) listOf(this) else statementMembers()
    val statuses = members.filterIsInstance<Call>().filter { it !is OperatorCall }.map { it.status }
    // Nodes without code of their own, e.g. inferred ones, show their name
    val node = toRefJSON().let { if (it.code.isEmpty()) it.copy(code = name.localName) else it }
    // Compound headers (branches, functions, try, synchronized) highlight only their header
    // line(s),
    // not the entire body
    val endLine =
        when {
            this is DoWhile || this is Function || this is Try -> node.startLine
            this is Synchronized -> expression?.location?.region?.endLine
            // They branch, but have no body to leave out of the highlight
            this is ShortCircuitOperator || this is Conditional -> location?.region?.endLine
            isBranching -> (this as? BranchingNode)?.branchedBy?.location?.region?.endLine
            else -> location?.region?.endLine
        }
    val overlay = kind == StatementKind.OVERLAY
    return StatementJSON(
        kind = kind,
        node = node,
        endLine = maxOf(endLine ?: node.startLine, node.startLine),
        depth = depth,
        hiddenStatements = hiddenStatements,
        overlays =
            if (overlay) emptyList()
            else
                members
                    .flatMap { it.overlays }
                    .filter { it.isConceptOverlay }
                    .map { it.toRefJSON() },
        unresolved = statuses.any { it == CallStatus.UNRESOLVED },
        external =
            if (kind == StatementKind.STUB) isInferred || location == null
            else statuses.any { it == CallStatus.EXTERNAL },
        warning = members.any { it is ProblemNode },
    )
}

private fun DependenceType.toDependenceKind(): StatementDependenceKind =
    when (this) {
        DependenceType.DATA -> StatementDependenceKind.DATA
        DependenceType.CONTROL -> StatementDependenceKind.CONTROL
    }

private fun SliceDependence.edgeLabel(): String? =
    when (type) {
        DependenceType.CONTROL -> branch?.toString()
        DependenceType.DATA -> variable?.localName
    }

/**
 * Groups the nodes of this slice in its function by their statements (see [enclosingStatement]) and
 * keeps the statements up to [hops] dependences away from the statement of [Slice.root]. The nodes
 * of called functions ([Slice.calleeNodes]) are not shown. A dependence between nodes of two
 * statements is a dependence between the statements; the nodes outside of the function
 * ([Slice.boundary]) become stubs next to the statements that depend on them or that they depend
 * on.
 */
fun Slice.toStatementGraph(hops: Int): StatementGraphJSON {
    val statementOf = IdentityHashMap<Node, Node>()
    fun statementOf(node: Node): Node = statementOf.getOrPut(node) { node.enclosingStatement() }
    val rootStatement = statementOf(root)
    val stubIds = boundary.mapTo(HashSet()) { statementOf(it).id }

    // The dependences between statements. Only the nodes of the function and the boundary are
    // shown: the nodes of called functions are left out, the summaries of the dependences through
    // them connect the statements of the function instead. The memory the analysis models (e.g. the
    // value a parameter points to) is no code and not shown either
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
        kind: DependenceType,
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
                dependence.type,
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
                            DependenceType.DATA
                        else DependenceType.CONTROL
                    val label = outDep.edgeLabel() ?: dependence.edgeLabel()
                    recordDependence(from, target, kind, label, dependence.from, outDep.to)
                }
            }
        }
    }
    // The statements a statement leads to in the direction of the slice, by their IDs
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
            // The statements further away that are not shown, so that the UI can offer them
            val hidden =
                next[id].orEmpty().distinctBy { it.id }.count { !shown(it) && it.id !in stubIds }
            statement.toStatementJSON(
                when {
                    statement.isConceptOverlay -> StatementKind.OVERLAY
                    statement.isBranching -> StatementKind.BRANCH
                    else -> StatementKind.STATEMENT
                },
                depth,
                hidden,
            )
        } +
            stubs.values.map { it.toStatementJSON(StatementKind.STUB, hops + 1, 0) } +
            overlays.map { (overlay, statement) ->
                overlay.toStatementJSON(StatementKind.OVERLAY, depths.getValue(statement.id), 0)
            }
    val rawEdges =
        dependences.values
            .filter { shown(it.from) && shown(it.to) }
            .map {
                StatementDependenceJSON(
                    from = it.from.id,
                    to = it.to.id,
                    kind = it.kind.toDependenceKind(),
                    label = it.label,
                    fromPart =
                        if (it.kind == DependenceType.DATA) it.fromPart.asPartOf(it.from) else null,
                    toPart = if (it.kind == DependenceType.DATA) it.toPart.asPartOf(it.to) else null,
                )
            }
    return StatementGraphJSON(
        root = rootStatement.id,
        direction = direction,
        hops = hops,
        function = function?.toRefJSON(),
        nodes = graphNodes,
        edges = attachOverlays(statements.values + stubs.values + overlays.keys, rawEdges),
        hiddenStatements = hiddenStatements,
        truncated = truncated,
    )
}

/** A dependence between two statements, before it is turned into JSON. */
private class StatementDependence(
    val from: Node,
    val to: Node,
    val kind: DependenceType,
    val label: String?,
    val fromPart: Node,
    val toPart: Node,
)

/**
 * The graph of statements of the slice of [root]'s enclosing statement in [direction], see
 * [toStatementGraph] and [slice] for [graph] and [interprocedural].
 */
fun statementGraph(
    root: Node,
    direction: SliceDirection,
    hops: Int,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = true,
): StatementGraphJSON =
    root.enclosingStatement().slice(direction, graph, interprocedural).toStatementGraph(hops)

/** Alias for [statementGraph] used by the console and evidence graph endpoints. */
fun slice(
    root: Node,
    direction: SliceDirection,
    hops: Int,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = true,
): StatementGraphJSON = statementGraph(root, direction, hops, graph, interprocedural)

/** The counts of the graphs of both directions. [graph] provides the graph of a direction. */
fun sliceCounts(graph: (SliceDirection) -> StatementGraphJSON): SliceCountsJSON {
    val backward = graph(SliceDirection.BACKWARD).nodes
    val forward = graph(SliceDirection.FORWARD).nodes
    fun List<StatementJSON>.statements() =
        count { it.kind != StatementKind.STUB && it.kind != StatementKind.OVERLAY } - 1
    fun List<StatementJSON>.outside() = count { it.kind == StatementKind.STUB }
    return SliceCountsJSON(
        backward = backward.statements(),
        forward = forward.statements(),
        backwardOutside = backward.outside(),
        forwardOutside = forward.outside(),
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
    val overlays = json.nodes.filter { it.kind == StatementKind.OVERLAY }.map { it.node.id }.toSet()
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
                .filter { it.node.id !in overlays }
                .map {
                    SliceStatement(
                        nodeId = it.node.id.toString(),
                        code = it.node.code,
                        fileName = it.node.fileName,
                        startLine = it.node.startLine,
                        depth = it.depth,
                        kind = it.kind,
                        hiddenStatements = it.hiddenStatements,
                        concepts = it.overlays.map { overlay -> overlay.type }.distinct(),
                        external = it.external,
                        unresolved = it.unresolved,
                    )
                },
        dependences =
            json.edges
                .filter { it.from !in overlays && it.to !in overlays }
                .map {
                    NodeSliceDependence(it.from.toString(), it.to.toString(), it.kind, it.label)
                },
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
fun pathsGraph(
    paths: List<List<Node>>,
    kind: String,
    truncated: Boolean = false,
): StatementGraphJSON {
    val statements = linkedMapOf<Uuid, Node>()
    val depths = mutableMapOf<Uuid, Int>()
    val edges = linkedMapOf<Pair<Uuid, Uuid>, StatementDependenceJSON>()
    val edgeKind =
        if (kind == "dataflow") StatementDependenceKind.DATA else StatementDependenceKind.CONTROL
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
                StatementDependenceJSON(
                    from = from.statement.id,
                    to = to.statement.id,
                    kind = edgeKind,
                    label =
                        if (edgeKind == StatementDependenceKind.DATA) valueName(to.entry) else null,
                    fromPart =
                        if (edgeKind == StatementDependenceKind.DATA)
                            from.exit.asPartOf(from.statement)
                        else null,
                    toPart =
                        if (edgeKind == StatementDependenceKind.DATA)
                            to.entry.asPartOf(to.statement)
                        else null,
                ),
            )
        }
    }
    val root = paths.firstOrNull()?.lastOrNull()
    val rootStatement = root?.let { if (it.location == null) it else it.enclosingStatement() }
    val overlays = overlaysOf(statements.values)
    return StatementGraphJSON(
        root = rootStatement?.id ?: Uuid.NIL,
        direction = SliceDirection.BACKWARD,
        hops = paths.maxOfOrNull { it.size } ?: 0,
        function = null,
        nodes =
            statements.values.map {
                val nodeKind =
                    when {
                        it.isConceptOverlay -> StatementKind.OVERLAY
                        it.location == null || it.isInferred -> StatementKind.STUB
                        it.isBranching -> StatementKind.BRANCH
                        else -> StatementKind.STATEMENT
                    }
                it.toStatementJSON(nodeKind, depths.getValue(it.id), 0)
            } +
                overlays.map { (overlay, statement) ->
                    overlay.toStatementJSON(StatementKind.OVERLAY, depths.getValue(statement.id), 0)
                },
        edges = attachOverlays(statements.values + overlays.keys, edges.values.toList()),
        truncated = truncated,
    )
}

/**
 * The union of [graphs] of statements, e.g. of the slices and paths a question to the agent led to.
 */
fun mergeGraphs(graphs: List<StatementGraphJSON>): StatementGraphJSON {
    val nodes = LinkedHashMap<Uuid, StatementJSON>()
    val edges = LinkedHashMap<List<Any?>, StatementDependenceJSON>()
    for (graph in graphs) {
        for (node in graph.nodes) {
            nodes.merge(node.node.id, node) { known, other ->
                known.copy(hiddenStatements = minOf(known.hiddenStatements, other.hiddenStatements))
            }
        }
        for (edge in graph.edges) {
            edges.putIfAbsent(listOf(edge.from, edge.to, edge.kind, edge.label), edge)
        }
    }
    val first = graphs.firstOrNull()
    return StatementGraphJSON(
        root = first?.root ?: Uuid.NIL,
        direction = first?.direction ?: SliceDirection.BACKWARD,
        hops = graphs.maxOfOrNull { it.hops } ?: 0,
        function = null,
        nodes = nodes.values.toList(),
        edges = edges.values.toList(),
        truncated = graphs.any { it.truncated },
    )
}
