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
import de.fraunhofer.aisec.cpg.graph.declarations.Field
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Method
import de.fraunhofer.aisec.cpg.graph.declarations.Record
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
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Switch
import de.fraunhofer.aisec.cpg.graph.expressions.Synchronized
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.helpers.identitySetOf

/*
 * Program slicing on the program dependence graph (PDG) of the CPG.
 *
 * A slice answers "what does this node depend on?" (backward) or "what depends on this node?"
 * (forward). The entry point is [Node.slice]: it starts at a node, follows the data and control
 * dependences of the PDG within the node's function (and into the functions it calls), and returns
 * a [Slice] with the nodes it reached and the [SliceDependence]s between them. [Slice.toJSON]
 * converts it for the web console.
 *
 * The PDG only exists if the ControlDependenceGraphPass and ProgramDependenceGraphPass have run;
 * without them, a slice contains only its criterion.
 *
 * The file is ordered as: the result types ([SliceDependence], [Slice]), helpers, the traversal
 * itself ([SliceCollector]) and the public functions.
 */

/**
 * A dependence between two nodes of a [Slice], from the node that is depended on ([from]) to the
 * node that depends on it ([to]).
 *
 * @property from The node that is depended on.
 * @property to The node that depends on [from].
 * @property type Whether it is a data or a control dependence.
 * @property variable For a data dependence, the name of the variable whose value flows. `null` for
 *   a control dependence, or if neither node is a reference or a declaration of a variable.
 * @property branch For a control dependence, the branch of the condition ([from]) that [to] is
 *   executed in: `true` or `false`. `null` for a data dependence, or if the control dependence is
 *   not tied to exactly one branch.
 * @property through The call this dependence summarizes, or `null` for an ordinary dependence. When
 *   the slice follows a call into the called function and back, it adds one summary dependence that
 *   skips the inside of the function. In `y = f(x)`, for example, it goes from the argument `x` to
 *   the call `f(x)`, with [through] being that call. The individual dependences inside `f` (from
 *   `x` to the parameter, to the return value, back to the call) are in the slice as well, as
 *   ordinary dependences.
 */
class SliceDependence(
    val from: Node,
    val to: Node,
    val type: DependenceType,
    val variable: Name?,
    val branch: Boolean?,
    val through: Call?,
)

/**
 * A slice of the program dependence graph: the nodes that affect the [criterion]
 * ([SliceDirection.BACKWARD]) or are affected by it ([SliceDirection.FORWARD]), and the dependences
 * between them.
 *
 * A slice belongs to one [function], the one that contains [root]. What it reaches is split by
 * where it is, as in this backward slice from `y = g(x)`:
 * ```
 * int g(int p) { return p * 2; }
 *
 * int f(int a) {
 *     int x = a + 1;
 *     int y = g(x);
 *     return y;
 * }
 *
 * int main() { f(1); }
 * ```
 * - [nodes] are in `f`, e.g. `y = g(x)`, `x = a + 1` and the parameter `a`
 * - [calleeNodes] are in a function that the slice passes through, here `p` and the return of `g`
 * - [boundary] is where the slice leaves `f` other than through a call, e.g. the argument `1` that
 *   `main` passes for `a`
 *
 * If [root] is not inside of a function, e.g. a global variable, [function] is `null`, and [nodes],
 * [calleeNodes], [boundary] and [dependences] are empty.
 *
 * @property root The node the slice was computed for, e.g. the node selected in the console.
 * @property criterion The nodes the slice starts from. These are [root] and its AST children, so
 *   that e.g. each argument of a call is included, but not nested blocks and bodies (for an if: its
 *   condition, not its branches). If [root] is the callee of a call, they are the whole call. A
 *   nested function, e.g. of a lambda, is included without its parameters and body.
 * @property direction Whether the slice follows what [root] depends on or what depends on it.
 * @property function The function that contains [root], or `null`.
 * @property nodes The nodes of the [function] in the slice, including the [criterion].
 * @property calleeNodes The nodes in the called functions that dependences of the slice lead
 *   through.
 * @property boundary The nodes outside of the [function] that dependences of the slice lead to.
 *   Their dependences are not followed.
 * @property dependences The dependences between the nodes of the slice (see [SliceDependence]).
 * @property truncated Whether the slice is incomplete because the traversal used up its budget (see
 *   the `maxStates` parameter of [slice]).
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

/**
 * The function a node is in. An overlay, e.g. a concept, is not part of the AST and is where its
 * underlying node is.
 */
private val Node.sliceFunction: Function?
    get() {
        val node = (this as? OverlayNode)?.underlyingNode ?: this
        return node as? Function ?: node.firstParentOrNull<Function>()
    }

/** The name a value has at [node], e.g. of the variable it is read from or written to. */
private fun valueName(node: Node): Name? =
    when (node) {
        is Reference,
        is ValueDeclaration -> node.name.takeIf { it.localName.isNotEmpty() }
        else -> null
    }

/**
 * The nodes a slice of [root] starts from, see [Slice.criterion]. A nested function stands for its
 * value: it is part of the criterion, but its parameters and body are not.
 */
private fun criterionOf(root: Node): IdentitySet<Node> {
    val call = root.astParent as? Call
    val start = if (call != null && call.callee === root) call else root
    val nodes =
        (start as? AstNode)?.allChildren<Node>(
            stopAtNode = {
                val parent = it.astParent
                it !== start &&
                    (it is Block ||
                        it is Record ||
                        (parent is Function && parent !== start) ||
                        parent?.let(it::isBodyOf) == true)
            }
        ) ?: listOf(start)
    return identitySetOf<Node>().apply { addAll(nodes) }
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
    private val maxCallDepth: Int,
    val maxStates: Int,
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
    private val scope = Interprocedural(maxCallDepth = maxCallDepth)
    private val sensitivities =
        when (graph) {
            DependenceGraph.DFG -> arrayOf<AnalysisSensitivity>(ContextSensitive)
            DependenceGraph.PDG,
            DependenceGraph.CDG -> arrayOf<AnalysisSensitivity>(Implicit, ContextSensitive)
        }

    val criterion = criterionOf(root)

    init {
        if (function != null || interprocedural) collect()
    }

    private fun isInFunction(node: Node) = node.sliceFunction === function

    private val Node.isOutsideOfAnalysis: Boolean
        get() = location == null || isInferred || sliceFunction?.isInferred == true

    /** Whether a dependence of [type] from [node] of the function of the slice is followed. */
    private fun follows(node: Node, type: DependenceType): Boolean =
        when {
            // A nested function of the criterion is a value defined there: its uses are followed,
            // but not its return values, which flow into it, nor its body, which it controls
            node is Function && node !== function && node in criterion ->
                direction == SliceDirection.FORWARD && type == DependenceType.DATA
            node in criterion -> true
            // In intraprocedural slices the function is the entry of control dependences: nodes
            // outside of a branch depend on it, but not on what the function itself depends on
            !interprocedural && node === function -> false
            else -> true
        }

    /**
     * Whether [next], reached backward from [node], is a declaration that says nothing about the
     * value at [node]:
     * - an analyzed function invoked there: the call is followed into it. A function without a body
     *   stays, it is where the slice leaves the analyzed code.
     * - a field without an initial value, accessed on a variable other than the receiver: the
     *   dependence on that variable covers it.
     */
    private fun isUninformative(node: Node, next: Node): Boolean {
        if (direction != SliceDirection.BACKWARD || next in nodes) return false
        return when (next) {
            is Function -> {
                val call = node as? Call ?: (node.astParent as? Call)?.takeIf { it.callee === node }
                call != null &&
                    call.invokes.any { it === next } &&
                    (next.definition ?: next).hasBody()
            }
            is Field -> {
                val base = (node as? MemberAccess)?.base as? Reference
                val value = base?.takeIf { it !is MemberAccess }?.refersTo as? ValueDeclaration
                value != null &&
                    (value.astParent as? Method)?.receiver !== value &&
                    next.initializer == null
            }
            else -> false
        }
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
            if (visited.size >= maxStates) {
                truncated = true
                return
            }
            if (visited.add(state.key)) queue.addLast(state)
        }
        nodes.addAll(criterion)
        criterion.forEach { enqueue(SliceState(it, Context(steps = 0), null, null)) }

        while (queue.isNotEmpty()) {
            val state = queue.removeFirst()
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
                if (state.origin == null && !follows(state.node, type)) continue
                // Across functions, these are the way to the writes of a field, the returns of a
                // callee and the callers of the function
                if (!interprocedural) {
                    if (isUninformative(state.node, next)) continue
                    // The function of the slice as the target of its return values: the returns are
                    // in the slice already
                    if (
                        direction == SliceDirection.FORWARD &&
                            next === function &&
                            next !in nodes &&
                            context.callStack.isEmpty()
                    ) {
                        continue
                    }
                }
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
                    // Includes the nested functions of the criterion, which are not in the function
                    next in nodes -> enqueue(SliceState(next, context, null, null))
                    !isInFunction(next) -> boundary += next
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
                            // This step does not go through the scope, which checks the depth
                            // for the steps along the dependences
                            if (state.context.callStack.depth >= maxCallDepth) {
                                return@mapNotNull null
                            }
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
 * ([SliceDirection.BACKWARD]) or are affected by it ([SliceDirection.FORWARD]). Calls are followed
 * into the functions they call and back (see [Slice.calleeNodes] and [SliceDependence.through]).
 * Without [interprocedural], the slice is limited to its function, and other dependences that leave
 * it end in [Slice.boundary].
 *
 * @param graph Which dependences the slice follows.
 * @param interprocedural Whether the slice continues into other functions, e.g. to the callers.
 * @param maxCallDepth How many calls deep the slice follows a call into the called function, and
 *   the functions that one calls. This sets the precision, not only the cost: deeper calls are not
 *   analyzed, their dependences come from the function summaries of the CPG, where they exist.
 * @param maxStates The budget of the traversal: the number of states (a node in a calling context)
 *   it visits. If it is used up, the slice stops and is [Slice.truncated]. A higher [maxCallDepth]
 *   needs more states for the same slice.
 */
fun Node.slice(
    direction: SliceDirection,
    graph: DependenceGraph = DependenceGraph.PDG,
    interprocedural: Boolean = false,
    maxCallDepth: Int = 3,
    maxStates: Int = 100_000,
): Slice {
    val collector = SliceCollector(this, direction, graph, interprocedural, maxCallDepth, maxStates)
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
                    variable = it.variable?.localName,
                    branch = it.branch,
                    through = it.through?.id,
                )
            },
        truncated = truncated,
    )
