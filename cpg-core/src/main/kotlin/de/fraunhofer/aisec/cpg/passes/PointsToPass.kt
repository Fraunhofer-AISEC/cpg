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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Function.FSEntry
import de.fraunhofer.aisec.cpg.graph.edges.flows.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.expressions.Return
import de.fraunhofer.aisec.cpg.graph.expressions.UnknownMemoryValue
import de.fraunhofer.aisec.cpg.graph.types.FunctionPointerType
import de.fraunhofer.aisec.cpg.graph.types.NumericType
import de.fraunhofer.aisec.cpg.graph.types.ObjectType
import de.fraunhofer.aisec.cpg.graph.types.PointerType
import de.fraunhofer.aisec.cpg.graph.types.UnknownType
import de.fraunhofer.aisec.cpg.helpers.ConcurrentIdentitySet
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.helpers.Util.matchArgumentsToCallParameters
import de.fraunhofer.aisec.cpg.helpers.concurrentIdentitySetOf
import de.fraunhofer.aisec.cpg.helpers.functional.*
import de.fraunhofer.aisec.cpg.helpers.functional.TripleLattice
import de.fraunhofer.aisec.cpg.helpers.functional.TupleLattice.Element
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import de.fraunhofer.aisec.cpg.helpers.mapFiltered
import de.fraunhofer.aisec.cpg.helpers.mapFilteredTo
import de.fraunhofer.aisec.cpg.helpers.mapFlatMappedTo
import de.fraunhofer.aisec.cpg.helpers.toIdentitySet
import de.fraunhofer.aisec.cpg.passes.PointsToPass.NodeWithPropertiesKey
import de.fraunhofer.aisec.cpg.passes.configuration.DependsOn
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.Pair
import kotlin.collections.MutableSet
import kotlin.collections.contains
import kotlin.collections.filter
import kotlin.collections.map
import kotlin.let
import kotlin.text.contains
import kotlin.text.ifEmpty
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

/**
 * The key of [nodesCreatingUnknownValues]. The [node] is compared by identity, the [name] by
 * equality.
 *
 * We cannot use a plain `Pair<Node, Name>` here: [Node.equals] compares name, code, location and
 * class, so two *different* nodes which happen to originate from the same source location - e.g.
 * the declarations of a header which is included by two translation units - would be considered the
 * same key and would share one synthetic value node. [Name], in contrast, is a value type where two
 * equal names must map to the same entry.
 *
 * [Literal]s are the exception: they are keyed by their value, because two literals with the same
 * value denote the same thing. Keying them by identity created a new synthetic node per literal, so
 * a loop added one per iteration and never reached its fixpoint.
 */
private data class UnknownValueKey(val node: Node, val name: Name) {
    /** What identifies [node] in this key: the value of a [Literal], the identity of all else. */
    private val nodeKey: Any =
        if (node is Literal<*>) LiteralValueKey(node.value) else PointsToPass.IdKey(node)

    override fun equals(other: Any?) =
        other is UnknownValueKey && nodeKey == other.nodeKey && name == other.name

    override fun hashCode() = 31 * nodeKey.hashCode() + name.hashCode()
}

/** The value of a [Literal], as part of an [UnknownValueKey]. */
private data class LiteralValueKey(val value: Any?)

/**
 * Caches the synthetic [MemoryAddress]/[UnknownMemoryValue] nodes we create for a node whose value
 * or field address we do not know, so that we create each of them only once. Cleared in
 * [PointsToPass.finalCleanup].
 */
private val nodesCreatingUnknownValues = ConcurrentHashMap<UnknownValueKey, MemoryAddress>()

/**
 * Where a synthetic node from [syntheticNodeFor] comes from: the first node of its chain which is
 * not synthetic, and how many synthetic nodes lie between that one and this one (including this
 * one).
 */
private class SyntheticOrigin(val root: Node, val depth: Int, val isSummary: Boolean)

/** The [SyntheticOrigin] of every node created by [syntheticNodeFor]. */
private val syntheticOrigins = ConcurrentHashMap<PointsToPass.IdKey<Node>, SyntheticOrigin>()

/** The key of [summaryNodes]: the root of a chain, the name, and whether this is a value. */
private data class SummaryKey(val rootAndName: UnknownValueKey, val isValue: Boolean)

/** The summary nodes created by [syntheticNodeFor] once a chain reached its maximum depth. */
private val summaryNodes = ConcurrentHashMap<SummaryKey, MemoryAddress>()

/**
 * The number of synthetic nodes a chain may consist of before [syntheticNodeFor] summarizes the
 * rest of it.
 */
/**
 * The configuration of the [PointsToPass] currently running.
 *
 * [syntheticNodeFor] and [normalizeFieldAccessPath] need limits from it, but they are top-level
 * helpers reached through a chain of [PointsToState.Element] extensions which never sees the pass,
 * and threading a parameter through all of them would change a dozen public signatures for a value
 * that is the same for a whole run. So it is kept here, next to the caches which are scoped the
 * same way: set in [PointsToPass.accept], reset in [PointsToPass.finalCleanup].
 *
 * It defaults to a [PointsToPass.Configuration] with its declared defaults rather than to "no
 * limits": these two limits are what stops a loop over a recursive data structure from producing a
 * new name on every iteration, and a pass which was never handed a configuration still needs them.
 */
@Volatile internal var activePointsToConfiguration = PointsToPass.Configuration()

/**
 * Returns the synthetic [MemoryAddress] or [UnknownMemoryValue] for [name] relative to [base], i.e.
 * the address of one of its fields or its unknown value, and creates it with [create] if there is
 * none yet.
 *
 * Every such node can be the [base] of another one, e.g. in a loop like `p = &p->next;`, which
 * reaches a new field address in every iteration. To make such loops reach a fixpoint, we count how
 * many synthetic nodes a chain consists of. Once it exceeds
 * [PointsToPass.Configuration.maxSyntheticChainDepth], we return one summary node per chain root
 * and [name] instead of a new node (k-limiting). A summary node stands for many memory locations,
 * so writes to it must not replace its previous values (see [isSummaryNode]).
 */
private fun syntheticNodeFor(
    base: Node,
    name: Name,
    isValue: Boolean,
    create: () -> MemoryAddress,
): MemoryAddress {
    val baseOrigin = syntheticOrigins[PointsToPass.IdKey(base)]
    val root = baseOrigin?.root ?: base
    val depth = (baseOrigin?.depth ?: 0) + 1

    val maxChainDepth = activePointsToConfiguration.maxSyntheticChainDepth
    if (maxChainDepth == null || depth <= maxChainDepth) {
        return nodesCreatingUnknownValues.computeIfAbsent(UnknownValueKey(base, name)) {
            create().also {
                syntheticOrigins[PointsToPass.IdKey(it)] = SyntheticOrigin(root, depth, false)
            }
        }
    }

    return summaryNodes.computeIfAbsent(SummaryKey(UnknownValueKey(root, name), isValue)) {
        create().also {
            // Everything derived from a summary node is summarized as well
            syntheticOrigins[PointsToPass.IdKey(it)] = SyntheticOrigin(root, maxChainDepth, true)
        }
    }
}

/**
 * Whether [node] is a summary node of [syntheticNodeFor], which stands for many memory locations.
 */
private fun isSummaryNode(node: Node): Boolean =
    syntheticOrigins[PointsToPass.IdKey(node)]?.isSummary == true

/**
 * The number of [Function]s in the [TranslationResult] we are analyzing, i.e. the number of targets
 * this pass is going to be handed. Note that this counts declarations and definitions separately,
 * so a function which is declared in a header and defined in a source file contributes two.
 *
 * This is global rather than a field because [consumeTarget] creates a fresh pass instance for
 * every single target, so an instance field could never accumulate anything.
 */
var totalFunctionCount = 0

/**
 * The number of targets we have been handed so far, used to report the progress against
 * [totalFunctionCount]. Only the top-level analysis of a target is counted: a function which we
 * analyze early because somebody calls it (see [PointsToPass.calculateFunctionSummaries]) is
 * counted when its own turn comes, not when it is analyzed as a callee. Otherwise this would count
 * *visits* rather than targets and would run past [totalFunctionCount].
 */
var analyzedFunctionCount = 0

private const val FIELD_ACCESS_SUMMARY_SEGMENT = "<summary>"

typealias GeneralStateEntry =
    TripleLattice<
        PowersetLattice.Element<Node>,
        PowersetLattice.Element<NodeWithPropertiesKey>,
        PowersetLattice.Element<NodeWithPropertiesKey>,
    >

/**
 * A typealias for an element in the generalState. The first element represent possible addresses,
 * the second element represents possible memory values and the third element represents the last
 * writes with their properties.
 */
typealias GeneralStateEntryElement =
    TripleLattice.Element<
        // Address
        PowersetLattice.Element<Node>,
        // MemoryValues
        PowersetLattice.Element<NodeWithPropertiesKey>,
        // prevDFG
        PowersetLattice.Element<NodeWithPropertiesKey>,
    >

/**
 * A typealias for an element in the declarationState. The first element represent possible
 * addresses, the second element represents the values with an indication if it comes from a short
 * function summary and the third element represents the last writes with their properties.
 */
typealias DeclarationStateEntryElement =
    TripleLattice.Element<
        // Address
        PowersetLattice.Element<Node>,
        // Values (Node, shortFS yes or no)
        PowersetLattice.Element<Pair<Node, Boolean>>,
        // LastWrites (Node, Properties(shortFS yes or no, Granularity, ...))
        PowersetLattice.Element<NodeWithPropertiesKey>,
    >

typealias SingleGeneralStateElement = ConcurrentMapLattice.Element<Node, GeneralStateEntryElement>

typealias SingleDeclarationStateElement =
    ConcurrentMapLattice.Element<Node, DeclarationStateEntryElement>

typealias SingleGeneralState = ConcurrentMapLattice<Node, GeneralStateEntryElement>

typealias SingleDeclarationState = ConcurrentMapLattice<Node, DeclarationStateEntryElement>

class DeclarationStateEntry(
    addresses: PowersetLattice<Node>,
    values: PowersetLattice<Pair<Node, Boolean>>,
    lastWrites: PowersetLattice<NodeWithPropertiesKey>,
) :
    TripleLattice<
        PowersetLattice.Element<Node>,
        PowersetLattice.Element<Pair<Node, Boolean>>,
        PowersetLattice.Element<NodeWithPropertiesKey>,
    >(addresses, values, lastWrites) {
    class Element(
        one: PowersetLattice.Element<Node>,
        two: PowersetLattice.Element<Pair<Node, Boolean>>,
        three: PowersetLattice.Element<NodeWithPropertiesKey>,
    ) :
        TripleLattice.Element<
            PowersetLattice.Element<Node>,
            PowersetLattice.Element<Pair<Node, Boolean>>,
            PowersetLattice.Element<NodeWithPropertiesKey>,
        >(one, two, three) {
        override fun compare(other: Lattice.Element): Order {
            if (this === other) return Order.EQUAL

            if (other !is DeclarationStateEntry.Element)
                throw IllegalArgumentException(
                    "$other should be of type Element but is of type ${other.javaClass}"
                )

            val result1 = this@Element.first.compare(other.first)
            val result2 = this@Element.second.compare(other.second)
            return compareMultiple(result1, result2)
        }
    }
}

class PointsToState(
    innerLattice1: Lattice<SingleGeneralStateElement>,
    innerLattice2: Lattice<SingleDeclarationStateElement>,
) :
    TupleLattice<SingleGeneralStateElement, SingleDeclarationStateElement>(
        innerLattice1,
        innerLattice2,
    ) {
    infix fun <A : Lattice.Element, B : Lattice.Element> A.to(that: B): TupleLattice.Element<A, B> =
        Element(this, that)

    override val bottom: Element
        get() = Element(innerLattice1.bottom, innerLattice2.bottom)

    override suspend fun lub(
        one: TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>,
        two: TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>,
        allowModify: Boolean,
        widen: Boolean,
        concurrencyCounter: Int,
    ): PointsToState.Element {
        val result =
            super.lub(
                one = one,
                two = two,
                allowModify = allowModify,
                widen = widen,
                concurrencyCounter = ParallelismBudget.inner,
            )
        return result as? PointsToState.Element ?: Element(result)
    }

    override suspend fun glb(
        one: TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>,
        two: TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>,
    ): PointsToState.Element {
        val result = super.glb(one, two)
        return result as? PointsToState.Element ?: Element(result)
    }

    override fun duplicate(
        one: TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>
    ): TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement> {
        return Element(super.duplicate(one))
    }

    class Element(first: SingleGeneralStateElement, second: SingleDeclarationStateElement) :
        TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>(
            first,
            second,
        ) {
        constructor(
            tupleState:
                TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement>
        ) : this(tupleState.first, tupleState.second)

        override fun compare(other: Lattice.Element): Order {
            if (this === other) return Order.EQUAL

            if (other !is Element)
                throw IllegalArgumentException(
                    "$other should be of type Element but is of type ${other.javaClass}"
                )

            // There are some occasions were we need to compare both the generalState and the
            // DeclarationState (instead of only the DeclarationState), so let's do that
            val firstResult = this@Element.first.compare(other.first)
            val secondResult = this@Element.second.compare(other.second)
            return compareMultiple(firstResult, secondResult)
        }

        suspend fun parallelCompare(other: Lattice.Element): Order {
            if (this === other) return Order.EQUAL

            if (other !is Element)
                throw IllegalArgumentException(
                    "$other should be of type Element but is of type ${other.javaClass}"
                )

            if (
                this.declarationsState.size < MIN_CHUNK_SIZE ||
                    this.generalState.size < MIN_CHUNK_SIZE
            ) {
                return compare(other)
            }

            // There are some occasions were we need to compare both the generalState and the
            // DeclarationState (instead of only the DeclarationState), so let's do that
            val firstResult = this@Element.first.parallelCompare(other.first)
            currentCoroutineContext().ensureActive()
            val secondResult = this@Element.second.parallelCompare(other.second)
            return compareMultiple(firstResult, secondResult)
        }

        override fun duplicate():
            TupleLattice.Element<SingleGeneralStateElement, SingleDeclarationStateElement> {
            return Element(super.duplicate())
        }
    }
}

/**
 * Returns a name that allows a human to identify the node. Mostly, this is simply the node's
 * localName, but for Literals, it is their value
 */
fun getNodeName(node: Node?): Name {
    if (node == null) return Name("")
    return when (node) {
        is Literal<*> -> Name(node.value.toString())
        is UnknownMemoryValue -> Name(node.name.localName, Name("UnknownMemoryValue"))
        is Field -> Name(node.name.localName)
        is BinaryOperator ->
            Name(
                getNodeName(node.lhs).localName +
                    " " +
                    node.operatorCode +
                    " " +
                    getNodeName(node.rhs).localName
            )
        else -> node.name
    }
}

/** Returns the depth of a Node based on its name */
fun stringToDepth(name: String): Int {
    return when (name) {
        "value" -> 1
        "derefvalue" -> 2
        "derefderefvalue" -> 3
        else -> 0
    }
}

/** clear dummys from a FunctionSummary */
fun clearFSDummies(functionSummary: ConcurrentIdentityHashMap<Node, MutableSet<FSEntry>>) {
    // Do not clear the dummies for which we don't have bodies, only the "obvious" dummies we
    // created for recursive functions
    functionSummary
        .filter { (it.key as? Literal<*>)?.value == "dummy" }
        .keys
        .forEach { functionSummary.remove(it) }
}

/**
 * Gives this node its [MemoryAddress] if it does not have one yet. Nodes which several functions
 * use, such as global variables, can get here from different threads at the same time, and they
 * must all end up with the same single address.
 */
/**
 * Whether [node] is [root] or part of the AST below it. This only follows the AST parents of [node]
 * instead of flattening the whole subtree of [root], which would also visit all the edge sets of
 * these nodes - including their DFG edges, which other threads write while they analyze their own
 * function - for every single value we look at.
 */
private val postProcessingMutex = kotlinx.coroutines.sync.Mutex()

private fun isWithin(node: Node, root: Node?): Boolean {
    if (root == null) return false
    var current: Node? = node
    while (current != null) {
        if (current === root) return true
        current = current.astParent
    }
    return false
}

private fun HasMemoryAddress.ensureMemoryAddress(create: () -> MemoryAddress) {
    if (memoryAddresses.isEmpty()) {
        synchronized(this) {
            if (memoryAddresses.isEmpty()) {
                memoryAddresses += create()
            }
        }
    }
}

private val CallToMemAddrMap =
    ConcurrentIdentityHashMap<Call, ConcurrentIdentityHashMap<Name, MemoryAddress>>()

/**
 * Resolve a MemberAccess as long as it's base no longer is a MemberAccess itself. Returns the base
 * a Name that identifies the access
 */
fun resolveMemberAccess(node: MemberAccess): Pair<Node, Name> {
    // As long as the base in itself is a MemberAccess, resolve that one
    var base: Node = node
    var newLocalname = ""
    while (base is MemberAccess) {
        val b = base.name.split("::", ".")
        val tmp = if (b.size > 1) b.last() else ""
        newLocalname = if (newLocalname.isEmpty()) tmp else "$tmp.$newLocalname"
        base = base.base
    }

    return Pair(base, Name(newLocalname, base.name))
}

private fun Name.pathDepth(): Int {
    var depth = 1
    var current = this.parent
    while (current != null) {
        depth++
        current = current.parent
    }
    return depth
}

private fun normalizeFieldAccessPath(name: Name): Name {
    val maxDepth = activePointsToConfiguration.maxFieldAccessPathDepth ?: return name
    if (name.pathDepth() <= maxDepth) {
        return name
    }

    val segments = mutableListOf<Name>()
    name.splitTo(segments)
    val rootToLeaf = segments.asReversed()
    val keep = (maxDepth - 1).coerceAtLeast(1)

    var normalized: Name? = null
    for (i in 0 until minOf(keep, rootToLeaf.size)) {
        val segment = rootToLeaf[i]
        normalized = Name(segment.localName, normalized, segment.delimiter)
    }

    val delimiter = rootToLeaf.lastOrNull()?.delimiter ?: "."
    return Name(FIELD_ACCESS_SUMMARY_SEGMENT, normalized, delimiter)
}

fun removePossibleCasts(node: Expression): Expression {
    var ret = node
    while (ret is Cast) ret = ret.expression
    return ret
}

fun isGlobal(node: Node): Boolean {
    return when (node) {
        is Variable -> {
            node.isGlobal || node.isNonLocal
        }
        is Parameter -> node.isNonLocal
        is MemberAccess -> isGlobal(node.base)
        is PointerDereference,
        is PointerReference -> {
            val input =
                removePossibleCasts(
                    (node as? PointerDereference)?.input ?: (node as PointerReference).input
                )
            isGlobal(input)
        }
        is Reference -> node.refersTo?.let(::isGlobal) == true
        is MemoryAddress -> node.isGlobal
        is Function -> true
        else -> false
    }
}

/* Recursively collect the bases from MemberAccesses and SubscriptExpressions */
fun collectBasesAndOffsets(node: Node): List<Pair<Node, Any?>> {
    val ret = mutableListOf<Pair<Node, Any?>>()

    var n: Node? = node
    while (n != null) {
        when (n) {
            is MemberAccess -> {
                ret.add(n.base to (n.refersTo ?: n.name.localName))
                n = n.base
            }
            is Subscription -> {
                ret.add(n.arrayExpression to n.subscriptExpression)
                n = n.arrayExpression
            }
            is Cast -> {
                n = n.expression
            }
            else -> break
        }
    }
    return ret
}

// We also need a place to store the derefs of global variables. The Boolean indicates if this is a
// value stored for a short function Summary
var globalDerefs = ConcurrentIdentityHashMap<Node, PowersetLattice.Element<Pair<Node, Boolean>>>()

@DependsOn(SymbolResolver::class)
@DependsOn(EvaluationOrderGraphPass::class)
@DependsOn(DFGPass::class)
open class PointsToPass(ctx: TranslationContext) : EOGStarterPass(ctx, orderDependencies = true) {
    class Configuration(
        /**
         * This specifies the maximum complexity (as calculated per
         * [Statement.cyclomaticComplexity]) a [Function] must have in order to be considered.
         */
        var maxComplexity: Int? = null,

        /** This specifies the address length (usually 64bit) */
        var addressLength: Int = 64,

        /**
         * The timeout after which we stop analyzing a function. Default 60 minutes.
         *
         * Analyzing a function has two phases which are both bounded by this, so one function can
         * take up to twice as long: first the fixpoint iteration over its EOG, and then the work of
         * writing the resulting state into the graph and deriving the function summary from it.
         *
         * Whichever phase runs out of time keeps the results it has and the analysis continues with
         * the next function, so a function which hits the timeout ends up with fewer dataflows than
         * it should have.
         *
         * Analyzing a function can also trigger a nested analysis of its own (e.g. to compute a
         * callee's function summary), which gets its own, independent [timeout] - time already
         * spent in such a callee is credited back to the caller's budget (see
         * [TimeoutBudget.credit]), so the caller is not unfairly charged for it twice, but each
         * nesting level can still *add* up to one more [timeout] of wall-clock time to the whole
         * chain if its callee is slow for a reason unrelated to the caller, up to a multiple of it;
         * see [calculateFunctionSummaries].
         */
        var timeout: Duration = 60.minutes,

        /**
         * The number of state entries after which we stop analyzing a function, i.e. the number of
         * states the analysis keeps alive times the number of entries in each of them. This is the
         * memory equivalent of [timeout] and it is treated in the same way: we keep the results we
         * have and continue with the next function.
         *
         * Unlimited (`null`) by default, matching [maxComplexity]'s convention for "no limit". An
         * entry costs roughly 500 bytes, so a budget of 20 million entries corresponds to about 10
         * GB. Set this if analyzing a single huge function must not be able to take the whole
         * analysis down with an [OutOfMemoryError].
         *
         * Unlike [timeout], a nested analysis's memory use is not credited back to its caller at
         * all: each nesting level enforces its own, fully independent [maxStateEntries], so the
         * memory bound for one top-level analysis is [maxStateEntries] times its call chain's
         * nesting depth.
         */
        var maxStateEntries: Long? = null,

        /**
         * The number of write-sites ([FSEntry.lastWrites]) a single entry of a
         * [Function.functionSummary] may record before we describe them in a coarser way. `null`
         * means unlimited, matching [maxComplexity]'s convention.
         *
         * Every write-site becomes one `prevDFG` edge at every call site of the function, so this
         * is what a summary actually costs: measured on wolfssh, `wolfSSH_connect` recorded 2,354
         * relationships but **329,573** write-sites for them, up to 404 for a single relationship -
         * and a summary that says "any of these 404 places may have written it" is barely more
         * informative than saying "this function wrote it", while costing 404 times as much to
         * apply.
         *
         * Going over the limit does not drop flows, it only describes them less precisely; see
         * [coarsenLastWrites] for the two steps it takes.
         */
        var maxLastWritesPerSummaryEntry: Int? = null,

        /**
         * The number of elements of an initializer list we analyze individually. `null` means
         * unlimited, matching [maxComplexity]'s convention. The default is the cutoff that used to
         * be hard-coded here, so a pass which is not configured keeps the limit it always had.
         *
         * Every element we look at adds a field address (and its value) to the state, so a large
         * array literal costs state without usually telling us much that its first few elements did
         * not already.
         */
        var maxArrayInitializers: Int? = 200,

        /**
         * The number of calls a [CallingContextOut] may name - the `k` of a k-CFA call-string
         * abstraction. `null` means unlimited, matching [maxComplexity]'s convention, and is what
         * this analysis did before the option existed.
         *
         * A calling context is part of a write-site's properties, and properties take part in
         * [NodeWithPropertiesKey.equals], so **every distinct call-string stores its own copy of
         * the same fact**. With no limit that is an unbounded context abstraction, and it is the
         * dominant multiplier on state size: measured on wolfssh, states above 20k powerset members
         * had 90% of their records carrying a context, averaging 2.9 calls, at 26 members per key -
         * while states below 5k had 48%, averaging 1.1 calls, at 2.4 members per key.
         *
         * Truncating keeps the *most recent* `k` calls, i.e. the ones nearest the program point the
         * record belongs to, which is what makes records collapse: they tend to share the calls
         * they came through last and to differ in the deeper chains they came from. It is applied
         * wherever a context is built, so pushes and pops are truncated alike and still match each
         * other (see [de.fraunhofer.aisec.cpg.graph.IfdsReachingSources], which compares a whole
         * call-string token for equality). Two contexts that differ only in the dropped outer calls
         * become one, which lets a flow match a return it could not have taken - an
         * over-approximation, so the result keeps every flow it had and may add some.
         */
        var maxCallStringLength: Int? = null,

        /**
         * How deep a field access path may be before we widen it to a single summary segment.
         * `null` means unlimited, matching [maxComplexity]'s convention.
         *
         * A loop like `p = p->next->next` reaches a new, longer path on every iteration, so without
         * a bound the analysis keeps producing names it has never seen and never reaches its
         * fixpoint. Beyond the limit every path collapses onto the same summary name, which is
         * applied when the name is *looked up* as well as when it is written, so a read still finds
         * what a sibling path wrote - an over-approximation rather than a lost flow.
         */
        var maxFieldAccessPathDepth: Int? = 6,

        /**
         * How many synthetic nodes a chain may consist of before we summarize the rest of it.
         * `null` means unlimited, matching [maxComplexity]'s convention.
         *
         * Same problem as [maxFieldAccessPathDepth] one level down: a loop like `p = &p->next`
         * reaches a new field address every iteration. Beyond the limit we hand out one summary
         * node per root and name instead. A summary node stands for many memory locations, so
         * writing to it must not replace its previous values - see `isSummaryNode`.
         */
        var maxSyntheticChainDepth: Int? = 6,

        /**
         * The multiple of [timeout] that the analysis of a single function may take in total,
         * including the analyses of the callees it triggers. `null` means unlimited, matching
         * [maxComplexity]'s convention.
         *
         * Analyzing a callee credits its time back to the caller's budget, so without a cap a
         * function with many callees - each with callees of their own - extends its budget over and
         * over and can run for an arbitrary multiple of [timeout]. This cap is what keeps the wall
         * clock time of one analysis bounded.
         */
        var maxTimeoutExtensionFactor: Int? = 4,

        /** This specifies if we are running after DFG edges to create the detailed shortFS * */
        var detailedShortFS: Boolean = true,

        /**
         * specifies if we draw the current(deref)derefvalue-DFG Edges. Not sure if we want/need
         * them
         */
        var drawCurrentDerefDFG: Boolean = true,
        /**
         * The number of functions which are analyzed at the same time. With a value larger than 1,
         * the functions are grouped into waves of independent components of the call graph (see
         * [de.fraunhofer.aisec.cpg.helpers.orderEOGStartersInWaves]) and the components of one wave
         * are analyzed in parallel, callees before callers. A callee is then analyzed in its own
         * turn and not on demand inside the time budget of its caller. The cores that are not used
         * by the tasks of a wave are used for the work inside the tasks. 1 (the default) analyzes
         * the functions one after the other. 0 chooses the number of available cores, but at most
         * one per gigabyte of the maximum heap size, as every function which is analyzed at the
         * same time keeps its own state in memory.
         *
         * Note: The result of a parallel analysis is not (yet) the same as the one of a sequential
         * analysis. On large inputs which hit the [timeout], it contains noticeably fewer
         * context-sensitive edges.
         */
        var parallelism: Int = 1,
    ) : PassConfiguration()

    override val maxParallelism: Int
        get() =
            passConfig<Configuration>()?.parallelism.let {
                if (it == null) 1 else if (it == 0) autoParallelism() else it.coerceAtLeast(1)
            }

    /** The number of cores, but at most one for every gigabyte of heap we may use. */
    private fun autoParallelism(): Int {
        val gigabytes = (Runtime.getRuntime().maxMemory() / (1L shl 30)).toInt()
        return CPU_CORES.coerceAtMost(gigabytes).coerceAtLeast(1)
    }

    // For recursive creation of FunctionSummaries, we have to make sure that we don't run in
    // circles. Therefore, we store the chain of Functions we currently analyze
    private val functionSummaryAnalysisChain = mutableListOf<Function>()

    /**
     * Index for [mergeFSEntry], keyed by the same [Node] (a parameter or a [Return]) that
     * [Function.functionSummary] itself is keyed by. See [mergeFSEntry] for why this is needed at
     * all. Scoped to this pass instance rather than made global: unlike
     * [nodesCreatingUnknownValues] or [CallToMemAddrMap], nothing here needs to survive past this
     * instance's own targets, and a fresh instance is created per target anyway (see
     * [consumeTarget]).
     */
    private val fsEntryIndex =
        ConcurrentIdentityHashMap<Node, ConcurrentHashMap<FSEntry, FSEntry>>()

    /**
     * Adds [newEntry] to the [Function.functionSummary] of the function it belongs to, under [key]
     * (one of its parameters, or a [Return]), merging its `lastWrites` into a matching existing
     * entry instead of adding a redundant, separate one.
     *
     * Without this, a set of [FSEntry] accumulates one entry *per write-site* instead of one entry
     * *per relationship*: [FSEntry.equals] ignores `lastWrites` on purpose, but a plain `Set.add()`
     * only checks equals to decide whether to skip an insert - it does not merge into whatever it
     * found equal. A widely-aliased parameter (many field addresses, each with its own partial
     * `lastWrites`) or a [Return] revisited many times while [Lattice.iterateEOG] converges to a
     * fixpoint both funnel through here, and either can turn one logical fact into many thousands
     * of entries that never collapse back down - which is how a single function's summary grows to
     * gigabytes.
     *
     * The index is keyed by [FSEntry] itself, using its `lastWrites`-excluding equals/hashCode, so
     * finding the existing entry (if any) is an O(1) lookup rather than a scan.
     */
    /**
     * Keeps [entry]'s write-sites within [Configuration.maxLastWritesPerSummaryEntry] by describing
     * them more coarsely, in two steps, so that we lose precision rather than whole dataflows:
     * 1. Forget *which field* each write targeted, i.e. record that the write went through `x`
     *    rather than through `x.field`, and let the write-sites which only differed in that
     *    collapse into one. A caller then draws one edge per write-site instead of one per
     *    (write-site, field) pair.
     * 2. If that is still not enough, replace the lot with the single statement that [owner] wrote
     *    it. This is the same description [calculatePrevDFGs] already falls back to for an entry
     *    with no write-sites at all, so callers need not learn anything new to handle it.
     *
     * A concurrent [mergeFSEntry] can add a write-site while we are replacing the set and have it
     * dropped. That is the same kind of loss we are deliberately taking here anyway, and the next
     * merge pushes the entry over the limit again and re-coarsens it, so the set stays bounded
     * either way.
     */
    private fun coarsenLastWrites(entry: FSEntry, owner: Function) {
        val limit = passConfig<Configuration>()?.maxLastWritesPerSummaryEntry ?: return
        if (entry.lastWrites.size <= limit) return

        synchronized(entry) {
            if (entry.lastWrites.size <= limit) return

            val withoutFields =
                entry.lastWrites.mapTo(mutableSetOf()) { (node, properties) ->
                    if (properties.none { it is PartialDataflowGranularity<*> }) {
                        NodeWithPropertiesKey(node, properties)
                    } else {
                        NodeWithPropertiesKey(
                            node,
                            properties.filterNotTo(equalLinkedHashSetOf()) {
                                it is PartialDataflowGranularity<*>
                            },
                        )
                    }
                }

            val replacement =
                if (withoutFields.size <= limit) withoutFields
                else setOf(NodeWithPropertiesKey(owner, equalLinkedHashSetOf()))

            entry.lastWrites.clear()
            entry.lastWrites.addAll(replacement)
        }
    }

    private fun mergeFSEntry(
        functionSummary: ConcurrentIdentityHashMap<Node, MutableSet<FSEntry>>,
        key: Node,
        newEntry: FSEntry,
        /** The [Function] whose summary this is; the coarsest description of any of its writes. */
        owner: Function,
        // Whether newEntry.lastWrites is shared with other entries; if so, a new entry gets a copy
        // that later merges may modify
        copyLastWritesOnInsert: Boolean = false,
    ) {
        val index = fsEntryIndex.computeIfAbsent(key) { ConcurrentHashMap() }
        // computeIfAbsent runs the lambda at most once per key and atomically publishes its result,
        // so concurrent inserters of the same logical entry cannot end up with two of them -
        // exactly
        // one of them wins and adds newEntry to functionSummary, and the others merge into it
        // below.
        var inserted: FSEntry? = null
        val stored =
            index.computeIfAbsent(newEntry) {
                (if (copyLastWritesOnInsert || it.lastWrites is PowersetLattice.Element<*>)
                    // A plain concurrent set is enough here: NodeWithPropertiesKey has a
                    // structural equals/hashCode, so we do not need the wrapper objects of
                    // the lattice element for every single write-site.
                    it.copy(lastWrites = concurrentCopyOfLastWrites(it.lastWrites))
                    else it)
                    .also { entry -> inserted = entry }
            }
        if (stored === inserted) {
            functionSummary.computeIfAbsent(key) { ConcurrentHashMap.newKeySet() }.add(stored)
        } else {
            stored.lastWrites.addAll(newEntry.lastWrites)
        }
        coarsenLastWrites(stored, owner)
    }

    override fun cleanup() {
        // Nothing to do. Note that the caches below are shared between all targets of one pass
        // execution, so they must not be cleared here, only in [finalCleanup].
    }

    /**
     * Clears the caches that are shared between all targets of this pass. They are only meaningful
     * while the pass is running: afterwards, they keep every [Call] and every synthetic
     * [MemoryAddress]/[UnknownMemoryValue] we ever created alive, including the ones which never
     * made it into the graph because the state they were created for was discarded again.
     */
    override fun finalCleanup() {
        nodesCreatingUnknownValues.clear()
        syntheticOrigins.clear()
        summaryNodes.clear()
        CallToMemAddrMap.clear()
        globalDerefs.clear()
        totalFunctionCount = 0
        analyzedFunctionCount = 0
        activePointsToConfiguration = Configuration()
    }

    override fun accept(node: Node) {
        // The top-level helpers below cannot reach our configuration on their own; see
        // [activePointsToConfiguration].
        activePointsToConfiguration = passConfig<Configuration>() ?: Configuration()
        functionSummaryAnalysisChain.clear()
        if (node !is EOGStarterHolder || node.eogStarters.isEmpty()) {
            return
        }

        return runBlocking {
            val starters =
                if (node is TranslationUnit)
                // We already analyzed the functions when we got them handed directly as node, so
                // skip them now
                node.eogStarters.filter { starter ->
                        starter !is Function && starter.prevEOG.isEmpty()
                    }
                else
                    node.eogStarters
                        // To avoid analyzing starters multiple times, we only take the ones w/o
                        // prevEOG
                        .filter { starter -> starter.prevEOG.isEmpty() }

            starters.forEach { starter -> acceptInternal(starter) }
        }
    }

    suspend fun acceptInternal(node: Node) {
        var analysisTimeout = false

        // Whether somebody else is already analyzing a function and we are only being called to
        // compute a summary for one of its callees. [accept] clears the chain for every target, and
        // the enclosing analysis has put itself on it, so an empty chain means that this is the
        // top-level analysis of a target.
        val isCalleeAnalysis = functionSummaryAnalysisChain.isNotEmpty()

        if (node is Function) {
            // If we haven't done so yet, set the total number of functions
            if (totalFunctionCount == 0)
                totalFunctionCount =
                    node.firstParentOrNull<TranslationResult>()?.functions?.size ?: 0

            // Only count the targets, not the callees we analyze on the way: a callee is counted
            // when its own turn comes. See [analyzedFunctionCount].
            if (!isCalleeAnalysis) analyzedFunctionCount++

            // If the node has a body and a function summary, we have visited it before and can
            // return here.
            if (
                (node.functionSummary.isNotEmpty() && node.body != null) &&
                    node.functionSummary.keys.any {
                        it in node.parameters ||
                            it in node.returns ||
                            // A function without a return statement has its dummy summary keyed by
                            // itself (see [addDummyFunctionSummary]), and only a dummy is ever
                            // keyed that way - everything else keys by a parameter or a Return.
                            // Without this, such a function counts as not-yet-analyzed and is
                            // analyzed again at every call site, hitting the same timeout each
                            // time, which is what the dummy exists to prevent.
                            it === node ||
                            // We already analyzed the function, but it doesn't affect any
                            // parameters or return values
                            (it as? Literal<*>)?.value == "dummy"
                    }
            ) {
                if (log.isTraceEnabled) {
                    log.trace(
                        "Skipping function ${node.name} because we already have a function Summary. (Function $analyzedFunctionCount / $totalFunctionCount)"
                    )
                }
                return
            }

            functionSummaryAnalysisChain.add(node)
            // Calculate the complexity of the function and see, if it exceeds our threshold
            val max = passConfig<Configuration>()?.maxComplexity
            val c = node.body?.cyclomaticComplexity() ?: 0
            if (max != null && c > max) {
                log.info(
                    "Ignoring function ${node.name} because its complexity (${
                                NumberFormat.getNumberInstance(Locale.US).format(c)
                            }) is greater than the configured maximum (${max})"
                )
                // Add an empty function Summary so that we don't try again
                node.functionSummary.computeIfAbsent(Return()) {
                    ConcurrentHashMap.newKeySet<FSEntry>()
                }
                // We have put ourselves on the chain above and are leaving again, so we have to
                // take ourselves off it. Otherwise we would stay on it for the rest of this target
                // and every further call of this function would be mistaken for a recursive one.
                functionSummaryAnalysisChain.remove(node)
                return
            }

            log.info(
                "Analyzing function ${node.name}. Complexity: ${
                            NumberFormat.getNumberInstance(Locale.US).format(c)
                        }. (Function $analyzedFunctionCount / $totalFunctionCount${
                            if (isCalleeAnalysis) ", as a callee at depth ${functionSummaryAnalysisChain.size}" else ""
                        })"
            )
        } else {
            if (log.isTraceEnabled) {
                log.trace("Analyzing EOGStarterHolder ${node.name}. Complexity unknown")
            }
        }

        // From here on we can be cancelled: the enclosing analysis runs our transformation
        // inside its own withTimeout, so its budget can run out while we are analyzing a callee
        // for it. Everything that has to happen either way goes into the finally below.
        var cancelled = false
        try {
            val lattice =
                PointsToState(
                    SingleGeneralState(
                        GeneralStateEntry(PowersetLattice(), PowersetLattice(), PowersetLattice())
                    ),
                    SingleDeclarationState(
                        DeclarationStateEntry(
                            PowersetLattice(),
                            PowersetLattice(),
                            PowersetLattice(),
                        )
                    ),
                )

            var startState = lattice.bottom
            val addresses = startState.getAddresses(node, node)
            startState =
                lattice.pushToDeclarationsState(
                    startState,
                    node,
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(addresses),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    ),
                )

            startState = transferInternal(lattice, node, startState)

            val finalState =
                if (node is Function && node.body == null) {
                    handleEmptyFunction(lattice, startState, node)
                } else {
                    var (result, aborted) =
                        lattice.iterateEOG(
                            node.nextEOGEdges,
                            startState,
                            ::transfer,
                            timeout = passConfig<Configuration>()?.timeout ?: Duration.INFINITE,
                            maxStateEntries = passConfig<Configuration>()?.maxStateEntries,
                        )
                    // If we ran out of time or memory, treat it as an empty Function but still
                    // include the results we got
                    if (aborted && node is Function) {
                        analysisTimeout = true
                        result = handleEmptyFunction(lattice, result as PointsToState.Element, node)
                    }
                    result as PointsToState.Element
                }

            // Turning the final state into graph edges and deriving the function summary from it is
            // linear in the size of that state, and for a state with more than a hundred thousand
            // entries that took over an hour - on top of whatever the fixpoint iteration above was
            // allowed to take, because this phase had no budget at all. It gets one now, so the
            // time we
            // spend on a single function is bounded by twice the timeout instead of by nothing.
            //
            // Running out of the budget means we stop where we are, so the function ends up with
            // fewer
            // dataflow edges, and possibly a smaller function summary, than the state we computed
            // would
            // justify. That is a loss of completeness rather than of correctness, and it is the
            // same
            // kind of loss that configuring a timeout at all already accepts.
            // Writing the edges and deriving the summary from the graph is done by one function at
            // a time: the summary follows the DFG edges of other functions (the callees and
            // callers), which would be modified by the analyses of other functions in the meantime.
            // The fixpoint iteration above, which is where most of the time is spent, still runs in
            // parallel. Waiting for the lock does not count against the timeout.
            val postProcessingFinished =
                postProcessingMutex.withLock {
                    withTimeoutOrNull(passConfig<Configuration>()?.timeout ?: Duration.INFINITE) {
                        drawDataflowEdges(finalState)

                        if (log.isTraceEnabled) {
                            log.trace("Finished drawing DFG Edges")
                        }

                        /* Store function summary for this Function. */
                        if (node is Function && node.body != null && !analysisTimeout) {
                            storeFunctionSummary(node, finalState)
                        }
                        true
                    }
                }
            if (postProcessingFinished == null) {
                log.warn(
                    "Ran out of time while writing the analysis result of {} into the graph. Its " +
                        "dataflows are incomplete and we fall back to a dummy function summary.",
                    node.name,
                )
                if (node is Function) {
                    // Whatever of the summary we got to write is derived from a graph we did not
                    // finish
                    // drawing, so it says less than it should. We throw it away and fall back to
                    // the
                    // over-approximation instead, which is both on the safe side and keeps the
                    // callers
                    // of this function from analyzing it again and hitting the same timeout once
                    // per
                    // call site. The edges we did draw stay: each of them is a flow we found, we
                    // only
                    // did not find all of them.
                    node.functionSummary.clear()
                    addDummyFunctionSummary(node)
                }
            }
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            if (node is Function) {
                // A cancelled analysis has already written part of a summary through
                // [mergeFSEntry], and that summary lives on the Function, so every later target
                // would reuse it and the "we already have a summary" check above would stop us
                // from ever completing it. Throw the partial result away and fall back to the
                // over-approximation, exactly as the post-processing timeout does.
                if (cancelled && node.body != null) {
                    node.functionSummary.clear()
                    addDummyFunctionSummary(node)
                }
                // Taking ourselves off the chain has to happen even when we are cancelled:
                // a stale entry makes every later call of this function look recursive. Being
                // somewhere other than the end is only surprising if we got here normally; when
                // we are unwinding a cancellation, a nested analysis simply has not finished
                // taking itself off yet.
                if (functionSummaryAnalysisChain.lastOrNull() !== node && !cancelled) {
                    log.error(
                        "finished analyzing $node, which is not at the end of the functionSummaryAnalysis chain, which is surprising"
                    )
                }
                functionSummaryAnalysisChain.remove(node)
            }
        }

        if (log.isTraceEnabled) {
            log.trace("Finished with acceptInternal for ${node.name.localName}")
        }
    }

    /**
     * Writes the result of the analysis into the graph: the memory addresses and the memory values
     * we computed for a node, and the dataflows which produced them.
     */
    private suspend fun drawDataflowEdges(finalState: PointsToState.Element) {
        for ((key, value) in finalState.generalState) {
            // This loop is the bulk of a phase which is bounded by a timeout, and nothing in it
            // suspends, so it has to offer that timeout a point at which it can take effect.
            currentCoroutineContext().ensureActive()

            // The generalState values have 3 items: The address, the value, and the
            // prevDFG-Edges with a set of properties
            // Let's start with fetching the addresses
            // In case the key is a global variable, there's no need to add the address, we already
            // have it
            if (key is HasMemoryAddress && (key !is Variable || !key.isGlobal)) {
                synchronized(key) {
                    key.memoryAddresses += value.first.filterIsInstance<MemoryAddress>()
                }
            }

            // Then the memoryValues
            if (key is HasMemoryValue && value.second.isNotEmpty()) {
                value.second.forEach { (v, properties) ->
                    // We already added the parameters value in initializeParameters, so we skip
                    // that now
                    if (v !is Parameter) {
                        var granularity = default()
                        var shortFS = false
                        properties.forEach { p ->
                            when (p) {
                                // String indicated a partial target
                                is String -> granularity = PartialDataflowGranularity(p)
                                // Boolean says if this is a shortFS or not
                                is Boolean -> shortFS = p
                                else -> TODO()
                            }
                        }
                        synchronized(key) {
                            key.memoryValueEdges += Dataflow(v, key, granularity, shortFS)
                        }
                    }
                }
            }

            // And now the prevDFGs. These are pairs, where the second item is a with a set of
            // properties for the edge
            value.third.forEach { (prev, properties) ->
                var callingContexts = listOf<CallingContext>()
                var granularity = default()
                var functionSummary = false
                var derefDepth: PointerAccess? = null

                // the properties can contain a lot of things. A granularity, a chain of
                // callingcontexts, or a boolean indicating if this is a functionSummary edge or
                // not
                properties.forEach { property ->
                    when (property) {
                        is PointerDataflowGranularity -> derefDepth = property.pointerTarget
                        is Granularity -> granularity = property
                        is CallingContextChain -> callingContexts = property.contexts
                        is Boolean -> functionSummary = property
                    }
                }

                // The key can be a node of another function, for example the parameter of a callee
                // which gets an edge from each of its callers
                synchronized(key) {
                    if (
                        callingContexts.isEmpty()
                    ) // TODO: add functionSummary flag for contextSensitive DFs
                        key.prevDFGEdges +=
                            Dataflow(prev, key, granularity, functionSummary, derefDepth)
                    else
                        key.prevDFGEdges.addContextSensitive(
                            prev,
                            granularity,
                            callingContexts,
                            functionSummary,
                            derefDepth,
                        )
                }
            }
        }
    }

    /**
     * Gives [function] the summary we use when we cannot determine its real one: every parameter
     * flows into the return value. That over-approximates whatever the function actually does, so
     * the callers stay on the safe side, and it stops us from analyzing [function] again for every
     * call site.
     *
     * Returns the dataflows such a summary implies, namely one from each parameter (and, for a
     * [Method], from the receiver) into the function. It is up to the caller to put them into the
     * state; see [handleEmptyFunction] for that.
     */
    private fun addDummyFunctionSummary(
        function: Function
    ): PowersetLattice.Element<NodeWithPropertiesKey> {
        // TODO: Also add possible dereference values to the input?
        val prevDFGs = PowersetLattice.Element<NodeWithPropertiesKey>()
        // Every per-parameter entry below shares (destValueDepth=0, srcNode=null, srcValueDepth=1,
        // subAccessName="") and differs only in lastWrites, which is what actually identifies which
        // parameter it is about. FSEntry.equals()/hashCode() deliberately ignore lastWrites - it is
        // where write-sites for one relationship are meant to accumulate - so a hash-based Set
        // would
        // treat every parameter's entry here as a duplicate of the first and silently drop it. This
        // has to stay identity-based instead.
        val newEntries =
            identitySetOf<FSEntry>().apply { add(FSEntry(0, function, 1, "", isDummy = true)) }
        function.parameters.forEach { param ->
            // The short FS
            newEntries.add(
                FSEntry(
                    0,
                    null,
                    1,
                    "",
                    mutableSetOf(
                        NodeWithPropertiesKey(param, equalLinkedHashSetOf(param.argumentIndex))
                    ),
                    equalLinkedHashSetOf(true),
                    true,
                )
            )
            // Since we can't determine the DFs, we draw a DFG-Edge from every parameter
            prevDFGs.add(NodeWithPropertiesKey(param, equalLinkedHashSetOf()))
        }
        // For Methods, we also add an edge to the receiver
        if (function is Method)
            function.receiver?.let {
                prevDFGs.add(NodeWithPropertiesKey(it, equalLinkedHashSetOf()))
            }
        val rets = identitySetOf<Node>()
        if (function.returns.isNotEmpty()) rets.addAll(function.returns) else rets.add(function)
        rets.forEach { ret -> function.functionSummary.put(ret, newEntries) }
        return prevDFGs
    }

    /**
     * This function draws the basic DFG-Edges based on the Function, such as edges between
     * Parameter/ParameterMemoryValues
     */
    private suspend fun handleEmptyFunction(
        lattice: PointsToState,
        startState: PointsToState.Element,
        function: Function,
    ): PointsToState.Element {
        var doubleState = startState

        if (function.functionSummary.isEmpty()) {
            val prevDFGs = addDummyFunctionSummary(function)
            // draw a DFG-Edge from all parameters to the Function
            doubleState =
                lattice.push(
                    doubleState,
                    function,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(prevDFGs),
                    ),
                )
            return doubleState
        }

        for ((param, fsEntries) in function.functionSummary) {
            fsEntries.forEach { entry ->
                if (param is Parameter) {
                    // In case this is a Parameter for which we didn't create deref-PMVs for some
                    // reason (for example an unexpected type) we do create them now
                    if (
                        entry.destValueDepth > 1 &&
                            param.memoryValues.none {
                                (it as? ParameterMemoryValue)?.name?.localName ==
                                    "deref".repeat(entry.destValueDepth - 1) + "value"
                            } &&
                            doubleState.getValues(param, param).none {
                                (it.first as? ParameterMemoryValue)?.let { pmv ->
                                    doubleState.hasDeclarationStateValueEntry(pmv)
                                } ?: false
                            }
                    ) {
                        doubleState =
                            initializeParameter(
                                lattice,
                                function,
                                param,
                                doubleState,
                                forceDerefPMVCreation = true,
                            )
                    }
                    val dst =
                        doubleState
                            .getNestedValues(
                                param,
                                entry.destValueDepth,
                                fetchFields = false,
                                onlyFetchExistingEntries = true,
                                excludeShortFSValues = true,
                            )
                            .map { it.first }
                            .singleOrNull()
                    val src =
                        when (entry.srcNode) {
                            is Parameter -> {
                                // In case this is a Parameter for which we didn't create deref-PMVs
                                // for some
                                // reason (for example an unexpected type) we do create them now
                                if (
                                    entry.srcValueDepth > 1 &&
                                        entry.srcNode.memoryValues.none {
                                            (it as? ParameterMemoryValue)?.name?.localName ==
                                                "deref".repeat(entry.destValueDepth - 1) + "value"
                                        } &&
                                        doubleState.getValues(entry.srcNode, entry.srcNode).none {
                                            (it.first as? ParameterMemoryValue)?.let { pmv ->
                                                doubleState.hasDeclarationStateValueEntry(pmv)
                                            } ?: false
                                        }
                                ) {
                                    doubleState =
                                        initializeParameter(
                                            lattice,
                                            function,
                                            entry.srcNode,
                                            doubleState,
                                            forceDerefPMVCreation = true,
                                        )
                                }
                                doubleState
                                    .getNestedValues(
                                        entry.srcNode,
                                        entry.srcValueDepth,
                                        fetchFields = false,
                                        onlyFetchExistingEntries = true,
                                        excludeShortFSValues = true,
                                    )
                                    .map { it.first }
                                    .singleOrNull()
                            }
                            // Probably a custom defined UnknownMemoryValue from the hardcoded
                            // FunctionSummaries
                            is UnknownMemoryValue -> entry.srcNode
                            else -> null
                        }
                    if (src != null && dst != null) {
                        // In cases where the lastWrites refers to a ParameterMemoryValue, we
                        // couldn't set the lastWrites when creating the functionSummary and set a
                        // Parameter as placeholder (but we know it's not the Parameter itself when
                        // the destValueDepth is != 1, meaning it has to refer to something deferred
                        // Now let's replace that
                        if (entry.destValueDepth != 1) {
                            entry.lastWrites.forEach { lastWrite ->
                                function.functionSummary[param]
                                    ?.singleOrNull { it == entry }
                                    ?.lastWrites
                                    ?.remove(lastWrite)
                            }
                            function.functionSummary[param]
                                ?.singleOrNull { it == entry }
                                ?.lastWrites
                                ?.add(NodeWithPropertiesKey(dst, equalLinkedHashSetOf()))
                        }
                        val propertySet = equalLinkedHashSetOf<Any>()
                        if (entry.subAccessName != "")
                            propertySet.add(Field().apply { name = Name(entry.subAccessName) })
                        val shortFsEntry = entry.properties.singleOrNull { it is Boolean }
                        if (shortFsEntry != null) propertySet.add(shortFsEntry)
                        doubleState =
                            lattice.push(
                                doubleState,
                                dst,
                                GeneralStateEntryElement(
                                    PowersetLattice.Element(),
                                    PowersetLattice.Element(),
                                    PowersetLattice.Element(NodeWithPropertiesKey(src, propertySet)),
                                ),
                            )
                    }
                }
            }
        }

        return doubleState
    }

    data class IndexKey(val node: Node, val index: Int) {
        // Since we are dealing with pairs, carefully check if we already have them
        override fun equals(other: Any?): Boolean =
            other is IndexKey && node == other.node && index == other.index
    }

    private fun addParameterInfoToFS(
        node: Function,
        param: Parameter,
        dstValueDepth: Int,
        value: Node,
        shortFS: Boolean,
        subAccessName: String,
        lastWrites: PowersetLattice.Element<NodeWithPropertiesKey>,
    ) {
        // Extract the value depth from the value's localName
        val srcValueDepth = stringToDepth(value.name.localName)
        val filteredLastWrites =
            lastWrites
                // for shortFS,only use these, and for !shortFS, only those
                .filterTo(PowersetLattice.Element()) { shortFS in it.properties }
        // If the value is a newly created MemoryAddress, we only set the name so that we know later
        // that we have to create a new MemoryAddress for each Call
        val addressName = (value as? MemoryAddress)?.name?.localName
        val v =
            if (addressName?.startsWith("NewMemoryAddress") == true) Name(addressName, node.name)
            else value
        // Store the information in the functionSummary. This same (param, value, depth)
        // relationship
        // is typically discovered again from a different field address or a different write-site,
        // so
        // this merges into a matching entry instead of adding a new one for every occurrence.
        mergeFSEntry(
            node.functionSummary,
            param,
            owner = node,
            newEntry =
                FSEntry(
                    dstValueDepth,
                    v,
                    srcValueDepth,
                    subAccessName,
                    filteredLastWrites,
                    equalLinkedHashSetOf(shortFS),
                ),
        )
        // Additionally, we store this as a shortFunctionSummary
        // where the function writes to the parameter
        mergeFSEntry(
            node.functionSummary,
            param,
            owner = node,
            newEntry =
                FSEntry(
                    dstValueDepth,
                    node,
                    0,
                    subAccessName,
                    PowersetLattice.Element(NodeWithPropertiesKey(node, equalLinkedHashSetOf())),
                    equalLinkedHashSetOf(true),
                ),
        )
        val propertySet = identitySetOf<Any>(true)
        if (subAccessName != "") propertySet.add(Field().apply { name = Name(subAccessName) })

        // Create the detailed shortFS. Like, which parameter
        // influences what.
        // This may take a lot of time, so this is optional
        // TODO: if detailedShortFS is false, create an overapproximated FS
        if ((passConfig<Configuration>()?.detailedShortFS ?: true)) {
            if (!shortFS) {
                // Check if the value is influenced by a Parameter and if so, add this information
                // to the functionSummary
                val paths =
                    value.followDFGEdgesUntilHitNodes(
                        direction = Backward(GraphToFollow.DFG),
                        sensitivities = OnlyFullDFG + FieldSensitive + ContextSensitive,
                        // We need to search interprocedural here.
                        // In order this acceptable also in larger graphs, we limit the maxCallDepth
                        // and hop size
                        scope = Interprocedural(maxCallDepth = 1, maxSteps = 10),
                        predicate = {
                            it is ParameterMemoryValue &&
                                /* If it's a ParameterMemoryValue from the node's
                                parameters, it has to have a DFG edge to one
                                of the node's parameters. Either partial to a derefvalue or full to the Parameter */
                                it.memoryValueUsageEdges
                                    .filter { edge ->
                                        ((((edge.granularity as? PartialDataflowGranularity<*>)
                                                ?.partialTarget as? String)
                                            ?.endsWith("derefvalue") == true) ||
                                            (edge.granularity is FullDataflowGranularity &&
                                                edge.end is Parameter)) &&
                                            edge.end in node.parameters
                                    }
                                    .size == 1 &&
                                node.parameters.any { param ->
                                    param.name.localName == it.name.parent?.localName
                                } || it in node.parameters
                        },
                    )
                paths.forEach { sourceParamValue ->
                    val matchingDeclarations =
                        if (sourceParamValue is ParameterMemoryValue)
                            node.parameters.singleOrNull {
                                it.name.localName == sourceParamValue.name.parent?.localName
                            }
                        else sourceParamValue as? Parameter
                    if (matchingDeclarations != null) {
                        // One matching entry per path found, same reasoning as above: a widely-used
                        // parameter can be reached via many distinct paths, so this merges rather
                        // than accumulating one FSEntry per path.
                        mergeFSEntry(
                            node.functionSummary,
                            param,
                            owner = node,
                            newEntry =
                                FSEntry(
                                    dstValueDepth,
                                    matchingDeclarations,
                                    stringToDepth(sourceParamValue.name.localName),
                                    subAccessName,
                                    // mergeFSEntry may fold this into an existing entry and then
                                    // call
                                    // .addAll() on its lastWrites concurrently with other
                                    // mergeFSEntry
                                    // calls for the same key, so this has to be a thread-safe set
                                    // rather
                                    // than a plain mutableSetOf().
                                    PowersetLattice.Element(
                                        NodeWithPropertiesKey(
                                            matchingDeclarations,
                                            // Add the parameter index to indicate to the
                                            // calculatePrevDFGs function that we need to
                                            // replace the value of the call argument
                                            equalLinkedHashSetOf(matchingDeclarations.argumentIndex),
                                        )
                                    ),
                                    equalLinkedHashSetOf(true),
                                ),
                        )
                    }
                }
            }
        }
    }

    private suspend fun storeFunctionSummary(node: Function, doubleState: PointsToState.Element) {
        clearFSDummies(node.functionSummary)
        // We try to run this in outer coroutines for each param and inner coroutines per
        // param.
        // In order not to launch an immense amount of coroutines, we calculate their number before
        val outerCoroutineCounter = node.parameters.size
        val innerCoroutineCounter =
            if (outerCoroutineCounter == 0) ParallelismBudget.inner
            else if (outerCoroutineCounter > ParallelismBudget.inner) 1
            else ParallelismBudget.inner / outerCoroutineCounter
        coroutineScope {
            node.parameters.forEach { param ->
                launch(Dispatchers.Default) {
                    // Collect all addresses of the parameter that we can use as index to look
                    // up possible new values
                    val indexes: MutableSet<IndexKey> = ConcurrentHashMap.newKeySet()
                    val values =
                        doubleState.getValues(param, param).mapTo(IdentitySet()) { it.first }

                    // We look at the deref and the derefderef, hence for depth 2 and 3
                    // We have to look up the index of the ParameterMemoryValue to check out
                    // changes on the dereferences
                    values.forEach { value ->
                        if (doubleState.hasDeclarationStateValueEntry(value)) {
                            indexes.add(IndexKey(value, 2))

                            // Additionally, we can check out the "dereference" itself to look for
                            // "derefdereferences"
                            val derefValues =
                                doubleState.getValues(value, value).mapTo(
                                    PowersetLattice.Element()
                                ) {
                                    it.first
                                }
                            // We are already inside $paramCount coroutines, so we have to divide
                            // the CPU_CORES by these routines
                            derefValues.forEachMaybeParallel(parallelism = innerCoroutineCounter) {
                                value ->
                                if (doubleState.hasDeclarationStateValueEntry(value))
                                    indexes.add(IndexKey(value, 3))
                            }
                        }
                    }

                    indexes.forEach { (idx, dstValueDepth) ->
                        val stateEntries =
                            doubleState
                                .fetchValueFromDeclarationState(
                                    idx,
                                    fetchFields = true,
                                    excludeShortFSValues = true,
                                )
                                .filterTo(PowersetLattice.Element()) { it.value.name != param.name }
                        // Remove overapproximated entries that do not indicate a subAccess
                        data class KeyWithSubAccessEntry(val value: Any, val shortFS: Any)
                        val keysWithSubAccess =
                            stateEntries
                                .filter { it.subAccessName.isNotEmpty() }
                                .mapTo(mutableSetOf()) {
                                    KeyWithSubAccessEntry(it.value, it.shortFS)
                                }

                        val filteredStateEntries =
                            stateEntries.filterNot { entry ->
                                entry.subAccessName.isEmpty() &&
                                    KeyWithSubAccessEntry(entry.value, entry.shortFS) in
                                        keysWithSubAccess
                            }
                        filteredStateEntries.forEachMaybeParallel(
                            parallelism = innerCoroutineCounter,
                            minChunkSize = 1,
                        ) { (value, shortFS, subAccessName, lastWrites) ->
                            // [addParameterInfoToFS] walks the DFG for every entry, which is the
                            // expensive half of this function, so we give the timeout around us a
                            // chance to stop us before each of them.
                            currentCoroutineContext().ensureActive()

                            /* See if we can find something that is different from the initial value.*/
                            if (
                                value.name != param.name &&
                                    /*Filter the PMVs from this parameter*/
                                    !(value is ParameterMemoryValue &&
                                        value.name.localName.contains("derefvalue") &&
                                        value.name.parent?.localName == param.name.localName)
                                    /* Filter the unknownMemoryValues that weren't written to*/
                                    &&
                                    !(value is UnknownMemoryValue && lastWrites.isEmpty())
                            ) {

                                // If so, store the information for the parameter in the
                                // FunctionSummary
                                // We are already inside $paramCount coroutines, so we have to
                                // divide the CPU_CORES by these routines
                                addParameterInfoToFS(
                                    node,
                                    param,
                                    dstValueDepth,
                                    value,
                                    shortFS,
                                    subAccessName,
                                    lastWrites,
                                )
                            }
                        }
                    }
                }
            }
        }

        // If we don't have anything to summarize, we add a dummy entry to the functionSummary
        if (node.functionSummary.isEmpty()) {
            node.functionSummary.put(newLiteral("dummy"), ConcurrentHashMap.newKeySet<FSEntry>())
        }
    }

    private fun MutableSet<NodeWithPropertiesKey>.parallelEquals(
        other: PowersetLattice.Element<NodeWithPropertiesKey?>
    ): Boolean {
        return this == other
    }

    protected suspend fun transfer(
        lattice: Lattice<Element<SingleGeneralStateElement, SingleDeclarationStateElement>>,
        currentEdge: EvaluationOrder,
        state: Element<SingleGeneralStateElement, SingleDeclarationStateElement>,
    ): PointsToState.Element {
        var doubleState =
            state as? PointsToState.Element
                ?: throw java.lang.IllegalArgumentException(
                    "Expected the state to be of type PointsToState.Element"
                )

        val lattice = lattice as? PointsToState ?: return state
        val currentNode = currentEdge.end

        doubleState = transferInternal(lattice, currentNode, state)
        return doubleState
    }

    protected suspend fun transferInternal(
        lattice: PointsToState,
        currentNode: Node,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState

        // Used to keep iterating for steps which do not modify the alias-state otherwise
        doubleState =
            lattice.pushToDeclarationsState(
                doubleState,
                currentNode,
                doubleState.getFromDecl(currentNode)
                    ?: DeclarationStateEntryElement(
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    ),
            )
        doubleState =
            when (currentNode) {
                is Comprehension,
                is ForEach -> handleForEach(lattice, currentNode, doubleState)
                is Function -> handleFunction(lattice, currentNode, doubleState)
                is Literal<*> -> {
                    // Literals don't have any prevDFG edges, so we skip those
                    doubleState
                }

                is Delete -> handleDelete(lattice, currentNode, doubleState)
                is Declaration,
                is MemoryAddress -> {
                    handleDeclaration(lattice, currentNode, doubleState)
                }
                is New -> {
                    handleNew(lattice, currentNode, doubleState)
                }
                is Assign -> {
                    handleAssign(lattice, currentNode, doubleState)
                }

                is UnaryOperator -> {
                    handleUnaryOperator(lattice, currentNode, doubleState)
                }

                is Call -> {
                    handleCall(lattice, currentNode, doubleState)
                }

                is Return -> handleReturn(lattice, currentNode, doubleState)

                is Expression -> {
                    if (currentNode.usedAsExpression)
                        handleExpression(lattice, currentNode, doubleState)
                    else doubleState
                }
                else -> doubleState
            }
        return doubleState
    }

    protected suspend fun handleFunction(
        lattice: PointsToState,
        function: Function,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        // For now, all we do here is to initialize the parameters
        var doubleState = doubleState
        function.parameters.forEach { param ->
            if (param.memoryValues.filterIsInstance<ParameterMemoryValue>().isEmpty()) {
                doubleState = initializeParameter(lattice, function, param, doubleState)
            }
        }
        return doubleState
    }

    protected fun handleNew(
        lattice: PointsToState,
        currentNode: New,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        // New creates a new memory address. This would cause infinite loops b/c there would always
        // be something new in the state.
        // To avoid this, we simply throw away the existing state for new
        val doubleState = doubleState
        if (doubleState.declarationsState[currentNode] != null) {
            // A fresh, empty triple instead of getForUpdate(currentNode)'s privatized copy: we are
            // about to discard all of its contents anyway, so there is nothing worth privatizing.
            doubleState.declarationsState.put(
                currentNode,
                DeclarationStateEntryElement(
                    PowersetLattice.Element(),
                    PowersetLattice.Element(),
                    PowersetLattice.Element(),
                ),
            )
        }
        return doubleState
    }

    protected suspend fun handleForEach(
        lattice: PointsToState,
        currentNode: Expression,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        // All we do for now is update the state of the loop variable
        val iterable =
            when (currentNode) {
                is ForEach -> currentNode.iterable as? Node
                is Comprehension -> currentNode.iterable as? Node
                else -> null
            }
        val variable =
            when (currentNode) {
                is ForEach -> currentNode.variable
                is Comprehension -> currentNode.variable
                else -> null
            }
        if (variable == null || iterable == null) {
            log.error("Unable to identify variable or log for $currentNode")
            return doubleState
        }
        val writtenTo: List<Node> =
            // Code from the ControlFlowSensitiveDFGPass suggests we should treat ForEach and
            // Comprehensions slightly different, so lets to this for now
            when (currentNode) {
                is ForEach -> {
                    when (variable) {
                        is DeclarationStatement -> {
                            if (variable.isSingleDeclaration()) {
                                listOf(variable.singleDeclaration as Node)
                            } else if (variable.variables.size == 2) {
                                // If there are two variables, we just blindly assume that the order
                                // is (key, value), so we return the second one
                                listOf(variable.declarations[1])
                            } else {
                                listOf() // null
                            }
                        }

                        else -> listOf(variable)
                    }
                }

                is Comprehension -> {
                    when (variable) {
                        is DeclarationStatement -> {
                            variable.declarations
                        }
                        is Reference -> listOf(variable)
                        is InitializerList -> variable.initializers
                        else -> {
                            log.error(
                                "The type ${variable.javaClass} is not yet supported as Comprehension::variable"
                            )
                            listOf()
                        }
                    }
                }

                else -> listOf()
            }
        writtenTo.forEach { wT ->
            // The new sources are the values of the iterable plus the already existing ones (since
            // the loop may not get executed)
            val newVals = doubleState.getValues(wT, wT) + doubleState.getValues(iterable, iterable)
            val sources =
                newVals.mapTo(PowersetLattice.Element<Triple<Node?, Boolean, Any?>>()) {
                    Triple(it.first, it.second, null)
                }
            val destinations = identitySetOf<Node>()
            if (wT is InitializerList) destinations.addAll(wT.initializers)
            else destinations.add(wT)
            val destinationsAddresses =
                destinations.flatMapTo(IdentitySet()) { doubleState.getAddresses(it, it) }
            // Also for the new lastWrites, we need the lastWrite from the wT as well as the
            // existing ones (in case the loop is not executed)
            val lastWrites =
                destinations.mapTo(mutableSetOf()) {
                    NodeWithPropertiesKey(it, equalLinkedHashSetOf<Any>(false))
                }
            lastWrites.addAll(doubleState.getLastWrites(wT))
            doubleState =
                doubleState.updateValues(
                    lattice,
                    doubleState,
                    sources,
                    // Don't actually add any destinations. That would cause the function to draw
                    // DFG-Edges, and we don't want that here.
                    identitySetOf(),
                    destinationsAddresses,
                    lastWrites,
                )
        }

        return doubleState
    }

    protected suspend fun handleDelete(
        lattice: PointsToState,
        currentNode: Delete,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        val sources =
            PowersetLattice.Element<Triple<Node?, Boolean, Any?>>(Triple(currentNode, false, null))
        val destinationsAddresses =
            currentNode.operands.flatMapTo(identitySetOf()) {
                doubleState.getValues(it, it).mapTo(identitySetOf()) { value -> value.first }
            }
        val lastWrites =
            mutableSetOf(NodeWithPropertiesKey(currentNode, equalLinkedHashSetOf<Any>(false)))
        doubleState =
            doubleState.updateValues(
                lattice,
                doubleState,
                sources,
                identitySetOf(),
                destinationsAddresses,
                lastWrites,
            )
        return doubleState
    }

    private suspend fun handleReturn(
        lattice: PointsToState,
        currentNode: Return,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        /* For Return Statements, all we really want to do is to collect their return values
        to add them to the FunctionSummary
        Additionally, we need a DFG-Edge to the functionSummary as required by the spec */
        var doubleState = doubleState
        if (currentNode.returnValues.isNotEmpty()) {
            val parentFD = currentNode.firstParentOrNull<Function>()
            if (parentFD != null) {
                currentNode.returnValues.forEach { rV ->
                    // Filter shortFS Values. We carry a subAccessName alongside each value:
                    // it is empty for the return value itself (depth 1) and holds the field name
                    // once we dereference into a struct field (depth 2+), so the summary records
                    // which field a value lives in and the call site can re-resolve it.
                    var values =
                        doubleState.getValues(rV, rV).mapFilteredTo(
                            mutableSetOf(),
                            { !it.second },
                        ) {
                            it.first to ""
                        }
                    var addresses = mutableSetOf<Node>()
                    for (depth in 1..3) {
                        // This Return is visited again every time Lattice.iterateEOG revisits this
                        // edge while converging to a fixpoint, so this runs far more than once per
                        // Return in the source. Without merging, every revisit would add its own
                        // FSEntry for the same (depth, v) relationship instead of contributing to
                        // one entry's lastWrites, which is how a summary balloons to way more
                        // entries than there are actual relationships.
                        //
                        // Beyond depth 1, the lastWrites are those of the addresses and the same
                        // for every value, so we collect them once per depth instead of once per
                        // value.
                        val depthLastWrites =
                            if (depth == 1) null
                            else
                                addresses.flatMapTo(PowersetLattice.Element()) { address ->
                                    doubleState.getLastWrites(address)
                                }
                        values.forEach { (value, subAccessName) ->
                            // Let the timeout of the enclosing iterateEOG interrupt us here
                            currentCoroutineContext().ensureActive()
                            // If the value is a newly created MemoryAddress, we only set the
                            // name so that we know later that we have to create a new
                            // MemoryAddress for each Call
                            val addressName = (value as? MemoryAddress)?.name?.localName
                            val v =
                                if (addressName?.startsWith("NewMemoryAddress") == true)
                                    Name(addressName, parentFD.name)
                                else value
                            // A thread-safe set: mergeFSEntry may fold this into an existing entry
                            // and .addAll() its contents concurrently with other revisits of this
                            // same edge. depthLastWrites is shared by all values, which is why
                            // mergeFSEntry has to copy it if it becomes the lastWrites of a new
                            // entry.
                            val lastWrite =
                                depthLastWrites
                                    ?: ConcurrentHashMap.newKeySet<NodeWithPropertiesKey>().apply {
                                        add(NodeWithPropertiesKey(parentFD, equalLinkedHashSetOf()))
                                    }
                            mergeFSEntry(
                                parentFD.functionSummary,
                                currentNode,
                                FSEntry(
                                    depth,
                                    v,
                                    0,
                                    subAccessName,
                                    lastWrite,
                                    equalLinkedHashSetOf(false),
                                ),
                                owner = parentFD,
                                copyLastWritesOnInsert = depthLastWrites != null,
                            )
                        }
                        // Try to deref the values. If we have nothing there, stop, otherwise,
                        // continue. We dereference with fetchFields=true (mirroring
                        // storeFunctionSummary), so that values stored in a field of a returned
                        // struct -- e.g. a malloc written to `b->data` before `return b` -- are
                        // picked up at depth 2 and recorded with their field name. We only deref a
                        // value that actually has content (a direct value or a known field);
                        // otherwise fetchValueFromDeclarationState would fabricate an
                        // UnknownMemoryValue for values that have neither (e.g. a returned literal)
                        // and we would loop on the node itself.
                        val derefValues =
                            values.flatMapTo(mutableSetOf()) { (value, _) ->
                                val hasDirectValues =
                                    doubleState.hasDeclarationStateValueEntry(value)
                                val hasFields =
                                    doubleState.declarationsState[value]?.first?.any {
                                        it !== value
                                    } == true
                                if (!hasDirectValues && !hasFields) {
                                    emptyList()
                                } else {
                                    doubleState
                                        .fetchValueFromDeclarationState(
                                            value,
                                            fetchFields = true,
                                            excludeShortFSValues = true,
                                        )
                                        .filter { it.value !== value }
                                        .map { it.value to it.subAccessName }
                                }
                            }
                        if (derefValues.isEmpty()) break
                        else {
                            // When we deref once, the values will become the addresses, and the
                            // derefvalues are the new values
                            addresses = values.mapTo(mutableSetOf()) { it.first }
                            values = derefValues
                        }
                    }
                }
            }
        }

        // Get the FD we are returning to
        currentNode.firstParentOrNull<Function>()?.let { fd ->
            doubleState =
                lattice.push(
                    doubleState,
                    fd,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(
                            NodeWithPropertiesKey(currentNode, equalLinkedHashSetOf())
                        ),
                    ),
                )
        }
        return doubleState
    }

    /**
     * Add the data flows from the Call's arguments to the Function's ParameterMemoryValues to the
     * doubleState
     */
    /**
     * Shortens [calls] to the innermost [Configuration.maxCallStringLength] of them, the `k` of a
     * k-CFA call-string abstraction. The innermost calls are the ones nearest the write, which are
     * also the ones that distinguish the flows we care about; the outer ones mostly separate paths
     * that reconverge anyway.
     *
     * Every site which builds a [CallingContextOut] goes through this, so a push and the pop it
     * belongs to are shortened the same way and still match.
     */
    private fun truncateCallString(calls: MutableList<Call>): MutableList<Call> {
        val limit = passConfig<Configuration>()?.maxCallStringLength ?: return calls
        if (calls.size <= limit) return calls
        // The list is built by appending the call we are handling to the ones the callee's summary
        // already carried, so it ends with the call at the current program point and starts with
        // the deepest one. k-CFA keeps the most recent calls, which are the ones at the end: two
        // records of the same fact at the same point tend to share the calls they came through
        // last and to differ in the deep chains they came from, so keeping the end is what lets
        // them collapse into one. Keeping the start would retain exactly what tells them apart.
        return calls.subList(calls.size - limit, calls.size).toMutableList()
    }

    private suspend fun calculateIncomingCallingContexts(
        lattice: PointsToState,
        function: Function,
        call: Call,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        val callingContext =
            CallingContextIn(
                mutableListOf(call)
            ) // TODO: Indicate somehow if this has already been done?

        if (call is MemberCall && function is Method) {
            val base = call.base
            val receiver = function.receiver
            if (base != null && receiver != null) {
                doubleState =
                    lattice.push(
                        doubleState,
                        receiver,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                            PowersetLattice.Element(NodeWithPropertiesKey(base, emptySet())),
                        ),
                    )
            }
        }

        // We use caches to avoid double work
        val getNestedValuesCache =
            ConcurrentHashMap<
                Triple<Node, Int, Boolean>,
                PowersetLattice.Element<Pair<Node, Boolean>>,
            >()

        val paramArgMatching = matchArgumentsToCallParameters(function, call)

        /* Check if the functionSummary states that we will write to the derefPMV */
        fun functionSummaryWritesToPMV(p: Parameter, destValueDepth: Int): Boolean =
            function.functionSummary.entries
                .filter { it.key == p }
                .any {
                    it.value.any { entry ->
                        entry.destValueDepth == destValueDepth &&
                            entry.properties.any { p -> p is FullDataflowGranularity }
                    }
                }

        call.arguments.forEach { arg ->
            if (arg.argumentIndex < function.parameters.size) {
                // In C(++), the reference to an array is a pointer, leading to the situation that
                // handing "arg" or "&arg" as argument is the same
                // We deal with this by drawing a DFG-Edge from the arg to the derefPMV in case of
                // an array pointerType.
                val argVals =
                    if (
                        (arg.type as? PointerType)?.pointerOrigin == PointerType.PointerOrigin.ARRAY
                    )
                        PowersetLattice.Element(Pair(arg, true))
                    else doubleState.getCachedNestedValues(getNestedValuesCache, arg, 1, false)
                // Create a DFG-Edge from the argument to the Parameter or its
                // ParameterMemoryValue
                val p = paramArgMatching[arg]
                if (p == null) {
                    log.warn(
                        "Did not find a matching parameter for argument $arg of call $call and function $function"
                    )
                    return@forEach
                }
                val derefPMVs =
                    /* If the PMV will be written to, we don't draw an incoming DFG-Edge */
                    if (functionSummaryWritesToPMV(p, 2)) emptyList()
                    else {
                        // Other callers write the edges of this parameter at the same time
                        synchronized(p) {
                            p.memoryValueEdges.mapFiltered({
                                (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                                    "derefvalue"
                            }) {
                                it.start
                            }
                        }
                    }
                val derefderefPMVs =
                    /* If the PMV will be written to, we don't draw an incoming DFG-Edge */
                    if (functionSummaryWritesToPMV(p, 3)) emptyList()
                    else {
                        // Other callers write the edges of this parameter at the same time
                        synchronized(p) {
                            p.memoryValueEdges.mapFiltered({
                                (it.granularity as? PartialDataflowGranularity<*>)?.partialTarget ==
                                    "derefderefvalue"
                            }) {
                                it.start
                            }
                        }
                    }
                // These tasks all add to the one state which [push] modifies in place, so the
                // assignment stores the same reference that `doubleState` already holds and no
                // task can lose the contribution of another one. It would be a lost update if
                // [push] ever started to return a new element instead.
                argVals.forEachMaybeParallel(minChunkSize = MIN_CHUNK_SIZE / 10) { (argVal, _) ->
                    doubleState =
                        innerCalculateIncomingCallingContexts(
                            arg,
                            doubleState,
                            getNestedValuesCache,
                            argVal,
                            callingContext,
                            derefPMVs,
                            lattice,
                            derefderefPMVs,
                        )
                }
                doubleState =
                    lattice.push(
                        doubleState,
                        p,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(),
                            PowersetLattice.Element(
                                NodeWithPropertiesKey(arg, equalLinkedHashSetOf())
                            ),
                            PowersetLattice.Element(
                                NodeWithPropertiesKey(
                                    arg,
                                    equalLinkedHashSetOf(
                                        CallingContextChain(listOf(callingContext))
                                    ),
                                )
                            ),
                        ),
                    )
            }
        }
        return doubleState
    }

    private suspend fun innerCalculateIncomingCallingContexts(
        arg: Expression,
        doubleState: PointsToState.Element,
        getNestedValuesCache:
            ConcurrentHashMap<
                Triple<Node, Int, Boolean>,
                PowersetLattice.Element<Pair<Node, Boolean>>,
            >,
        argVal: Node,
        callingContext: CallingContextIn,
        derefPMVs: List<Node>,
        lattice: PointsToState,
        derefderefPMVs: List<Node>,
    ): PointsToState.Element {
        fun createNewProperties(key: NodeWithPropertiesKey): MutableSet<Any> {
            val newProperties = mutableSetOf<Any>()
            // The chain is kept in flow order and the call we are entering here happens after
            // everything the value went through before, so the new CallingContext comes last.
            val inherited =
                key.properties.filterIsInstance<CallingContextChain>().flatMap { it.contexts }
            newProperties.add(
                CallingContextChain(inherited.filter { it != callingContext } + callingContext)
            )
            // Then add old but still relevant properties (the shortFS-Flag)
            // Note: What is left is the granularity, we don't consider this one
            // since other code knows better about that
            newProperties.add(true in key.properties)
            return newProperties
        }

        var retDoubleState = doubleState
        val argDerefVals =
            // If the derefPMVs are empty, no need to search for the argDerefVals
            if (derefPMVs.isEmpty()) equalLinkedHashSetOf()
            else if ((arg.type as? PointerType)?.pointerOrigin == PointerType.PointerOrigin.ARRAY)
                equalLinkedHashSetOf<Node>(arg)
            else {
                retDoubleState
                    .getCachedNestedValues(getNestedValuesCache, argVal, 1, fetchFields = false)
                    .mapTo(equalLinkedHashSetOf()) { it.first }
            }
        val lastDerefWrites =
            // If the derefPMVs are empty, no need to search for the lastDerefWrites, b/c we won't
            // draw a DFG edge
            if (derefPMVs.isEmpty()) PowersetLattice.Element()
            else if ((arg.type as? PointerType)?.pointerOrigin == PointerType.PointerOrigin.ARRAY)
                PowersetLattice.Element(
                    NodeWithPropertiesKey(
                        arg,
                        equalLinkedHashSetOf(CallingContextChain(listOf(callingContext)), false),
                    )
                )
            else {
                // Since we already have the argVal, AKA the memoryAddress
                // of the argDerefVal, we simply fetch the last write for the
                // argVal from the declarationState and add the properties
                // TODO: what if argVal is global?
                retDoubleState.declarationsState[argVal]?.third?.mapTo(PowersetLattice.Element()) {
                    NodeWithPropertiesKey(it.node, createNewProperties(it))
                }
                    ?: (arg as? PointerReference)?.let {
                        doubleState.getLastWrites(it.input).mapTo(PowersetLattice.Element()) {
                            NodeWithPropertiesKey(it.node, createNewProperties(it))
                        }
                    }
                    ?: PowersetLattice.Element()
            }
        // Also draw the edges for the (deref)derefvalues if we have
        // any and are dealing with a pointer parameter (AKA memoryValue is
        // not null)
        val argDerefValsElement =
            PowersetLattice.Element(
                argDerefVals.mapTo(PowersetLattice.Element()) {
                    NodeWithPropertiesKey(it, equalLinkedHashSetOf())
                }
            )
        val argDerefDerefVals =
            argDerefVals
                .flatMap {
                    retDoubleState.getCachedNestedValues(
                        getNestedValuesCache,
                        it,
                        1,
                        fetchFields = false,
                    )
                }
                .mapTo(equalLinkedHashSetOf()) { it.first }
        val derefderefElement =
            argDerefDerefVals.mapTo(PowersetLattice.Element()) { derefderefValue ->
                NodeWithPropertiesKey(derefderefValue, equalLinkedHashSetOf())
            }

        val lastDerefDerefWrites =
            if ((arg.type as? PointerType)?.pointerOrigin == PointerType.PointerOrigin.ARRAY)
                argDerefVals.mapTo(PowersetLattice.Element()) { argDerefVal ->
                    NodeWithPropertiesKey(
                        argDerefVal,
                        equalLinkedHashSetOf(CallingContextChain(listOf(callingContext)), false),
                    )
                }
            else {
                // As for the lastDerefWrites, we already have the ArgDerefVals
                // which we treat as the addresses, so we directly look up the
                // lastWrites for those addresses in the declarationState
                argDerefVals.flatMapTo(PowersetLattice.Element()) { argDerefVal ->
                    val directWrites =
                        retDoubleState.declarationsState[argDerefVal]?.third
                            ?: PowersetLattice.Element()
                    if (directWrites.isNotEmpty()) {
                        directWrites.map { NodeWithPropertiesKey(it.node, createNewProperties(it)) }
                    } else if (argDerefVal is UnknownMemoryValue) {
                        // If there is no direct last write at the address itself, the value
                        // may have been written to a field of it (e.g. an array element written
                        // via `data[i] = ...`), so we collect the last writes of all field
                        // addresses stored under it, excluding the address itself to avoid a
                        // self-referential lookup. This only applies to unknown memory values
                        // (e.g. arrays), not to regular pointer addresses.
                        retDoubleState.declarationsState[argDerefVal]
                            ?.first
                            ?.filter { it !== argDerefVal }
                            ?.flatMapTo(PowersetLattice.Element()) { fieldAddr ->
                                retDoubleState.declarationsState[fieldAddr]?.third
                                    ?: PowersetLattice.Element()
                            }
                            ?.map { NodeWithPropertiesKey(it.node, createNewProperties(it)) }
                            ?: PowersetLattice.Element()
                    } else {
                        PowersetLattice.Element()
                    }
                }
            }
        derefPMVs.forEach { derefPMV ->
            retDoubleState =
                lattice.push(
                    retDoubleState,
                    derefPMV,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(),
                        argDerefValsElement,
                        lastDerefWrites,
                    ),
                )
            // The same for the derefderef values
            derefderefPMVs.forEach { derefderefPMV ->
                retDoubleState =
                    lattice.push(
                        retDoubleState,
                        derefderefPMV,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(derefPMV),
                            derefderefElement,
                            PowersetLattice.Element(lastDerefDerefWrites),
                        ),
                    )
            }
        }
        return retDoubleState
    }

    data class MapDstToSrcEntry(
        val param: Node?, // From which parameter entry in the functionSummary did we gather the
        // information
        val srcNode: Node?,
        val lastWrites: MutableSet<NodeWithPropertiesKey>,
        val propertySet: EqualLinkedHashSet<Any>,
        val dst: IdentitySet<Node> = identitySetOf(),
    ) {
        /**
         * The collections already merged into [lastWrites], by identity. Merging one again cannot
         * add anything, so [mergeLastWrites] skips it. Applying a large summary merges the same
         * `prev` set into the same entry many times, and each merge would otherwise hash all its
         * elements again.
         *
         * This is only sound while merged collections are not modified, which holds for the `prev`
         * sets of [handleCall]: they are complete once [deduplicatePreprocessedFSEntries] is done.
         */
        private val mergedFrom = ConcurrentHashMap.newKeySet<IdKey<Any>>()

        /** Adds [newLastWrites] to [lastWrites], unless we already did so before. */
        fun mergeLastWrites(newLastWrites: Collection<NodeWithPropertiesKey>) {
            if (mergedFrom.add(IdKey(newLastWrites))) {
                lastWrites.addAll(newLastWrites)
            }
        }

        override fun equals(other: Any?): Boolean {
            return other is MapDstToSrcEntry &&
                param === other.param &&
                srcNode === other.srcNode &&
                // Skip checking for lastWrites b/c we change that
                propertySet == other.propertySet &&
                dst == other.dst
        }

        override fun hashCode(): Int {
            var result = System.identityHashCode(param)
            result = 31 * result + System.identityHashCode(srcNode)
            // Skip including lastWrites b/c we change that
            result = 31 * result + propertySet.hashCode()
            result = 31 * result + dst.hashCode()
            return result
        }
    }

    private enum class AddEntryDedupMode {
        PARAMETER_SINGLETON,
        PARAMETER_MEMORY,
        MEMORY_ADDRESS,
        GENERIC,
    }

    private data class AddEntryPropertySetKey(
        val basePropertySet: IdKey<EqualLinkedHashSet<Any>>,
        val shortFS: Boolean,
        val partialWrite: String?,
    )

    private data class AddEntryDedupKey(
        val mode: AddEntryDedupMode,
        val writesSignature: Any?,
        val propertySet: EqualLinkedHashSet<Any>?,
        val shortFS: Boolean,
    )

    private class AddEntryDedupBucket {
        val sources: ConcurrentIdentitySet<Node?> = concurrentIdentitySetOf()

        @Volatile var initialized: Boolean = false
    }

    private data class AddEntryArgumentValuesKey(
        val argument: IdKey<Node>,
        val srcValueDepth: Int,
        val shortFS: Boolean,
    )

    private data class AddEntryParameterValuesKey(
        val parameterName: String,
        val srcValueDepth: Int,
    )

    private data class AddEntryGenericSourcesKey(
        val srcNode: IdKey<Node>?,
        val srcValueDepth: Int,
        val shortFS: Boolean,
    )

    private data class PreprocessedFSEntry(
        val dstValueDepth: Int,
        val subAccessName: String,
        val srcNode: Node?,
        val srcValueDepth: Int,
        val shortFS: Boolean,
        var propertySet: EqualLinkedHashSet<Any>,
        val prev: MutableSet<NodeWithPropertiesKey>,
    )

    /* Needed for deduplication */
    private data class PreprocessedFSEntryDedupKey(
        val dstValueDepth: Int,
        val subAccessName: String,
        val srcNode: IdKey<Node>?,
        val srcValueDepth: Int,
        val shortFS: Boolean,
        val propertySet: EqualLinkedHashSet<Any>,
    )

    private data class AddEntryDestinationDedupCache(
        val buckets: ConcurrentHashMap<AddEntryDedupKey, AddEntryDedupBucket> = ConcurrentHashMap(),
        /**
         * Looks up the [MapDstToSrcEntry] for one destination that matches a given (param, srcNode,
         * propertySet, dst) combination, which is exactly what [MapDstToSrcEntry.equals] and
         * [MapDstToSrcEntry.hashCode] compare - they deliberately ignore `lastWrites` so that a
         * lookup key does not have to carry one. See [insertOrMerge], which is the only reader and
         * writer of this map.
         *
         * Without this index, [insertOrMerge] scanned the (unindexed, identity-keyed)
         * [DestinationContext.currentSet] with `firstOrNull` for every source it inserts. That set
         * accumulates over the whole [handleCall] of a Call - across every dereference depth and
         * every one of its invokes - so a Call with many invokes made every insert scan a set that
         * kept growing, which is quadratic in the number of entries. A production run got stuck for
         * over ten minutes transforming a single Call edge because of exactly this.
         */
        val entryIndex: ConcurrentHashMap<MapDstToSrcEntry, MapDstToSrcEntry> = ConcurrentHashMap(),
    )

    private class AddEntryToMapCache {
        val propertySetCache = ConcurrentHashMap<AddEntryPropertySetKey, EqualLinkedHashSet<Any>>()
        val destinationDedup = ConcurrentIdentityHashMap<Node, AddEntryDestinationDedupCache>()
        val argumentValuesCache = ConcurrentHashMap<AddEntryArgumentValuesKey, IdentitySet<Node?>>()
        val parameterValuesCache =
            ConcurrentHashMap<AddEntryParameterValuesKey, IdentitySet<Node?>>()
        val genericSourcesCache = ConcurrentHashMap<AddEntryGenericSourcesKey, IdentitySet<Node?>>()
    }

    private fun concurrentCopyOfLastWrites(
        lastWrites: MutableSet<NodeWithPropertiesKey>
    ): MutableSet<NodeWithPropertiesKey> {
        return ConcurrentHashMap.newKeySet<NodeWithPropertiesKey>().apply { addAll(lastWrites) }
    }

    /**
     * Removes duplicate [PreprocessedFSEntry] entries based on a logical key derived from the
     * entry's fields (dstValueDepth, subAccessName, srcNode, srcValueDepth, shortFS, propertySet).
     * When a duplicate is found, the `prev` list of the existing entry is extended with the
     * duplicate's `prev`.
     *
     * @param entries list to deduplicate
     * @return new list containing unique entries
     */
    private fun deduplicatePreprocessedFSEntries(
        entries: List<PreprocessedFSEntry>
    ): List<PreprocessedFSEntry> {
        val deduplicated = LinkedHashMap<PreprocessedFSEntryDedupKey, PreprocessedFSEntry>()

        for (entry in entries) {
            val key =
                PreprocessedFSEntryDedupKey(
                    dstValueDepth = entry.dstValueDepth,
                    subAccessName = entry.subAccessName,
                    srcNode = entry.srcNode?.let { IdKey(it) },
                    srcValueDepth = entry.srcValueDepth,
                    shortFS = entry.shortFS,
                    propertySet = equalLinkedHashSetOf<Any>().apply { addAll(entry.propertySet) },
                )

            val existing = deduplicated[key]
            if (existing == null) {
                deduplicated[key] = entry
            } else {
                existing.prev.addAll(entry.prev)
            }
        }

        return deduplicated.values.toList()
    }

    /** Perform a deep copy of mapDstToSrc */
    private fun copyMapDstToSrc(
        original: ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>>
    ): ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>> {
        val copy = ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>>()

        for ((dstAddr, entries) in original) {
            val copiedEntries = concurrentIdentitySetOf<MapDstToSrcEntry>()

            for (entry in entries) {
                copiedEntries.add(
                    MapDstToSrcEntry(
                        param = entry.param,
                        srcNode = entry.srcNode,
                        lastWrites = concurrentCopyOfLastWrites(entry.lastWrites),
                        propertySet = copyPropertySet(entry.propertySet),
                        dst = identitySetOf<Node>().apply { addAll(entry.dst) },
                    )
                )
            }

            copy.put(dstAddr, copiedEntries)
        }

        return copy
    }

    private fun copyPropertySet(propertySet: EqualLinkedHashSet<Any>): EqualLinkedHashSet<Any> {
        return equalLinkedHashSetOf<Any>().apply { addAll(propertySet) }
    }

    private suspend fun handleCall(
        lattice: PointsToState,
        currentNode: Call,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        val mapDstToSrc = ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>>()
        val addEntryToMapCache = AddEntryToMapCache()
        /* Collect all the shortFS edges and add them later in one go */
        val shortFsPrevEdges = linkedSetOf<NodeWithPropertiesKey>()

        // If the call is a function pointer, and we don't yet have invokes edges we try to fetch
        // them now
        addDynamicInvokesEdges(currentNode, doubleState)

        // The toIdentitySet avoids having the same elements multiple times
        var invokes = currentNode.invokes.toIdentitySet()
        // If we have multiple functions with the same name and the same signature and one has an
        // empty body, we assume that this is from the header so we ignore it
        invokes =
            invokes.mapFilteredTo(
                identitySetOf(),
                { inv ->
                    !(inv.body == null &&
                        // If the body is empty, check if we have the "real" Function
                        // somewhere in our list
                        invokes.any { it != inv && it.name == inv.name && it.type == inv.type })
                },
            ) { inv ->
                inv
            }
        invokes.forEach { invoke ->
            // Handling a single call is the most expensive thing the analysis does: it may analyze
            // the callee, and it applies the callee's whole function summary to our state. The
            // timeout of the enclosing [iterateEOG] can only cut that short where we let it, so we
            // offer it a cancellation point per callee and per dereference depth below.
            currentCoroutineContext().ensureActive()
            val inv = calculateFunctionSummaries(invoke)
            if (inv != null) {
                doubleState =
                    calculateIncomingCallingContexts(lattice, inv, currentNode, doubleState)

                data class ParamFsWork(
                    val param: Node,
                    val argument: Expression,
                    val entriesByDepth: Array<List<PreprocessedFSEntry>>,
                )

                val parameterWork =
                    inv.functionSummary.mapNotNull { (param, fsEntries) ->
                        val dst =
                            when (param) {
                                // If we have a record, we use the base as argument
                                is Record -> {
                                    (currentNode as? MemberCall)?.base
                                }
                                is Parameter ->
                                    if (param.argumentIndex < currentNode.arguments.size)
                                        currentNode.arguments[param.argumentIndex]
                                    else null
                                is Return,
                                is Function -> currentNode
                                else -> null
                            }

                        if (dst == null) {
                            null
                        } else {
                            val depthBuckets = Array(4) { mutableListOf<PreprocessedFSEntry>() }
                            for ((
                                dstValueDepth,
                                srcNode,
                                srcValueDepth,
                                subAccessName,
                                lastWrites,
                                properties,
                            ) in fsEntries) {
                                if (dstValueDepth in 0..3) {
                                    val shortFS = properties.any { it == true }
                                    val propertySet =
                                        equalLinkedHashSetOf<Any>().apply { addAll(properties) }
                                    val normalizedSrcNode =
                                        when (srcNode) {
                                            is Function -> currentNode
                                            is Name -> {
                                                val memoryAddress =
                                                    CallToMemAddrMap.computeIfAbsent(currentNode) {
                                                            ConcurrentIdentityHashMap()
                                                        }
                                                        .computeIfAbsent(srcNode) {
                                                            MemoryAddress(srcNode)
                                                        }
                                                memoryAddress.nextDFGEdges +=
                                                    Dataflow(memoryAddress, inv)
                                                memoryAddress
                                            }

                                            else -> srcNode as? Node
                                        }
                                    val prev =
                                        calculatePrevDFGs(
                                            lastWrites,
                                            shortFS,
                                            currentNode,
                                            inv,
                                            srcNode,
                                            dstValueDepth,
                                            dst,
                                            doubleState,
                                        )
                                    depthBuckets[dstValueDepth].add(
                                        PreprocessedFSEntry(
                                            dstValueDepth,
                                            subAccessName,
                                            normalizedSrcNode,
                                            srcValueDepth,
                                            shortFS,
                                            propertySet,
                                            prev,
                                        )
                                    )
                                }
                            }

                            ParamFsWork(
                                param,
                                dst,
                                Array(4) { depth ->
                                    deduplicatePreprocessedFSEntries(depthBuckets[depth])
                                },
                            )
                        }
                    }

                if (parameterWork.isEmpty()) {
                    return@forEach
                }

                // If we have a FunctionSummary, we push the values of the arguments and
                // return value after executing the function call to our doubleState.
                // We can't go through all levels at once as a change at a lower level may
                // affect a higher level. So let's do this step by step
                for (depth in 0..3) {
                    currentCoroutineContext().ensureActive()
                    // Create a snapshot of mapDstToSrc. calculateCallDestinations reads from this,
                    // it should contain all the required information (the info from the previous
                    // depths). This allows us to use threads in which addEntryToMap at the same
                    // time manipulates the actual mapDstToSrc
                    val mapDstToSrcSnapshot = copyMapDstToSrc(mapDstToSrc)
                    coroutineScope {
                        for (work in parameterWork) {
                            if (work.entriesByDepth[depth].isEmpty()) {
                                continue
                            }

                            launch(Dispatchers.Default) {
                                work.entriesByDepth[depth].forEachMaybeParallel { entry ->
                                    val (destinationAddresses, destinations) =
                                        calculateCallDestinations(
                                            doubleState,
                                            mapDstToSrcSnapshot,
                                            entry.dstValueDepth,
                                            entry.subAccessName,
                                            work.argument,
                                            entry.propertySet,
                                            work.param,
                                        )
                                    addEntryToMap(
                                        doubleState,
                                        mapDstToSrc,
                                        addEntryToMapCache,
                                        destinationAddresses,
                                        destinations,
                                        entry.srcNode,
                                        entry.shortFS,
                                        entry.srcValueDepth,
                                        entry.propertySet,
                                        currentNode,
                                        entry.prev,
                                        work.param,
                                        shortFsPrevEdges,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (log.isTraceEnabled) {
                log.trace("inv is null, skipping")
            }
        }

        val callingContextOut = CallingContextOut(mutableListOf(currentNode))
        mapDstToSrc.forEach { (dstAddr, values) ->
            currentCoroutineContext().ensureActive()
            doubleState =
                writeMapEntriesToState(lattice, doubleState, dstAddr, values, callingContextOut)
        }

        if (shortFsPrevEdges.isNotEmpty()) {
            doubleState =
                lattice.push(
                    doubleState,
                    currentNode,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(shortFsPrevEdges),
                    ),
                )
        }

        return doubleState
    }

    private fun calculatePrevDFGs(
        lastWrites: MutableSet<NodeWithPropertiesKey>,
        shortFS: Boolean,
        currentNode: Call,
        invoke: Function,
        srcNode: Any?,
        dstValueDepth: Int,
        dst: Expression,
        doubleState: PointsToState.Element,
    ): MutableSet<NodeWithPropertiesKey> {
        val ret = mutableSetOf<NodeWithPropertiesKey>()
        // If we have nothing, the last write is probably the Function
        if (lastWrites.isEmpty()) ret.add(NodeWithPropertiesKey(invoke, equalLinkedHashSetOf()))
        lastWrites.forEach { (lw, properties) ->
            // If the lastWrite is a Record, that's a hint from the functionSummary that we have
            // a write to the base. Since we didn't know the base yet when creating the
            // functionSummary, we fetch it now
            val prev =
                when (lw) {
                    is Record if srcNode is Node -> srcNode
                    is Parameter if srcNode is Parameter && dstValueDepth > 1 -> {
                        val newPrev = doubleState.getNestedValues(dst, dstValueDepth)
                        srcNode
                    }

                    else -> lw
                }
            if (shortFS) {
                when (prev) {
                    is Function -> ret.add(NodeWithPropertiesKey(currentNode, properties))
                    is Parameter -> {
                        // For dummy functionSummary entries, we have an Integer indicating the
                        // parameter's index for which we should use the Call's argument
                        // here
                        // Otherwise, the lastWrite was the Parameter itself, so we leave
                        // it as is
                        val index = properties.filterIsInstance<Int>().singleOrNull()
                        if (index != null && index < currentNode.arguments.size)
                            ret.add(NodeWithPropertiesKey(currentNode.arguments[index], properties))
                        else ret.add(NodeWithPropertiesKey(prev, properties))
                    }
                    else -> ret.add(NodeWithPropertiesKey(prev, properties))
                }
            } else ret.add(NodeWithPropertiesKey(prev, properties))
        }
        return ret
    }

    private suspend fun calculateFunctionSummaries(invoke: Function): Function? {
        fun addDummyFS() {
            val newValues = ConcurrentHashMap.newKeySet<FSEntry>()
            invoke.parameters.forEach { newValues.add(FSEntry(0, it, 1, "", isDummy = true)) }
            val entries = identitySetOf<Node>()
            if (invoke.returns.isNotEmpty()) entries.addAll(invoke.returns) else entries.add(invoke)
            entries.forEach { entry -> invoke.functionSummary.put(entry, newValues) }
        }

        if (invoke.functionSummary.isEmpty()) {
            if (invoke.hasBody()) {
                if (log.isTraceEnabled) {
                    log.trace(
                        "functionSummaryAnalysisChain: {}",
                        functionSummaryAnalysisChain.map { it.name.localName },
                    )
                }
                if (invoke !in functionSummaryAnalysisChain) {
                    // If the node has a body and a functionSummary, we have visited it before, no
                    // need to analyze it again.
                    // Otherwise, we call acceptInternal on it
                    if (
                        (invoke.functionSummary.isNotEmpty() && invoke.body != null) &&
                            invoke.functionSummary.keys.any {
                                it in invoke.parameters || it in invoke.returns
                            }
                    ) {
                        if (log.isTraceEnabled) {
                            log.trace(
                                "Not calling acceptInternal on ${invoke.name} because we already have a functionSummary."
                            )
                        }
                    } else {
                        if (log.isTraceEnabled) {
                            log.trace("Calling acceptInternal(${invoke.name.localName})")
                        }
                        val startTime = TimeSource.Monotonic.markNow()
                        acceptInternal(invoke)
                        if (log.isTraceEnabled) {
                            log.trace("Finished with acceptInternal(${invoke.name.localName})")
                        }
                        // acceptInternal ran its own, independently timed nested analysis. Credit
                        // the time it took back to our own (enclosing) budget, if any, so that we
                        // aren't unfairly penalized for time spent in a callee that has already
                        // been charged against its own budget. The credit is capped at
                        // maxTimeoutExtensionFactor times the configured timeout: a function
                        // with many callees, each of which has callees of its own, would otherwise
                        // extend its budget over and over and could run for an arbitrary multiple
                        // of the configured timeout. The cap is what makes the wall clock time of
                        // one analysis bounded again.
                        val budget = currentCoroutineContext()[TimeoutBudget]
                        if (budget != null) {
                            val elapsed = startTime.elapsedNow()
                            if (log.isTraceEnabled) {
                                log.trace("Old remaining timeout: ${budget.remaining}")
                            }
                            val configuredTimeout = passConfig<Configuration>()?.timeout
                            // A factor below 1 would cap the budget below the timeout the caller
                            // was granted in the first place, and a factor of 0 would zero it and
                            // abort the analysis on the first credit, so refuse to go under 1.
                            val extensionFactor =
                                activePointsToConfiguration.maxTimeoutExtensionFactor
                                    ?.coerceAtLeast(1)
                            if (configuredTimeout != null && extensionFactor != null) {
                                budget.creditUpTo(elapsed, configuredTimeout * extensionFactor)
                            } else {
                                budget.credit(elapsed)
                            }
                            if (log.isTraceEnabled) {
                                log.trace(
                                    "Increased remaining timeout to consider time spent in acceptInternal. New remaining timeout: ${budget.remaining}"
                                )
                            }
                        }
                    }
                } else {
                    log.error(
                        "Cannot calculate functionSummary for ${invoke.name.localName} as it's recursively called. callChain: ${functionSummaryAnalysisChain.map{it.name.localName}}"
                    )
                    addDummyFS()
                }
            } else {
                // Add a dummy function summary so that we don't try this every time
                // In this dummy, all parameters point either to returns if we have any, or the
                // Function itself
                addDummyFS()
            }
        }
        return invoke
    }

    // Internal wrapper that delegates equality / hash to object identity
    data class IdKey<T>(val ref: T) {
        override fun equals(other: Any?) = (other as? IdKey<*>)?.ref === ref // reference equality

        override fun hashCode(): Int = System.identityHashCode(ref) // identity hash
    }

    /**
     * A [node] together with the [properties] of the dataflow that led to it (flags, granularities,
     * calling contexts, ...).
     *
     * There are millions of these keys during an analysis but only a few distinct property sets, so
     * the properties are kept as a shared, immutable copy (see [internProperties]) instead of one
     * mutable set per key.
     */
    class NodeWithPropertiesKey(val node: Node, properties: Set<Any> = emptySet<Any>()) {
        val properties: Set<Any> = internProperties(properties)

        operator fun component1(): Node = node

        operator fun component2(): Set<Any> = this.properties

        // Since we are dealing with pairs, carefully check if we already have them
        override fun equals(other: Any?): Boolean =
            other is NodeWithPropertiesKey && node === other.node && properties == other.properties

        override fun hashCode(): Int {
            var h = System.identityHashCode(node)
            // The order of the properties doesn't matter
            for (p in properties) h += p.hashCode()
            return h
        }
    }

    private companion object PropertySets {
        /** Stop interning when there are this many distinct sets, so that the table stays small. */
        private const val MAX_INTERNED_PROPERTY_SETS = 100_000
        private val internedProperties = ConcurrentHashMap<Set<Any>, Set<Any>>()

        /**
         * Returns an immutable set with the elements (and the iteration order) of [properties].
         * Most sets have only a few elements, so they are kept in an array instead of a hash map,
         * and equal sets are shared as long as there are not too many of them.
         */
        fun internProperties(properties: Set<Any>): Set<Any> {
            if (properties.isEmpty()) return emptySet()
            val copy: Set<Any> = SmallSet.of(properties)
            if (copy !is SmallSet<*>) return copy
            if (internedProperties.size >= MAX_INTERNED_PROPERTY_SETS) {
                return internedProperties[copy] ?: copy
            }
            return internedProperties.putIfAbsent(copy, copy) ?: copy
        }
    }

    private suspend fun writeMapEntriesToState(
        lattice: PointsToState,
        doubleState: PointsToState.Element,
        dstAddr: Node,
        values: ConcurrentIdentitySet<MapDstToSrcEntry>,
        callingContext: CallingContextOut,
    ): PointsToState.Element = coroutineScope {
        // A triple: the sourceNode, a flag if this is a shortFS, and a flag if this is a
        // partialWrite
        val sources =
            // by first mapping to a Set, we filter out doubles that may have appeared due to
            // concurrent processing of mapDstToSrc
            PowersetLattice.Element(
                values.mapTo(HashSet()) {
                    Triple(
                        it.srcNode,
                        true in it.propertySet,
                        it.propertySet
                            .filterIsInstance<PartialDataflowGranularity<*>>()
                            .singleOrNull()
                            ?.partialTarget,
                    )
                }
            )

        val lastWrites: MutableSet<NodeWithPropertiesKey> = ConcurrentHashMap.newKeySet()
        val destinations: MutableSet<IdKey<Node>> = ConcurrentHashMap.newKeySet()

        values.forEachMaybeParallel(minChunkSize = 1) { value ->
            value.lastWrites.forEach { (lw, lwProps) ->
                // For short FunctionSummaries (AKA one of the lastWrite
                // properties set to 'true',
                // we don't add the callingContext
                val lwPropertySet = EqualLinkedHashSet<Any>()
                lwPropertySet.addAll(value.propertySet)
                // If this is not a shortFS edge, we add the new callingcontext to the chain the
                // value already went through. The chain is in flow order and leaving the current
                // call happens last, so the new context goes to the end. Consecutive returns are
                // merged into a single [CallingContextOut] holding the whole call string.
                if (value.propertySet.none { it == true }) {
                    val existingChain =
                        lwProps.filterIsInstance<CallingContextChain>().flatMap { it.contexts }
                    // Canonicalize the chain by call identity so that it does not grow with
                    // duplicates across iterations.
                    val seenCalls =
                        existingChain.flatMapTo(hashSetOf<IdKey<Call>>()) { context ->
                            context.calls.map { IdKey(it) }
                        }
                    val newCalls = callingContext.calls.filter { seenCalls.add(IdKey(it)) }
                    val last = existingChain.lastOrNull()
                    val chain =
                        when {
                            newCalls.isEmpty() -> existingChain
                            last is CallingContextOut ->
                                existingChain.dropLast(1) +
                                    CallingContextOut(
                                        truncateCallString((last.calls + newCalls).toMutableList())
                                    )
                            else ->
                                existingChain +
                                    CallingContextOut(truncateCallString(newCalls.toMutableList()))
                        }
                    if (chain.isNotEmpty()) lwPropertySet.add(CallingContextChain(chain))
                }
                // Add all other previous properties
                lwPropertySet.addAll(lwProps.filter { it !is CallingContextChain })
                // Add them to the set of lastWrites if there is no same element
                // in there yet
                lastWrites.add(NodeWithPropertiesKey(lw, lwPropertySet))
            }
            value.dst.forEach { destinations.add(IdKey(it)) }
        }

        return@coroutineScope doubleState.updateValues(
            lattice,
            doubleState,
            sources,
            destinations.mapTo(identitySetOf()) { it.ref },
            identitySetOf(dstAddr),
            lastWrites,
            false,
        )
    }

    /**
     * Adds entries to the map that tracks the source nodes for each destination node.
     *
     * This method updates the `mapDstToSrc` map with the source nodes and their properties for each
     * destination node. It handles different types of source nodes, including `Parameter`,
     * `ParameterMemoryValue`, `MemoryAddress`, and other nodes. Depending on the type of source
     * node, it may also update the general state to draw additional Data Flow Graph (DFG) edges.
     *
     * @param doubleState The current state of the points-to analysis.
     * @param mapDstToSrc The map that tracks the source nodes for each destination node.
     * @param destinationAddresses The set of destination nodes.
     * @param srcNode The source node to be added to the map.
     * @param shortFS A flag indicating if this is a short function summary.
     * @param srcValueDepth The depth of the source value.
     * @param propertySet The set of properties associated with the source node.
     * @param currentNode The current call expression being analyzed.
     * @return The updated map that tracks the source nodes for each destination node.
     */
    private fun addEntryToMap(
        doubleState: PointsToState.Element,
        mapDstToSrc: ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>>,
        addEntryToMapCache: AddEntryToMapCache,
        destinationAddresses: IdentitySet<Pair<Node, String?>>,
        destinations: IdentitySet<Node>,
        srcNode: Node?,
        shortFS: Boolean,
        srcValueDepth: Int,
        propertySet: EqualLinkedHashSet<Any>,
        currentNode: Call,
        lastWrites: MutableSet<NodeWithPropertiesKey>,
        param: Node,
        shortFsPrevEdges: LinkedHashSet<NodeWithPropertiesKey>,
    ): ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>> {
        val doubleState = doubleState

        data class DestinationContext(
            val currentSet: ConcurrentIdentitySet<MapDstToSrcEntry>,
            val updatedPropertySet: EqualLinkedHashSet<Any>,
            val dedupCache: AddEntryDestinationDedupCache,
        )

        if (destinationAddresses.isEmpty()) {
            return mapDstToSrc
        }

        val basePropertySetKey = IdKey(propertySet)
        fun getUpdatedPropertySet(partialWrite: String?): EqualLinkedHashSet<Any> {
            val cacheKey = AddEntryPropertySetKey(basePropertySetKey, shortFS, partialWrite)
            val cached = addEntryToMapCache.propertySetCache[cacheKey]
            if (cached != null) {
                return cached
            }

            return createPropertySet(propertySet, shortFS, partialWrite).also {
                addEntryToMapCache.propertySetCache[cacheKey] = it
            }
        }

        var destinationContexts: List<DestinationContext>? = null
        fun getDestinationContexts(): List<DestinationContext> {
            return destinationContexts
                ?: destinationAddresses
                    .map { (destination, partialWrite) ->
                        DestinationContext(
                            mapDstToSrc.computeIfAbsent(destination) { concurrentIdentitySetOf() },
                            getUpdatedPropertySet(partialWrite),
                            addEntryToMapCache.destinationDedup.computeIfAbsent(destination) {
                                AddEntryDestinationDedupCache()
                            },
                        )
                    }
                    .also { destinationContexts = it }
        }

        fun getOrBuildSources(
            context: DestinationContext,
            dedupKey: AddEntryDedupKey,
            matcher: (MapDstToSrcEntry) -> Boolean,
        ): ConcurrentIdentitySet<Node?> {
            val bucket =
                context.dedupCache.buckets.computeIfAbsent(dedupKey) { AddEntryDedupBucket() }
            if (bucket.initialized) {
                return bucket.sources
            }

            synchronized(bucket) {
                if (!bucket.initialized) {
                    for (entry in context.currentSet) {
                        if (matcher(entry)) {
                            bucket.sources.add(entry.srcNode)
                        }
                    }
                    bucket.initialized = true
                }
            }
            return bucket.sources
        }

        fun skipIfSaturated(
            existingSources: ConcurrentIdentitySet<Node?>,
            candidates: Collection<Node?>,
        ): Boolean {
            if (candidates.isEmpty()) {
                return true
            }

            for (candidate in candidates) {
                if (candidate !in existingSources) {
                    return false
                }
            }

            return true
        }

        /**
         * Inserts a new map entry into [context.currentSet] or merges the provided [newLastWrites]
         * into an existing entry that matches the same logical key (srcNode, param, propertySet,
         * dst).
         *
         * The lookup goes through [AddEntryDestinationDedupCache.entryIndex], which is keyed by
         * exactly that logical key - see the KDoc there for why: [context.currentSet] itself is
         * identity-keyed and unindexed, and used to be scanned with `firstOrNull` here, which does
         * not scale to the size this set reaches over a whole [handleCall].
         *
         * @param context the destination context holding the current set of entries
         * @param source the source node that the entry points from (compared by reference)
         * @param newLastWrites collection of keys to add to the matching entry's `lastWrites`
         * @param entry factory that creates a new `MapDstToSrcEntry` when no match is found
         */
        fun insertOrMerge(
            context: DestinationContext,
            source: Node?,
            newLastWrites: Collection<NodeWithPropertiesKey>,
            entry: () -> MapDstToSrcEntry,
        ) {
            // Only used as a lookup key: equals/hashCode ignore lastWrites, so an empty one here
            // does not affect the lookup, and we never mutate or expose this object.
            val probe =
                MapDstToSrcEntry(
                    param = param,
                    srcNode = source,
                    lastWrites = mutableSetOf(),
                    propertySet = context.updatedPropertySet,
                    dst = destinations,
                )
            // computeIfAbsent runs the lambda at most once per key and atomically publishes its
            // result, so concurrent inserters of the same key cannot create two entries for it -
            // exactly one of them creates the entry and adds it to currentSet, and the others get
            // that same entry back below to merge their newLastWrites into.
            var created: MapDstToSrcEntry? = null
            val stored =
                context.dedupCache.entryIndex.computeIfAbsent(probe) {
                    entry().also {
                        created = it
                        context.currentSet += it
                    }
                }
            if (stored !== created) {
                // Somebody already inserted a matching entry; extend it instead of creating a
                // duplicate we would otherwise never find again.
                stored.mergeLastWrites(newLastWrites)
            }
        }

        when (srcNode) {
            is Parameter -> {
                // Add the (dereferenced) value of the respective argument
                // in the Call
                if (srcNode.argumentIndex < currentNode.arguments.size) {
                    val src = currentNode.arguments[srcNode.argumentIndex]
                    // If this is a short FunctionSummary, we later also have to
                    // update the generalState to draw the additional DFG Edges
                    if (shortFS) {
                        shortFsPrevEdges.add(
                            NodeWithPropertiesKey(src, equalLinkedHashSetOf<Any>(true))
                        )
                    }
                    val argumentValuesKey =
                        AddEntryArgumentValuesKey(IdKey(src), srcValueDepth, shortFS)
                    val cachedValues = addEntryToMapCache.argumentValuesCache[argumentValuesKey]
                    val values =
                        if (cachedValues != null) {
                            cachedValues
                        } else {
                            val computedValues =
                                if (!shortFS)
                                    doubleState
                                        .getNestedValues(
                                            src,
                                            srcValueDepth,
                                            fetchFields = true,
                                            excludeShortFSValues = true,
                                        )
                                        .mapTo(identitySetOf<Node?>()) { it.first }
                                else identitySetOf<Node?>(src)
                            addEntryToMapCache.argumentValuesCache[argumentValuesKey] =
                                computedValues
                            computedValues
                        }

                    if (values.isEmpty()) {
                        return mapDstToSrc
                    }

                    val singletonLastWrite = lastWrites.singleOrNull()
                    val singletonLastWrites = PowersetLattice.Element(singletonLastWrite)
                    for (context in getDestinationContexts()) {
                        val dedupKey =
                            AddEntryDedupKey(
                                AddEntryDedupMode.PARAMETER_SINGLETON,
                                singletonLastWrite,
                                context.updatedPropertySet,
                                shortFS,
                            )
                        val existingSources =
                            getOrBuildSources(context, dedupKey) {
                                it.lastWrites.parallelEquals(singletonLastWrites) &&
                                    it.propertySet == context.updatedPropertySet
                            }

                        if (skipIfSaturated(existingSources, values)) {
                            continue
                        }

                        for (value in values) {
                            insertOrMerge(context, value, lastWrites) {
                                MapDstToSrcEntry(
                                    param,
                                    value,
                                    concurrentCopyOfLastWrites(lastWrites),
                                    context.updatedPropertySet,
                                    destinations,
                                )
                            }
                        }
                    }
                }
            }

            is ParameterMemoryValue -> {
                // In case the FunctionSummary says that we have to use the
                // dereferenced value here, we look up the argument,
                // dereference it, and then add it to the sources
                val fullLastWrites =
                    PowersetLattice.Element<NodeWithPropertiesKey?>().apply { addAll(lastWrites) }
                val parameterName = srcNode.name.parent?.localName ?: return mapDstToSrc

                val parameterValuesKey = AddEntryParameterValuesKey(parameterName, srcValueDepth)
                val cachedParameterValues =
                    addEntryToMapCache.parameterValuesCache[parameterValuesKey]
                val parameterValues =
                    if (cachedParameterValues != null) {
                        cachedParameterValues
                    } else {
                        val computedParameterValues = identitySetOf<Node?>()
                        for (invokedFunction in currentNode.invokes) {
                            for (parameter in invokedFunction.parameters) {
                                if (parameter.name.localName != parameterName) {
                                    continue
                                }

                                if (parameter.argumentIndex < currentNode.arguments.size) {
                                    val arg = currentNode.arguments[parameter.argumentIndex]
                                    for ((value, _) in
                                        doubleState.getNestedValues(arg, srcValueDepth)) {
                                        computedParameterValues.add(value)
                                    }
                                }
                            }
                        }
                        addEntryToMapCache.parameterValuesCache[parameterValuesKey] =
                            computedParameterValues
                        computedParameterValues
                    }

                if (parameterValues.isEmpty()) {
                    return mapDstToSrc
                }

                val lastWritesSignature = lastWrites.mapTo(HashSet()) { it }
                for (context in getDestinationContexts()) {
                    val dedupKey =
                        AddEntryDedupKey(
                            AddEntryDedupMode.PARAMETER_MEMORY,
                            lastWritesSignature,
                            context.updatedPropertySet,
                            shortFS,
                        )
                    val existingSources =
                        getOrBuildSources(context, dedupKey) {
                            it.lastWrites.parallelEquals(fullLastWrites) &&
                                it.propertySet == context.updatedPropertySet
                        }

                    if (skipIfSaturated(existingSources, parameterValues)) {
                        continue
                    }

                    for (value in parameterValues) {
                        insertOrMerge(context, value, lastWrites) {
                            MapDstToSrcEntry(
                                param,
                                value,
                                concurrentCopyOfLastWrites(lastWrites),
                                context.updatedPropertySet,
                                destinations,
                            )
                        }
                    }
                }
            }

            is MemoryAddress -> {
                val writesIdentity = IdKey(lastWrites)
                for (context in getDestinationContexts()) {
                    insertOrMerge(context, srcNode, lastWrites) {
                        MapDstToSrcEntry(
                            param,
                            srcNode,
                            concurrentCopyOfLastWrites(lastWrites),
                            context.updatedPropertySet,
                            destinations,
                        )
                    }
                }
            }

            else -> {
                val genericSourcesKey =
                    AddEntryGenericSourcesKey(srcNode?.let { IdKey(it) }, srcValueDepth, shortFS)
                val cachedNewSources = addEntryToMapCache.genericSourcesCache[genericSourcesKey]
                val newSources =
                    if (cachedNewSources != null) {
                        cachedNewSources
                    } else {
                        val newSet =
                            if (srcValueDepth == 0) PowersetLattice.Element(Pair(srcNode, shortFS))
                            else
                                srcNode?.let {
                                    doubleState.getNestedValues(it, srcValueDepth).mapTo(
                                        PowersetLattice.Element()
                                    ) {
                                        Pair(it.first, shortFS)
                                    }
                                } ?: PowersetLattice.Element(Pair(null, shortFS))
                        if (newSet.isEmpty()) {
                            return mapDstToSrc
                        }

                        newSet
                            .mapTo(identitySetOf<Node?>()) { it.first }
                            .also { addEntryToMapCache.genericSourcesCache[genericSourcesKey] = it }
                    }
                if (newSources.isEmpty()) {
                    return mapDstToSrc
                }

                val writesIdentity = IdKey(lastWrites)
                for (context in getDestinationContexts()) {
                    val dedupKey =
                        AddEntryDedupKey(AddEntryDedupMode.GENERIC, writesIdentity, null, shortFS)
                    val existingSources =
                        getOrBuildSources(context, dedupKey) {
                            it.lastWrites === lastWrites && shortFS in it.propertySet
                        }

                    if (skipIfSaturated(existingSources, newSources)) {
                        continue
                    }

                    for (newSource in newSources) {
                        insertOrMerge(context, newSource, lastWrites) {
                            MapDstToSrcEntry(
                                param,
                                newSource,
                                concurrentCopyOfLastWrites(lastWrites),
                                context.updatedPropertySet,
                                destinations,
                            )
                        }
                    }
                }
            }
        }
        return mapDstToSrc
    }

    private fun createPropertySet(
        propertySet: EqualLinkedHashSet<Any>,
        shortFS: Boolean,
        partialWrite: String?,
    ): EqualLinkedHashSet<Any> {
        val hasShortFS = shortFS in propertySet

        if (partialWrite == null) {
            if (hasShortFS) return propertySet

            return equalLinkedHashSetOf<Any>().apply {
                addAll(propertySet)
                add(shortFS)
            }
        }

        val hasFullGranularity = propertySet.any { it is FullDataflowGranularity }
        val hasMatchingPartialGranularity =
            propertySet.any {
                it is PartialDataflowGranularity<*> &&
                    (it.partialTarget as? Field)?.name?.localName == partialWrite
            }

        if (hasShortFS && !hasFullGranularity && hasMatchingPartialGranularity) {
            return propertySet
        }

        return equalLinkedHashSetOf<Any>().apply {
            addAll(propertySet)
            add(shortFS)
            // If the partialWrite is not null, it means this is the base memory address and no
            // field, so we add the partial write property
            removeIf { it is FullDataflowGranularity }
            add(PartialDataflowGranularity(Field().apply { name = Name(partialWrite) }))
        }
    }

    /**
     * Returns a Pair of destination (for the general State) and destinationAddresses The return
     * address are a Pair. The string has the following coding:
     * 1) null: No partial write
     * 2) any other value: The field to which we write to
     */
    private fun calculateCallDestinations(
        doubleState: PointsToState.Element,
        mapDstToSrc: ConcurrentIdentityHashMap<Node, ConcurrentIdentitySet<MapDstToSrcEntry>>,
        dstValueDepth: Int,
        subAccessName: String,
        argument: Node,
        properties: EqualLinkedHashSet<Any>,
        param: Node,
    ): Pair<IdentitySet<Pair<Node, String?>>, IdentitySet<Node>> {
        // If the dstAddr is a Call, the dst is the same. Otherwise, we don't really know,
        // so we leave it empty
        val destination: IdentitySet<Node> =
            if (argument is Call) {
                // For calls, if the dstValueDepth is 0, the destination is the argument AKA the
                // call
                // If the dstValueDepth is larger, we leave the destination empty for now
                if (dstValueDepth == 0) identitySetOf(argument) else identitySetOf()
            }
            // If the argument is a PointerReference for a global variable, the destination is it's
            // refersTo
            // It might also be the case that argument is a Reference to an array, so then we treat
            // it like a PointerReference
            // TODO: This does make sense for C(++), but how about other languages?
            else if (
                (argument is PointerReference ||
                    argument is Reference &&
                        (argument.type as? PointerType)?.pointerOrigin?.name == "ARRAY") &&
                    isGlobal(argument) &&
                    argument.refersTo != null
            )
                identitySetOf(argument.refersTo!!)
            else identitySetOf()

        val destAddrDepth = dstValueDepth - 1
        // Check if the declarationState might be outdated by reading the mapDstToSrc. When the
        // argument is a call, we check for a lower depth (>1) as changes already at the deref
        // (depth 2) can affect return
        // values, otherwise it's probably about a parameter, so we start at a depth of > 2 since
        // there won't be any effect on the first depth (AKA the value)
        if (argument is Call && dstValueDepth > 1) {
            val updatedAddresses: IdentitySet<Pair<Node, String?>> =
                mapDstToSrc.entries.flatMapTo(IdentitySet()) {
                    if (it.key == argument) {
                        it.value.mapFilteredTo(
                            IdentitySet(),
                            { it.param == param && it.srcNode != null },
                        ) {
                            it.srcNode!! to null
                        }
                    } else emptySet()
                }
            if (updatedAddresses.isNotEmpty()) return Pair(updatedAddresses, destination)
        } else if (dstValueDepth > 2) {
            val argumentValues =
                doubleState.getValues(argument, argument).mapTo(IdentitySet()) { it.first }
            val updatedAddresses: IdentitySet<Pair<Node, String?>> =
                mapDstToSrc.entries.flatMapTo(IdentitySet()) {
                    if (it.key in argumentValues) {
                        it.value.mapNotNullTo(IdentitySet()) { it.srcNode?.let { it to null } }
                    } else emptySet()
                }
            if (updatedAddresses.isNotEmpty()) return Pair(updatedAddresses, destination)
        }

        val partialAccess =
            properties.filterIsInstance<PartialDataflowGranularity<*>>().singleOrNull()
        // If the param is a record, we are dealing with a MemberCall, for which we don't need to
        // fetch the fieldAddresses
        if (subAccessName.isNotEmpty() || (partialAccess != null && param !is Record)) {
            val fieldAddresses = identitySetOf<Pair<Node, String?>>()
            // Collect the fieldAddresses for each possible value
            val argumentValues =
                doubleState.getNestedValues(argument, destAddrDepth, fetchFields = true)
            argumentValues.forEach { (v, _) ->
                // We over approximate here and also add the main memory Address to the list of
                // destinations
                fieldAddresses.add(v to subAccessName)

                val parentName = getNodeName(v)
                val partialString =
                    subAccessName.ifEmpty { (partialAccess?.partialTarget as? String) ?: "" }
                val newName = Name(partialString, parentName)
                fieldAddresses.addAll(
                    doubleState.fetchFieldAddresses(identitySetOf(v), newName).map { it to null }
                )
            }
            return Pair(fieldAddresses, destination)
        } else {
            val destinationAddresses =
                doubleState.getNestedValues(argument, destAddrDepth).mapTo(
                    identitySetOf<Pair<Node, String?>>()
                ) {
                    it.first to null
                }
            // If the argument is a MemberAccess, we also collect the addresses of the bases
            // We build the offsetStr from all offsets we find, so if the argument is 'a.b.c.d', the
            // offset str of the last element should be 'b.c.d'
            var offsetStr = ""
            collectBasesAndOffsets(argument).reversed().forEach { (base, offset) ->
                if (offsetStr != "") offsetStr += "."
                offsetStr +=
                    ((offset as? String)
                        ?: (offset as? Field)?.name?.toString()
                        ?: (offset as? Field)?.name?.localName)
                doubleState.getNestedValues(base, destAddrDepth).forEach { (value, isShortFS) ->
                    if (!isShortFS) {
                        destinationAddresses.add(value to offsetStr)
                    }
                }
            }

            return Pair(destinationAddresses, destination)
        }
    }

    private suspend fun handleUnaryOperator(
        lattice: PointsToState,
        currentNode: UnaryOperator,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        /* For UnaryOperators, we have to update the value if it's a ++ or -- operator
        The edges are drawn by the DFGPass */
        // TODO: Check out cases where the input is no Reference
        if (currentNode.operatorCode in (listOf("++", "--")) && currentNode.input is Reference) {
            val newDeclState = doubleState.declarationsState
            /* Update the declarationState for the refersTo */
            doubleState.getAddresses(currentNode.input, currentNode.input).forEach { addr ->
                var newValueEntry = Pair<Node, Boolean>(currentNode, false)
                var newLastWriteEntry =
                    NodeWithPropertiesKey(currentNode.input, equalLinkedHashSetOf(false))
                // If we already have exactly that entry, no need to re-write it, otherwise we might
                // confuse the iterateEOG function
                newValueEntry =
                    newDeclState[addr]?.second?.firstOrNull {
                        it.first === newValueEntry.first && it.second == newValueEntry.second
                    } ?: newValueEntry
                newLastWriteEntry =
                    newDeclState[addr]?.third?.firstOrNull {
                        it.node === newLastWriteEntry.node &&
                            it.properties == newLastWriteEntry.properties
                    } ?: newLastWriteEntry

                newDeclState.put(
                    addr,
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(addr),
                        PowersetLattice.Element(newValueEntry),
                        PowersetLattice.Element(newLastWriteEntry),
                    ),
                )
            }
            doubleState =
                PointsToState.Element(
                    doubleState.generalState,
                    ConcurrentMapLattice.Element(newDeclState),
                )
        }

        doubleState =
            lattice.push(
                doubleState,
                currentNode,
                GeneralStateEntryElement(
                    PowersetLattice.Element(doubleState.getAddresses(currentNode, currentNode)),
                    PowersetLattice.Element(
                        doubleState.getValues(currentNode, currentNode).mapTo(
                            PowersetLattice.Element()
                        ) {
                            NodeWithPropertiesKey(it.first, equalLinkedHashSetOf())
                        }
                    ),
                    PowersetLattice.Element(),
                ),
            )

        return doubleState
    }

    private suspend fun handleAssign(
        lattice: PointsToState,
        currentNode: Assign,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        /* For Assigns, we update the value of the lhs with the rhs */
        val sources =
            currentNode.rhs.flatMapTo(PowersetLattice.Element<Triple<Node?, Boolean, Any?>>()) {
                doubleState.getValues(it, it).map { Triple(it.first, it.second, null) }
            }
        val destinations = identitySetOf<Node>()
        currentNode.lhs.forEach {
            if (it is InitializerList) destinations.addAll(it.initializers)
            else destinations.add(it)
        }
        val destinationsAddresses =
            destinations.flatMapTo(identitySetOf()) { dest ->
                if (dest is Subscription && dest.subscriptExpression !is Literal<*>) {
                    // A variable-indexed array write (e.g. data[i] = x) has an unknown runtime
                    // offset, so we cannot know which element is written. We overapproximate by
                    // storing at the base address (the value of the array expression) instead of a
                    // per-variable field address, so any element read can find the write.
                    doubleState.getValues(dest.arrayExpression, dest).mapTo(identitySetOf()) {
                        it.first
                    }
                } else {
                    doubleState.getAddresses(dest, dest)
                }
            }
        val lastWrites: MutableSet<NodeWithPropertiesKey> =
            destinations.mapTo(identitySetOf()) {
                NodeWithPropertiesKey(it, equalLinkedHashSetOf<Any>(false))
            }

        /* For literals, we store the address as "theirs" in the DeclarationState */
        // TODO: would this make sense for everything in the lhs?
        val l = currentNode.rhs.singleOrNull() as? Literal<*>
        l?.let {
            doubleState =
                lattice.pushToDeclarationsState(
                    doubleState,
                    l,
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(destinationsAddresses),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    ),
                )
        }
        /* For compound assigns, we need to a DFG Edge to the lhs, so we store that before overwriting the state */
        val destinationLastWrites =
            if (currentNode.isCompoundAssignment)
                currentNode.lhs.map { Pair(it, doubleState.getLastWrites(it)) }
            else null
        /* If the lhs is a MemberAccess or a Subscription, we additionally set the last write to the base/arrayExpression here */
        doubleState = updateBaseLastWrites(doubleState, destinations)

        doubleState =
            doubleState.updateValues(
                lattice,
                doubleState,
                sources,
                destinations,
                destinationsAddresses,
                lastWrites,
            )
        /* If we have a compoundAssignment, we restore the DFG edge from the lhs' last write to the lhs */
        destinationLastWrites?.forEach { (destination, destinationLastWrites) ->
            doubleState =
                lattice.push(
                    doubleState,
                    destination,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(destinationLastWrites),
                    ),
                )
        }
        /* If the assignment is within a BinaryOperator, some languages treat this as DF from the rhs to the BinaryOperator, so we draw a DFG-Edge to the Assign to link the path */
        val astParent = (currentNode.astParent as? BinaryOperator)
        if (astParent != null) {
            currentNode.rhs.forEach { rhs ->
                doubleState =
                    lattice.push(
                        doubleState,
                        currentNode,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                            PowersetLattice.Element(NodeWithPropertiesKey(rhs)),
                        ),
                    )
            }
        }
        return doubleState
    }

    /* Update MemberAccess or a Subscription listed in [destinations] to set the last write to the base/arrayExpression here
     *  Make sure to catch nested MemberAccesses/Subscriptions too */
    private fun updateBaseLastWrites(
        doubleState: PointsToState.Element,
        destinations: IdentitySet<Node>,
    ): PointsToState.Element {
        val doubleState = doubleState
        val basesAndOffsets =
            destinations.flatMap { destination -> collectBasesAndOffsets(destination) }
        basesAndOffsets.forEach { (base, offset) ->
            doubleState.getAddresses(base, base).forEach { baseAddress ->
                val entry =
                    doubleState.declarationsState.computeIfAbsent(baseAddress) {
                        TripleLattice.Element(
                            PowersetLattice.Element(baseAddress),
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                        )
                    }
                val newProperties = equalLinkedHashSetOf(false, PartialDataflowGranularity(offset))
                // If we already have an entry with exactly the same properties (so a write to the
                // same field), we remove that one
                entry.third.removeIf { nwpk -> nwpk.properties.containsAll(newProperties) }
                entry.third.add(NodeWithPropertiesKey(base, newProperties))
            }
        }
        return doubleState
    }

    private suspend fun handleExpression(
        lattice: PointsToState,
        currentNode: Expression,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState

        // TODO: If the expression is global, the DFG-Edges should have already been drawn by the
        // DFGPass. However, we still need to add for example the memoryValues

        /* If we have an Expression that is written to, we handle its values later and ignore it now */
        val access =
            when (currentNode) {
                is Reference,
                is BinaryOperator -> currentNode.access
                is Subscription if currentNode.arrayExpression is Reference ->
                    (currentNode.arrayExpression as Reference).access
                else -> null
            }
        if (access in setOf(AccessValues.READ, AccessValues.READWRITE)) {
            val addresses = doubleState.getAddresses(currentNode, currentNode)
            val values =
                doubleState
                    .getValues(currentNode, currentNode)
                    // Filter only the values that are not stored for short FunctionSummaries (aka
                    // it.second set to true)
                    .mapFilteredTo(IdentitySet(), { !it.second }) { it.first }
            val prevDFGs = doubleState.getLastWrites(currentNode)

            // If we have any information from the dereferenced value, we also fetch that (if it's
            // not written to)
            if (
                (passConfig<Configuration>()?.drawCurrentDerefDFG != false) &&
                    (currentNode.astParent as? PointerDereference)?.access != AccessValues.WRITE
            ) {
                // The derefValues we already handled below, by identity
                val processedDerefValues = IdentitySet<Node>()
                values.forEach { value ->
                    // TODO: This probably can be optimized
                    /* If all we have here as a PMV value, we can skip it
                    Note: This only applies to the value, the deref and derefderefvalues
                    might be from different functions, so we leave those */
                    if (doubleState.hasDeclarationStateValueEntry(value, true)) {
                        // draw the DFG Edges
                        doubleState
                            .getLastWrites(value)
                            .filter { it.properties.none { it == true } }
                            .forEach {
                                prevDFGs.add(
                                    NodeWithPropertiesKey(
                                        it.node,
                                        equalLinkedHashSetOf(
                                            PointerDataflowGranularity(
                                                PointerAccess.CURRENT_DEREF_VALUE
                                            ),
                                            // Remove the FullDataGranularity, since here we only
                                            // want to indicate derefValues
                                            *it.properties
                                                .filter { it !is FullDataflowGranularity }
                                                .toTypedArray(),
                                        ),
                                    )
                                )
                            }

                        // Let's see if we can deref once more
                        doubleState
                            .fetchValueFromDeclarationState(
                                node = value,
                                excludeShortFSValues = true,
                            )
                            .forEach { entry ->
                                val derefValue = entry.value
                                // What we add for a derefValue does not depend on the value we
                                // reached it through, and different values mostly share their
                                // derefValues, so we handle each one only once.
                                if (!processedDerefValues.add(derefValue)) {
                                    return@forEach
                                }
                                if (!doubleState.hasDeclarationStateValueEntry(derefValue)) {
                                    return@forEach
                                }
                                doubleState
                                    .getLastWrites(derefValue)
                                    .filter { it.properties.none { it == true } }
                                    .forEach {
                                        prevDFGs.add(
                                            NodeWithPropertiesKey(
                                                it.node,
                                                equalLinkedHashSetOf(
                                                    PointerDataflowGranularity(
                                                        PointerAccess.CURRENT_DEREF_DEREF_VALUE
                                                    ),
                                                    // Here again, filter the
                                                    // FullDataflowGranularity since
                                                    // we indicate a
                                                    // currentDerefDerefValue
                                                    *it.properties
                                                        .filter { it !is FullDataflowGranularity }
                                                        .toTypedArray(),
                                                ),
                                            )
                                        )
                                    }
                            }
                    }
                }
            }

            doubleState =
                lattice.push(
                    doubleState,
                    currentNode,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(addresses),
                        PowersetLattice.Element(
                            values.mapTo(PowersetLattice.Element()) {
                                NodeWithPropertiesKey(it, equalLinkedHashSetOf())
                            }
                        ),
                        PowersetLattice.Element(prevDFGs),
                    ),
                )
        } else {
            // We write to this node, but we probably want to store the memory address which
            // it has right now
            doubleState =
                lattice.push(
                    doubleState,
                    currentNode,
                    GeneralStateEntryElement(
                        PowersetLattice.Element(doubleState.getAddresses(currentNode, currentNode)),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    ),
                )
        }
        return doubleState
    }

    private suspend fun handleDeclaration(
        lattice: PointsToState,
        currentNode: Node,
        doubleState: PointsToState.Element,
    ): PointsToState.Element {
        var doubleState = doubleState
        // The entries we want to add to the declarationState
        val declEntriesMap = ConcurrentIdentityHashMap<Node, DeclarationStateEntryElement>()
        /* No need to set the address, this already happens in the constructor */
        val addresses =
            if (currentNode is Tuple) {
                currentNode.elements.flatMapTo(IdentitySet()) { doubleState.getAddresses(it, it) }
            } else {
                doubleState.getAddresses(currentNode, currentNode)
            }

        val values = PowersetLattice.Element<NodeWithPropertiesKey>()

        val lastWrites =
            if (currentNode is Tuple) {
                currentNode.elements.mapTo(PowersetLattice.Element()) {
                    NodeWithPropertiesKey(it, equalLinkedHashSetOf<Any>(false))
                }
            } else {
                PowersetLattice.Element(
                    NodeWithPropertiesKey(currentNode, equalLinkedHashSetOf<Any>(false))
                )
            }

        // Skip a dimension-only array declaration (e.g. int n[5];): it has no element values, and
        // storing it as the value would displace global/function-summary edges.
        val isArrayDeclaration =
            (currentNode as? Variable)?.type?.let { it as? PointerType }?.isArray == true

        addresses.forEach { addr ->
            declEntriesMap.computeIfAbsent(addr) {
                DeclarationStateEntryElement(
                    PowersetLattice.Element(addresses),
                    PowersetLattice.Element(),
                    lastWrites,
                )
            }
        }

        // A local variable that is declared without an initializer has no value, so an
        // UnknownMemoryValue is created.
        // Otherwise, a read before the first write would find nothing.
        // Static and global variables are skipped, they are initialized implicitly.
        if (
            currentNode is Variable &&
                !currentNode.isStatic &&
                currentNode.initializer == null &&
                !isGlobal(currentNode)
        ) {
            val unknown =
                nodesCreatingUnknownValues.computeIfAbsent(
                    UnknownValueKey(currentNode, getNodeName(currentNode))
                ) {
                    UnknownMemoryValue(getNodeName(currentNode))
                }
            declEntriesMap[currentNode]?.second?.add(Pair(unknown, false))
            addresses.forEach { addr -> declEntriesMap[addr]?.second?.add(Pair(unknown, false)) }
        }

        (currentNode as? HasInitializer)?.initializer?.let { initializer ->
            if (initializer is Literal<*>) {
                values.add(NodeWithPropertiesKey(initializer, equalLinkedHashSetOf()))
                declEntriesMap.forEach {
                    it.value.second.addAll(
                        values.mapTo(PowersetLattice.Element()) { Pair(it.node, false) }
                    )
                }
                // Hacky: Also add the info to the declarationState of the literal so that when we
                // want to draw a prevDFG later we know the "address" (we use the declaration here)
                // and the lastwrite (again, the declaration)
                declEntriesMap.computeIfAbsent(initializer) {
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(addresses),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    )
                }
            } else {
                // The EOG of Declarations does not play in our favor: We will handle the
                // Declaration before we handled the initializer. So we explicitly handle the
                // initializer before continuing
                val ini = removePossibleCasts(initializer)
                doubleState =
                    when (ini) {
                        is PointerReference -> handleExpression(lattice, ini.input, doubleState)
                        is PointerDereference -> handleExpression(lattice, ini.input, doubleState)
                        // TODO: This will cause us to handle the call twice (also afterwards in the
                        // regular EOG iteration), not sure if this is a problem
                        is Call -> handleCall(lattice, ini, doubleState)
                        else -> handleExpression(lattice, ini, doubleState)
                    }
                if (ini is InitializerList) {
                    // If we have an InitializerList that consists of only assigns, we handled
                    // it via the normal EOG path, so we can ignore it now
                    if (ini.initializers.any { it !is Assign }) {
                        // Create a field for every initializer, i.e. at offset 0 we store the first
                        // element, at offset 1 the second, etc...
                        val fieldAddresses = identitySetOf<Node>()
                        // We only analyze the first elements in order not to have a too large state
                        val analyzedInitializers =
                            activePointsToConfiguration.maxArrayInitializers?.let {
                                ini.initializers.size.coerceAtMost(it)
                            } ?: ini.initializers.size
                        for (i in 0..<analyzedInitializers) {
                            val fieldVal = ini.initializers[i]
                            val parentName = getNodeName(currentNode)
                            val newName = Name(i.toString(), parentName)
                            doubleState.fetchFieldAddresses(addresses, newName).forEach { fieldAddr
                                ->
                                fieldAddresses.add(fieldAddr)
                                val newEntry =
                                    declEntriesMap.computeIfAbsent(fieldAddr) {
                                        DeclarationStateEntryElement(
                                            PowersetLattice.Element(),
                                            PowersetLattice.Element(),
                                            PowersetLattice.Element(),
                                        )
                                    }
                                newEntry.first.add(fieldAddr)
                                newEntry.second.add(Pair(fieldVal, false))
                                newEntry.third.add(
                                    NodeWithPropertiesKey(fieldVal, equalLinkedHashSetOf())
                                )
                            }
                        }
                        // add the entries for the fieldAddress to the main addresses
                        addresses.forEach { addr ->
                            declEntriesMap[addr]?.first?.addAll(fieldAddresses)
                            // The value of the base is the address of the first element in the
                            // initializer
                            fieldAddresses
                                .singleOrNull { it.name.localName == "0" }
                                ?.let { element0Addr ->
                                    declEntriesMap[addr]?.second?.add(Pair(element0Addr, false))
                                }
                        }
                    } else {
                        // We have assigns in the list, those should have already been handled
                        // All we need to do is to set the correct entry for the base address
                        // If we initialize a struct we don't know, we fetch all fieldAddresses from
                        // the declarationState and set those as values
                        // If we know the record, we set the value to the address of the first field
                        val rd = currentNode.type.root.declaredFrom as? Record
                        rd.fields
                        val fieldAddresses =
                            if (rd == null) {
                                // If we don't have anything at all, all we can do is fetch
                                // fieldAddresses from the declaration state
                                addresses.flatMap { address ->
                                    doubleState.declarationsState[address]?.first?.filter {
                                        it != address
                                    } ?: PowersetLattice.Element()
                                }
                            } else if (rd.isInferred) {
                                // We don't know which field is the first one, so we take all of
                                // them
                                rd.fields.flatMapTo(PowersetLattice.Element()) { field ->
                                    doubleState.fetchFieldAddresses(
                                        addresses,
                                        Name(field.name.localName, currentNode.name),
                                    )
                                }
                            } else {
                                // We know the record so we only take the first address
                                doubleState.fetchFieldAddresses(
                                    addresses,
                                    Name(
                                        rd.fields.firstOrNull()?.name?.localName
                                            ?: rd.name.localName,
                                        currentNode.name,
                                    ),
                                )
                            }
                        addresses.forEach { addr ->
                            declEntriesMap[addr]
                                ?.second
                                ?.addAll(fieldAddresses.map { Pair(it, false) })
                        }
                    }
                } else if (
                    ini !is ArrayConstruction || ini.initializer != null || !isArrayDeclaration
                ) {
                    values.addAll(
                        doubleState.getValues(ini, ini).mapTo(PowersetLattice.Element()) {
                            NodeWithPropertiesKey(it.first, equalLinkedHashSetOf())
                        }
                    )
                    declEntriesMap.forEach {
                        it.value.second.addAll(
                            values.mapTo(PowersetLattice.Element()) { Pair(it.node, false) }
                        )
                    }
                }
            }
        }

        doubleState =
            lattice.push(
                doubleState,
                currentNode,
                GeneralStateEntryElement(
                    PowersetLattice.Element(addresses),
                    values,
                    PowersetLattice.Element(),
                ),
            )

        /* In the DeclarationsState, we save the address which we wrote to the value for easier work with pointers
         */
        declEntriesMap.forEach {
            doubleState = lattice.pushToDeclarationsState(doubleState, it.key, it.value)
        }
        return doubleState
    }

    /** Create ParameterMemoryValues up to depth `depth` */
    private suspend fun initializeParameter(
        lattice: PointsToState,
        function: Function,
        param: Parameter,
        doubleState: PointsToState.Element,
        // Until which depth do we create ParameterMemoryValues
        depth: Int = 2,
        // Create the PMVs independent of the parameter type
        forceDerefPMVCreation: Boolean = false,
    ): PointsToState.Element {
        var doubleState = doubleState

        // In the first step, we have a triangle of Parameter, the
        // Parameter's Memory Address and the ParameterMemoryValue
        // Therefore, the src and the addresses are different. For all other depths,
        // we set both to the ParameterMemoryValue we create in the first step
        var src: Node = param
        var addresses = doubleState.getAddresses(src, src)
        var prevAddresses: IdentitySet<Node> = identitySetOf()
        // If we have a Pointer as param, we initialize all levels, otherwise, only
        // the first one
        val paramDepth =
            if (
                param.type is PointerType ||
                    param.language.hasReferenceSemantics(param.type) ||
                    forceDerefPMVCreation ||
                    // If the type is unknown we also
                    // initialize all levels to be sure. A type whose record we only inferred
                    // (e.g. from a dependency that is not parsed) is unknown as well: it may be a
                    // pointer-like type, e.g. an interface in Go.
                    param.type is UnknownType ||
                    (param.type as? ObjectType)?.recordDeclaration?.isInferred == true ||
                    // Another guess we take: If the length is the same as the
                    // addressLength, again, to be sure we initialize all levels
                    (param.type as? NumericType)?.bitWidth ==
                        // TODO: passConfig<Configuration> should never be null?
                        (passConfig<Configuration>()?.addressLength ?: 64)
            )
                depth
            else 0
        for (pD in 0..paramDepth) {
            val pmvName = "deref".repeat(pD) + "value"
            // If we force the DerefPMVCreation, we probably create the first PMV already, so let's
            // search it. For this, we check the memoryValues and the
            // state, and if all is null, we create a new PMV
            val pmv =
                if (forceDerefPMVCreation && pD == 0) {
                    param.memoryValues.singleOrNull { it.name.localName == pmvName }
                        as? ParameterMemoryValue
                        ?: doubleState
                            .getValues(param, param)
                            .singleOrNull { it.first.name.localName == pmvName }
                            ?.first as? ParameterMemoryValue
                        ?: ParameterMemoryValue(
                            Name(pmvName, Name(param.name.localName, function.name))
                        )
                } else {
                    ParameterMemoryValue(Name(pmvName, Name(param.name.localName, function.name)))
                }
            (src as? MemoryAddress)?.let { pmv.memoryAddresses = mutableSetOf(it) }

            // In the first step, we link the Parameter to the PMV to be
            // able to also access it outside the function
            if (src is Parameter) {
                doubleState =
                    lattice.push(
                        doubleState,
                        src,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(addresses),
                            PowersetLattice.Element(
                                NodeWithPropertiesKey(pmv, equalLinkedHashSetOf())
                            ),
                            PowersetLattice.Element(),
                        ),
                    )
                // Additionally, directly add the value to the node. This is necessary on recursive
                // calls, when we are not yet finished with acceptInternal of one function, but we
                // already need to fetch the PMVs because we have a recursive call while handling
                // the function
                src.memoryValueEdges += Dataflow(pmv, src)
            } else {
                // Link the PMVs with each other so that we can find them. This is
                // especially important outside the respective function where we
                // don't have a state
                addresses.filterIsInstance<ParameterMemoryValue>().forEach {
                    doubleState =
                        lattice.push(
                            doubleState,
                            it,
                            GeneralStateEntryElement(
                                PowersetLattice.Element(prevAddresses),
                                PowersetLattice.Element(
                                    NodeWithPropertiesKey(pmv, equalLinkedHashSetOf())
                                ),
                                PowersetLattice.Element(),
                            ),
                        )
                }
                doubleState =
                    lattice.push(
                        doubleState,
                        pmv,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(addresses),
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                        ),
                    )
                doubleState =
                    lattice.push(
                        doubleState,
                        param,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(),
                            PowersetLattice.Element(
                                NodeWithPropertiesKey(pmv, equalLinkedHashSetOf(pmvName))
                            ),
                            PowersetLattice.Element(),
                        ),
                    )
                // Here again, directly add the value to the param to be able to access it directly
                // instead of having to wait until acceptInternal is finished
                param.memoryValueEdges +=
                    Dataflow(pmv, param, granularity = PartialDataflowGranularity(pmvName))
            }

            // Update the states
            val declStateElement =
                if (src is Parameter)
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(prevAddresses),
                        PowersetLattice.Element(Pair(pmv, false)),
                        PowersetLattice.Element(NodeWithPropertiesKey(src, equalLinkedHashSetOf())),
                    )
                else
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(addresses),
                        PowersetLattice.Element(Pair(pmv, false)),
                        PowersetLattice.Element(NodeWithPropertiesKey(pmv, equalLinkedHashSetOf())),
                    )
            addresses.forEach { addr ->
                doubleState = lattice.pushToDeclarationsState(doubleState, addr, declStateElement)
            }

            prevAddresses = addresses
            src = pmv
            addresses = identitySetOf(pmv)
        }
        return doubleState
    }
}

/**
 * If a call doesn't have any invokes edges and could be a FunctionPointer, this function tries to
 * identify possible invokes edges and adds them to the call
 */
private fun addDynamicInvokesEdges(call: Call, doubleState: PointsToState.Element) {
    if (call.invokes.isNotEmpty()) return
    val callee = call.callee
    val expr =
        if (
            (callee.type is FunctionPointerType ||
                ((callee as? Reference)?.refersTo is Parameter ||
                    (callee as? Reference)?.refersTo is Variable))
        ) {
            callee
        } else if (callee is BinaryOperator && callee.rhs.type is FunctionPointerType) {
            callee.rhs
        } else return

    // Fetch all the memory values for the callee that could be the invokes edge, e.g. are
    // either a Function or a Variable
    val pointerType = getFunctionPointerType(expr) ?: return
    val currentNodeValues = doubleState.getValues(expr, expr)
    val candidates =
        currentNodeValues.mapNotNull {
            if (it.second || (it.first !is Variable && it.first !is Function)) null else it.first
        }
    val invocationCandidates = mutableListOf<Function>()
    // For those candidates, check if we have any that have a matching signature
    candidates.forEach { curr ->
        val isLambda = curr is Variable && curr.initializer is Lambda
        val currentFunction =
            if (isLambda) {
                (curr.initializer as Lambda).function
            } else {
                curr
            }
        if (
            currentFunction is Function &&
                matchInvokesCandidateSignature(currentFunction, pointerType, isLambda)
        )
            invocationCandidates.add(currentFunction)
    }
    // If we found invocation candidates in the currentNode's memory values, we add them and
    // continue.
    if (invocationCandidates.isNotEmpty()) {
        call.invokes = invocationCandidates
        call.invokeEdges.forEach { it.dynamicInvoke = true }
    }
}

val PointsToState.Element.generalState: SingleGeneralStateElement
    get() = this.first

val PointsToState.Element.declarationsState: SingleDeclarationStateElement
    get() = this.second

fun PointsToState.Element.getFromDecl(key: Node): DeclarationStateEntryElement? {
    return this.declarationsState[key]
}

/**
 * Adds [newLatticeElement] to what the [generalState] of [currentState] holds for [newNode].
 *
 * This modifies [currentState] and returns that very same object rather than a new one, which is
 * what lets several coroutines push into one state in parallel: they all contribute to the same
 * element, and assigning the result back to the variable they read it from stores the reference it
 * already held. Anybody who needs the state to stay as it is has to [Lattice.duplicate] it first.
 */
suspend fun PointsToState.push(
    currentState: PointsToState.Element,
    newNode: Node,
    newLatticeElement: GeneralStateEntryElement,
): PointsToState.Element {
    // If we already have exactly that entry, no need to re-write it, otherwise we might confuse the
    // iterateEOG function
    val newLatticeCopy = newLatticeElement.duplicate()
    newLatticeElement.third.forEachMaybeParallel { existingEntry ->
        if (
            currentState.generalState[newNode]?.third?.any {
                it.node === existingEntry.node && it.properties == existingEntry.properties
            } == true
        ) {
            newLatticeCopy.third.remove(existingEntry)
        }
    }

    coroutineScope {
        this@push.innerLattice1.lub(
            currentState.generalState,
            ConcurrentMapLattice.Element(newNode to newLatticeCopy),
            true,
        )
    }
    return currentState
}

/**
 * Pushes the [newNode] and its [newLatticeElement] to the [declarationsState]. Like [push], this
 * modifies [currentState] and hands back the same object.
 */
suspend fun PointsToState.pushToDeclarationsState(
    currentState: PointsToState.Element,
    newNode: Node,
    newLatticeElement: DeclarationStateEntryElement,
): PointsToState.Element = coroutineScope {
    // If we already have exactly that entry, no need to re-write it, otherwise we might confuse the
    // iterateEOG function
    val newLatticeCopy = newLatticeElement.duplicate()

    newLatticeElement.second.forEachMaybeParallel { pair ->
        if (
            currentState.declarationsState[newNode]?.second?.any {
                it.first === pair.first && it.second == pair.second
            } == true
        )
            newLatticeCopy.second.remove(pair)
    }

    newLatticeElement.third.forEachMaybeParallel { nwpk ->
        if (currentState.declarationsState[newNode]?.third?.contains(nwpk) == true) {
            newLatticeCopy.third.remove(nwpk)
        }
    }

    this@pushToDeclarationsState.innerLattice2.lub(
        currentState.declarationsState,
        ConcurrentMapLattice.Element(newNode to newLatticeCopy),
        true,
    )
    return@coroutineScope currentState
}

/** Check if `node` has an entry for its value in the DeclarationState */
fun PointsToState.Element.hasDeclarationStateValueEntry(
    node: Node,
    excludeShortFSValues: Boolean = true,
): Boolean {

    return if (excludeShortFSValues)
        (this.declarationsState[node]?.second?.any { !it.second } == true)
    else (this.declarationsState[node]?.second?.isNotEmpty() == true)
}

data class FetchElementFromDeclarationStateEntry(
    val value: Node,
    val shortFS: Boolean,
    val subAccessName: String,
    val lastWrites: PowersetLattice.Element<NodeWithPropertiesKey>,
)

/** Fetch the value for `node` from the GeneralState */
fun PointsToState.Element.fetchValueFromGeneralState(
    node: Node
): PowersetLattice.Element<NodeWithPropertiesKey> {
    return this.generalState[node]?.second ?: PowersetLattice.Element()
}

/**
 * Fetch the value entry for `node` from the DeclarationState. If there isn't any, create an
 * UnknownMemoryValue
 */
fun PointsToState.Element.fetchValueFromDeclarationState(
    node: Node,
    fetchFields: Boolean = false,
    excludeShortFSValues: Boolean = false,
): IdentitySet<FetchElementFromDeclarationStateEntry> {
    val ret = identitySetOf<FetchElementFromDeclarationStateEntry>()

    // For global nodes, we check the globalDerefs map
    if (isGlobal(node)) {
        // The value of a Function is the Function itself
        if (node is Function) {
            ret.add(
                FetchElementFromDeclarationStateEntry(node, false, "", PowersetLattice.Element())
            )
            return ret
        }

        val element = globalDerefs[node]
        if (element != null)
            element.forEach {
                ret.add(
                    FetchElementFromDeclarationStateEntry(
                        it.first,
                        false,
                        "",
                        PowersetLattice.Element(),
                    )
                )
            }
        else {
            if (node is UnknownMemoryValue) {
                ret.add(
                    FetchElementFromDeclarationStateEntry(
                        node,
                        false,
                        "",
                        PowersetLattice.Element(),
                    )
                )
            } else {
                val newName = getNodeName(node)
                val newEntry =
                    syntheticNodeFor(node, newName, isValue = true) {
                        UnknownMemoryValue(newName, true)
                    }
                // TODO: Check if the boolean should be true sometimes
                globalDerefs.put(node, PowersetLattice.Element(Pair(newEntry, false)))
                ret.add(
                    FetchElementFromDeclarationStateEntry(
                        newEntry,
                        false,
                        "",
                        PowersetLattice.Element(),
                    )
                )
            }
        }
    } else {
        // Otherwise, we read the declarationState.
        // Let's start with the main element
        val declarationEntry = this.declarationsState[node]
        val values = declarationEntry?.second
        val hasUsableValues = values?.any { pair -> !excludeShortFSValues || !pair.second } == true
        if (!hasUsableValues) {
            // If we are already dealing with an UnknownMemoryValue, we simply return that in order
            // to avoid too much looping in the unknown
            if (node is UnknownMemoryValue) {
                ret.add(
                    FetchElementFromDeclarationStateEntry(
                        node,
                        false,
                        "",
                        PowersetLattice.Element(),
                    )
                )
            } else {
                val newName = getNodeName(node)
                val newEntry =
                    syntheticNodeFor(node, newName, isValue = true) { UnknownMemoryValue(newName) }
                val newPair = Pair(newEntry, false)
                // Use computeIfAbsent's own result instead of a separate, subsequent lookup: it is
                // the only reference guaranteed to be private (not shared with another state), and
                // a second lookup could race with a concurrent duplicate() of this map.
                val newElements =
                    this.declarationsState
                        .computeIfAbsent(node) {
                            TripleLattice.Element(
                                PowersetLattice.Element(node),
                                PowersetLattice.Element(),
                                PowersetLattice.Element(),
                            )
                        }
                        .second
                if (
                    newElements.none { it.first === newPair.first && it.second == newPair.second }
                ) {
                    newElements.add(newPair)
                }
                ret.add(
                    FetchElementFromDeclarationStateEntry(
                        newEntry,
                        false,
                        "",
                        PowersetLattice.Element(),
                    )
                )
            }
        } else {
            // A defensive copy: declarationEntry.third is the live, state-owned set, and handing
            // that out directly would let a caller mutate shared state without going through
            // getForUpdate.
            val lastWrites = PowersetLattice.Element(declarationEntry.third)
            values.forEach {
                if (excludeShortFSValues && it.second) return@forEach
                ret.add(FetchElementFromDeclarationStateEntry(it.first, it.second, "", lastWrites))
            }
        }

        // if fetchFields is true, we also fetch the values for fields
        // TODO: handle globals
        if (fetchFields) {
            val nodeAddresses = this.getAddresses(node, node)
            this.declarationsState[node]?.first?.forEach { field ->
                if (field === node || nodeAddresses.contains(field)) return@forEach
                this.declarationsState[field]?.second?.forEach {
                    if (excludeShortFSValues && !it.second || !excludeShortFSValues)
                        ret.add(
                            FetchElementFromDeclarationStateEntry(
                                it.first,
                                it.second,
                                field.name.localName,
                                // Defensive copy, same reasoning as above.
                                this.declarationsState[field]?.third?.let {
                                    PowersetLattice.Element(it)
                                } ?: PowersetLattice.Element(),
                            )
                        )
                }
            }
        }
    }

    return ret
}

private fun copyNodeProperties(properties: Set<Any>): Set<Any> {
    if (properties.isEmpty()) return emptySet()
    return properties
}

private fun PointsToState.Element.collectLastWritesFromAddresses(
    addresses: Iterable<Node>
): PowersetLattice.Element<NodeWithPropertiesKey> {
    val lastWrites = PowersetLattice.Element<NodeWithPropertiesKey>()
    addresses.forEach { address ->
        this.declarationsState[address]?.third?.forEach { entry ->
            lastWrites.add(NodeWithPropertiesKey(entry.node, copyNodeProperties(entry.properties)))
        }
    }
    return lastWrites
}

fun PointsToState.Element.getLastWrites(
    node: Node
): PowersetLattice.Element<NodeWithPropertiesKey> {
    // For pointerReferences, it shouldn't make a difference if they are global or local
    if (node is PointerReference) {
        return when (val input = node.input) {
            is Subscription,
            is MemberAccess -> {
                // For Subscriptions and MemberAccesses, we have to look up an address from the
                // field or from the base,
                // and then we fetch the lastWrites from the declarationState
                // TODO: In C(++), there should be a difference for Subscriptions if the
                // arrayExpression is a pointer
                // or an array, think more about if we also have to make this differentiation here
                val base =
                    if (input is MemberAccess) {
                        input.base
                    } else {
                        (input as Subscription).arrayExpression
                    }
                val fieldName =
                    if (input is MemberAccess) {
                        getNodeName(input.refersTo)
                    } else {
                        getNodeName((input as Subscription).subscriptExpression)
                    }
                val fieldAddresses = fetchFieldAddresses(identitySetOf(base), fieldName)
                // If we have no fieldAddresses, we resort to the base address
                val addresses =
                    if (
                        fieldAddresses.isEmpty() ||
                            fieldAddresses.all { this.declarationsState[it] == null }
                    ) {
                        this.getAddresses(base, base)
                    } else fieldAddresses
                val ret = PowersetLattice.Element<NodeWithPropertiesKey>()
                addresses.forEach { address ->
                    this.declarationsState[address]?.third?.let { ret.addAll(it) }
                }
                ret
            }
            is Reference -> {
                // In case the input is a reference, the lastwrite is its memoryAddress
                getAddresses(input, input).mapTo(PowersetLattice.Element()) {
                    NodeWithPropertiesKey(it, equalLinkedHashSetOf())
                }
            }
            else -> PowersetLattice.Element()
        }
    }
    if (isGlobal(node)) {
        return when (node) {
            is MemberAccess -> {
                // We overapproximate here: For MemberAccesss, we ignore the field and only
                // consider the base
                val (base, _) = resolveMemberAccess(node)
                PowersetLattice.Element(
                    NodeWithPropertiesKey(
                        (base as? Reference)?.refersTo ?: base,
                        equalLinkedHashSetOf(),
                    )
                )
            }
            is Reference ->
                PowersetLattice.Element(
                    NodeWithPropertiesKey(node.refersTo ?: node, equalLinkedHashSetOf())
                )
            else -> PowersetLattice.Element(NodeWithPropertiesKey(node, equalLinkedHashSetOf()))
        }
    }
    return when (node) {
        is PointerDereference -> {
            val ret = PowersetLattice.Element<NodeWithPropertiesKey>()
            this.getAddresses(node, node).forEach { addr ->
                if (isGlobal(addr)) {
                    // for globals, the last Write is the Declaration. For Functions, we
                    // find that in the globalDerefs map
                    globalDerefs[addr]?.forEach { entry ->
                        ret.add(
                            NodeWithPropertiesKey(entry.first, equalLinkedHashSetOf(entry.second))
                        )
                    }
                } else {
                    val lastWrite = this.declarationsState[addr]?.third
                    // Usually, we should have a lastwrite, so we take that
                    if (lastWrite?.isNotEmpty() == true)
                        lastWrite.forEach {
                            ret.add(
                                NodeWithPropertiesKey(it.node, copyNodeProperties(it.properties))
                            )
                        }
                    // However, there might be cases were we don't yet have written to the
                    // dereferenced
                    // value, in this case we return an UnknownMemoryValue
                    else {
                        val newName = Name(getNodeName(addr).localName + ".derefvalue")
                        ret.add(
                            NodeWithPropertiesKey(
                                syntheticNodeFor(addr, newName, isValue = true) {
                                    UnknownMemoryValue(newName)
                                },
                                equalLinkedHashSetOf(),
                            )
                        )
                    }
                }
            }
            ret
        }
        is Subscription -> {
            // For Subscriptions, we additionally check if the partial write matches
            val partial = getNodeName(node.subscriptExpression)
            val addresses = this.getAddresses(node, node)
            val ret = PowersetLattice.Element<NodeWithPropertiesKey>()
            addresses.forEach { addr ->
                this.declarationsState[addr]?.third?.forEach { entry ->
                    ret.add(
                        NodeWithPropertiesKey(
                            entry.node,
                            entry.properties.filterTo(EqualLinkedHashSet()) {
                                !(it is PartialDataflowGranularity<*> &&
                                    it.partialTarget is Field &&
                                    it.partialTarget.name.localName == partial.localName)
                            },
                        )
                    )
                }
            }
            // A variable-indexed read (e.g. data[i], where i is a non-literal subscript) has an
            // unknown runtime offset, so we overapproximate by also reading the last writes
            // stored at the base address (the value of the array expression) — this is where
            // variable-index writes are stored. A literal-indexed read (e.g. data[1]) stays
            // precise: it only finds writes to its exact offset and does not fall back to the
            // base.
            if (node.subscriptExpression !is Literal<*>) {
                val baseValues =
                    this.getValues(node.arrayExpression, node).mapTo(identitySetOf()) { it.first }
                baseValues.forEach { base ->
                    this.declarationsState[base]?.third?.forEach { entry ->
                        ret.add(
                            NodeWithPropertiesKey(entry.node, copyNodeProperties(entry.properties))
                        )
                    }
                }
            }
            ret
        }
        is MemberAccess -> {
            // For MemberAccess, the lastWrite is the Field if we don't have anything
            // else
            val lastWrites = this.collectLastWritesFromAddresses(this.getAddresses(node, node))
            if (lastWrites.isEmpty()) {
                val ref = node.refersTo
                if (ref != null)
                    PowersetLattice.Element(NodeWithPropertiesKey(ref, equalLinkedHashSetOf()))
                else
                // If we don't have a referring declaration, we return the empty set
                lastWrites
            } else lastWrites
        }
        is ParameterMemoryValue -> {
            // For parameterMemoryValues, we have to check if there was a write within the function.
            // If not, it's the deref value itself.
            // For PMVs, we store this information directly for the PMV itself, so no need to fetch
            // its addresses
            // TODO: Unsure if this is consistent?
            val entries = this.declarationsState[node]?.third
            // Defensive copy: entries is the live, state-owned set, and handing that out directly
            // would let a caller mutate shared state without going through getForUpdate.
            if (!entries.isNullOrEmpty()) PowersetLattice.Element(entries)
            else
                node.memoryValues
                    .filter { it.name.localName == "deref" + node.name.localName }
                    .mapTo(PowersetLattice.Element()) {
                        NodeWithPropertiesKey(it, equalLinkedHashSetOf())
                    }
        }
        else ->
            // For the rest, we read the declarationState to determine when the memoryAddress of the
            // node was last written to
            this.collectLastWritesFromAddresses(this.getAddresses(node, node))
    }
}

fun PointsToState.Element.getValues(
    node: Node,
    startNode: Node,
): PowersetLattice.Element<Pair<Node, Boolean>> {
    return when (node) {
        is PointerReference -> {
            /*
             * For PointerReferences, the value is the address of the input
             * For example, the value of `&i` is the address of `i`
             */
            this.getAddresses(node.input, node.input).mapTo(PowersetLattice.Element()) {
                Pair(it, false)
            }
        }
        is PointerDereference -> {
            /* To find the value for PointerDereferences, we first fetch the values form its input from the generalstate, which is probably a MemoryAddress
             * Then we look up the current value at this MemoryAddress
             */
            val inputVals =
                if (node.input is Reference)
                    this.fetchValueFromGeneralState(node.input).map { it.node }
                else this.getValues(node.input, node.input).map { it.first }
            val retVal = PowersetLattice.Element<Pair<Node, Boolean>>()
            /* If the node is not the same as the startNode, we should have already assigned a value, so we fetch it from the generalstate */
            if (node != startNode && node !in ((startNode as? AstNode)?.astChildren ?: listOf()))
                inputVals.forEach {
                    retVal.addAll(
                        fetchValueFromGeneralState(it).mapTo(PowersetLattice.Element()) {
                            Pair(it.node, true in it.properties)
                        }
                    )
                }
            else {
                inputVals.forEach { input ->
                    retVal.addAll(
                        fetchValueFromDeclarationState(input, true).mapTo(
                            PowersetLattice.Element()
                        ) {
                            Pair(it.value, it.shortFS)
                        }
                    )
                }
            }
            retVal
        }
        is ValueDeclaration -> {
            /* For value declarations, we have to look up the last value written to it. Only
             * value declarations carry a memory address (see HasMemoryAddress on ValueDeclaration).
             */
            node.ensureMemoryAddress { MemoryAddress(node.name, isGlobal(node)) }
            node.memoryAddresses.mapFlatMappedTo(
                PowersetLattice.Element(),
                { fetchValueFromDeclarationState(it) },
            ) {
                Pair(it.value, false)
            }
        }
        is MemoryAddress,
        is Call -> {
            fetchValueFromDeclarationState(node).mapTo(PowersetLattice.Element()) {
                Pair(it.value, it.shortFS)
            }
        }
        is MemberAccess -> {
            val (base, fieldName) = resolveMemberAccess(node)
            val baseAddresses = getAddresses(base, startNode)
            val fieldAddresses = fetchFieldAddresses(baseAddresses, fieldName)
            if (fieldAddresses.isNotEmpty()) {
                getFieldValueOrBase(fieldAddresses, baseAddresses, node, fieldName)
            } else {
                val newName = Name(getNodeName(node).localName, base.name)
                PowersetLattice.Element(
                    Pair(
                        syntheticNodeFor(node, newName, isValue = true) {
                            UnknownMemoryValue(newName)
                        },
                        false,
                    )
                )
            }
        }
        is Reference -> {
            /* If the node is not the same as the startNode, we should have already assigned a value to the reference, so we fetch it from the generalstate */
            if (node != startNode && node !in ((startNode as? AstNode)?.astChildren ?: emptyList()))
                return fetchValueFromGeneralState(node).mapTo(PowersetLattice.Element()) {
                    Pair(it.node, true in it.properties)
                }

            /* Otherwise, we have to look up the last value written to the reference's declaration. */
            val retVals = PowersetLattice.Element<Pair<Node, Boolean>>()
            this.getAddresses(node, startNode).forEach { addr ->
                // For globals fetch the values from the globalDeref map
                if (isGlobal(node)) {
                    retVals.addAll(
                        fetchValueFromDeclarationState(addr).map { Pair(it.value, false) }
                    )
                } else {
                    this.getValues(addr, startNode).forEach { v ->
                        // We want to skip values that contain the node itself and therefore could
                        // cause a loop
                        // So we fetch parent Assign of the value in the AST, and if the
                        // node is any of its children, we skip that value
                        var valueParentAssign: Node? = v.first
                        while (
                            valueParentAssign !is Assign && valueParentAssign != null
                        ) valueParentAssign = valueParentAssign.astParent
                        if (!isWithin(node, valueParentAssign)) retVals.add(v)
                    }
                }
            }
            retVals
        }
        is Cast -> {
            this.getValues(node.expression, startNode)
        }
        is Subscription -> {
            val offsetName = getNodeName(node.subscriptExpression)
            // This seems confusing, but since a Subscription always dereferences, the address of
            // the base is actually its value
            val baseAddresses =
                getValues(node.arrayExpression, startNode).mapNotNullTo(IdentitySet()) {
                    if (it.second) null else it.first
                }
            val fieldAddresses = getAddresses(node, startNode)
            getFieldValueOrBase(fieldAddresses, baseAddresses, node, offsetName)
        }
        // For BinaryOperators, UnaryOperators, Literals etc. we'll end up here
        // For those, we define that they are the values of themselves
        // However, if we have a DeclarationState entry, we will return this one.
        // This can be for example the can when a Literal depicts and address and the
        // program writes something to this address
        else ->
            if (hasDeclarationStateValueEntry(node)) {
                this.fetchValueFromDeclarationState(node).mapTo(PowersetLattice.Element()) {
                    Pair(it.value, it.shortFS)
                }
            } else {
                PowersetLattice.Element(Pair(node, false))
            }
    }
}

/*
Given a set of fieldAddresses, either fetch the values of those, or if there are none in the state, get the one from the base
*/
private fun PointsToState.Element.getFieldValueOrBase(
    fieldAddresses: IdentitySet<Node>,
    baseAddresses: IdentitySet<Node>,
    node: Node,
    fieldName: Name,
): PowersetLattice.Element<Pair<Node, Boolean>> {
    val retVal = PowersetLattice.Element<Pair<Node, Boolean>>()
    fieldAddresses.forEach { fa ->
        if (hasDeclarationStateValueEntry(fa)) {
            fetchValueFromDeclarationState(fa).forEach { retVal.add(Pair(it.value, it.shortFS)) }
        } else {
            // Let's overapproximate here: In case we find no known value for the field,
            // we try again with the baseAddresses
            baseAddresses.forEach { ba ->
                if (hasDeclarationStateValueEntry(ba)) {
                    fetchValueFromDeclarationState(ba).forEach {
                        retVal.add(Pair(it.value, it.shortFS))
                    }
                }
            }
            // To indicate that there is another value than the one of the
            // base, we add an UnknownMemoryValue
            val umv =
                nodesCreatingUnknownValues.computeIfAbsent(UnknownValueKey(node, fieldName)) {
                    UnknownMemoryValue(fieldName)
                }
            retVal.add(Pair(umv, false))
        }
    }
    return retVal
}

fun PointsToState.Element.getAddresses(node: Node, startNode: Node): IdentitySet<Node> {
    return when (node) {
        is ValueDeclaration -> {
            /*
             * For value declarations, we created a new MemoryAddress node, so that's the one we use
             * here. Only value declarations carry a memory address.
             */
            node.ensureMemoryAddress { MemoryAddress(node.name, isGlobal(node)) }

            node.memoryAddresses.toIdentitySet()
        }
        is ParameterMemoryValue -> {
            // Here, it depends on our scope. When we are outside the function to which the PMV
            // belongs, we assume it has already been initialized and can simply look up the
            // `memoryAddresses` field
            // However, if we are dealing with a PMV from the function we are currently in, this
            // information has not yet been propagated to the node, so we check out the state
            val ret = node.memoryAddresses.toIdentitySet<Node>()

            if (ret.isNotEmpty()) ret
            else this.declarationsState[node]?.first?.toIdentitySet() ?: identitySetOf()
        }
        is MemoryAddress -> {
            identitySetOf(node)
        }
        is PointerReference -> {
            identitySetOf()
        }
        is PointerDereference -> {
            /*
             * PointerDereferences have as address the value of their input.
             * For example, the address of `*a` is the value of `a`
             */
            val ret = identitySetOf<Node>()
            // When the node.input is not the startNode,
            // we should already now the value, so no need to fetch it from the generalState
            // This way we avoid loops
            val inputVals =
                if (node.input != startNode && node != startNode)
                    this.fetchValueFromGeneralState(node.input).map { it.node }
                else this.getValues(node.input, startNode).map { it.first }
            inputVals.forEach { value ->
                // In case the value is a BinaryOperator (like `*(ptr + 8)`), we treat this as a
                // Subscription for now
                // We assume that the rhs of the BinaryOperator is the pointer, and the rhs is a
                // literal that describes the offset
                if (
                    value is BinaryOperator &&
                        value.operatorCode == "+" &&
                        (value.lhs is Reference || value.lhs is Cast) &&
                        value.rhs is Literal<*>
                ) {
                    val sub = Subscription()
                    sub.arrayExpression = removePossibleCasts(value.lhs)
                    sub.subscriptExpression = value.rhs
                    ret.addAll(getAddresses(sub, startNode))
                } else ret.add(value)
            }
            ret
        }
        is MemberAccess -> {
            /*
             * For MemberAccesss, the fieldAddresses in the MemoryAddress node of the base hold the information we are looking for
             */
            val (base, newName) = resolveMemberAccess(node)
            fetchFieldAddresses(this.getAddresses(base, startNode), newName)
        }
        is Reference -> {
            /*
             * For references, the address is the same as for the declaration, AKA the refersTo
             */
            node.refersTo?.let { refersTo ->
                /* If the refersTo is a Function, its address is the Function itself */
                if (refersTo is Function) {
                    globalDerefs.put(refersTo, PowersetLattice.Element(Pair(refersTo, false)))
                    identitySetOf(refersTo)
                } else if (refersTo is ValueDeclaration) {
                    /* In some cases, the refersTo might not yet have an initialized MemoryAddress, for example if it's a Function. So let's do this here */
                    refersTo.ensureMemoryAddress { MemoryAddress(node.name, isGlobal(node)) }

                    refersTo.memoryAddresses.toIdentitySet()
                } else {
                    /* Only value declarations carry a memory address. */
                    identitySetOf()
                }
            } ?: identitySetOf()
        }
        is Cast -> {
            /*
             * For casts, we take the expression as the cast itself does not have any impact on the address
             */
            this.getAddresses(node.expression, startNode)
        }
        is Subscription -> {
            val localName = getNodeName(node.subscriptExpression)
            if (localName.localName == "0") {
                return this.getValues(node.base, startNode).mapTo(IdentitySet()) { it.first }
            }
            // When startNode is different from the current node, we should already have an entry,
            // so we fetch that from the general state
            // TODO: Should we skip dereferencing if the base is not a pointer (The C(++) compiler
            // does that), or does it make no difference in our abstract model?
            val baseValues =
                if (startNode != node)
                    fetchValueFromGeneralState(node.base).mapTo(IdentitySet()) { it.node }
                else this.getValues(node.base, startNode).mapTo(IdentitySet()) { it.first }
            baseValues.flatMapTo(identitySetOf()) { node ->
                fetchFieldAddresses(
                    identitySetOf(node),
                    Name(localName.localName, getNodeName(node)),
                )
            }
        }
        // TODO: This should work for all HasMemoryAddresses
        //        is HasMemoryAddress -> {
        is BinaryOperator -> {
            node.ensureMemoryAddress { MemoryAddress(node.name, isGlobal(node)) }
            node.memoryAddresses.toIdentitySet()
        }
        else -> identitySetOf(node)
    }
}

/**
 * nestingDepth 0 gets the `node`'s address. 1 fetches the current value, 2 the dereference, 3 the
 * derefdereference, etc... -1 returns the node
 */
fun PointsToState.Element.getNestedValues(
    node: Node,
    nestingDepth: Int,
    fetchFields: Boolean = false,
    onlyFetchExistingEntries: Boolean = false,
    excludeShortFSValues: Boolean = false,
): PowersetLattice.Element<Pair<Node, Boolean>> {
    if (nestingDepth == -1) return PowersetLattice.Element(Pair(node, false))
    if (nestingDepth == 0)
        return this.getAddresses(node, node).mapTo(PowersetLattice.Element()) { Pair(it, false) }
    val skipInitialFetch =
        if (node !is PointerReference && onlyFetchExistingEntries) {
            val hasDirectAddressEntries =
                this.getAddresses(node, node).any { addr ->
                    this.hasDeclarationStateValueEntry(addr, excludeShortFSValues)
                }
            if (hasDirectAddressEntries) {
                false
            } else {
                var hasBaseEntries = false
                collectBasesAndOffsets(node).forEach { (base, _) ->
                    if (hasBaseEntries) return@forEach
                    if (
                        this.getAddresses(base, base).any { addr ->
                            this.hasDeclarationStateValueEntry(addr, excludeShortFSValues)
                        }
                    ) {
                        hasBaseEntries = true
                    }
                }
                !hasBaseEntries
            }
        } else {
            false
        }
    var ret = PowersetLattice.Element<Pair<Node, Boolean>>()
    if (!skipInitialFetch) {
        getValues(node, node).forEach {
            if (!excludeShortFSValues || !it.second) {
                ret.add(it)
            }
        }
    }
    for (i in 1..<nestingDepth) {
        val next = PowersetLattice.Element<Pair<Node, Boolean>>()
        ret.forEach {
            if (
                !onlyFetchExistingEntries ||
                    this.hasDeclarationStateValueEntry(it.first, excludeShortFSValues)
            ) {
                this.fetchValueFromDeclarationState(it.first, fetchFields, excludeShortFSValues)
                    .forEach { fetched -> next.add(Pair(fetched.value, fetched.shortFS)) }
            }
        }
        ret = next
    }
    return ret
}

fun PointsToState.Element.getCachedNestedValues(
    cache: MutableMap<Triple<Node, Int, Boolean>, PowersetLattice.Element<Pair<Node, Boolean>>>,
    node: Node,
    depth: Int,
    fetchFields: Boolean,
): PowersetLattice.Element<Pair<Node, Boolean>> =
    // We cache some results. Cache is coming from the caller, it knows better when to refresh the
    // cache.
    cache.getOrPut(Triple(node, depth, fetchFields)) {
        this.getNestedValues(
            node,
            depth,
            fetchFields,
            onlyFetchExistingEntries = true,
            excludeShortFSValues = true,
        )
    }

/*
Takes a set of basenodes and fetches the field addresses if any
*/
fun PointsToState.Element.fetchFieldAddresses(
    baseAddresses: IdentitySet<Node>,
    nodeName: Name,
): IdentitySet<Node> {
    val fieldAddresses = identitySetOf<Node>()
    // Widen very deep access paths to a stable summary segment.
    val normalizedNodeName = normalizeFieldAccessPath(nodeName)

    baseAddresses.forEach { addr ->
        var foundAnyFieldAddress = false
        declarationsState[addr]?.first?.forEach { candidate ->
            if (candidate.name.localName == normalizedNodeName.localName) {
                fieldAddresses.add(candidate)
                foundAnyFieldAddress = true
            }
        }

        if (!foundAnyFieldAddress) {
            val newEntry =
                syntheticNodeFor(addr, normalizedNodeName, isValue = false) {
                    MemoryAddress(normalizedNodeName, isGlobal(addr))
                }

            // Register the field address under the base address so that dereferencing the base
            // (e.g. an UnknownMemoryValue returned from malloc) can later rediscover the field's
            // value.
            val declarationEntry =
                this.declarationsState.computeIfAbsent(addr) {
                    TripleLattice.Element(
                        PowersetLattice.Element(addr),
                        PowersetLattice.Element(),
                        PowersetLattice.Element(),
                    )
                }
            declarationEntry.first.add(newEntry)
            fieldAddresses.add(newEntry)
        }
    }

    return fieldAddresses
}

/**
 * Updates the declarationState at `destinationAddresses` to the values in `sources`. Additionally,
 * updates the generalstate at `destinations` if there is any. When `overwriteGeneralState` is set
 * to true, old generalState will be eliminated, otherwise it will be kept
 */
suspend fun PointsToState.Element.updateValues(
    lattice: PointsToState,
    doubleState: PointsToState.Element,
    sources: PowersetLattice.Element<Triple<Node?, Boolean, Any?>>,
    destinations: IdentitySet<Node>,
    // Node and short FS yes or no
    destinationAddresses: IdentitySet<Node>,
    lastWrites: MutableSet<NodeWithPropertiesKey>,
    // In some cases, we want to remove the old generalState (for example for assigns), in others,
    // we want to keep it (in handeCall for example)
    overwriteGeneralState: Boolean = true,
): PointsToState.Element = coroutineScope {
    var doubleState = doubleState

    val noDestinationWithBody =
        destinations.none { it is Call && it.invokes.singleOrNull()?.body == null }

    val mappedSources =
        sources.mapNotNullTo(PowersetLattice.Element()) {
            it.first?.let { first ->
                NodeWithPropertiesKey(first, equalLinkedHashSetOf<Any>().apply { add(it.second) })
            }
        }

    /* Update the declarationState for the addresses */
    destinationAddresses.forEach { destAddr ->
        if (!isGlobal(destAddr)) {
            val currentEntries =
                this@updateValues.declarationsState[destAddr]?.first?.toIdentitySet()
                    ?: identitySetOf(destAddr)

            // If we want to update the State with exactly the same elements as are already in the
            // state, we do nothing in order not to confuse the iterateEOG function
            val newSources: PowersetLattice.Element<Pair<Node, Boolean>> =
                sources.mapNotNullTo(PowersetLattice.Element()) { triple ->
                    val existingPair =
                        this@updateValues.declarationsState[destAddr]?.second?.firstOrNull {
                            it.first === triple.first && it.second == triple.second
                        } ?: Pair(triple.first, triple.second)
                    existingPair.first?.let { first -> Pair(first, existingPair.second) }
                }

            // TODO: Do we also need to fetch some properties here?
            // If we already have exactly this value in the state for the prevDFGs, we take that in
            // order not to confuse the iterateEOG function
            val prevDFG: MutableSet<NodeWithPropertiesKey> = ConcurrentHashMap.newKeySet()
            lastWrites.forEachMaybeParallel { lw ->
                val existingEntries =
                    doubleState.declarationsState[destAddr]?.third?.filter { entry -> entry == lw }
                if (existingEntries?.isNotEmpty() == true) prevDFG.addAll(existingEntries)
                else prevDFG.add(lw)
            }

            // Check if we have any full writes. This is the case if a source has as third element
            // null, AKA does not write to a field
            val fullSourcesExist = sources.any { it.third == null }

            // A summary node stands for many memory locations, so a write to it only reaches one
            // of them, and we must keep the previous values (weak update)
            val isSummary = isSummaryNode(destAddr)

            // If we have any full writes, we eliminate the previous state
            if (fullSourcesExist && !isSummary) {
                doubleState.declarationsState.put(
                    destAddr,
                    DeclarationStateEntryElement(
                        PowersetLattice.Element(currentEntries),
                        PowersetLattice.Element(newSources),
                        PowersetLattice.Element(prevDFG),
                    ),
                )
            } else {
                // If the write is to a field, we check if we have any writes to the same field and
                // remove those
                // Note: If it's not to a field, we keep it, it is probably something like
                // Method.add()
                // TODO: this should be fields, but for now we deal with the names
                val writtenFields =
                    if (isSummary) emptySet()
                    else sources.mapNotNullTo(HashSet()) { (it.third as? Field)?.name?.localName }
                doubleState.declarationsState.getForUpdate(destAddr)?.third?.removeIf {
                    it.properties.any { p ->
                        ((p as? PartialDataflowGranularity<*>)?.partialTarget as? Field)
                            ?.name
                            ?.localName in writtenFields
                    }
                }

                doubleState =
                    lattice.pushToDeclarationsState(
                        doubleState,
                        destAddr,
                        DeclarationStateEntryElement(
                            PowersetLattice.Element(currentEntries),
                            PowersetLattice.Element(newSources),
                            PowersetLattice.Element(prevDFG),
                        ),
                    )
            }

            /* Also update the generalState for dst (if we have any destinations) */
            // If the lastWrites are in the sources or destinations, we don't have to set the
            // prevDFG edges
            // Except for Calls w/o invokes body for which we have to do this to create
            // the short FS paths
            val newLastWrites: MutableSet<NodeWithPropertiesKey> = ConcurrentHashMap.newKeySet()
            newLastWrites.addAll(lastWrites)

            newLastWrites.forEachMaybeParallel { lw ->
                if (
                    noDestinationWithBody &&
                        (sources.any { src ->
                            src.first === lw.node && src.second in lw.properties
                        } || lw.node in destinations)
                ) {
                    newLastWrites.remove(lw)
                }
            }

            if (overwriteGeneralState) {
                destinations.forEachMaybeParallel { d ->
                    doubleState.generalState.put(
                        d,
                        GeneralStateEntryElement(
                            PowersetLattice.Element(destinationAddresses),
                            PowersetLattice.Element(mappedSources),
                            PowersetLattice.Element(newLastWrites),
                        ),
                    )
                }
            } else {
                // As in [calculateIncomingCallingContexts], the parallel tasks all modify the one
                // state that [push] returns to them, so nothing is lost here.
                destinations.forEachMaybeParallel { d ->
                    doubleState =
                        lattice.push(
                            doubleState,
                            d,
                            GeneralStateEntryElement(
                                PowersetLattice.Element(destinationAddresses),
                                PowersetLattice.Element(mappedSources),
                                PowersetLattice.Element(newLastWrites),
                            ),
                        )
                }
            }
        } else {
            val mappedSources =
                sources.mapNotNullTo(IdentitySet()) {
                    it.first?.let { first ->
                        NodeWithPropertiesKey(
                            first,
                            equalLinkedHashSetOf<Any>().apply { add(it.second) },
                        )
                    }
                }
            // For globals, we draw a DFG Edge from the source to the destination
            destinations.forEachMaybeParallel { d ->
                val entry =
                    doubleState.generalState.computeIfAbsent(d) {
                        GeneralStateEntryElement(
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                            PowersetLattice.Element(),
                        )
                    }
                entry.third.addAll(mappedSources)
            }
        }
    }

    return@coroutineScope doubleState
}
