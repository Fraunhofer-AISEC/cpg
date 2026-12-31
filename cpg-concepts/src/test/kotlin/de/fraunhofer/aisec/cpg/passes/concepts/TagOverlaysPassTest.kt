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
package de.fraunhofer.aisec.cpg.passes.concepts

import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.TestLanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.singleTranslationUnit
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Cipher
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Encrypt
import de.fraunhofer.aisec.cpg.graph.concepts.crypto.encryption.Secret
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.edges.flows.EvaluationOrder
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.helpers.functional.PowersetLattice
import de.fraunhofer.aisec.cpg.passes.EvaluationOrderGraphPass
import de.fraunhofer.aisec.cpg.passes.PointsToPass
import de.fraunhofer.aisec.cpg.passes.configuration.DependsOn
import de.fraunhofer.aisec.cpg.passes.markDirty
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import de.fraunhofer.aisec.cpg.sarif.Region
import java.net.URI
import java.util.Objects
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class TagOverlaysPassTest {

    class CryptoArgument(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean {
            return other is CryptoArgument && super.equals(other)
        }

        override fun hashCode() = Objects.hash(super.hashCode())
    }

    class SecretKey(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean {
            return other is SecretKey && super.equals(other)
        }

        override fun hashCode() = Objects.hash(super.hashCode())
    }

    class Resource(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean {
            return other is Resource && super.equals(other)
        }

        override fun hashCode() = super.hashCode()
    }

    class Use(concept: Concept) : Operation(concept) {
        override fun equals(other: Any?): Boolean {
            return other is Use && super.equals(other)
        }

        override fun hashCode() = super.hashCode()
    }

    class Release(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean {
            return other is Release && super.equals(other)
        }

        override fun hashCode() = Objects.hash(super.hashCode())
    }

    /**
     * Tags `release()` in `early` only if `acquire()` in `later`, a function processed after
     * `early`, already has its [Resource]. Returns the result and how often the pass visited
     * `acquire()`, i.e., how often it was executed.
     */
    private fun tagAcrossFunctions(iterateToFixpoint: Boolean): Pair<TranslationResult, Int> {
        val acquireVisits = AtomicInteger()
        val tagging = tag {
            each<Call>("acquire").with {
                acquireVisits.incrementAndGet()
                Resource()
            }
            each<Call>("release").with {
                val resources =
                    node.translationUnit.allChildrenWithOverlays<Resource>() +
                        state.values.flatten().filterIsInstance<Resource>()
                if (resources.isNotEmpty()) Release() else null
            }
        }
        val result =
            buildFunctions(listOf("early" to "release", "later" to "acquire")) {
                registerPass<TagOverlaysPass>()
                configurePass<TagOverlaysPass>(
                    TagOverlaysPass.Configuration(tagging, iterateToFixpoint)
                )
            }
        return Pair(result, acquireVisits.get())
    }

    /**
     * Builds a translation unit with one function per entry of [functions] (name to the callee it
     * calls) and runs the passes that [configure] registers.
     */
    private fun buildFunctions(
        functions: List<Pair<String, String>>,
        configure: TranslationConfiguration.Builder.() -> Unit,
    ): TranslationResult {
        val config = TranslationConfiguration.builder().apply(configure).build()
        return with(TestLanguageFrontend(ctx = TranslationContext(config = config))) {
            build {
                singleTranslationUnit { tu ->
                    for ((name, callee) in functions) {
                        newFunction(name, holder = tu, enterScope = true) { function ->
                            function.body =
                                newBlock(enterScope = true) { block ->
                                    block.statements += newCall(newReference(callee))
                                }
                        }
                    }
                }
            }
        }
    }

    /**
     * Attaches a [Resource] to `acquire()` without [NodeToOverlayState.addOverlays], so that every
     * execution attaches a new, equal one.
     */
    @DependsOn(EvaluationOrderGraphPass::class)
    class BypassingInterningPass(ctx: TranslationContext) : EOGConceptPass(ctx) {
        override val iterateToFixpoint: Boolean
            get() = true

        override fun handleCall(
            lattice: NodeToOverlayState,
            state: NodeToOverlayStateElement,
            node: Call,
        ): Collection<OverlayNode> {
            if (node.name.localName == "acquire") {
                executions.incrementAndGet()
                runBlocking {
                    lattice.lub(
                        state,
                        NodeToOverlayStateElement(node to PowersetLattice.Element(Resource())),
                        true,
                    )
                }
            }
            return emptySet()
        }

        companion object {
            val executions = AtomicInteger()
        }
    }

    @Test
    fun testTag() {
        val result =
            with(
                TestLanguageFrontend(
                    ctx =
                        TranslationContext(
                            config =
                                TranslationConfiguration.builder()
                                    .registerPass<TagOverlaysPass>()
                                    .registerPass<PointsToPass>()
                                    .configurePass<TagOverlaysPass>(
                                        TagOverlaysPass.Configuration(
                                            tag =
                                                tag {
                                                    each<Record>("Encryption").with { Cipher() }
                                                    each<Variable>("key").with { Secret() }
                                                    each<Call>("encrypt").withMultiple {
                                                        propagate { node.arguments[0] }
                                                            .with { SecretKey() }

                                                        propagate { node.arguments[0] }
                                                            .with { CryptoArgument() }

                                                        // "By accident", we assign the same overlay
                                                        // twice. This should be filtered out.
                                                        propagate { node.arguments[0] }
                                                            .with { CryptoArgument() }

                                                        val secrets =
                                                            node.getOverlaysByPrevDFG<Secret>(state)
                                                        val encryptOps =
                                                            secrets.flatMap { secret ->
                                                                val ciphers =
                                                                    node.translationUnit
                                                                        .allChildrenWithOverlays<
                                                                            Cipher
                                                                        >() +
                                                                        state.values
                                                                            .flatMap { it }
                                                                            .filterIsInstance<
                                                                                Cipher
                                                                            >()
                                                                ciphers.map { cipher ->
                                                                    Encrypt(
                                                                        concept = cipher,
                                                                        key = secret,
                                                                    )
                                                                }
                                                            }
                                                        encryptOps
                                                    }
                                                }
                                        )
                                    )
                                    .build()
                        )
                )
            ) {
                build {
                    singleTranslationUnit { tu ->
                        newRecord("Encryption", "class", holder = tu, enterScope = true)

                        newFunction("main", holder = tu, enterScope = true) { main ->
                            main.body =
                                newBlock(enterScope = true) { block ->
                                    block.statements += newDeclarationStatement { declStmt ->
                                        newVariable(
                                            "key",
                                            objectType("string"),
                                            holder = declStmt,
                                        ) {
                                            it.initializer = newLiteral("secret")
                                        }
                                    }

                                    block.statements +=
                                        newCall(newReference("encrypt")) {
                                            it.arguments += newReference("key")
                                        }
                                }
                        }
                    }
                }
            }

        val encryption = result.records["Encryption"]
        assertNotNull(encryption)

        val cipher = encryption.conceptNodes.singleOrNull()
        assertIs<Cipher>(cipher)

        val key = result.variables["key"]
        assertNotNull(key)

        val secret = key.conceptNodes.singleOrNull()
        assertIs<Secret>(secret)

        val encryptCall = result.calls["encrypt"]
        assertNotNull(encryptCall)

        val encrypt = encryptCall.operationNodes.singleOrNull()
        assertIs<Encrypt>(encrypt)
        assertSame(cipher, encrypt.concept)

        val arg0 = encryptCall.arguments[0]
        assertIs<Reference>(arg0)
        val arg0OverlaySecretKey = arg0.overlays.filterIsInstance<SecretKey>().singleOrNull()
        assertNotNull(arg0OverlaySecretKey)
        val arg0OverlayCryptoArgument =
            arg0.overlays.filterIsInstance<CryptoArgument>().singleOrNull()
        assertNotNull(arg0OverlayCryptoArgument)
    }

    @Test
    fun testInternedOverlaysAreShared() {
        val lattice = NodeToOverlayState(PowersetLattice())
        val call = Call()
        val first = Resource()
        assertSame(first, lattice.intern(call, first))

        // An equal overlay for the same node is represented by the first one, e.g. when the node
        // is evaluated again
        assertSame(first, lattice.intern(call, Resource()))

        // An equal overlay for another node is not
        val other = Call()
        val forOther = Resource()
        assertSame(forOther, lattice.intern(other, forOther))

        // An equal overlay that is attached already (e.g. by an earlier execution of the pass)
        // represents it, too
        val attached = Resource()
        attached.underlyingNode = other
        assertSame(attached, lattice.intern(other, Resource()))
    }

    @Test
    fun testAddOverlays() {
        val lattice = NodeToOverlayState(PowersetLattice())
        val call = Call()
        val first = Resource()
        val state = lattice.bottom
        assertEquals(
            listOf<OverlayNode>(first),
            lattice.addOverlays(state, call, listOf(first, Resource())),
        )
        assertSame(first, state[call]?.single())

        // Nothing is added again
        assertEquals(emptyList(), lattice.addOverlays(state, call, listOf(Resource())))

        // The state of another EOG path gets the same instance
        val otherState = lattice.bottom
        assertEquals(
            listOf<OverlayNode>(first),
            lattice.addOverlays(otherState, call, listOf(Resource())),
        )
        assertSame(first, otherState[call]?.single())
    }

    @Test
    fun testOperationsOfConceptsWithDifferentLocationsAreKept() {
        val lattice = NodeToOverlayState(PowersetLattice())
        val first =
            Call().apply { location = PhysicalLocation(URI("./some/path"), Region(1, 1, 1, 5)) }
        val second =
            Call().apply { location = PhysicalLocation(URI("./some/path"), Region(2, 1, 2, 5)) }
        val call = Call()

        // Unattached concepts that copied the location of different nodes, as newConcept does
        val firstResource = Resource().codeAndLocationFrom(first)
        val secondResource = Resource().codeAndLocationFrom(second)
        val added =
            lattice.addOverlays(
                lattice.bottom,
                call,
                listOf(Use(firstResource), Use(secondResource)),
            )
        assertEquals(2, added.size)
        assertSame(firstResource, (added[0] as? Use)?.concept)
        assertSame(secondResource, (added[1] as? Use)?.concept)
    }

    @Test
    fun testAttachedOverlaysAreSkipped() {
        val pass = TagOverlaysPass(TranslationContext(TranslationConfiguration.builder().build()))
        val call = Call()

        val first = Resource()
        assertEquals(listOf<Node>(first), pass.attachOverlays(call, listOf(first)))

        // E.g. interned to the attached instance in a later execution of the pass
        assertEquals(emptyList(), pass.attachOverlays(call, listOf(first)))
        assertEquals(listOf<Node>(first), call.overlays.toList())

        // An equal overlay that bypassed the interning is attached anyway (with a warning), so
        // that nothing refers to an unattached overlay
        val second = Resource()
        assertEquals(listOf<Node>(second), pass.attachOverlays(call, listOf(second)))
        assertEquals(listOf<Node>(first, second), call.overlays.toList())
    }

    @Test
    fun testOperationsAreAttachedOnce() {
        val pass = TagOverlaysPass(TranslationContext(TranslationConfiguration.builder().build()))
        val call = Call()
        val next = Reference()
        call.nextEOGEdges += EvaluationOrder(call, next)
        val resource = Resource()

        val use = Use(resource)
        assertEquals(listOf<Node>(use), pass.attachOverlays(call, listOf(use)))
        assertEquals(emptyList(), pass.attachOverlays(call, listOf(use)))

        // The operation is inserted into the EOG and added to its concept only once
        assertEquals(listOf<Node>(use), call.nextEOG.toList())
        assertEquals(listOf<Node>(next), use.nextEOG.toList())
        assertSame(use, resource.ops.single())
    }

    @Test
    fun testOverlaysOfLaterFunctionsNeedFixpoint() {
        val (result, executions) = tagAcrossFunctions(iterateToFixpoint = false)

        assertEquals(1, executions)
        assertNotNull(result.calls["acquire"]?.conceptNodes?.singleOrNull() as? Resource)
        assertTrue(result.calls["release"]?.conceptNodes.isNullOrEmpty())
    }

    @Test
    fun testIterateToFixpoint() {
        val (result, executions) = tagAcrossFunctions(iterateToFixpoint = true)

        // The first execution tags acquire, the second one release, the third one nothing new
        assertEquals(3, executions)
        assertNotNull(result.calls["acquire"]?.conceptNodes?.singleOrNull() as? Resource)
        assertNotNull(result.calls["release"]?.conceptNodes?.singleOrNull() as? Release)
        assertTrue(result.dirtyNodes.values.none { TagOverlaysPass::class in it })
    }

    @Test
    fun testIterateToFixpointKeepsMarksSetDuringAnExecution() {
        val acquireVisits = AtomicInteger()
        val tagging = tag {
            each<Call>("acquire").with {
                // The second execution attaches nothing new, but asks for another one. The
                // acquire call itself is dirty already, since the first execution tagged it.
                if (acquireVisits.incrementAndGet() == 2) {
                    node.translationUnit?.markDirty<TagOverlaysPass>()
                }
                Resource()
            }
        }
        val result =
            buildFunctions(listOf("main" to "acquire")) {
                registerPass<TagOverlaysPass>()
                configurePass<TagOverlaysPass>(
                    TagOverlaysPass.Configuration(tagging, iterateToFixpoint = true)
                )
            }

        assertEquals(3, acquireVisits.get())
        assertNotNull(result.calls["acquire"]?.conceptNodes?.singleOrNull() as? Resource)
        assertTrue(result.dirtyNodes.values.none { TagOverlaysPass::class in it })
    }

    @Test
    fun testIterateToFixpointStopsAtReattachedEqualOverlays() {
        BypassingInterningPass.executions.set(0)
        val result =
            buildFunctions(listOf("main" to "acquire")) { registerPass<BypassingInterningPass>() }

        // The second execution attaches an equal resource again, which is not new
        assertEquals(2, BypassingInterningPass.executions.get())
        assertEquals(2, result.calls["acquire"]?.overlays?.filterIsInstance<Resource>()?.size)
        assertTrue(result.dirtyNodes.values.none { BypassingInterningPass::class in it })
    }
}
