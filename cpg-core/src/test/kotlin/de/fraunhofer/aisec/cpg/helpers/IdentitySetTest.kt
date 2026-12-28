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

import kotlin.test.*

class IdentitySetTest {
    @Test
    fun testDoubleAdd() {
        val set = IdentitySet<Int>()
        assertTrue(set.add(1))
        assertFalse(set.add(1))
        assertTrue(set.add(2))

        assertEquals(2, set.size)

        assertTrue(set.addAll(setOf(1, 2, 3)))
        assertFalse(set.addAll(setOf(1, 2)))
    }

    @Test
    fun testContains() {
        val set = IdentitySet<Int>(2)
        set.add(1)
        set.add(2)

        assertTrue(1 in set)
        assertTrue(2 in set)
        assertFalse(3 in set)

        assertTrue(set.contains(1))
        assertTrue(set.contains(2))
        assertFalse(set.contains(3))
    }

    @Test
    fun testEquals() {
        val set = IdentitySet<Int>()
        set.add(1)
        set.add(2)

        assertEquals(set, identitySetOf(1, 2))
        assertNotEquals(set, identitySetOf(1, 2, 3))
        assertFalse(set == identitySetOf("1", "2", 3))
        assertNotEquals(set, identitySetOf(1))

        assertEquals(identitySetOf(1, 2), set)
        assertNotEquals(identitySetOf(1, 2, 3), set)
        assertNotEquals(identitySetOf(1), set)
        assertFalse(set == identitySetOf("1", "2", 3))
        assertFalse(set == listOf(1, 2))
    }

    @Test
    fun testIsEmpty() {
        val set = IdentitySet<Int>()
        assertTrue(set.isEmpty())
        assertFalse(set.isNotEmpty())
        set.add(1)
        assertFalse(set.isEmpty())
        assertTrue(set.isNotEmpty())
    }

    @Test
    fun testRemove() {
        val set = IdentitySet<Int>()
        set.add(1)
        set.add(2)
        set.add(3)
        set.add(4)
        set.add(5)
        set.add(6)

        assertEquals(setOf(1, 2, 3, 4, 5, 6), set)
        set.remove(2)
        assertEquals(setOf(1, 3, 4, 5, 6), set)
        set.remove(2)
        assertEquals(setOf(1, 3, 4, 5, 6), set)

        set.removeAll(setOf(1, 3))
        assertEquals(setOf(4, 5, 6), set)

        set.removeAll(setOf(3, 4))
        assertEquals(setOf(5, 6), set)

        set.clear()
        assertTrue(set.isEmpty())
    }

    @Test
    fun testToSortedList() {
        val set = IdentitySet<Int>()
        set.add(1)
        set.add(2)
        set.add(3)
        set.add(4)
        set.add(5)
        set.add(6)

        assertEquals(listOf(1, 2, 3, 4, 5, 6), set.toSortedList())
    }

    /**
     * The backing map is allocated lazily; these operations must all behave correctly while it is
     * still `null` (i.e. before anything was added).
     */
    @Test
    fun testEmptyBeforeFirstAdd() {
        val set = IdentitySet<Int>()

        assertEquals(0, set.size)
        assertTrue(set.isEmpty())
        assertFalse(set.contains(1))
        assertFalse(set.iterator().hasNext())
        assertTrue(set.containsAll(emptyList()))
        assertFalse(set.containsAll(listOf(1)))
        assertTrue(set.toSortedList().isEmpty())
        assertFalse(set.remove(1))
        assertFalse(set.removeAll(listOf(1, 2)))
        assertEquals(0, set.hashCode())
        assertEquals(IdentitySet<Int>(), set)

        // Adding all of an empty set is a no-op that must not allocate/break anything.
        set.addAllWithoutCheck(IdentitySet())
        assertTrue(set.isEmpty())

        // Clearing an empty (never-allocated) set is safe.
        set.clear()
        assertTrue(set.isEmpty())
    }

    /**
     * Equal sets must have equal hash codes regardless of the order in which their elements were
     * added, because [IdentitySet]s are used as part of hash keys.
     */
    @Test
    fun testHashCodeIsConsistentWithEquals() {
        // More elements than the Integer cache holds, so that the insertion counters are boxed
        // into distinct objects.
        val elements = List(300) { Any() }
        val forward = IdentitySet<Any>().apply { addAll(elements) }
        val backward = IdentitySet<Any>().apply { addAll(elements.reversed()) }
        val copy = IdentitySet<Any>().apply { addAll(forward) }

        assertEquals(forward, backward)
        assertEquals(forward.hashCode(), backward.hashCode())
        assertEquals(forward, copy)
        assertEquals(forward.hashCode(), copy.hashCode())

        val map = HashMap<IdentitySet<Any>, String>()
        map[forward] = "found"
        assertEquals("found", map[backward])
    }

    /**
     * [IdentitySet.toSortedList] has to hand back the elements in the order they were inserted,
     * which the backing [java.util.IdentityHashMap] does not preserve by itself - it iterates in an
     * order derived from identity hash codes, and therefore differs between JVM runs. Callers rely
     * on this: `SubgraphWalker.flattenAST` inserts in pre-order from the root, so the first element
     * is the root and nearer nodes come first.
     */
    @Test
    fun testToSortedListKeepsInsertionOrder() {
        val set = IdentitySet<String>()
        // Deliberately more than a handful, so the result cannot be right by luck, and far enough
        // apart in hash code that the map will not iterate them in insertion order on its own.
        val inserted = (1..100).map { "element-$it" }
        inserted.forEach { set.add(it) }

        assertEquals(inserted, set.toSortedList())
    }

    /**
     * Removing elements punches gaps into the insertion indices, which is the one case the
     * direct-placement fast path cannot handle. The remaining elements must still come back in
     * insertion order.
     */
    @Test
    fun testToSortedListKeepsInsertionOrderWithGaps() {
        val set = IdentitySet<String>()
        val inserted = (1..20).map { "element-$it" }
        inserted.forEach { set.add(it) }

        val removed = inserted.filterIndexed { index, _ -> index % 3 == 0 }
        removed.forEach { set.remove(it) }

        assertEquals(inserted - removed.toSet(), set.toSortedList())

        // Adding again after a removal continues the order at the end.
        set.add("element-last")
        assertEquals((inserted - removed.toSet()) + "element-last", set.toSortedList())
    }

    @Test
    fun testToSortedListOfEmptySet() {
        assertEquals(emptyList(), IdentitySet<String>().toSortedList())
    }

    /**
     * [IdentitySet.iterator] must return elements in insertion order, not in [IdentityHashMap]'s
     * hash-table order (which is non-deterministic across JVM runs). This is a deterministic test:
     * it asserts exact iteration order, so it fails reliably without the insertion-order iterator.
     */
    @Test
    fun testIteratorReturnsInsertionOrder() {
        val set = IdentitySet<String>()
        // Insert in an order deliberately different from any natural sort, with enough elements
        // that the IdentityHashMap's internal hash-table order cannot accidentally match.
        val inserted = listOf("c", "a", "g", "b", "f", "d", "e", "h", "j", "i")
        inserted.forEach { set.add(it) }

        val iterated = mutableListOf<String>()
        val iter = set.iterator()
        while (iter.hasNext()) iterated.add(iter.next())

        assertEquals(inserted, iterated)
    }

    /**
     * [MutableIterator.remove] via [IdentitySet.iterator] must remove the last-returned element
     * from the live set.
     */
    @Test
    fun testIteratorRemove() {
        val set = IdentitySet<String>()
        listOf("a", "b", "c").forEach { set.add(it) }

        val iter = set.iterator()
        iter.next() // "a"
        iter.remove()

        assertFalse(set.contains("a"))
        assertTrue(set.contains("b"))
        assertTrue(set.contains("c"))
        assertEquals(2, set.size)
    }
}
