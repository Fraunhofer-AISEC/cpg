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

import com.fasterxml.jackson.annotation.JsonIgnore
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.passes.Pass
import java.io.File
import kotlin.reflect.KClass

/**
 * State of a single [PassStep] within an [ExecutionPlan].
 * - [PENDING]: not yet executed (or re-scheduled for re-execution via the dirty/clean fixpoint).
 * - [RUNNING]: currently executing.
 * - [DONE]: executed to completion.
 * - [SKIPPED]: not executed, e.g. because it reached [TranslationConfiguration.maxPassExecutions].
 */
enum class StepState {
    PENDING,
    RUNNING,
    DONE,
    SKIPPED,
}

/**
 * One execution entry of a [Pass] in the plan. There is one [PassStep] per *execution attempt*, not
 * per pass class: the initial plan holds one PENDING step per registered pass, and each time the
 * dirty/clean fixpoint re-schedules a pass, a new PENDING step is appended. A step that hit
 * [TranslationConfiguration.maxPassExecutions] becomes [StepState.SKIPPED] instead of
 * [StepState.DONE]. The list of steps is therefore both the plan and the execution log — how many
 * times a pass ran is the number of its [StepState.DONE] entries.
 *
 * The pass class is stored by its fully-qualified JVM name ([passClassName]) so that the whole
 * [ExecutionPlan] round-trips through the field-based Jackson serializer in
 * `cpg-core/persistence/JacksonSerializer.kt` without needing the Kotlin Jackson module. [pass]
 * resolves it back to a [KClass] via `Class.forName`.
 */
class PassStep {
    /**
     * Fully-qualified JVM name of the [Pass] class, e.g. `de.fraunhofer.aisec.cpg.passes.DFGPass`.
     */
    var passClassName: String = ""

    /** Current execution state of this step. */
    var state: StepState = StepState.PENDING

    constructor()

    constructor(passClassName: String, state: StepState = StepState.PENDING) {
        this.passClassName = passClassName
        this.state = state
    }

    /**
     * Resolves [passClassName] back to a [KClass]. Throws [IllegalStateException] if the class is
     * not on the classpath (e.g. a snapshot from a build with different passes, or a renamed pass)
     * instead of returning a placeholder: the driver would otherwise try to instantiate the sealed
     * [Pass] base class or match stop points against the wrong class name, producing obscure
     * failures much later.
     */
    @get:JsonIgnore
    val pass: KClass<out Pass<out Node>>
        get() {
            @Suppress("UNCHECKED_CAST")
            return try {
                Class.forName(passClassName).kotlin as KClass<out Pass<out Node>>
            } catch (e: ClassNotFoundException) {
                throw IllegalStateException(
                    "Pass class $passClassName from the execution plan is not on the classpath; " +
                        "the snapshot cannot be resumed with the current set of registered passes.",
                    e,
                )
            }
        }

    /** True if there is still work to do for this step. */
    val isRemaining: Boolean
        get() = state != StepState.DONE && state != StepState.SKIPPED

    override fun toString(): String = "$passClassName[$state]"
}

/**
 * The planned set of source files for one [de.fraunhofer.aisec.cpg.graph.Component], as derived
 * from [TranslationConfiguration.softwareComponents].
 */
class ComponentPlan {
    var name: String = ""
    var files: MutableList<String> = mutableListOf()

    constructor()

    constructor(name: String, files: List<File>) {
        this.name = name
        this.files = files.map { it.path }.toMutableList()
    }
}

/**
 * The planned (or, when populated after the fact, the actually-run) [LanguageFrontend] for a set of
 * files. A frontend is determined by the [Language] that matches a file's extension; this is
 * resolved during `runFrontends`, so [FrontendPlan] is filled in *after* frontends have run.
 */
class FrontendPlan {
    var languageClassName: String = ""
    var frontendClassName: String = ""
    var files: MutableList<String> = mutableListOf()

    constructor()

    constructor(languageClassName: String, frontendClassName: String, files: List<File>) {
        this.languageClassName = languageClassName
        this.frontendClassName = frontendClassName
        this.files = files.map { it.path }.toMutableList()
    }
}

/**
 * A first-class, storable execution plan for one translation. It is computed once from a
 * [TranslationConfiguration] (see [fromConfig]) and attached to a [TranslationResult] as
 * [TranslationResult.executionPlan]. As translation progresses, each [PassStep]'s [PassStep.state]
 * is updated, so the plan records both what was supposed to run and how far it got.
 *
 * The plan is a plain class with a no-arg constructor and `var` fields so that it survives the
 * field-based Jackson round-trip in `deserializeFromJson` (which does not register the Kotlin
 * module and therefore needs a no-arg constructor, like [TranslationStats]).
 * - [components] and [passSteps] are determined upfront from the config; [passSteps] is a flat,
 *   ordered list (the runtime driver runs passes sequentially, so the parallel-group structure that
 *   [TranslationConfiguration.registeredPasses] carries is not needed here and can be recomputed
 *   via [de.fraunhofer.aisec.cpg.passes.configuration.PassOrderingHelper] if ever required).
 * - [frontends] are populated *after* `runFrontends`, since the file→frontend mapping is resolved
 *   during the file walk, not at config time.
 *
 * [remainingPassSteps] answers "which passes still need to run, in order" — this is what resume
 * (load a snapshot and continue) drives off of: a deserialized plan already carries `DONE` markers,
 * so `executePassesSequentially` runs only the remaining steps.
 */
class ExecutionPlan {
    /** The planned components and their source files. */
    var components: MutableList<ComponentPlan> = mutableListOf()

    /** The frontends that ran (populated after `runFrontends`). Empty until then. */
    var frontends: MutableList<FrontendPlan> = mutableListOf()

    /** The ordered pass steps, flat (no parallel grouping). */
    var passSteps: MutableList<PassStep> = mutableListOf()

    /** Whether the frontend/parsing phase has completed. */
    var frontendsExecuted: Boolean = false

    constructor()

    /**
     * The pass steps that still need to run, in order: everything not [StepState.DONE] and not
     * [StepState.SKIPPED] (i.e. [StepState.PENDING] or [StepState.RUNNING]). On a freshly built
     * plan these are all the initial steps; on a plan deserialized from a snapshot, only the
     * executions that did not yet complete.
     */
    @get:JsonIgnore
    val remainingPassSteps: List<PassStep>
        get() = passSteps.filter { it.isRemaining }

    /**
     * How many times [passClass] has already executed to completion, i.e. the number of its
     * [StepState.DONE] steps. Used by the driver to enforce
     * [TranslationConfiguration.maxPassExecutions].
     */
    fun executedCount(passClass: KClass<out Pass<out Node>>): Int =
        passSteps.count { it.passClassName == passClass.java.name && it.state == StepState.DONE }

    override fun toString(): String {
        val done = passSteps.count { it.state == StepState.DONE }
        val total = passSteps.size
        return "ExecutionPlan(frontendsExecuted=$frontendsExecuted, passes=$done/$total done)"
    }

    companion object {
        /**
         * Builds an [ExecutionPlan] from a [TranslationConfiguration]: components from
         * [TranslationConfiguration.softwareComponents] and pass steps from the already-ordered
         * [TranslationConfiguration.registeredPasses]. All pass steps start [StepState.PENDING].
         * Frontends are left empty; they are filled in after `runFrontends` runs.
         */
        fun fromConfig(config: TranslationConfiguration): ExecutionPlan {
            val plan = ExecutionPlan()
            plan.components =
                config.softwareComponents
                    .map { (name, files) -> ComponentPlan(name, files) }
                    .toMutableList()
            plan.passSteps =
                config.registeredPasses.flatten().map { PassStep(it.java.name) }.toMutableList()
            return plan
        }
    }
}
