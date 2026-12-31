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
package de.fraunhofer.aisec.cpg.analysis.similarity

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.edges.flows.ControlDependence
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.slf4j.LoggerFactory

private val log =
    LoggerFactory.getLogger("de.fraunhofer.aisec.cpg.analysis.similarity.ConceptSequences")

/**
 * Explores the PDG reachable from [starts] via depth-limited DFS, following outgoing PDG edges
 * ([Node.nextPDG]), and applies [predicate] to every node visited. For every maximal DFS branch --
 * one that either reaches [maxDepth] hops or runs out of not-yet-visited-on-this-branch outgoing
 * neighbors -- the non-null [predicate] results encountered along that branch are collected, in
 * visiting order, into a `List<T>`. The distinct such lists across all branches from all [starts]
 * are returned as a `Set<List<T>>`.
 *
 * [starts] is a set rather than a single node because a "program point" of interest is often more
 * than one node (e.g. every entry statement of a function); everything reachable from any of them
 * is treated as one comparison target.
 *
 * Cycles are handled per-branch: a node already on the *current* DFS branch is not revisited
 * (avoiding infinite recursion on PDG back-edges from loops), but the same node may legitimately
 * appear on several different branches, from the same or different start nodes.
 *
 * Requires [de.fraunhofer.aisec.cpg.passes.ProgramDependenceGraphPass] to have populated
 * [Node.nextPDGEdges] beforehand.
 *
 * Note on complexity: this enumerates every DFS branch up to [maxDepth], which is
 * branching-factor^[maxDepth] in the worst case. In practice, most nodes make [predicate] return
 * `null`, so many raw branches collapse onto the same (typically much shorter) non-null `List<T>`,
 * and the result `Set` deduplicates them -- but [maxDepth] should still be kept small (e.g. 3-6) on
 * non-trivial graphs.
 *
 * Implementation notes (performance): each element of [starts] is explored on its own coroutine,
 * since the branches below different starts never interact. Those coroutines run on
 * [Dispatchers.Default], so [predicate] may be invoked concurrently from several threads. This is a
 * suspending function: it waits for them without blocking the caller's thread, so it can be called
 * from a coroutine that itself runs on [Dispatchers.Default]; callers outside a coroutine wrap it
 * in [kotlinx.coroutines.runBlocking]. [maxExplorationSteps] bounds the exhaustive exploration of a
 * single start: once it has consumed that many DFS calls, every branch still open at that point is
 * cut short exactly as if it had just run out of [maxDepth], and a warning is logged. The
 * already-completed parts of the result are returned as-is; nothing throws and the other elements
 * of [starts] are unaffected. The result for the truncated start is a best-effort,
 * possibly-incomplete subset of the true complete set -- treat a truncation warning as a signal to
 * lower [maxDepth], not as a transient error to retry.
 *
 * [maxWallClockMillis] is an optional *additional* safety net on top of [maxExplorationSteps], for
 * callers that care about a hard wall-clock deadline (e.g. a CI time budget) more than exact
 * reproducibility: once that many milliseconds have elapsed since this call began -- a single
 * deadline shared by every element of [starts], not a fresh budget per element -- each one still
 * exploring is truncated the same way [maxExplorationSteps] truncates it. Sharing one deadline
 * matters because [starts] are explored concurrently on [Dispatchers.Default], which only has as
 * many worker threads as CPU cores: with more elements in [starts] than that, later ones wait for
 * an earlier batch to finish before they even start, and a per-element deadline would let each
 * batch consume its own full budget, making the actual wall-clock bound a multiple of
 * [maxWallClockMillis] instead of [maxWallClockMillis] itself. Unlike [maxExplorationSteps], this
 * makes the result non-deterministic. Defaults to 10 minutes as a safety net; pass `null` to
 * disable it and rely solely on the deterministic [maxDepth]/[maxExplorationSteps] budgets when
 * exact reproducibility matters more than a hard deadline.
 */
suspend fun <T> collectConceptSequences(
    starts: Set<Node>,
    maxDepth: Int,
    predicate: (Node) -> T?,
    maxExplorationSteps: Long = 500_000L,
    maxWallClockMillis: Long? = 600_000L,
): Set<List<T>> = coroutineScope {
    // Computed once, before any coroutine is dispatched, so the deadline is a single point in
    // time shared by every element of [starts] -- see [collectMaximalConceptSequences] for the
    // full rationale.
    val deadlineNanos = maxWallClockMillis?.let { System.nanoTime() + it * 1_000_000L }
    starts
        .map { start ->
            async(Dispatchers.Default) {
                collectConceptSequencesFrom(
                    start,
                    maxDepth,
                    predicate,
                    maxExplorationSteps,
                    maxWallClockMillis,
                    deadlineNanos,
                )
            }
        }
        // Built directly into one Set, instead of flatten()-ing into an intermediate List first:
        // with a lot of overlap between starts' results (a common case, since different starts
        // often reach the same downstream nodes), that intermediate List would carry duplicates
        // that are immediately thrown away by a subsequent toSet() anyway.
        .awaitAll()
        .fold(mutableSetOf<List<T>>()) { acc, sequences -> acc.apply { addAll(sequences) } }
}

/**
 * Explores [start] alone (see [collectConceptSequences]) and returns the resulting set of
 * sequences. Split out so each start can run on its own coroutine independently.
 */
private fun <T> collectConceptSequencesFrom(
    start: Node,
    maxDepth: Int,
    predicate: (Node) -> T?,
    maxExplorationSteps: Long,
    maxWallClockMillis: Long?,
    deadlineNanos: Long?,
): Set<List<T>> {
    val results = mutableSetOf<List<T>>()

    // A per-start call counter, checked on every [dfs] invocation. Once it crosses
    // [maxExplorationSteps] (see [collectConceptSequences]'s KDoc), every branch still open is
    // truncated -- treated as having run out of depth -- instead of continuing to explore, so a
    // pathological branching-factor^maxDepth blowup degrades to a fast, logged, partial result
    // instead of a silent, very long (but technically finite) hang.
    var steps = 0L
    var budgetExceeded = false

    fun dfs(node: Node, depth: Int, onBranch: MutableSet<Node>, sequence: MutableList<T>) {
        if (!budgetExceeded) {
            ++steps
            val stepBudgetExceeded = steps > maxExplorationSteps
            // Checking the clock on every step would dominate runtime on cheap steps, so it's only
            // sampled every 4096 steps -- plenty fine-grained relative to [maxExplorationSteps].
            val wallClockExceeded =
                deadlineNanos != null &&
                    (steps and 0xFFFL) == 0L &&
                    System.nanoTime() >= deadlineNanos
            if (stepBudgetExceeded || wallClockExceeded) {
                budgetExceeded = true
                log.warn(
                    "collectConceptSequences: exploration from {} truncated after {} steps " +
                        "(maxDepth={}) because its {} was exceeded; truncating all branches " +
                        "still open at this point as if they had run out of depth. The returned " +
                        "sequences for this start are a best-effort, possibly-incomplete subset " +
                        "of the true complete set.",
                    start,
                    steps,
                    maxDepth,
                    if (wallClockExceeded) "wall-clock deadline ($maxWallClockMillis ms)"
                    else "step budget ($maxExplorationSteps steps)",
                )
            }
        }

        val hit = predicate(node)
        if (hit != null) sequence.add(hit)

        // Count live edges without allocating a filtered list: this runs once per node per
        // branch, so avoiding the intermediate List (and the extra nextPDG wrapper allocation
        // node.nextPDG.filter{} would need) matters given how often dfs() can run. Iterating
        // nextPDGEdges directly also skips that wrapper, since it's the already-cached
        // collection nextPDG itself has to allocate a view over on every access.
        var liveEdgeCount = 0
        if (depth < maxDepth && !budgetExceeded) {
            for (edge in node.nextPDGEdges) {
                if (edge.end !in onBranch) liveEdgeCount++
            }
        }

        if (liveEdgeCount == 0) {
            results.add(sequence.toList())
        } else {
            for (edge in node.nextPDGEdges) {
                val next = edge.end
                if (next in onBranch) continue
                onBranch.add(next)
                dfs(next, depth + 1, onBranch, sequence)
                onBranch.remove(next)
            }
        }

        if (hit != null) sequence.removeAt(sequence.lastIndex)
    }

    dfs(start, 0, identitySetOf(start), mutableListOf())

    return results
}

/**
 * TEMPORARY, ISOLATED WORKAROUND -- do not generalize, and remove this function (switching its call
 * site(s) back to [collectConceptSequences]) once it's no longer needed.
 *
 * Same contract as [collectConceptSequences], except it suppresses a specific degenerate case that
 * breaks [compareSequenceSets]/[sequenceSimilarity]-based comparisons: whenever a node has more
 * than one *not mutually exclusive* outgoing [de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow]
 * PDG edge (i.e. a value with several independent downstream readers that *all* execute on every
 * run, not alternative branches), a DFS branch that reaches a dead end without picking up a single
 * further [predicate] hit after that point is dropped instead of being added to the result. Such a
 * branch doesn't represent a real alternative execution -- every one of its sibling branches from
 * the same fork happens too -- so keeping it around only adds a content-free, pure-prefix duplicate
 * of whichever sibling branch *did* pick up more hits, and that duplicate is exactly what skews
 * [compareSequenceSets]'s `min` aggregation (see `CryptoConceptSimilarityTest`).
 *
 * Genuine [de.fraunhofer.aisec.cpg.graph.edges.flows.ControlDependence] forks (e.g. an early
 * return) are never affected: a branch that stops short because of a real, mutually-exclusive
 * control decision is always kept, regardless of length, since it reflects an execution that
 * actually differs from its sibling branches.
 *
 * Implementation notes (performance): each element of [starts] is explored on its own coroutine,
 * since the branches below different starts never interact. Those coroutines run on
 * [Dispatchers.Default], so [predicate] may be invoked concurrently from several threads. This is a
 * suspending function: it waits for them without blocking the caller's thread, so it can be called
 * from a coroutine that itself runs on [Dispatchers.Default]; callers outside a coroutine wrap it
 * in [kotlinx.coroutines.runBlocking]. Within a single start's exploration, [predicate] is cached
 * per node (it is invoked at most once per distinct node), and the set of continuations
 * ("suffixes") of a node is memoized whenever that node cannot be its own descendant -- i.e. it is
 * not part of any cycle in the [maxDepth]-bounded reachable subgraph, detected once up front via
 * Tarjan's algorithm. This collapses the repeated re-exploration that would otherwise happen every
 * time two branches reconverge on the same downstream node (a very common "diamond" shape wherever
 * a value has more than one reader), without affecting nodes that sit on an actual PDG cycle
 * (loops): those keep the original, ancestor-sensitive, branch-by-branch recursion.
 *
 * That ancestor-sensitive fallback is unmemoized, so a loop body that also contains a "real fork"
 * (a node with more than one live, non-exclusive outgoing edge, e.g. several readers of the same
 * loop-carried value) is re-explored from scratch on every iteration reachable within [maxDepth],
 * i.e. up to branching-factor^iterations work -- astronomically slow, though still mathematically
 * finite, for an unlucky combination of loop and [maxDepth]. [maxExplorationSteps] bounds this:
 * once a single element of [starts] has consumed that many [suffixesOf] calls, every branch still
 * open at that point is cut short exactly as if it had just run out of [maxDepth] (same as any
 * other dead end -- see [collectConceptSequences]'s KDoc), and a warning is logged. The
 * already-completed parts of the result are returned as-is; nothing throws and the other elements
 * of [starts] are unaffected. The result for the truncated start is a best-effort,
 * possibly-incomplete subset of the true maximal sequences -- treat a truncation warning as a
 * signal to lower [maxDepth] or investigate the loop/fork combination responsible, not as a
 * transient error to retry.
 *
 * [maxWallClockMillis] is an optional *additional* safety net on top of [maxExplorationSteps], for
 * callers that care about a hard wall-clock deadline (e.g. a CI time budget) more than exact
 * reproducibility: once that many milliseconds have elapsed since this call began -- a single
 * deadline shared by every element of [starts], not a fresh budget per element -- each one still
 * exploring is truncated the same way [maxExplorationSteps] truncates it (every branch still open
 * at that point is cut short as if it had just run out of [maxDepth], and already-completed
 * branches are kept). Sharing one deadline matters because [starts] are explored concurrently on
 * [Dispatchers.Default], which only has as many worker threads as CPU cores: with more elements in
 * [starts] than that, later ones wait for an earlier batch to finish before they even start, and a
 * per-element deadline would let each batch consume its own full budget, making the actual
 * wall-clock bound a multiple of [maxWallClockMillis] instead of [maxWallClockMillis] itself.
 * Unlike [maxExplorationSteps], this makes the result non-deterministic -- the same graph can
 * truncate at a different point, or not at all, depending on machine speed and load at the time it
 * ran, which breaks the "same graph always yields the same score" property the rest of this
 * similarity pipeline otherwise guarantees. Defaults to 10 minutes as a safety net against the
 * pathological (loop + non-exclusive fork) blowup described above outrunning [maxExplorationSteps]
 * on a slow or loaded machine; pass `null` to disable it and rely solely on the deterministic
 * [maxDepth]/[maxExplorationSteps] budgets when exact reproducibility matters more than a hard
 * deadline.
 */
suspend fun <T> collectMaximalConceptSequences(
    starts: Set<Node>,
    maxDepth: Int,
    predicate: (Node) -> T?,
    maxExplorationSteps: Long = 500_000L,
    maxWallClockMillis: Long? = 600_000L,
): Set<List<T>> = coroutineScope {
    // Computed once, before any coroutine is dispatched, so the deadline is a single point in
    // time shared by every element of [starts] -- not a fresh "maxWallClockMillis from now"
    // granted to each one individually. Dispatchers.Default only has as many worker threads as
    // there are CPU cores, so if [starts] has more elements than that, later ones don't start
    // running until an earlier batch finishes; computing the deadline per-start would let each
    // batch consume its own full budget, making the real wall-clock bound a multiple of
    // [maxWallClockMillis] instead of [maxWallClockMillis] itself.
    val deadlineNanos = maxWallClockMillis?.let { System.nanoTime() + it * 1_000_000L }
    starts
        .map { start ->
            async(Dispatchers.Default) {
                collectMaximalSuffixesFrom(
                    start,
                    maxDepth,
                    predicate,
                    maxExplorationSteps,
                    maxWallClockMillis,
                    deadlineNanos,
                )
            }
        }
        .awaitAll()
        .flatten()
        .toSet()
}

/**
 * Explores [start] alone (see [collectMaximalConceptSequences]) and returns the resulting set of
 * sequences. Split out so each start can run on its own coroutine independently.
 */
private fun <T> collectMaximalSuffixesFrom(
    start: Node,
    maxDepth: Int,
    predicate: (Node) -> T?,
    maxExplorationSteps: Long,
    maxWallClockMillis: Long?,
    deadlineNanos: Long?,
): Set<List<T>> {
    val predicateCache = IdentityHashMap<Node, T?>()
    fun cachedPredicate(node: Node): T? {
        if (predicateCache.containsKey(node)) return predicateCache[node]
        return predicate(node).also { predicateCache[node] = it }
    }

    // Nodes that cannot be their own ancestor (i.e. cannot sit on a cycle) within the reachable,
    // depth-bounded subgraph: these are safe to memoize regardless of which ancestors happen to be
    // on the current DFS branch, since nothing below them can ever loop back to one of those
    // ancestors (doing so would make them part of a cycle themselves, contradicting that they
    // aren't). See [acyclicNodesWithin]'s KDoc for the full argument.
    val memoizable = acyclicNodesWithin(start, maxDepth)
    val memo = IdentityHashMap<Node, MutableMap<Int, Set<List<T>>>>()

    // A per-start call counter, checked on every [suffixesOf] invocation. Once it crosses
    // [maxExplorationSteps] (see [collectMaximalConceptSequences]'s KDoc), every branch still open
    // is truncated -- treated as having run out of depth -- instead of continuing to explore, so a
    // pathological (loop + non-exclusive fork) blowup degrades to a fast, logged, partial result
    // instead of a silent, very long (but technically finite) hang.
    var steps = 0L
    var budgetExceeded = false

    // Returns the set of maximal continuations from [node] onward (including [node]'s own hit, if
    // any), i.e. what the original mutable-sequence-plus-backtracking DFS would have appended to
    // `sequence` before unwinding past [node]. [depthRemaining] counts hops still allowed, and
    // [onBranch] is the set of nodes already on the current branch (for cycle avoidance) -- both
    // match the original dfs()'s (depth, maxDepth) and `onBranch` one-to-one.
    fun suffixesOf(
        node: Node,
        depthRemaining: Int,
        droppableIn: Boolean,
        onBranch: MutableSet<Node>,
    ): Set<List<T>> {
        if (!budgetExceeded) {
            ++steps
            val stepBudgetExceeded = steps > maxExplorationSteps
            // Checking the clock on every step would dominate runtime on cheap steps, so it's only
            // sampled every 4096 steps -- plenty fine-grained relative to [maxExplorationSteps].
            val wallClockExceeded =
                deadlineNanos != null &&
                    (steps and 0xFFFL) == 0L &&
                    System.nanoTime() >= deadlineNanos
            if (stepBudgetExceeded || wallClockExceeded) {
                budgetExceeded = true
                log.warn(
                    "collectMaximalConceptSequences: exploration from {} truncated after {} " +
                        "steps (maxDepth={}) because its {} was exceeded; truncating all " +
                        "branches still open at this point as if they had run out of depth. The " +
                        "returned sequences for this start are a best-effort, " +
                        "possibly-incomplete subset of the true maximal ones. This usually means " +
                        "a PDG cycle (loop) contains a non-exclusive fork (a node with several " +
                        "live readers of the same value), which defeats this function's " +
                        "memoization and falls back to exponential, branch-by-branch " +
                        "re-exploration on every loop iteration reachable within maxDepth.",
                    start,
                    steps,
                    maxDepth,
                    if (wallClockExceeded) "wall-clock deadline ($maxWallClockMillis ms)"
                    else "step budget ($maxExplorationSteps steps)",
                )
            }
        }

        val canMemo = node in memoizable
        val memoKey = (depthRemaining shl 1) or (if (droppableIn) 1 else 0)
        if (canMemo) {
            memo[node]?.get(memoKey)?.let {
                return it
            }
        }

        val hit = cachedPredicate(node)
        // A hit always proves this branch carries information beyond its last fork; otherwise the
        // incoming state (droppable or not) still applies.
        val droppable = if (hit != null) false else droppableIn

        // Count live edges without allocating a filtered list: this runs once per node per branch,
        // so avoiding the intermediate List matters.
        var liveEdgeCount = 0
        if (depthRemaining > 0 && !budgetExceeded) {
            for (edge in node.nextPDGEdges) {
                if (edge.end !in onBranch) liveEdgeCount++
            }
        }

        val tails: Set<List<T>> =
            if (liveEdgeCount == 0) {
                if (!droppable) setOf(emptyList()) else emptySet()
            } else {
                // Only a node with more than one live outgoing edge is an actual fork/choice; a
                // single successor is a mandatory hop, not something to be "redundant" relative to.
                val isRealFork = liveEdgeCount > 1
                val acc = mutableSetOf<List<T>>()
                for (edge in node.nextPDGEdges) {
                    val next = edge.end
                    if (next in onBranch) continue
                    val childDroppable =
                        when {
                            // A real control alternative is never discarded, however short.
                            edge is ControlDependence -> false
                            // Re-arm: this child is one of several non-exclusive readers of the
                            // same value, so it's only worth keeping if it adds something new.
                            edge is Dataflow && isRealFork -> true
                            // No real choice was made reaching this child; inherit current state.
                            else -> droppable
                        }
                    onBranch.add(next)
                    acc += suffixesOf(next, depthRemaining - 1, childDroppable, onBranch)
                    onBranch.remove(next)
                }
                acc
            }

        val result = if (hit != null) tails.mapTo(mutableSetOf()) { listOf(hit) + it } else tails

        if (canMemo) {
            memo.getOrPut(node) { mutableMapOf() }[memoKey] = result
        }

        return result
    }

    return suffixesOf(start, maxDepth, droppableIn = false, onBranch = identitySetOf(start))
}

/**
 * The nodes reachable from [start] within [maxDepth] [Node.nextPDG] hops (a safe superset of what
 * the bounded DFS in [collectMaximalConceptSequences] can ever visit from [start]), restricted to
 * those that are *not* part of any cycle in that reachable subgraph -- found via Tarjan's strongly
 * connected components algorithm.
 *
 * Why this is the right (and sound) criterion for memoizing a node's continuations independent of
 * the ancestors on the current DFS branch: suppose node `X` is not part of any cycle, but one of
 * its descendants `Y` (reachable from `X`) has an edge back to some node `A` that is an ancestor of
 * `X` on the current branch. Since `A` is an ancestor of `X`, there is a path `A -> ... -> X`;
 * since `Y` is a descendant of `X`, there is a path `X -> ... -> Y`; and `Y -> A` closes the loop.
 * That means `A`, `X`, and `Y` all lie on one cycle -- including `X`, contradicting the assumption
 * that `X` isn't part of any cycle. So a non-cyclic node can never have a descendant that loops
 * back to one of *its* ancestors, which is exactly the only way [Node.nextPDG]'s cycle-avoidance
 * (`onBranch` in the DFS above) could make a node's continuations depend on anything other than
 * `(node, depthRemaining, droppable)`.
 */
private fun acyclicNodesWithin(start: Node, maxDepth: Int): IdentitySet<Node> {
    val universe = identitySetOf(start)
    var frontier: List<Node> = listOf(start)
    var hops = 0
    while (hops < maxDepth && frontier.isNotEmpty()) {
        val next = mutableListOf<Node>()
        for (node in frontier) {
            for (successor in node.nextPDG) {
                if (universe.add(successor)) next.add(successor)
            }
        }
        frontier = next
        hops++
    }

    val adjacency = IdentityHashMap<Node, List<Node>>()
    universe.forEach { node -> adjacency[node] = node.nextPDG.filter { it in universe } }

    var indexCounter = 0
    val indices = IdentityHashMap<Node, Int>()
    val lowlink = IdentityHashMap<Node, Int>()
    val onStack = identitySetOf<Node>()
    val stack = ArrayDeque<Node>()
    val acyclic = identitySetOf<Node>()

    fun strongConnect(v: Node) {
        indices[v] = indexCounter
        lowlink[v] = indexCounter
        indexCounter++
        stack.addLast(v)
        onStack.add(v)

        for (w in adjacency[v] ?: emptyList()) {
            if (w !in indices) {
                strongConnect(w)
                lowlink[v] = minOf(lowlink[v]!!, lowlink[w]!!)
            } else if (w in onStack) {
                lowlink[v] = minOf(lowlink[v]!!, indices[w]!!)
            }
        }

        if (lowlink[v] == indices[v]) {
            val component = mutableListOf<Node>()
            while (true) {
                val w = stack.removeLast()
                onStack.remove(w)
                component.add(w)
                if (w === v) break
            }
            // A trivial (single-node) component is only truly acyclic if that node has no
            // self-loop -- Tarjan reports a self-loop as its own singleton SCC too.
            val only = component.singleOrNull()
            if (only != null && only !in (adjacency[only] ?: emptyList())) {
                acyclic.add(only)
            }
        }
    }

    universe.forEach { node -> if (node !in indices) strongConnect(node) }

    return acyclic
}

/**
 * Applies [toLabel] to every element of every list in `this`, returning the (again deduplicated)
 * set of resulting `List<String>`s. Two elements that map to the same label collapse together, so
 * this is expected to shrink the set further on top of [collectConceptSequences]'s own
 * deduplication (e.g. two different [de.fraunhofer.aisec.cpg.graph.concepts.Concept] *instances* of
 * the same concept class/attributes become the same string).
 */
fun <T> Set<List<T>>.mapElements(toLabel: (T) -> String): Set<List<String>> =
    map { list -> list.map(toLabel) }.toSet()
