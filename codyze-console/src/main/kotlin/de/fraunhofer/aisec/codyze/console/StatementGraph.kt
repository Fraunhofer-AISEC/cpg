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

import de.fraunhofer.aisec.cpg.graph.*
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
import de.fraunhofer.aisec.cpg.serialization.CallStatus
import de.fraunhofer.aisec.cpg.serialization.DependenceGraph
import de.fraunhofer.aisec.cpg.serialization.NodeJSON
import de.fraunhofer.aisec.cpg.serialization.Slice
import de.fraunhofer.aisec.cpg.serialization.SliceDependence
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import de.fraunhofer.aisec.cpg.serialization.isBodyOf
import de.fraunhofer.aisec.cpg.serialization.slice
import de.fraunhofer.aisec.cpg.serialization.status
import de.fraunhofer.aisec.cpg.serialization.toRefJSON
import java.util.IdentityHashMap
import kotlin.uuid.Uuid

/*
 * The graph of statements the console shows for a slice: the nodes of the slice grouped by their
 * statements, limited to the statements a number of hops away from the statement of its root.
 */

/** Upper bound for the statements of a graph, so that hub statements do not blow up the view. */
private const val MAX_STATEMENTS = 80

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
private fun Node.statementNodes(): List<Node> =
    (this as? AstNode)?.allChildren<Node>(
        stopAtNode = { it !== this && it.astParent?.let(it::isStatementIn) == true }
    ) ?: listOf(this)

/** Whether this statement is shown as a branch. */
private val Node.isBranching: Boolean
    get() = this is BranchingNode

private fun Node.toStatementJSON(
    kind: StatementKind,
    depth: Int,
    hiddenStatements: Int,
): StatementJSON {
    // Stubs are shown as they are, without everything they contain
    val nodes = if (kind == StatementKind.STUB) listOf(this) else statementNodes()
    val statuses = nodes.filterIsInstance<Call>().filter { it !is OperatorCall }.map { it.status }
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
    return StatementJSON(
        kind = kind,
        node = node,
        endLine = maxOf(endLine ?: node.startLine, node.startLine),
        depth = depth,
        hiddenStatements = hiddenStatements,
        concept = nodes.any { n -> n.overlays.any { it is Concept || it is Operation } },
        unresolved = statuses.any { it == CallStatus.UNRESOLVED },
        external =
            if (kind == StatementKind.STUB) isInferred || location == null
            else statuses.any { it == CallStatus.EXTERNAL },
        warning = nodes.any { it is ProblemNode },
    )
}

/** This node as a part of [statement], or `null` if it is the statement itself. */
private fun Node.asPartOf(statement: Node): NodeJSON? =
    if (this === statement) null else toRefJSON()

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

    // The statements by their distance from the root, without the stubs
    val depths = LinkedHashMap<Uuid, Int>()
    val statements = HashMap<Uuid, Node>()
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
    return StatementGraphJSON(
        root = rootStatement.id,
        direction = direction,
        hops = hops,
        function = function?.toRefJSON(),
        nodes =
            depths.map { (id, depth) ->
                val statement = statements.getValue(id)
                // The statements further away that are not shown, so that the UI can offer them
                val hidden =
                    next[id]
                        .orEmpty()
                        .distinctBy { it.id }
                        .count { !shown(it) && it.id !in stubIds }
                statement.toStatementJSON(
                    if (statement.isBranching) StatementKind.BRANCH else StatementKind.STATEMENT,
                    depth,
                    hidden,
                )
            } + stubs.values.map { it.toStatementJSON(StatementKind.STUB, hops + 1, 0) },
        edges =
            dependences.values
                .filter { shown(it.from) && shown(it.to) }
                .map {
                    StatementDependenceJSON(
                        from = it.from.id,
                        to = it.to.id,
                        kind = it.kind,
                        label = it.label,
                        fromPart = it.fromPart.asPartOf(it.from),
                        toPart = it.toPart.asPartOf(it.to),
                    )
                },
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

/** The counts of the graphs of both directions. [graph] provides the graph of a direction. */
fun sliceCounts(graph: (SliceDirection) -> StatementGraphJSON): SliceCountsJSON {
    val backward = graph(SliceDirection.BACKWARD).nodes
    val forward = graph(SliceDirection.FORWARD).nodes
    fun List<StatementJSON>.statements() = count { it.kind != StatementKind.STUB } - 1
    fun List<StatementJSON>.outside() = count { it.kind == StatementKind.STUB }
    return SliceCountsJSON(
        backward = backward.statements(),
        forward = forward.statements(),
        backwardOutside = backward.outside(),
        forwardOutside = forward.outside(),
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
 * console shows them like one. Consecutive nodes of a path that belong to the same statement are
 * one statement; a step between two statements becomes an edge, a data dependence for dataflows
 * ([kind] `dataflow`) and a control dependence otherwise. Nodes outside of the analysed code are
 * stubs. The root is the end of the first path, and the depth of a statement is its distance from
 * the end of its path.
 */
fun pathsGraph(
    paths: List<List<Node>>,
    kind: String,
    truncated: Boolean = false,
): StatementGraphJSON {
    val statements = linkedMapOf<Uuid, Node>()
    val depths = mutableMapOf<Uuid, Int>()
    val edges = linkedMapOf<Pair<Uuid, Uuid>, StatementDependenceJSON>()
    val edgeKind = if (kind == "dataflow") DependenceType.DATA else DependenceType.CONTROL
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
                    label = if (edgeKind == DependenceType.DATA) valueName(to.entry) else null,
                    fromPart = from.exit.asPartOf(from.statement),
                    toPart = to.entry.asPartOf(to.statement),
                ),
            )
        }
    }
    val root = paths.firstOrNull()?.lastOrNull()
    val rootStatement = root?.let { if (it.location == null) it else it.enclosingStatement() }
    return StatementGraphJSON(
        root = rootStatement?.id ?: Uuid.NIL,
        direction = SliceDirection.BACKWARD,
        hops = paths.maxOfOrNull { it.size } ?: 0,
        function = null,
        nodes =
            statements.values.map {
                val nodeKind =
                    when {
                        it.location == null || it.isInferred -> StatementKind.STUB
                        it.isBranching -> StatementKind.BRANCH
                        else -> StatementKind.STATEMENT
                    }
                it.toStatementJSON(nodeKind, depths.getValue(it.id), 0)
            },
        edges = edges.values.toList(),
        truncated = truncated,
    )
}
