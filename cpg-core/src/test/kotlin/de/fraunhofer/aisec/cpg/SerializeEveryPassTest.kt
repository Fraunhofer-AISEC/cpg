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
package de.fraunhofer.aisec.cpg

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.EvaluationOrderGraphPass
import de.fraunhofer.aisec.cpg.passes.ImportResolver
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.passes.TypeHierarchyResolver
import de.fraunhofer.aisec.cpg.passes.TypeResolver
import de.fraunhofer.aisec.cpg.passes.executePass
import de.fraunhofer.aisec.cpg.persistence.deserializeFromJson
import de.fraunhofer.aisec.cpg.persistence.serializeToJson
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Stress test: serialize + deserialize after every pass execution and assert the final graph is
 * equivalent to a one-shot translation.
 */
class SerializeEveryPassTest {

    private fun tempSource(topLevel: File, fileName: String, content: String): File =
        File(topLevel, fileName).apply {
            writeText(content)
            deleteOnExit()
        }

    private fun TranslationConfiguration.Builder.minimalPasses(): TranslationConfiguration.Builder {
        registerPass<TypeHierarchyResolver>()
        registerPass<SymbolResolver>()
        registerPass<ImportResolver>()
        registerPass<DFGPass>()
        registerPass<EvaluationOrderGraphPass>()
        registerPass<TypeResolver>()
        return this
    }

    private fun analyzeStub(): TranslationResult {
        val topLevel =
            Files.createTempDirectory("cpg-serialize-every-pass-test").toFile().apply {
                deleteOnExit()
            }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .build()
        return TranslationManager.builder().config(config).build().analyze().get()
    }

    /**
     * Asserts that two results have the same node count, edge count, and node-type distribution.
     */
    private fun assertGraphSimilar(expected: TranslationResult, actual: TranslationResult) {
        val expectedNodes = expected.allChildrenWithOverlays<Node>()
        val actualNodes = actual.allChildrenWithOverlays<Node>()

        val expectedEdges =
            IdentitySet<Edge<*>>().apply {
                expectedNodes.flatMap { it.edges<Edge<*>>() }.let { addAll(it) }
            }
        val actualEdges =
            IdentitySet<Edge<*>>().apply {
                actualNodes.flatMap { it.edges<Edge<*>>() }.let { addAll(it) }
            }

        val expectedTypeCounts = expectedNodes.groupingBy { it::class.java.name }.eachCount()
        val actualTypeCounts = actualNodes.groupingBy { it::class.java.name }.eachCount()

        assertEquals(expectedNodes.size, actualNodes.size, "node count mismatch")
        assertEquals(expectedEdges.size, actualEdges.size, "edge count mismatch")
        assertEquals(expectedTypeCounts, actualTypeCounts, "node-type count mismatch")
    }

    @Test
    fun testSerializeDeserializeAfterEveryPassYieldsSimilarGraphToOneShot() {
        // 1. One-shot full translation
        val oneShot = analyzeStub()

        // 2. Build the every-pass graph step by step
        val topLevel =
            Files.createTempDirectory("cpg-serialize-every-pass-iter").toFile().apply {
                deleteOnExit()
            }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .build()

        val tm = TranslationManager.builder().config(config).build()
        var ctx = TranslationContext(config)
        var result = TranslationResult(tm, ctx)
        result.executionPlan = ExecutionPlan.fromConfig(config)

        // Run frontends (mirror analyzeNonAsync)
        val frontends = tm.runFrontends(ctx, result)
        ctx.executedFrontends.addAll(frontends)
        val plan = result.executionPlan!!
        plan.frontendsExecuted = true
        plan.frontends =
            frontends
                .map {
                    FrontendPlan(it.language::class.java.name, it::class.java.name, emptyList())
                }
                .toMutableList()

        // 3. Loop: execute one pass, serialize/deserialize, repeat
        //
        // This mirrors executePassesSequentially but inserts a serialize/deserialize cycle after
        // every pass. Dirty re-injection ordering matches the real driver: dirty steps are inserted
        // right after the current step's position in passSteps (so remainingPassSteps.first()
        // picks them up next), which is equivalent to the real driver's queue.addFirst().
        while (result.executionPlan!!.remainingPassSteps.isNotEmpty()) {
            val currentPlan = result.executionPlan!!
            val step = currentPlan.remainingPassSteps.first()
            val stepIndex = currentPlan.passSteps.indexOf(step)
            val currentCtx = result.finalCtx

            executePass(step.pass, currentCtx, result, currentCtx.executedFrontends)

            // Insert dirty pass re-runs at the front of the remaining queue (matching
            // executePassesSequentially's queue.addFirst). We insert them right after the current
            // step's position in passSteps so remainingPassSteps.first() returns them next.
            val scheduledPasses = result.dirtyNodes.values.flatten()
            var insertAt = stepIndex + 1
            for (scheduledPass in scheduledPasses) {
                if (
                    currentPlan.remainingPassSteps.any { it.pass == scheduledPass } ||
                        currentPlan.passSteps.any {
                            it.passClassName == scheduledPass.java.name &&
                                it.state != StepState.DONE
                        }
                ) {
                    continue
                }
                val dirtyStep = PassStep(scheduledPass.java.name)
                currentPlan.passSteps.add(insertAt, dirtyStep)
                insertAt++
            }

            step.state = StepState.DONE

            result = deserializeFromJson(serializeToJson(result))
            ctx = result.finalCtx
        }

        // 4. Assert equivalence to one-shot
        assertGraphSimilar(oneShot, result)

        // Print exact numbers for reporting
        val oneShotNodes = oneShot.allChildrenWithOverlays<Node>()
        val iterNodes = result.allChildrenWithOverlays<Node>()
        val oneShotEdges =
            IdentitySet<Edge<*>>().apply {
                oneShotNodes.flatMap { it.edges<Edge<*>>() }.let { addAll(it) }
            }
        val iterEdges =
            IdentitySet<Edge<*>>().apply {
                iterNodes.flatMap { it.edges<Edge<*>>() }.let { addAll(it) }
            }
        println(
            "One-shot: ${oneShotNodes.size} nodes, ${oneShotEdges.size} edges, ${oneShotNodes.groupingBy { it::class.java.name }.eachCount().size} types"
        )
        println(
            "Every-pass: ${iterNodes.size} nodes, ${iterEdges.size} edges, ${iterNodes.groupingBy { it::class.java.name }.eachCount().size} types"
        )
    }

    @Test
    fun testSerializeDeserializeAfterEveryPassDoesNotLoseNodes() {
        val oneShot = analyzeStub()
        val oneShotNodeCount = oneShot.allChildrenWithOverlays<Node>().size

        val topLevel =
            Files.createTempDirectory("cpg-serialize-every-pass-noloss").toFile().apply {
                deleteOnExit()
            }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .build()

        val tm = TranslationManager.builder().config(config).build()
        var ctx = TranslationContext(config)
        var result = TranslationResult(tm, ctx)
        result.executionPlan = ExecutionPlan.fromConfig(config)

        val frontends = tm.runFrontends(ctx, result)
        ctx.executedFrontends.addAll(frontends)
        val plan = result.executionPlan!!
        plan.frontendsExecuted = true
        plan.frontends =
            frontends
                .map {
                    FrontendPlan(it.language::class.java.name, it::class.java.name, emptyList())
                }
                .toMutableList()

        while (result.executionPlan!!.remainingPassSteps.isNotEmpty()) {
            val currentPlan = result.executionPlan!!
            val step = currentPlan.remainingPassSteps.first()
            val stepIndex = currentPlan.passSteps.indexOf(step)
            val currentCtx = result.finalCtx

            executePass(step.pass, currentCtx, result, currentCtx.executedFrontends)

            val scheduledPasses = result.dirtyNodes.values.flatten()
            var insertAt = stepIndex + 1
            for (scheduledPass in scheduledPasses) {
                if (
                    currentPlan.remainingPassSteps.any { it.pass == scheduledPass } ||
                        currentPlan.passSteps.any {
                            it.passClassName == scheduledPass.java.name &&
                                it.state != StepState.DONE
                        }
                ) {
                    continue
                }
                val dirtyStep = PassStep(scheduledPass.java.name)
                currentPlan.passSteps.add(insertAt, dirtyStep)
                insertAt++
            }

            step.state = StepState.DONE

            result = deserializeFromJson(serializeToJson(result))
            ctx = result.finalCtx
        }

        val restoredNodeCount = result.allChildrenWithOverlays<Node>().size
        assertEquals(oneShotNodeCount, restoredNodeCount, "restored node count must match one-shot")
    }
}
