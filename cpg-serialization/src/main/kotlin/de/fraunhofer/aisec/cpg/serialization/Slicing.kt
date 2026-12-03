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
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.edges.flows.ControlDependence
import de.fraunhofer.aisec.cpg.graph.edges.flows.DependenceType
import de.fraunhofer.aisec.cpg.graph.edges.flows.ProgramDependence
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.CatchClause
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Label
import de.fraunhofer.aisec.cpg.graph.expressions.Loop
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Switch
import de.fraunhofer.aisec.cpg.graph.expressions.Synchronized
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.helpers.identitySetOf

/** Upper bound for the nodes of a slice, a backstop for very large functions. */
private const val MAX_SLICE_NODES = 5_000

/**
 * How deep the slice follows calls into the functions they call. Deeper calls are summarized by the
 * function summaries of the CPG, where they exist.
 */
private const val MAX_CALL_DEPTH = 3

/** Upper bound for the states the traversal visits, a backstop for large call graphs. */
private const val MAX_VISITED_STATES = 100_000

/**
 * A dependence between two nodes of a [Slice], from the node that is depended on ([from]) to the
 * node that depends on it ([to]).
 *
 * @property variable For a data dependence, the name of the variable whose value flows, if any.
 * @property branch For a control dependence, the branch of the condition the dependent node is
 *   executed in, if it is a single one.
 * @property through For a summary of a dependence through a called function: the call it goes
 *   through, e.g. from an argument through the parameter and the return value of the function to
 *   the call. The dependences inside of the called function are part of the slice as well, with
 *   [through] being `null`.
 */
class SliceDependence(
    val from: Node,
    val to: Node,
    val type: DependenceType,
    val variable: String?,
    val branch: Boolean?,
    val through: Call?,
)

/**
 * A slice of the program dependence graph of a function: the nodes that affect the [criterion]
 * ([SliceDirection.BACKWARD]) or are affected by it ([SliceDirection.FORWARD]), and the dependences
 * between them. It contains the nodes of the [function] and of the functions it calls, as far as
 * dependences of the slice lead through them.
 *
 * @property root The node the slice was computed for.
 * @property criterion The nodes the slice starts from: [root] and its parts, e.g. the arguments of
 *   a call.
 * @property nodes The nodes of the [function] in the slice, including the [criterion].
 * @property calleeNodes The nodes in the functions called from the [function] that dependences of
 *   the slice lead through, e.g. the parameters and return values of a called function.
 * @property boundary The nodes outside of the [function] that dependences of the slice lead to,
 *   e.g. the arguments of the callers of a parameter. Their dependences are not followed.
 * @property truncated Whether the slice is incomplete because it reached an upper bound.
 */
class Slice(
    val root: Node,
    val criterion: Set<Node>,
    val direction: SliceDirection,
    val function: Function?,
    val nodes: Set<Node>,
    val calleeNodes: Set<Node>,
    val boundary: Set<Node>,
    val dependences: List<SliceDependence>,
    val truncated: Boolean,
)

/**
 * Whether this node is the body of [parent], e.g. the then branch of an if, the body of a loop, of
 * a catch clause, of a synchronized block, of a label or of a function.
 */
fun Node.isBodyOf(parent: Node): Boolean =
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

private val Node.sliceFunction: Function?
    get() = this as? Function ?: firstParentOrNull<Function>()

/** The name a value has at [node], e.g. of the variable it is read from or written to. */
private fun valueName(node: Node): String? =
    when (node) {
        is Reference,
        is ValueDeclaration -> node.name.localName.ifEmpty { null }
        else -> null
    }

/**
 * A state of the traversal: a [node] reached under a [context] (its call stack). Inside of a call
 * that the traversal entered from the function of the slice, [origin] is the node of that function
 * it was entered from and [through] the call; for the nodes of the function itself, both are
 * `null`.
 */
private class SliceState(
    val node: Node,
    val context: Context,
    val origin: Node?,
    val through: Call?,
) {
    val key: List<Any?> = listOf(node.id, context.callStack.toList().map { it.id }, origin?.id)
}

/**
 * Collects the [Slice] of [root]. The traversal follows the program dependence graph from the
 * criterion with the analysis API of the CPG ([AnalysisDirection.pickNextStep] on the
 * [GraphToFollow.DFG] with [Implicit] dependences, i.e. data and control dependences,
 * [Interprocedural] and [ContextSensitive]).
 *
 * A call to a function with a body is followed into that function and back to the same call, e.g.
 * from the value of the call through its return values to the parameters and the arguments that
 * flow into them. The nodes the traversal passes in the called function become [Slice.calleeNodes],
 * and the nodes of the function of the slice it was entered from and returned to are connected by a
 * summary dependence, see [SliceDependence.through]. Dependences that leave the function otherwise
 * end in the boundary.
 */
private class SliceCollector(
    val root: Node,
    val direction: SliceDirection,
    val graph: DependenceGraph = DependenceGraph.PDG,
    val interprocedural: Boolean = false,
) {
    val function = root.sliceFunction
    val nodes = identitySetOf<Node>()
    val calleeNodes = identitySetOf<Node>()
    val boundary = identitySetOf<Node>()
    val dependences = LinkedHashMap<List<Any?>, SliceDependence>()
    var truncated = false

    private val analysisDirection =
        when (direction) {
            SliceDirection.BACKWARD -> Backward(GraphToFollow.DFG)
            SliceDirection.FORWARD -> Forward(GraphToFollow.DFG)
        }
    private val scope = Interprocedural(maxCallDepth = MAX_CALL_DEPTH)
    private val sensitivities =
        when (graph) {
            DependenceGraph.DFG -> arrayOf<AnalysisSensitivity>(ContextSensitive)
            DependenceGraph.PDG,
            DependenceGraph.CDG -> arrayOf<AnalysisSensitivity>(Implicit, ContextSensitive)
        }

    /**
     * [root] with its parts, without nested blocks and the bodies of control flow statements. The
     * name of a call stands for the call, not for the function it refers to.
     */
    val criterion: IdentitySet<Node> =
        identitySetOf<Node>().apply {
            val call = root.astParent as? Call
            val start = if (call != null && call.callee === root) call else root
            addAll(
                (start as? AstNode)?.allChildren<Node>(
                    stopAtNode = {
                        it !== start && (it is Block || it.astParent?.let(it::isBodyOf) == true)
                    }
                ) ?: listOf(start)
            )
        }

    init {
        if (function != null || interprocedural) collect()
    }

    private fun isInFunction(node: Node) = node.sliceFunction === function

    private val Node.isOutsideOfAnalysis: Boolean
        get() = location == null || isInferred || sliceFunction?.isInferred == true

    /** Whether the dependences of a node of the function of the slice are followed. */
    private fun isExpanded(node: Node): Boolean =
        when {
            node in criterion -> true
            // In intraprocedural slices the function is the entry of control dependences: nodes
            // outside of a branch depend on it, but not on what the function itself depends on
            !interprocedural && node === function -> false
            else -> true
        }

    /** Adds the dependence between [current] and [next], oriented in the direction of the slice. */
    private fun addDependence(
        current: Node,
        next: Node,
        type: DependenceType,
        branch: Boolean?,
        through: Call?,
    ) {
        val (from, to) =
            if (direction == SliceDirection.BACKWARD) next to current else current to next
        if (from === to) return
        val variable = if (type == DependenceType.DATA) valueName(to) ?: valueName(from) else null
        val dependence = SliceDependence(from, to, type, variable, branch, through)
        dependences.putIfAbsent(
            listOf(from.id, to.id, type, variable, branch, through?.id),
            dependence,
        )
    }

    private fun collect() {
        val visited = HashSet<List<Any?>>()
        val queue = ArrayDeque<SliceState>()
        fun enqueue(state: SliceState) {
            if (visited.size >= MAX_VISITED_STATES) {
                truncated = true
                return
            }
            if (visited.add(state.key)) queue.addLast(state)
        }
        nodes.addAll(criterion)
        criterion.forEach { enqueue(SliceState(it, Context(steps = 0), null, null)) }

        while (queue.isNotEmpty()) {
            val state = queue.removeFirst()
            if (state.origin == null && !isExpanded(state.node)) continue
            // The node of the function of the slice this part of the traversal belongs to
            val current = state.origin ?: state.node
            val steps =
                analysisDirection.pickNextStep(
                    state.node,
                    scope,
                    state.context,
                    emptyList(),
                    mutableSetOf(),
                    *sensitivities,
                )
            for ((next, edge, context) in steps) {
                val type = (edge as? ProgramDependence)?.dependence ?: DependenceType.DATA
                if (graph == DependenceGraph.CDG && type != DependenceType.CONTROL) continue
                if (graph == DependenceGraph.DFG && type != DependenceType.DATA) continue
                addDependence(
                    state.node,
                    next,
                    type,
                    (edge as? ControlDependence)?.branches?.singleOrNull(),
                    null,
                )
                if (interprocedural) {
                    when {
                        next.isOutsideOfAnalysis -> boundary += next
                        next in nodes -> enqueue(SliceState(next, context, null, null))
                        nodes.size >= MAX_SLICE_NODES -> truncated = true
                        else -> {
                            nodes += next
                            enqueue(SliceState(next, context, null, null))
                        }
                    }
                    continue
                }
                // Inside of a called function: part of the call it was entered from
                if (!context.callStack.isEmpty()) {
                    calleeNodes += next
                    val through = state.through ?: context.callStack.toList().last()
                    enqueue(SliceState(next, context, current, through))
                    continue
                }
                // Back from a called function: the summary of the dependence through it
                if (state.through != null) {
                    addDependence(current, next, DependenceType.DATA, null, state.through)
                }
                when {
                    !isInFunction(next) -> boundary += next
                    next in nodes -> enqueue(SliceState(next, context, null, null))
                    nodes.size >= MAX_SLICE_NODES -> truncated = true
                    else -> {
                        nodes += next
                        enqueue(SliceState(next, context, null, null))
                    }
                }
            }
            // In an interprocedural PDG/CDG, connect functions to their call sites
            if (interprocedural && graph != DependenceGraph.DFG) {
                val callSteps: List<Pair<Node, Context>> =
                    if (direction == SliceDirection.BACKWARD) {
                        (state.node as? Function)?.usageEdges.orEmpty().mapNotNull { edge ->
                            val call = edge.end.astParent as? Call ?: return@mapNotNull null
                            val nextCtx = state.context.clone().also { it.callStack.push(call) }
                            edge.end to nextCtx
                        }
                    } else {
                        (state.node as? Call)?.invokeEdges.orEmpty().map { edge ->
                            edge.end to state.context.clone()
                        }
                    }
                for ((next, context) in callSteps) {
                    addDependence(state.node, next, DependenceType.CONTROL, null, null)
                    when {
                        next.isOutsideOfAnalysis -> boundary += next
                        next in nodes -> enqueue(SliceState(next, context, null, null))
                        nodes.size >= MAX_SLICE_NODES -> truncated = true
                        else -> {
                            nodes += next
                            enqueue(SliceState(next, context, null, null))
                        }
                    }
                }
            }
        }
    }
}

/**
 * The slice of the program dependence graph around this node: the nodes that affect it
 * ([SliceDirection.BACKWARD]) or are affected by it ([SliceDirection.FORWARD]). When
 * [interprocedural] is `false`, the slice is limited to its function, following calls into the
 * functions they call and back (see [Slice.calleeNodes] and [SliceDependence.through]); other
 * dependences that leave the function end in [Slice.boundary].
 */
fun Node.slice(
    direction: SliceDirection,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = false,
): Slice {
    val collector = SliceCollector(this, direction, graph, interprocedural)
    return Slice(
        root = this,
        criterion = collector.criterion,
        direction = direction,
        function = collector.function,
        nodes = collector.nodes,
        calleeNodes = collector.calleeNodes,
        boundary = collector.boundary,
        dependences = collector.dependences.values.toList(),
        truncated = collector.truncated,
    )
}

/** Converts a [Slice] into its JSON representation, with the nodes as references. */
fun Slice.toJSON(): SliceJSON =
    SliceJSON(
        root = root.id,
        criterion = criterion.map { it.id },
        direction = direction,
        function = function?.toRefJSON(),
        nodes = nodes.map { it.toRefJSON() },
        calleeNodes = calleeNodes.map { it.toRefJSON() },
        boundary = boundary.map { it.toRefJSON() },
        dependences =
            dependences.map {
                SliceDependenceJSON(
                    from = it.from.id,
                    to = it.to.id,
                    type = it.type,
                    variable = it.variable,
                    branch = it.branch,
                    through = it.through?.id,
                )
            },
        truncated = truncated,
    )
