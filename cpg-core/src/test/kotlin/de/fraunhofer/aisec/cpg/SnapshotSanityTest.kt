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
import de.fraunhofer.aisec.cpg.passes.executePassesSequentially
import de.fraunhofer.aisec.cpg.persistence.deserializeFromJson
import de.fraunhofer.aisec.cpg.persistence.serializeToJson
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Proves that an interrupted translation (translate to a point → serialize → deserialize →
 * continue) yields a graph equivalent to a one-shot translation by node count, edge count, and
 * node-type counts.
 *
 * The interrupted flow mirrors [TranslationManager.analyzeNonAsync] up to a given pass index, then
 * serializes the intermediate result, deserializes it, and runs the remaining passes via
 * [executePassesSequentially] — exactly as a snapshot/resume cycle would.
 */
class SnapshotSanityTest {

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

    private fun buildConfig(): TranslationConfiguration {
        val topLevel =
            Files.createTempDirectory("cpg-snapshot-sanity-test").toFile().apply { deleteOnExit() }
        tempSource(topLevel, "caller.stale", "call:foo")
        return TranslationConfiguration.builder()
            .topLevels(mapOf("app" to topLevel))
            .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
            .registerLanguage<StaleStubTestLanguage>()
            .minimalPasses()
            .disableCleanup()
            .build()
    }

    /** A full one-shot translation run. */
    private fun oneShot(): TranslationResult =
        TranslationManager.builder().config(buildConfig()).build().analyze().get()

    /**
     * An interrupted translation: runs frontends and the first [passIndex] pass steps, then
     * serializes → deserializes → runs the remaining passes via [executePassesSequentially].
     */
    private fun interruptedAt(passIndex: Int): TranslationResult {
        val config = buildConfig()
        val tm = TranslationManager.builder().config(config).build()
        val ctx = TranslationContext(config)
        val result = TranslationResult(tm, ctx)
        result.executionPlan = ExecutionPlan.fromConfig(config)
        val plan = result.executionPlan!!

        // Run frontends — mirrors analyzeNonAsync up to the pass phase.
        val frontends = tm.runFrontends(ctx, result)
        ctx.executedFrontends.addAll(frontends)
        plan.frontendsExecuted = true
        plan.frontends =
            frontends
                .map {
                    FrontendPlan(it.language::class.java.name, it::class.java.name, emptyList())
                }
                .toMutableList()

        // Run the first passIndex plan steps manually, marking each DONE.
        for (i in 0 until passIndex) {
            val step = plan.passSteps[i]
            step.state = StepState.RUNNING
            executePass(step.pass, ctx, result, ctx.executedFrontends)
            step.state = StepState.DONE
        }

        // Snapshot: serialize → deserialize.
        val restored = deserializeFromJson(serializeToJson(result))

        // Resume: run all remaining passes on the restored result.
        executePassesSequentially(restored.finalCtx, restored, restored.finalCtx.executedFrontends)

        return restored
    }

    /** Counts all distinct edges (by identity) across every node in the graph. */
    private fun countEdges(result: TranslationResult): Int {
        val seen = IdentitySet<Edge<*>>()
        for (node in result.allChildrenWithOverlays<Node>()) {
            for (edge in node.edges<Edge<*>>()) {
                seen.add(edge)
            }
        }
        return seen.size
    }

    /** Asserts that two results have equal node count, edge count, and node-type counts. */
    private fun assertGraphSimilar(expected: TranslationResult, actual: TranslationResult) {
        val expectedNodes = expected.allChildrenWithOverlays<Node>()
        val actualNodes = actual.allChildrenWithOverlays<Node>()

        assertEquals(expectedNodes.size, actualNodes.size, "node count mismatch")
        assertEquals(countEdges(expected), countEdges(actual), "edge count mismatch")

        val expectedTypeCounts = expectedNodes.groupingBy { it::class.java.name }.eachCount()
        val actualTypeCounts = actualNodes.groupingBy { it::class.java.name }.eachCount()
        assertEquals(expectedTypeCounts, actualTypeCounts, "node-type count mismatch")
    }

    @Test
    fun testOneShotEqualsStopAfterFirstPass() {
        assertGraphSimilar(oneShot(), interruptedAt(1))
    }

    @Test
    fun testOneShotEqualsStopAfterFrontendPhase() {
        assertGraphSimilar(oneShot(), interruptedAt(0))
    }

    @Test
    fun testOneShotEqualsStopAfterSeveralPasses() {
        val planSize = ExecutionPlan.fromConfig(buildConfig()).passSteps.size
        for (passIndex in listOf(0, planSize / 2, planSize - 1)) {
            assertGraphSimilar(oneShot(), interruptedAt(passIndex))
        }
    }

    @Test
    fun testOneShotEqualsStopBeforeLastPass() {
        val planSize = ExecutionPlan.fromConfig(buildConfig()).passSteps.size
        assertGraphSimilar(oneShot(), interruptedAt(planSize - 1))
    }
}
