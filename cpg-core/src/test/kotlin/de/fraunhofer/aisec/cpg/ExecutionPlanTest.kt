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

import de.fraunhofer.aisec.cpg.graph.Node as GraphNode
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.EvaluationOrderGraphPass
import de.fraunhofer.aisec.cpg.passes.ImportResolver
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.passes.TypeHierarchyResolver
import de.fraunhofer.aisec.cpg.passes.TypeResolver
import de.fraunhofer.aisec.cpg.passes.executePassesSequentially
import de.fraunhofer.aisec.cpg.persistence.deserializeFromJson
import de.fraunhofer.aisec.cpg.persistence.serializeToJson
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Tests for the [ExecutionPlan]: that it is computed from the config, updated as passes run, and
 * that a serialized/deserialized plan reports the correct remaining steps for resume.
 */
class ExecutionPlanTest {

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
            Files.createTempDirectory("cpg-execution-plan-test").toFile().apply { deleteOnExit() }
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

    @Test
    fun testPlanBuiltFromConfig() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .build()
        val plan = ExecutionPlan.fromConfig(config)

        val expected = config.registeredPasses.flatten().map { it.java.name }
        assertEquals(expected, plan.passSteps.map { it.passClassName })
        assertTrue(plan.passSteps.all { it.state == StepState.PENDING })
        assertEquals(plan.passSteps.toList(), plan.remainingPassSteps)
        assertFalse(plan.frontendsExecuted)
    }

    @Test
    fun testMultipleEntriesPerPassAndExecutedCount() {
        val config =
            TranslationConfiguration.builder()
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .build()
        val plan = ExecutionPlan.fromConfig(config)
        val dfgName = DFGPass::class.java.name

        // Simulate: DFGPass ran once (DONE), got re-scheduled (new PENDING entry), and one pass
        // hit maxExecutions (SKIPPED) — mirroring what the driver appends on dirty re-injection.
        val dfgDone = plan.passSteps.first { it.passClassName == dfgName }
        dfgDone.state = StepState.DONE
        plan.passSteps.add(PassStep(dfgName, StepState.PENDING))
        val skipped = plan.passSteps.first { it.passClassName != dfgName }
        val skippedName = skipped.passClassName
        skipped.state = StepState.SKIPPED

        // executedCount counts only DONE entries for the given pass.
        assertEquals(1, plan.executedCount(DFGPass::class))
        assertEquals(0, plan.executedCount(SymbolResolver::class))
        // remainingPassSteps includes the PENDING re-run entry and the still-pending passes, but
        // excludes DONE and SKIPPED.
        val remaining = plan.remainingPassSteps
        assertTrue(remaining.any { it.passClassName == dfgName && it.state == StepState.PENDING })
        assertTrue(
            remaining.none { it.passClassName == skippedName && it.state == StepState.SKIPPED }
        )
        assertTrue(remaining.none { it.state == StepState.DONE })
    }

    @Test
    fun testPlanUpdatedAfterAnalyze() {
        val result = analyzeStub()
        val plan = result.executionPlan
        assertNotNull(plan)
        // Every registered pass step is DONE after a full run, so nothing remains.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        assertTrue(plan.remainingPassSteps.isEmpty())
        // In this simple stub graph no pass re-schedules another, so there is exactly one entry
        // per registered pass — the plan doubles as an execution log.
        val registered = result.config.registeredPasses.flatten()
        assertEquals(registered.size, plan.passSteps.size)
        assertEquals(registered.map { it.java.name }, plan.passSteps.map { it.passClassName })
        // executedCount reflects the DONE entries.
        registered.forEach { assertEquals(1, plan.executedCount(it)) }
        // Frontend phase recorded.
        assertTrue(plan.frontendsExecuted)
        assertEquals(1, plan.frontends.size)
        // Component recorded from the config.
        assertEquals(listOf("app"), plan.components.map { it.name })
    }

    @Test
    fun testPlanSurvivesRoundTripForResume() {
        val result = analyzeStub()
        val json = serializeToJson(result)
        val restored = deserializeFromJson(json)

        val plan = restored.executionPlan
        assertNotNull(plan, "executionPlan must survive the round trip")
        // After a full run, every step is DONE and resume has nothing to do.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        assertTrue(plan.remainingPassSteps.isEmpty())
    }

    @Test
    fun testResumeIsNoOpWhenPlanIsComplete() {
        val result = analyzeStub()
        val plan = result.executionPlan!!
        assertTrue(plan.remainingPassSteps.isEmpty())

        // Re-running the driver on an already-complete plan must be a no-op: no steps change,
        // no exceptions, graph untouched.
        val ctx = result.finalCtx
        val nodeCountBefore = result.allChildrenWithOverlays<GraphNode>().size
        executePassesSequentially(ctx, result, ctx.executedFrontends)
        assertEquals(nodeCountBefore, result.allChildrenWithOverlays<GraphNode>().size)
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
    }

    @Test
    fun testResumeRunsOnlyPendingSteps() {
        val result = analyzeStub()
        val plan = result.executionPlan!!
        // Simulate a snapshot loaded after the first pass ran but the rest didn't.
        val dfgClassName = DFGPass::class.java.name
        val firstPendingIndex = plan.passSteps.indexOfFirst { it.passClassName == dfgClassName }
        assertTrue(firstPendingIndex >= 0, "DFGPass must be in the plan")
        plan.passSteps.forEachIndexed { i, step ->
            step.state = if (i >= firstPendingIndex) StepState.PENDING else StepState.DONE
        }
        val expectedToRun = plan.remainingPassSteps.map { it.passClassName }.toSet()
        assertTrue(expectedToRun.isNotEmpty())
        val stepsBefore = plan.passSteps.size

        val ctx = result.finalCtx
        executePassesSequentially(ctx, result, ctx.executedFrontends)

        // The previously-DONE prefix stays DONE; the pending suffix is now DONE too.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        // No new steps were appended (nothing got re-scheduled dirty in this stub graph).
        assertEquals(stepsBefore, plan.passSteps.size)
        // The steps that were pending actually executed.
        plan.passSteps
            .filter { it.passClassName in expectedToRun }
            .forEach { assertEquals(StepState.DONE, it.state) }
    }
}
