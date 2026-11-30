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
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import kotlin.uuid.Uuid

/**
 * Upper bound for the statements of a slice, so that hub statements do not blow up the response.
 */
private const val MAX_SLICE_NODES = 80

/**
 * How deep the slice follows calls into the functions they call. Deeper calls are summarized by the
 * function summaries of the CPG, where they exist.
 */
private const val MAX_CALL_DEPTH = 3

/** Upper bound for the states the traversal visits, a backstop for large call graphs. */
private const val MAX_VISITED_STATES = 100_000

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
    val kind: DependenceType,
    val label: String?,
) {
    val key = listOf(from.id, to.id, kind, label)
}

/**
 * A state of the traversal: a [node] reached under a [context] (its call stack). Inside of a call
 * that the traversal entered from the function of the slice, [origin] is the node of that function
 * it was entered from; for the nodes of the function itself, it is `null`.
 */
private class SliceState(
    val node: Node,
    val context: Context,
    val origin: Node?,
    val distance: Int,
) {
    val key: List<Any?> = listOf(node.id, context.callStack.toList().map { it.id }, origin?.id)
}

/**
 * Collects the slice around [root] within its function. The traversal follows the program
 * dependence graph from the nodes of [root] with the analysis API of the CPG
 * ([AnalysisDirection.pickNextStep] on the [GraphToFollow.DFG] with [Implicit] dependences, i.e.
 * data and control dependences, [Interprocedural] and [ContextSensitive]). It maps every node of
 * the function it reaches to its statement (see [enclosingStatement]); the statements and the
 * dependences between them form the result.
 *
 * A call to a function with a body is followed into that function and back to the same call, e.g.
 * from the value of the call through its return values to the parameters and the arguments that
 * flow into them. The nodes of the called function are not part of the result: they connect the
 * statements of the function of the slice they were entered from and returned to. Dependences that
 * leave the function otherwise, e.g. from a parameter to the arguments of its callers, end in
 * stubs.
 *
 * The distance of a statement is the number of statements a chain of dependences crosses to reach
 * it, so dependences between nodes of the same statement, or through a called function, do not
 * count as a hop.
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

    private val analysisDirection =
        when (direction) {
            SliceDirection.BACKWARD -> Backward(GraphToFollow.DFG)
            SliceDirection.FORWARD -> Forward(GraphToFollow.DFG)
        }
    private val scope = Interprocedural(maxCallDepth = MAX_CALL_DEPTH)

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

    /** Whether the dependences of a node of the function of the slice are followed. */
    private fun isExpanded(node: Node): Boolean =
        when {
            node in criterion -> true
            // The function is the entry of the control dependences: statements outside of a branch
            // depend on it, but not on what the function itself depends on, e.g. its return values
            node === function -> false
            else -> true
        }

    /** The dependence between the statements of [from] and [to], in the direction of the slice. */
    private fun dependence(from: Node, to: Node, kind: DependenceType, label: String?) =
        if (direction == SliceDirection.BACKWARD)
            StatementDependence(to.enclosingStatement(), from.enclosingStatement(), kind, label)
        else StatementDependence(from.enclosingStatement(), to.enclosingStatement(), kind, label)

    private fun collect() {
        // Nodes of the same statement, and the nodes of a called function, are 0 hops apart, so a
        // deque that adds those at its front visits the states by their distance (0-1 BFS)
        val distances = HashMap<List<Any?>, Int>()
        val queue = ArrayDeque<SliceState>()
        for (node in criterion) {
            val state = SliceState(node, Context(steps = 0), null, 0)
            distances[state.key] = 0
            queue.addLast(state)
        }
        depths[rootStatement.id] = 0
        statements[rootStatement.id] = rootStatement
        // Statements beyond the hop limit, by the statement they would have been reached from
        val border = HashMap<Uuid, MutableSet<Uuid>>()

        fun enqueue(state: SliceState, front: Boolean) {
            if (state.distance >= (distances[state.key] ?: Int.MAX_VALUE)) return
            if (distances.size >= MAX_VISITED_STATES) {
                truncated = true
                return
            }
            distances[state.key] = state.distance
            if (front) queue.addFirst(state) else queue.addLast(state)
        }

        while (queue.isNotEmpty()) {
            val state = queue.removeFirst()
            if (state.distance > distances.getValue(state.key)) continue
            if (state.origin == null && !isExpanded(state.node)) continue
            // The node of the function of the slice this part of the traversal belongs to
            val from = state.origin ?: state.node
            val fromStatement = from.enclosingStatement()

            val steps =
                analysisDirection.pickNextStep(
                    state.node,
                    scope,
                    state.context,
                    emptyList(),
                    mutableSetOf(),
                    Implicit,
                    ContextSensitive,
                )
            for ((next, edge, context) in steps) {
                // Inside of a called function: part of the call it was entered from
                if (!context.callStack.isEmpty()) {
                    enqueue(SliceState(next, context, from, state.distance), front = true)
                    continue
                }

                val nextStatement = next.enclosingStatement()
                if (nextStatement is Block) continue
                // A dependence through a called function is one of the value of the call
                val dependence =
                    if (state.origin == null) {
                        val kind = (edge as? ProgramDependence)?.dependence ?: DependenceType.DATA
                        val label =
                            when (edge) {
                                is ControlDependence -> edge.branches.singleOrNull()?.toString()
                                else -> valueName(edge.end) ?: valueName(edge.start)
                            }
                        dependence(from, next, kind, label)
                    } else {
                        dependence(
                            from,
                            next,
                            DependenceType.DATA,
                            valueName(next) ?: valueName(from),
                        )
                    }
                val crosses = nextStatement !== fromStatement
                val nextDistance = if (crosses) state.distance + 1 else state.distance
                when {
                    !crosses -> {}
                    !isInFunction(next) -> {
                        stubs[nextStatement.id] = nextStatement
                        dependences.putIfAbsent(dependence.key, dependence)
                        continue
                    }
                    nextDistance > hops -> {
                        border.getOrPut(fromStatement.id) { mutableSetOf() } += nextStatement.id
                        dependences.putIfAbsent(dependence.key, dependence)
                        continue
                    }
                    nextStatement.id !in depths && depths.size >= MAX_SLICE_NODES -> {
                        truncated = true
                        continue
                    }
                }
                if (crosses) {
                    dependences.putIfAbsent(dependence.key, dependence)
                    if ((depths[nextStatement.id] ?: Int.MAX_VALUE) > nextDistance) {
                        depths[nextStatement.id] = nextDistance
                        statements[nextStatement.id] = nextStatement
                    }
                }
                enqueue(SliceState(next, context, null, nextDistance), front = !crosses)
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
 * [hops] statements away. Calls are followed into the functions they call and back (see
 * [SliceCollector]); other dependences that leave the function end in stub nodes.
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
        root = collector.rootStatement.id,
        direction = direction,
        hops = hops,
        function = collector.function?.toRefJSON(),
        nodes = nodes,
        edges =
            collector.dependences.values.map {
                GraphEdgeJSON(it.from.id, it.to.id, it.kind, it.label)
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
