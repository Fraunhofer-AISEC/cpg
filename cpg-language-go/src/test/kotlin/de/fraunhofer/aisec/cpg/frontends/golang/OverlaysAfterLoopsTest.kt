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
package de.fraunhofer.aisec.cpg.frontends.golang

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.passes.concepts.TagOverlaysPass
import de.fraunhofer.aisec.cpg.passes.concepts.each
import de.fraunhofer.aisec.cpg.passes.concepts.getOverlaysByPrevDFG
import de.fraunhofer.aisec.cpg.passes.concepts.tag
import de.fraunhofer.aisec.cpg.passes.concepts.with
import de.fraunhofer.aisec.cpg.passes.concepts.withMultiple
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OverlaysAfterLoopsTest {
    class Tagged(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean = other is Tagged && super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    class Resource(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean = other is Resource && super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    class Release(concept: Resource) : Operation(concept) {
        override fun equals(other: Any?): Boolean = other is Release && super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    private val topLevel = Path.of("src", "test", "resources", "golang")

    @Test
    fun testCallsAfterLoopsGetOneOverlay() {
        val result =
            analyze(listOf(topLevel.resolve("overlays_after_loops.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
                it.registerPass<TagOverlaysPass>()
                it.configurePass<TagOverlaysPass>(
                    TagOverlaysPass.Configuration(
                        tag = tag { each<Call>("log.Printf").with { Tagged() } }
                    )
                )
            }

        // The EOG iteration evaluates the call after a loop again once the overlays of the loop
        // body reach it, each time creating an equal overlay
        for (name in listOf("rangeLoop", "indexLoop")) {
            val function = result.functions[name]
            assertNotNull(function, name)
            for (call in function.calls("log.Printf")) {
                assertEquals(
                    1,
                    call.overlays.filterIsInstance<Tagged>().size,
                    "$name: ${call.code}",
                )
            }
        }
    }

    @Test
    fun testOperationsAfterLoopsReferToTheAttachedConcept() {
        // The acquire after the loop is evaluated again once the overlay of the log.Printf in the
        // loop reaches it, each time creating an equal resource. Whether the release attached in
        // the end refers to the attached resource depends on the iteration order, which varies
        // between analyses, so we check every release that is built and not only the attached one.
        val releasedResources = mutableListOf<Resource>()
        val result =
            analyze(listOf(topLevel.resolve("overlays_after_loops.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
                it.registerPass<TagOverlaysPass>()
                it.configurePass<TagOverlaysPass>(
                    TagOverlaysPass.Configuration(
                        tag =
                            tag {
                                each<Call>("log.Printf").with { Tagged() }
                                each<Call>("acquire").with { Resource() }
                                each<Call>("release").withMultiple {
                                    node.arguments
                                        .first()
                                        .getOverlaysByPrevDFG<Resource>(state)
                                        .map {
                                            releasedResources += it
                                            Release(it)
                                        }
                                }
                            }
                    )
                )
            }

        val function = result.functions["useAfterLoop"]
        assertNotNull(function)
        val resource = function.calls["acquire"]?.overlays?.filterIsInstance<Resource>()?.single()
        assertTrue(releasedResources.isNotEmpty())
        assertTrue(
            releasedResources.all { it === resource },
            "A release was built for a resource that is not attached",
        )
        assertReleaseRefersToTheAttachedResource(function)
    }

    @Test
    fun testLaterExecutionsReferToTheAttachedConcepts() {
        val result =
            analyze(
                listOf(topLevel.resolve("overlays_across_executions.go").toFile()),
                topLevel,
                true,
            ) {
                it.registerLanguage<GoLanguage>()
                it.registerPass<TagOverlaysPass>()
                it.configurePass<TagOverlaysPass>(
                    TagOverlaysPass.Configuration(
                        tag =
                            tag {
                                each<Call>("acquire").with { Resource() }
                                // Depending on the order of the functions, the resource of main
                                // is only attached in a later execution of the pass. The
                                // resources are looked up in the whole translation unit and in
                                // the state, so that the release in releaseLater, which has no
                                // resource of its own, refers to the resource of main.
                                each<Call>("release").withMultiple {
                                    (node.translationUnit.allChildrenWithOverlays<Resource>() +
                                            state.values.flatten().filterIsInstance<Resource>())
                                        .map { Release(it) }
                                }
                            }
                    )
                )
            }

        // Execute the pass twice more on all functions, like later rounds of tagging would. They
        // create the resource again and must use the attached one instead.
        repeat(2) {
            for (function in result.functions) {
                TagOverlaysPass(result.finalCtx).accept(function)
            }
        }
        assertReleaseRefersToTheAttachedResource(result)
    }

    /**
     * Asserts that the release in [node] refers to the resource attached to the acquire, which
     * knows the release as its only operation.
     */
    private fun assertReleaseRefersToTheAttachedResource(node: AstNode) {
        val resource = node.calls["acquire"]?.overlays?.filterIsInstance<Resource>()?.singleOrNull()
        assertNotNull(resource)
        val release = node.calls["release"]?.overlays?.filterIsInstance<Release>()?.singleOrNull()
        assertNotNull(release)
        assertSame(resource, release.concept)
        assertSame(release, resource.ops.single())
    }
}
