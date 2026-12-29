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

import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.EvaluationOrderGraphPass
import de.fraunhofer.aisec.cpg.passes.ImportResolver
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.passes.TypeHierarchyResolver
import de.fraunhofer.aisec.cpg.passes.TypeResolver
import de.fraunhofer.aisec.cpg.persistence.deserializeFromJson
import de.fraunhofer.aisec.cpg.persistence.serializeToJson
import de.fraunhofer.aisec.cpg.test.assertGraphSimilar
import de.fraunhofer.aisec.cpg.test.metrics
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Tests for the targetable [TranslationPoint] and the [TranslationManager.resume] entry point:
 * after a pass, stopping after the frontend phase, and resuming (including after
 * serialize/deserialize) to produce a graph equivalent to a one-shot analyze.
 */
class ResumeEntryPointTest {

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

    /** Builds a config + one-shot result for comparison, using the StaleStubTestLanguage stub. */
    private fun oneShotResult(): TranslationResult {
        val topLevel =
            Files.createTempDirectory("cpg-resume-test").toFile().apply { deleteOnExit() }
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
     * Same as [oneShotResult] but with two components ("app" and "lib"), so component-level stop
     * points can be exercised. "app" calls foo, "lib" defines it.
     */
    private fun twoComponentOneShotResult(): TranslationResult {
        val topLevel =
            Files.createTempDirectory("cpg-resume-two-comp-test").toFile().apply { deleteOnExit() }
        val caller = tempSource(topLevel, "caller.stale", "call:foo")
        val def = tempSource(topLevel, "foo.stale", "define:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel, "lib" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(caller), "lib" to listOf(def)))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .build()
        return TranslationManager.builder().config(config).build().analyze().get()
    }

    @Test
    fun testStopAfterPassThenResume() {
        val oneShot = oneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // Build a config that stops after SymbolResolver (occurrence 1). SymbolResolver is in the
        // middle of the ordered pass list, so some passes will be PENDING after the stop.
        val topLevel =
            Files.createTempDirectory("cpg-resume-stop-pass").toFile().apply { deleteOnExit() }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .stopAfter(TranslationPoint.AfterPass(SymbolResolver::class, 1))
                .build()
        val tm = TranslationManager.builder().config(config).build()
        val stopped = tm.analyze().get()

        val plan = stopped.executionPlan
        assertNotNull(plan)

        // SymbolResolver must be DONE; DFGPass (which runs after SymbolResolver in the ordered
        // list) must be PENDING.
        val symbolResolverName = SymbolResolver::class.java.name
        val srStep = plan.passSteps.first { it.passClassName == symbolResolverName }
        assertEquals(StepState.DONE, srStep.state)
        val dfgClassName = DFGPass::class.java.name
        val dfgStep = plan.passSteps.first { it.passClassName == dfgClassName }
        assertEquals(StepState.PENDING, dfgStep.state)

        // The graph is not yet complete — it should differ from the one-shot result.
        val stoppedMetrics = stopped.metrics()
        assertFalse(
            stoppedMetrics.edgeCount == oneShotMetrics.edgeCount,
            "stopped graph should have fewer edges than one-shot before resume",
        )

        // Resume: the remaining passes run.
        tm.resume(stopped)

        // All steps should now be DONE.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })

        // The resumed graph should be structurally equivalent to the one-shot result.
        assertGraphSimilar(oneShotMetrics, stopped.metrics(), "resumed vs one-shot")
    }

    @Test
    fun testStopBeforePassThenResume() {
        val oneShot = oneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // Build a config that stops *before* DFGPass (occurrence 1). DFGPass must NOT have run;
        // it stays PENDING. Passes before it (TypeHierarchyResolver, SymbolResolver,
        // ImportResolver) are DONE.
        val topLevel =
            Files.createTempDirectory("cpg-resume-stop-resume-before").toFile().apply {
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
                .stopBefore(TranslationPoint.BeforePass(DFGPass::class, 1))
                .build()
        val tm = TranslationManager.builder().config(config).build()
        val stopped = tm.analyze().get()

        val plan = stopped.executionPlan
        assertNotNull(plan)

        // DFGPass must be PENDING (it did not run).
        val dfgClassName = DFGPass::class.java.name
        val dfgStep = plan.passSteps.first { it.passClassName == dfgClassName }
        assertEquals(StepState.PENDING, dfgStep.state)
        // SymbolResolver (which runs before DFGPass) must be DONE.
        val symbolResolverName = SymbolResolver::class.java.name
        val srStep = plan.passSteps.first { it.passClassName == symbolResolverName }
        assertEquals(StepState.DONE, srStep.state)

        // The graph is not yet complete.
        val stoppedMetrics = stopped.metrics()
        assertFalse(
            stoppedMetrics.edgeCount == oneShotMetrics.edgeCount,
            "stopped graph should have fewer edges than one-shot before resume",
        )

        // Resume: the remaining passes (including DFGPass) run.
        tm.resume(stopped)

        // All steps should now be DONE.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        assertTrue(plan.remainingPassSteps.isEmpty())

        // The resumed graph should be structurally equivalent to the one-shot result.
        assertGraphSimilar(oneShotMetrics, stopped.metrics(), "resumed vs one-shot")
    }

    @Test
    fun testDeserializeAndReexecuteWholePlan() {
        val oneShot = oneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // Serialize the one-shot result and deserialize it back.
        val json = serializeToJson(oneShot)
        val restored = deserializeFromJson(json)

        val plan = restored.executionPlan
        assertNotNull(plan, "executionPlan must survive the round trip")
        // After a full run, every step is DONE.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })

        // UC4: reset all steps to PENDING to re-execute the whole plan.
        plan.passSteps.forEach { it.state = StepState.PENDING }

        // Resume: all passes re-execute on the deserialized graph.
        restored.translationManager.resume(restored)

        // All steps should be DONE again.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })

        // The re-executed graph should have the same node count and type distribution as the
        // one-shot result. Edge counts may differ because some passes (e.g. DFGPass) are not
        // fully idempotent when re-run on an already-enriched graph — they may add duplicate
        // edges. The node structure, however, should be stable.
        val reexecutedMetrics = restored.metrics()
        assertEquals(
            oneShotMetrics.nodeCount,
            reexecutedMetrics.nodeCount,
            "node count should match after re-execution",
        )
        assertEquals(
            oneShotMetrics.nodeTypeCounts,
            reexecutedMetrics.nodeTypeCounts,
            "node type counts should match after re-execution",
        )
    }

    @Test
    fun testStopAfterFrontendPhase() {
        val oneShot = oneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // Build a config that stops after the whole frontend phase (componentName == null).
        val topLevel =
            Files.createTempDirectory("cpg-resume-stop-frontend").toFile().apply { deleteOnExit() }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .stopAfter(TranslationPoint.AfterFrontend())
                .build()
        val tm = TranslationManager.builder().config(config).build()
        val stopped = tm.analyze().get()

        val plan = stopped.executionPlan
        assertNotNull(plan)

        // Frontend phase completed (componentName == null → frontendsExecuted = true).
        assertTrue(
            plan.frontendsExecuted,
            "frontendsExecuted should be true after full frontend phase",
        )

        // No passes should have run — all steps are PENDING.
        assertTrue(
            plan.passSteps.all { it.state == StepState.PENDING },
            "all pass steps should be PENDING after frontend-only stop",
        )

        // The graph has AST nodes but no pass-computed edges.
        val stoppedMetrics = stopped.metrics()
        assertTrue(stoppedMetrics.nodeCount > 0, "AST nodes should exist after frontend phase")
        assertFalse(
            stoppedMetrics.edgeCount == oneShotMetrics.edgeCount,
            "stopped graph should have fewer edges than one-shot before resume",
        )

        // Resume: all passes run (plan has all steps PENDING).
        tm.resume(stopped)

        // All steps should now be DONE.
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })

        // The resumed graph should be structurally equivalent to the one-shot result.
        assertGraphSimilar(oneShotMetrics, stopped.metrics(), "resumed vs one-shot")
    }

    @Test
    fun testResumeFailsWhenExecutionPlanIsMissing() {
        // A snapshot that was supposed to carry a plan but has none (e.g. because restoring it
        // failed during deserialization) must not silently re-run every pass on an
        // already-processed graph. resume() requires an execution plan and fails fast.
        val result = oneShotResult()
        val tm = result.translationManager
        result.executionPlan = null

        assertFailsWith<IllegalStateException> { tm.resume(result) }
    }

    @Test
    fun testResumeWithNonNullResumePointStopsAtNewPoint() {
        val oneShot = oneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // First, stop after the frontend phase (no passes run).
        val topLevel =
            Files.createTempDirectory("cpg-resume-resume-point").toFile().apply { deleteOnExit() }
        tempSource(topLevel, "caller.stale", "call:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(File(topLevel, "caller.stale"))))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .stopAfter(TranslationPoint.AfterFrontend())
                .build()
        val tm = TranslationManager.builder().config(config).build()
        val stopped = tm.analyze().get()
        val plan = stopped.executionPlan!!
        assertTrue(plan.passSteps.all { it.state == StepState.PENDING })

        // Resume with a non-null resumePoint: stop again after SymbolResolver (occurrence 1).
        tm.resume(stopped, TranslationPoint.AfterPass(SymbolResolver::class, 1))

        // SymbolResolver is DONE; DFGPass (later in the order) is still PENDING — the resumePoint
        // stopped the resume before it ran.
        assertEquals(
            StepState.DONE,
            plan.passSteps.first { it.passClassName == SymbolResolver::class.java.name }.state,
        )
        assertEquals(
            StepState.PENDING,
            plan.passSteps.first { it.passClassName == DFGPass::class.java.name }.state,
        )

        // The original stop point (AfterFrontend) is restored on the shared config, so a second
        // resume() with no resumePoint runs to completion.
        tm.resume(stopped)
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        assertGraphSimilar(oneShotMetrics, stopped.metrics(), "resumed vs one-shot")
    }

    @Test
    fun testStopAfterOneComponentFrontendThenResumeSkipsAlreadyParsedComponent() {
        val oneShot = twoComponentOneShotResult()
        val oneShotMetrics = oneShot.metrics()

        // Two components: stop after the "app" component's frontend only. The "lib" component is
        // not parsed yet, and no passes have run.
        val topLevel =
            Files.createTempDirectory("cpg-resume-comp-skip").toFile().apply { deleteOnExit() }
        val caller = tempSource(topLevel, "caller.stale", "call:foo")
        val def = tempSource(topLevel, "foo.stale", "define:foo")
        val config =
            TranslationConfiguration.builder()
                .topLevels(mapOf("app" to topLevel, "lib" to topLevel))
                .softwareComponents(mutableMapOf("app" to listOf(caller), "lib" to listOf(def)))
                .registerLanguage<StaleStubTestLanguage>()
                .minimalPasses()
                .disableCleanup()
                .stopAfter(TranslationPoint.AfterFrontend("app"))
                .build()
        val tm = TranslationManager.builder().config(config).build()
        val stopped = tm.analyze().get()
        val plan = stopped.executionPlan!!

        // Only the "app" component was parsed; frontendsExecuted is false because the whole
        // frontend phase did not complete.
        assertFalse(plan.frontendsExecuted)
        assertEquals(1, stopped.components.size)
        assertEquals("app", stopped.components.single().name.localName)
        assertTrue(plan.passSteps.all { it.state == StepState.PENDING })

        // Resume: runFrontends skips the already-present "app" component and parses "lib"; then
        // all passes run.
        tm.resume(stopped)

        assertTrue(plan.frontendsExecuted)
        assertTrue(plan.passSteps.all { it.state == StepState.DONE })
        assertEquals(setOf("app", "lib"), stopped.components.map { it.name.localName }.toSet())
        assertGraphSimilar(oneShotMetrics, stopped.metrics(), "resumed vs one-shot")
    }
}
