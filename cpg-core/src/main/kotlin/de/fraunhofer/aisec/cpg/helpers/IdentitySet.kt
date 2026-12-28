/*
 * Copyright (c) 2022, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.helpers

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.passes.PointsToPass
import java.lang.UnsupportedOperationException
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Predicate

/**
 * This class implements the [MutableSet] interface with an underlying map and reference-equality
 * instead of object-equality. That means, objects are only considered equal, if they are the *same*
 * object. This logic is primarily implemented by the underlying [IdentityHashMap].
 *
 * The use case of this [MutableSet] is quite simple: In order to avoid loops while traversing in
 * the CPG AST we often need to store [Node] objects in a work-list (usually a set), in order to
 * filter out nodes that were already visited or processed (for example, see
 * [SubgraphWalker.flattenAST]. However, using a normal set triggers object-equality functions, such
 * as [Node.hashCode] or even worse [Node.equals], if the hashcode is the same. This can potentially
 * be very resource-intensive if nodes are very similar but not the *same*, in a work-list however
 * we only want just to avoid to place the exact node twice.
 *
 * The default [expectedMaxSize] is deliberately small: the vast majority of these sets hold a
 * handful of elements at most, and the backing table is by far the largest part of a small set.
 * Sets that grow beyond it pay an amortized O(n) rehash, which is cheap compared to reserving space
 * for 16 elements in every single one of them. Pass a bigger value if you know the set will be
 * large.
 */
open class IdentitySet<T>(private val expectedMaxSize: Int = 4) : MutableSet<T> {
    /**
     * The backing hashmap for our set. The [IdentityHashMap] offers reference-equality for keys and
     * values. In this case we use it to determine, if a node is already in our set or not. The
     * value of the map is not used and is always true. A [Boolean] is used because it seems to be
     * the smallest data type possible.
     *
     * It is allocated lazily on the first insertion: a great many [IdentitySet]s (e.g. every node's
     * `typeObservers`) stay empty for their whole lifetime, and an [IdentityHashMap] eagerly
     * allocates its backing table in its constructor. Keeping this `null` until something is added
     * avoids that allocation for the empty case.
     *
     * Note that we pass [expectedMaxSize] on unchanged: [IdentityHashMap] already reserves room for
     * its load factor internally (it sizes its table for `3 * expectedMaxSize / 2` *interleaved*
     * key/value slots), so inflating the size here again quadruples the table array. For a set that
     * holds a single element, that is the difference between 165 and 622 bytes, and there are
     * millions of these sets in a large graph.
     */
    private var map: IdentityHashMap<T, Int>? = null

    /**
     * Hands out the insertion index stored as each entry's value, which is what [toSortedList]
     * reconstructs the insertion order from.
     *
     * A plain [Int] rather than an [java.util.concurrent.atomic.AtomicInteger]: the backing
     * [IdentityHashMap] is not thread-safe either, so making just the counter atomic never bought
     * this class anything, while costing an extra object in every single one of the millions of
     * [IdentitySet]s a large graph holds. Use [ConcurrentIdentitySet] where concurrent access is
     * actually needed.
     */
    private var counter = 0

    /** Returns the backing map, allocating it on first use. */
    private fun ensureMap(): IdentityHashMap<T, Int> {
        return map ?: IdentityHashMap<T, Int>(expectedMaxSize).also { map = it }
    }

    override operator fun contains(element: T): Boolean {
        // We are using the backing reference-equality based map to check, if the element is already
        // in the set.
        return map?.containsKey(element) == true
    }

    override fun equals(other: Any?): Boolean {
        if (other === this) return true
        if (other !is Set<*>) return false
        return this.size == other.size && this.containsAll(other)
    }

    override fun add(element: T): Boolean {
        // Since we are a Set, we only want to add elements that are not already there
        if (!contains(element)) {
            ensureMap()[element] = ++counter
            return true
        }

        return false
    }

    /**
     * Adds all [elements] to this [IdentitySet] without checking if they are already present. This
     * should only be used if this set is empty!
     */
    open fun addAllWithoutCheck(elements: IdentitySet<T>) {
        if (elements.isEmpty()) {
            return
        }
        // We rely on the input set and add everything without checking if an element is already
        // present.
        val backing = ensureMap()
        for (element in elements) {
            backing[element] = ++counter
        }
    }

    override fun containsAll(elements: Collection<T>): Boolean {
        val backing = map ?: return elements.isEmpty()
        return elements.all { backing.containsKey(it) }
    }

    override fun isEmpty(): Boolean {
        return map?.isEmpty() != false
    }

    override fun iterator(): MutableIterator<T> {
        // Iterate in insertion order (tracked by `counter`), not in IdentityHashMap's hash-table
        // order, which is non-deterministic across JVM runs (it depends on
        // System.identityHashCode, which varies with ASLR). This is essential for typeObservers,
        // where iteration order determines the order in which type propagation cascades fire —
        // and thus which inference nodes get created.
        //
        // The iterator walks a snapshot of the set (via [toSortedList]); concurrent modifications
        // are not detected (no CME). [remove] delegates to [IdentitySet.remove] so it mutates the
        // live set, but the snapshot is not updated.
        val sorted = toSortedList()
        return object : MutableIterator<T> {
            private val inner = sorted.iterator()
            private var last: T? = null

            override fun hasNext() = inner.hasNext()

            override fun next(): T {
                last = inner.next()
                return last!!
            }

            override fun remove() {
                val l = last ?: throw IllegalStateException()
                this@IdentitySet.remove(l)
            }
        }
    }

    /**
     * Returns the contents of this [IdentitySet] as a sorted [List] according to order the nodes
     * were inserted to. This is particularly useful, if you need to look up values in the list
     * according to their "closeness" to the root AST node.
     */
    open fun toSortedList(): List<T> {
        val map = this.map ?: return listOf()
        val size = map.size
        if (size == 0) {
            return listOf()
        }

        // The indices handed out by `counter` are consecutive unless something was removed from
        // this set again, so in the overwhelmingly common case each element's position in the
        // result is simply its index relative to the smallest one. Then we can place every element
        // directly instead of sorting, which turns this from O(n log n) into O(n) and builds the
        // one array we have to return anyway rather than a list of entries, a sorted copy of it
        // and a list of keys mapped out of that.
        //
        // This is worth the two passes: a large graph runs this hundreds of thousands of times,
        // and while most of those sets are tiny (where what is saved is the intermediate lists),
        // a few are enormous - a `SubgraphWalker.flattenAST` over a whole component reaches a
        // million nodes - and that is where the sort itself hurts.
        var min = Int.MAX_VALUE
        var max = Int.MIN_VALUE
        for (index in map.values) {
            if (index < min) {
                min = index
            }
            if (index > max) {
                max = index
            }
        }

        if (max - min + 1 != size) {
            // There are gaps, i.e. elements were removed: fall back to sorting.
            return map.entries.sortedBy { it.value }.map { it.key }
        }

        val ordered = arrayOfNulls<Any?>(size)
        for ((element, index) in map) {
            ordered[index - min] = element
        }

        @Suppress("UNCHECKED_CAST")
        return (ordered as Array<T>).asList()
    }

    override fun addAll(elements: Collection<T>): Boolean {
        // We need to keep track, whether we modified the set
        var modified = false

        elements.forEach {
            if (add(it)) {
                modified = true
            }
        }

        return modified
    }

    override fun clear() {
        map?.clear()
    }

    override fun remove(element: T): Boolean {
        return map?.remove(element) != null
    }

    override fun removeAll(elements: Collection<T>): Boolean {
        // We need to keep track, whether we modified the set
        var modified = false

        elements.forEach {
            if (remove(it)) {
                modified = true
            }
        }

        return modified
    }

    override fun retainAll(elements: Collection<T>): Boolean {
        throw UnsupportedOperationException()
    }

    /**
     * The sum of the identity hashes of the elements, which is consistent with [equals] because it
     * ignores the insertion order.
     *
     * It must not use the [hashCode] of [map]: an [IdentityHashMap] also hashes its values by
     * identity, and ours are boxed insertion counters, so equal sets would get different hash
     * codes.
     */
    override fun hashCode(): Int {
        var h = 0
        map?.keys?.forEach { h += System.identityHashCode(it) }
        return h
    }

    override val size: Int
        get() = map?.size ?: 0
}

/**
 * Shared implementation behind [ConcurrentIdentitySet] and
 * [de.fraunhofer.aisec.cpg.helpers.functional.PowersetLattice.Element]: a [MutableSet] backed by a
 * single [ConcurrentHashMap], keyed by [keyFor] of the element. [K] is fixed per leaf class (see
 * the two implementations), rather than a common [Any], since no caller ever needs to see both
 * leaves through this shared base - everyone works with one of the two concrete classes directly.
 *
 * This is purely a code-sharing device between those two leaves, not a public extension point (it
 * has to be `public`, not `internal`, only because Kotlin requires a class's supertypes to be at
 * least as visible as the class itself): a third implementation should not be built by subclassing
 * this, it should get its own [K] here instead.
 *
 * Keeping everything in one map is what makes this class cheap enough to allocate millions of times
 * during a points-to analysis: a set holding a single element costs the set itself, the map, its
 * table and one key wrapper, and nothing else.
 */
abstract class AbstractConcurrentSet<T, K : Any>(expectedMaxSize: Int) : MutableSet<T> {
    /**
     * The backing map: the key is [keyFor] of the element, the value is the element itself (boxed
     * into [NullElement] if it is `null`, since a [ConcurrentHashMap] cannot hold `null` values).
     *
     * Note that we must not inflate [expectedMaxSize] here: a [ConcurrentHashMap] already reserves
     * room for its load factor internally, so multiplying the size again doubles the table array of
     * every single set. There are millions of these sets in a points-to analysis, so this matters.
     */
    protected val map: ConcurrentHashMap<K, Any> = ConcurrentHashMap(expectedMaxSize)

    /**
     * Returns the key under which [element] is stored. Two elements are the same element for this
     * set if and only if their keys are equal, so this method defines the set's notion of equality.
     */
    protected abstract fun keyFor(element: T): K

    /**
     * Called by every *checked* mutating method of this class, before it does so. Subclasses can
     * use it to enforce invariants; the default implementation does nothing.
     *
     * The fast-path `addAllWithoutCheck(same-type set)` overloads leaf classes provide (see
     * [ConcurrentIdentitySet.addAllWithoutCheck] and
     * [de.fraunhofer.aisec.cpg.helpers.functional.PowersetLattice.Element.addAllWithoutCheck]) do
     * *not* call this: they exist specifically to copy another instance's backing map directly,
     * which is only ever used to populate a set that was just constructed and cannot be shared yet.
     * If that assumption ever stops holding - e.g. someone starts calling them on a set that is
     * already visible to another owner - this barrier will not catch it.
     */
    protected open fun onMutate() {}

    override operator fun contains(element: T): Boolean {
        // We are using the backing map to check, if the element is already in the set.
        return map.containsKey(keyFor(element))
    }

    override fun equals(other: Any?): Boolean {
        if (other === this) return true
        if (other !is Set<*>) return false
        return this.size == other.size && this.containsAll(other)
    }

    override fun add(element: T): Boolean {
        onMutate()
        // Since we are a Set, we only want to add elements that are not already there
        return map.putIfAbsent(keyFor(element), box(element)) == null
    }

    /**
     * Adds all [elements] to this set without checking if they are already present. This should
     * only be used if this set is empty!
     *
     * Note that we still have to compute [keyFor] for every element: the keys of another set were
     * computed by *its* [keyFor] and are not necessarily the keys this set would use. Leaf classes
     * provide a faster overload for the case where that other set is known to use the exact same
     * [keyFor].
     */
    open fun addAllWithoutCheck(elements: Iterable<T>) {
        onMutate()
        for (element in elements) {
            map.put(keyFor(element), box(element))
        }
    }

    override fun containsAll(elements: Collection<T>): Boolean {
        return elements.all { map.containsKey(keyFor(it)) }
    }

    override fun isEmpty(): Boolean {
        return map.isEmpty()
    }

    override fun iterator(): MutableIterator<T> {
        val iterator = map.values.iterator()
        return object : MutableIterator<T> {
            override fun hasNext(): Boolean = iterator.hasNext()

            override fun next(): T = unbox(iterator.next())

            override fun remove() {
                onMutate()
                iterator.remove()
            }
        }
    }

    override fun addAll(elements: Collection<T>): Boolean {
        // We need to keep track, whether we modified the set
        var modified = false

        elements.forEach {
            if (add(it)) {
                modified = true
            }
        }

        return modified
    }

    override fun clear() {
        onMutate()
        map.clear()
    }

    override fun remove(element: T): Boolean {
        onMutate()
        return map.remove(keyFor(element)) != null
    }

    override fun removeIf(filter: Predicate<in T>): Boolean {
        onMutate()
        var removed = false
        val iterator = map.values.iterator()
        while (iterator.hasNext()) {
            if (filter.test(unbox(iterator.next()))) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    override fun removeAll(elements: Collection<T>): Boolean {
        // We need to keep track, whether we modified the set
        var modified = false

        elements.forEach {
            if (remove(it)) {
                modified = true
            }
        }

        return modified
    }

    override fun retainAll(elements: Collection<T>): Boolean {
        throw UnsupportedOperationException()
    }

    /**
     * Note that we only hash the *keys*: the elements themselves may have an expensive (and, for
     * [Node]s, deeply structural) [hashCode], and summing the keys is enough to stay consistent
     * with [equals], which also only looks at the keys.
     */
    override fun hashCode(): Int {
        return map.keys.sumOf { it.hashCode() }
    }

    override val size: Int
        get() = map.size

    private fun box(element: T): Any = element ?: NullElement

    @Suppress("UNCHECKED_CAST")
    private fun unbox(value: Any): T = if (value === NullElement) null as T else value as T
}

/**
 * The concurrent sibling of [IdentitySet]: a [MutableSet] which compares its elements by reference
 * instead of by [Object.equals] and which is safe to use from multiple threads.
 *
 * Every element is keyed by [PointsToPass.IdKey], a reference-equality wrapper, so - as in
 * [IdentitySet] - only the very same object counts as already contained. Unlike before, there is no
 * override point for a different key type any more: the one case that needed one,
 * [de.fraunhofer.aisec.cpg.helpers.functional.PowersetLattice.Element], is its own class nowadays,
 * sharing an implementation with this one via [AbstractConcurrentSet] instead of subclassing it, so
 * that every [ConcurrentIdentitySet] is guaranteed to compute keys the same way.
 */
open class ConcurrentIdentitySet<T>(expectedMaxSize: Int = 16) :
    AbstractConcurrentSet<T, PointsToPass.IdKey<T>>(expectedMaxSize) {

    final override fun keyFor(element: T): PointsToPass.IdKey<T> = PointsToPass.IdKey(element)

    /**
     * Fast path for [addAllWithoutCheck]: since every [ConcurrentIdentitySet] computes its keys the
     * same way, we can copy [elements]' backing map directly instead of recomputing a key for every
     * element.
     */
    fun addAllWithoutCheck(elements: ConcurrentIdentitySet<T>) {
        map.putAll(elements.map)
    }
}

/** Marker for a `null` element, which a [ConcurrentHashMap] cannot store as a value. */
private object NullElement

/** A shared, allocation-free empty [MutableIterator], used for empty [IdentitySet]s. */
private object EmptyMutableIterator : MutableIterator<Any?> {
    override fun hasNext() = false

    override fun next(): Any? = throw NoSuchElementException()

    override fun remove() = throw IllegalStateException()
}

fun <T> identitySetOf(vararg elements: T): IdentitySet<T> {
    val set = IdentitySet<T>(elements.size)
    for (element in elements) set.add(element)

    return set
}

fun <T> concurrentIdentitySetOf(vararg elements: T): ConcurrentIdentitySet<T> {
    val set = ConcurrentIdentitySet<T>(elements.size)
    for (element in elements) set.add(element)

    return set
}

infix fun <T> IdentitySet<T>.union(other: Iterable<T>): IdentitySet<T> {
    val set = IdentitySet<T>(this.size * 2)
    set += this
    set += other
    return set
}

fun <T> Collection<T>.toIdentitySet(): IdentitySet<T> {
    val set = IdentitySet<T>(this.size)
    set += this
    return set
}

fun <T> Collection<T>.toConcurrentIdentitySet(): ConcurrentIdentitySet<T> {
    val set = ConcurrentIdentitySet<T>(this.size)
    set += this
    return set
}
