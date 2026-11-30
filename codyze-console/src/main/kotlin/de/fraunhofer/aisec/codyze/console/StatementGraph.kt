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

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Namespace
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.CatchClause
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Loop
import de.fraunhofer.aisec.cpg.graph.expressions.MemoryAddress
import de.fraunhofer.aisec.cpg.graph.expressions.OperatorCall
import de.fraunhofer.aisec.cpg.graph.expressions.Switch
import de.fraunhofer.aisec.cpg.graph.expressions.Try
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import de.fraunhofer.aisec.cpg.serialization.CallStatus
import de.fraunhofer.aisec.cpg.serialization.Slice
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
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
 * Whether this node is the body of [parent], e.g. the then branch of an if, the body of a loop, of
 * a catch clause or of a function.
 */
private fun Node.isBodyOf(parent: Node): Boolean =
    when (parent) {
        is IfElse -> this === parent.thenStatement || this === parent.elseStatement
        is Loop -> this === parent.statement || this === parent.elseStatement
        is Switch -> this === parent.statement
        is CatchClause -> this === parent.body
        is Function -> this === parent.body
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
 *
 * The CPG has no type for statements, they are expressions as well; a statement is an expression in
 * the position of a statement, e.g. an element of [Block.statements]. A node belongs to the
 * statement whose subtree contains it without a statement in between: the condition of an if or a
 * loop (and the initializer and iteration of a for loop) belongs to it, while its body consists of
 * statements of their own. Likewise, a variable and its initializer belong to the statement that
 * declares it, and the parameters of a function to the function, its header.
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
private fun Node.statementNodes(): List<Node> =
    (this as? AstNode)?.allChildren<Node>(
        stopAtNode = { it !== this && it.astParent?.let(it::isStatementIn) == true }
    ) ?: listOf(this)

private val Node.isBranching: Boolean
    get() = this is IfElse || this is Loop || this is Switch || this is CatchClause

private fun Node.toStatementJSON(kind: StatementKind, depth: Int, more: Int): StatementJSON {
    // Stubs are shown as they are, without everything they contain
    val nodes = if (kind == StatementKind.STUB) listOf(this) else statementNodes()
    val statuses = nodes.filterIsInstance<Call>().filter { it !is OperatorCall }.map { it.status }
    val node = toRefJSON()
    val endLine =
        if (isBranching) (this as? BranchingNode)?.branchedBy?.location?.region?.endLine
        else location?.region?.endLine
    return StatementJSON(
        kind = kind,
        node = node,
        endLine = maxOf(endLine ?: node.startLine, node.startLine),
        depth = depth,
        more = more,
        concept = nodes.any { n -> n.overlays.any { it is Concept || it is Operation } },
        unresolved = statuses.any { it == CallStatus.UNRESOLVED },
        external =
            if (kind == StatementKind.STUB) isInferred || location == null
            else statuses.any { it == CallStatus.EXTERNAL },
        warning = nodes.any { it is ProblemNode },
    )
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
    val dependences = LinkedHashMap<List<Any?>, StatementDependence>()
    for (dependence in this.dependences) {
        if (dependence.from !in shownNodes || dependence.to !in shownNodes) continue
        val from = statementOf(dependence.from)
        val to = statementOf(dependence.to)
        if (from === to || from is Block || to is Block) continue
        val label =
            when (dependence.type) {
                DependenceType.CONTROL -> dependence.branch?.toString()
                DependenceType.DATA -> dependence.variable
            }
        dependences.putIfAbsent(
            listOf(from.id, to.id, dependence.type, label),
            StatementDependence(from, to, dependence.type, label),
        )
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
    return StatementGraphJSON(
        root = rootStatement.id,
        direction = direction,
        hops = hops,
        function = function?.toRefJSON(),
        nodes =
            depths.map { (id, depth) ->
                val statement = statements.getValue(id)
                // The statements further away that are not shown, so that the UI can offer them
                val more =
                    next[id]
                        .orEmpty()
                        .distinctBy { it.id }
                        .count { !shown(it) && it.id !in stubIds }
                statement.toStatementJSON(
                    if (statement.isBranching) StatementKind.BRANCH else StatementKind.STATEMENT,
                    depth,
                    more,
                )
            } + stubs.values.map { it.toStatementJSON(StatementKind.STUB, hops + 1, 0) },
        edges =
            dependences.values
                .filter { shown(it.from) && shown(it.to) }
                .map { StatementDependenceJSON(it.from.id, it.to.id, it.kind, it.label) },
        truncated = truncated,
    )
}

/** A dependence between two statements, before it is turned into JSON. */
private class StatementDependence(
    val from: Node,
    val to: Node,
    val kind: DependenceType,
    val label: String?,
)

/** The graph of statements of the slice of [root] in [direction], see [toStatementGraph]. */
fun statementGraph(root: Node, direction: SliceDirection, hops: Int): StatementGraphJSON =
    root.slice(direction).toStatementGraph(hops)

/** The number of statements in the graphs of [root] in each direction, without its own. */
fun sliceCounts(root: Node, hops: Int): SliceCountsJSON {
    fun count(direction: SliceDirection) =
        statementGraph(root, direction, hops).nodes.count { it.kind != StatementKind.STUB } - 1
    return SliceCountsJSON(
        backward = count(SliceDirection.BACKWARD),
        forward = count(SliceDirection.FORWARD),
    )
}
