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

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.MemberCall
import de.fraunhofer.aisec.cpg.passes.concepts.TagOverlaysPass
import de.fraunhofer.aisec.cpg.passes.concepts.each
import de.fraunhofer.aisec.cpg.passes.concepts.getOverlaysByPrevDFG
import de.fraunhofer.aisec.cpg.passes.concepts.tag
import de.fraunhofer.aisec.cpg.passes.concepts.with
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TagOverlaysFixpointTest {
    class Connection(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean = other is Connection && super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    class Closed(underlyingNode: Node? = null) : Concept(underlyingNode) {
        override fun equals(other: Any?): Boolean = other is Closed && super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    /**
     * Tags `dial()` with a [Connection] and `c.Close()` with [Closed] if its receiver stems from a
     * [Connection] via the DFG. `closeSilent`, which calls `Close()`, is processed before `main`,
     * which calls `dial()`.
     */
    private fun analyzeConnection(iterateToFixpoint: Boolean): TranslationResult {
        val topLevel = Path.of("src", "test", "resources", "golang")
        return analyze(
            listOf(topLevel.resolve("overlays_across_functions.go").toFile()),
            topLevel,
            true,
        ) {
            it.registerLanguage<GoLanguage>()
            it.registerPass<TagOverlaysPass>()
            it.configurePass<TagOverlaysPass>(
                TagOverlaysPass.Configuration(
                    tag {
                        each<Call>("dial").with { Connection() }
                        each<MemberCall> { it.name.localName == "Close" }
                            .with {
                                val connections = node.base?.getOverlaysByPrevDFG<Connection>(state)
                                if (connections.isNullOrEmpty()) null else Closed()
                            }
                    },
                    iterateToFixpoint,
                )
            )
        }
    }

    @Test
    fun testRulesMissOverlaysOfLaterFunctions() {
        val result = analyzeConnection(iterateToFixpoint = false)

        assertNotNull(result.calls["dial"]?.conceptNodes?.singleOrNull() as? Connection)
        assertTrue(result.calls["Close"]?.conceptNodes.isNullOrEmpty())
    }

    @Test
    fun testIterateToFixpointFindsOverlaysOfLaterFunctions() {
        val result = analyzeConnection(iterateToFixpoint = true)

        assertNotNull(result.calls["dial"]?.conceptNodes?.singleOrNull() as? Connection)
        assertNotNull(result.calls["Close"]?.conceptNodes?.singleOrNull() as? Closed)
        assertTrue(result.dirtyNodes.values.none { TagOverlaysPass::class in it })
    }
}
