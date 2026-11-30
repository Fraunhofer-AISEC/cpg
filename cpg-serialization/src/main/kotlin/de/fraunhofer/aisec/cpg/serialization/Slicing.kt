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
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.edges.flows.ControlDependence
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.edges.flows.ProgramDependence
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.MemberCall
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import java.util.IdentityHashMap
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/** Upper bound for the nodes of a slice, so that hub statements do not blow up the response. */
private const val MAX_SLICE_NODES = 80

/** In which direction the program dependence graph is followed from a node. */
enum class SliceDirection {
    /** To what the node depends on, i.e. what affects it. */
    BACKWARD,
    /** To what depends on the node, i.e. what it affects. */
    FORWARD,
}

/** How many statements around a statement are affected by it or affect it, without itself. */
@Serializable data class SliceCountsJSON(val backward: Int, val forward: Int)

private val Node.sliceFunction: Function?
    get() = this as? Function ?: firstParentOrNull<Function>()

/**
 * A dependence between two statements, before it is turned into JSON. It is derived from a
 * dependence between two nodes of these statements. Nodes are compared by their ID, not
 * structurally, see [key].
 */
private class StatementDependence(
    val from: Node,
    val to: Node,
    val kind: GraphEdgeKind,
    val label: String?,
) {
    val key = listOf(from.id, to.id, kind, label)
}

/**
 * Collects the slice around [root] within its function. The traversal follows the program
 * dependence graph from node to node, starting at the nodes of [root], and maps every node it
 * reaches to its statement (see [enclosingStatement]). The statements and the dependences between
 * them form the result.
 *
 * The distance of a statement is the number of statements a chain of dependences crosses to reach
 * it, so dependences between nodes of the same statement do not count as a hop.
 */
private class SliceCollector(val root: Node, val direction: SliceDirection, val hops: Int) {
    val rootStatement = root.enclosingStatement()
    val function = rootStatement.sliceFunction
    /** The statements of the slice, by their ID, and their distance from the root */
    val depths = LinkedHashMap<Uuid, Int>()
    val statements = LinkedHashMap<Uuid, Node>()
    val stubs = LinkedHashMap<Uuid, Node>()
    val more = HashMap<Uuid, Int>()
    val dependences = LinkedHashMap<List<Any?>, StatementDependence>()
    var truncated = false

    /**
     * The nodes the slice starts from: [root] and its parts, e.g. the arguments of a call. The name
     * of a call stands for the call, not for the function it refers to.
     */
    private val criterion =
        identitySetOf<Node>().apply {
            val call = root.astParent as? Call
            addAll((if (call != null && call.callee === root) call else root).statementMembers())
        }

    init {
        if (function != null) collect()
    }

    private fun isInFunction(node: Node) = node.sliceFunction === function

    /**
     * The nodes that [node] depends on ([SliceDirection.BACKWARD]) or that depend on it
     * ([SliceDirection.FORWARD]), each with the dependence between their statements, from the
     * statement that is depended on to the dependent one.
     *
     * Besides the edges of the program dependence graph, a call depends on its arguments and its
     * base. In the program dependence graph, the arguments of a call to a function with a body flow
     * into its parameters and the call receives the return values of the function, both outside of
     * the function of the slice. This summary connects the arguments to the call within it.
     */
    private fun neighbours(node: Node): List<Pair<Node, StatementDependence>> {
        val result = mutableListOf<Pair<Node, StatementDependence>>()
        val edges =
            if (direction == SliceDirection.BACKWARD) node.prevPDGEdges else node.nextPDGEdges
        for (edge in edges) {
            val kind =
                when ((edge as? ProgramDependence)?.dependence) {
                    DependenceType.DATA -> GraphEdgeKind.DATA
                    DependenceType.CONTROL -> GraphEdgeKind.CONTROL
                    null -> continue
                }
            val label =
                when (edge) {
                    is ControlDependence -> edge.branches.singleOrNull()?.toString()
                    else -> valueName(edge.end) ?: valueName(edge.start)
                }
            val other = if (direction == SliceDirection.BACKWARD) edge.start else edge.end
            result +=
                other to
                    StatementDependence(
                        edge.start.enclosingStatement(),
                        edge.end.enclosingStatement(),
                        kind,
                        label,
                    )
        }
        when (direction) {
            SliceDirection.BACKWARD ->
                if (node is Call) {
                    for (input in node.inputs) {
                        result += input to summaryOf(input, node)
                    }
                }
            SliceDirection.FORWARD -> {
                val call = node.astParent as? Call
                if (call != null && call.inputs.any { it === node }) {
                    result += call to summaryOf(node, call)
                }
            }
        }
        return result
    }

    /** The arguments and the base of a call, the inputs of its value. */
    private val Call.inputs: List<Node>
        get() = arguments + listOfNotNull((this as? MemberCall)?.base)

    private fun summaryOf(input: Node, call: Call) =
        StatementDependence(
            input.enclosingStatement(),
            call.enclosingStatement(),
            GraphEdgeKind.DATA,
            valueName(input),
        )

    /** Whether the dependences of [node] are followed. */
    private fun isExpanded(node: Node): Boolean =
        when {
            node in criterion -> true
            // Dependences that leave the function end in stubs
            !isInFunction(node) -> false
            // The function is the entry of the control dependences: statements outside of a branch
            // depend on it, but not on what the function itself depends on, e.g. its return values
            node === function -> false
            else -> true
        }

    private fun collect() {
        // The distance of each node in hops; nodes of the same statement are 0 hops apart, so a
        // deque that adds those at its front visits the nodes by their distance (0-1 BFS)
        val distances = IdentityHashMap<Node, Int>()
        val queue = ArrayDeque<Node>()
        for (node in criterion) {
            distances[node] = 0
            queue.addLast(node)
        }
        depths[rootStatement.id] = 0
        statements[rootStatement.id] = rootStatement
        // Statements beyond the hop limit, by the statement they would have been reached from
        val border = HashMap<Uuid, MutableSet<Uuid>>()

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val distance = distances.getValue(node)
            if (!isExpanded(node)) continue
            val statement = node.enclosingStatement()
            for ((other, dependence) in neighbours(node)) {
                val otherStatement = other.enclosingStatement()
                if (otherStatement is Block) continue
                val crosses = otherStatement !== statement
                val otherDistance = if (crosses) distance + 1 else distance
                when {
                    !crosses -> {}
                    !isInFunction(other) -> {
                        stubs[otherStatement.id] = otherStatement
                        dependences.putIfAbsent(dependence.key, dependence)
                        continue
                    }
                    otherDistance > hops -> {
                        border.getOrPut(statement.id) { mutableSetOf() } += otherStatement.id
                        dependences.putIfAbsent(dependence.key, dependence)
                        continue
                    }
                    otherStatement.id !in depths && depths.size >= MAX_SLICE_NODES -> {
                        truncated = true
                        continue
                    }
                }
                if (crosses) {
                    dependences.putIfAbsent(dependence.key, dependence)
                    if ((depths[otherStatement.id] ?: Int.MAX_VALUE) > otherDistance) {
                        depths[otherStatement.id] = otherDistance
                        statements[otherStatement.id] = otherStatement
                    }
                }
                if (otherDistance < (distances[other] ?: Int.MAX_VALUE)) {
                    distances[other] = otherDistance
                    if (crosses) queue.addLast(other) else queue.addFirst(other)
                }
            }
        }

        // Only the dependences between statements of the slice (or to stubs) are shown, the others
        // are counted at the border
        dependences.values.removeIf { dependence ->
            listOf(dependence.from, dependence.to).any { it.id !in depths && it.id !in stubs }
        }
        for ((statement, others) in border) {
            val outside = others.count { it !in depths }
            if (outside > 0) more[statement] = outside
        }
    }
}

/**
 * The slice of the program dependence graph around [root]: the statements of its function that
 * affect it ([SliceDirection.BACKWARD]) or are affected by it ([SliceDirection.FORWARD]), up to
 * [hops] statements away. Dependences that leave the function end in stub nodes.
 */
fun slice(root: Node, direction: SliceDirection, hops: Int): GraphSliceJSON {
    val collector = SliceCollector(root, direction, hops)
    val nodes =
        collector.statements.values.map {
            it.toGraphNode(
                if (it.isBranching) GraphNodeKind.BRANCH else GraphNodeKind.STATEMENT,
                collector.depths.getValue(it.id),
                collector.more[it.id] ?: 0,
            )
        } + collector.stubs.values.map { it.toGraphNode(GraphNodeKind.STUB, hops + 1, 0) }
    return GraphSliceJSON(
        root = collector.rootStatement.id.toString(),
        direction = direction,
        hops = hops,
        function = collector.function?.toRefJSON(),
        nodes = nodes,
        edges =
            collector.dependences.values.map {
                GraphEdgeJSON(it.from.id.toString(), it.to.id.toString(), it.kind, it.label)
            },
        truncated = collector.truncated,
    )
}

/** The number of statements in the function of [root] in each direction, without the root. */
fun sliceCounts(root: Node, hops: Int): SliceCountsJSON =
    SliceCountsJSON(
        backward = SliceCollector(root, SliceDirection.BACKWARD, hops).statements.size - 1,
        forward = SliceCollector(root, SliceDirection.FORWARD, hops).statements.size - 1,
    )
