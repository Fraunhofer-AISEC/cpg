/*
 * Copyright (c) 2019, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.*
import de.fraunhofer.aisec.cpg.assumptions.AssumptionType
import de.fraunhofer.aisec.cpg.assumptions.assume
import de.fraunhofer.aisec.cpg.frontends.*
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.expressions.CatchClause
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.helpers.Benchmark
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker.ScopedWalker
import de.fraunhofer.aisec.cpg.helpers.mapFilteredTo
import de.fraunhofer.aisec.cpg.helpers.orderEOGStartersBasedOnDependencies
import de.fraunhofer.aisec.cpg.passes.Pass.Companion.log
import de.fraunhofer.aisec.cpg.passes.configuration.DependsOn
import de.fraunhofer.aisec.cpg.passes.configuration.ExecuteBefore
import de.fraunhofer.aisec.cpg.passes.configuration.ExecuteFirst
import de.fraunhofer.aisec.cpg.passes.configuration.ExecuteLast
import de.fraunhofer.aisec.cpg.passes.configuration.ExecuteLate
import de.fraunhofer.aisec.cpg.passes.configuration.RequiresLanguage
import de.fraunhofer.aisec.cpg.passes.configuration.RequiresLanguageTrait
import de.fraunhofer.aisec.cpg.processing.strategy.Strategy
import java.util.function.Consumer
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotations
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.primaryConstructor
import org.apache.commons.lang3.builder.ToStringBuilder
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * A [TranslationResultPass] is a pass that operates on a [TranslationResult]. If used with
 * [executePass], one [Pass] object is instantiated for the whole [TranslationResult].
 */
abstract class TranslationResultPass(
    ctx: TranslationContext,
    sort: Sorter<TranslationResult> = TranslationResultSorter,
) : Pass<TranslationResult>(ctx, sort)

/**
 * A [ComponentPass] is a pass that operates on a [Component]. If used with [executePass], one
 * [Pass] object is instantiated for each [Component] in a [TranslationResult].
 */
abstract class ComponentPass(
    ctx: TranslationContext,
    sort: Sorter<Component> = LeastImportComponentSorter,
) : Pass<Component>(ctx, sort)

/**
 * A [TranslationUnitPass] is a pass that operates on a [TranslationUnit]. If used with
 * [executePass], one [Pass] object is instantiated for each [TranslationUnit] in a [Component].
 */
abstract class TranslationUnitPass(
    ctx: TranslationContext,
    sort: Sorter<TranslationUnit> = LeastImportTranslationUnitSorter,
) : Pass<TranslationUnit>(ctx, sort)

/**
 * A [EOGStarterPass] is a pass that operates on nodes that are contained in a [EOGStarterHolder].
 * If used with [executePass], one [Pass] object is instantiated for each [Node] in a
 * [EOGStarterHolder] in each [TranslationUnit] in each [Component].
 */
abstract class EOGStarterPass(
    ctx: TranslationContext,
    sort: Sorter<Node> = EOGStarterLeastTUImportSorter,
    val orderDependencies: Boolean = false,
) : Pass<Node>(ctx, sort)

open class PassConfiguration

/** Implementations of this abstract class sort nodes before they are passed to the [Pass]es. */
abstract class Sorter<T : Node> : (TranslationResult) -> List<T>

/**
 * This class is only used to provide a common interface also for [TranslationResultPass]es. It will
 * return a list containing only the [TranslationResult].
 */
object TranslationResultSorter : Sorter<TranslationResult>() {
    override fun invoke(result: TranslationResult): List<TranslationResult> = listOf(result)
}

/**
 * Execute the [Component]s in the "sorted" order (if available). They are sorted based on least
 * import dependencies.
 */
object LeastImportComponentSorter : Sorter<Component>() {
    override fun invoke(result: TranslationResult): List<Component> =
        (Strategy::COMPONENTS_LEAST_IMPORTS)(result).asSequence().toList()
}

/**
 * Execute the [TranslationUnit]s in the "sorted" order (if available) w.r.t. less import
 * dependencies. To do so, it first sorts the [Component]s using the [LeastImportComponentSorter]
 * and then decides on their [TranslationUnit]s.
 */
object LeastImportTranslationUnitSorter : Sorter<TranslationUnit>() {
    override fun invoke(result: TranslationResult): List<TranslationUnit> =
        LeastImportComponentSorter.invoke(result).flatMap {
            (Strategy::TRANSLATION_UNITS_LEAST_IMPORTS)(it).asSequence()
        }
}

/**
 * First, sorts the [TranslationUnit]s with the [LeastImportTranslationUnitSorter] and then gathers
 * all resolution EOG starters; and make sure they really do not have a predecessor, otherwise we
 * might analyze a node multiple times. Note that the [EOGStarterHolder]s are not sorted.
 */
object EOGStarterLeastTUImportSorter : Sorter<Node>() {
    override fun invoke(result: TranslationResult): List<Node> =
        LeastImportTranslationUnitSorter.invoke(result).flatMap { it.allUniqueEOGStartersOrSingles }
}

/**
 * First, sorts the [TranslationUnit]s with the [LeastImportTranslationUnitSorter] and then gathers
 * all resolution EOG starters; and make sure they really do not have a predecessor, otherwise we
 * might analyze a node multiple times. The [EOGStarterHolder]s are only sorted as follows: The
 * [CatchClause]s come last in the order because they actually are executed after a part of the
 * `try` block and, more importantly, the code before it, which is not guaranteed by the EOG.
 */
object EOGStarterLeastTUImportCatchLastSorter : Sorter<Node>() {
    override fun invoke(result: TranslationResult): List<Node> =
        LeastImportTranslationUnitSorter.invoke(result).flatMap {
            val allUniqueStarters = it.allUniqueEOGStartersOrSingles
            val result = mutableListOf<Node>()
            result.addAll(allUniqueStarters.filter { it !is CatchClause })
            result.addAll(allUniqueStarters.filterIsInstance<CatchClause>())
            result
        }
}

/**
 * Represents an abstract class that enhances the graph before it is persisted. Passes can exist at
 * different levels:
 * - the overall [TranslationResult]
 * - a [Component],
 * - a [TranslationUnit], and
 * - a [EOGStarterHolder].
 *
 * A level should be chosen as granular as possible, to allow for the (future) parallel execution of
 * passes. Instead of directly subclassing this type, one of the types [TranslationResultPass],
 * [ComponentPass] or [TranslationUnitPass] must be used.
 *
 * [sort] can be used to specify the order in which the Pass will visit/process the nodes.
 */
sealed class Pass<T : Node>(final override val ctx: TranslationContext, val sort: Sorter<T>) :
    Consumer<T>, ContextProvider, RawNodeTypeProvider<Nothing>, ScopeProvider {

    var name: String
        protected set

    val config: TranslationConfiguration = ctx.config
    val scopeManager: ScopeManager = ctx.scopeManager
    val typeManager: TypeManager = ctx.typeManager

    init {
        name = this.javaClass.name
    }

    /**
     * The current [Scope] of the [scopeManager]. Please note, that each pass is responsible for
     * actually setting the correct scope within the [scopeManager], e.g., by using the
     * [ScopedWalker].
     */
    override val scope: Scope?
        get() = scopeManager.currentScope

    /** This method is called for each "target" that is passed to the pass. */
    abstract fun cleanup()

    /**
     * This method is called after all targets have been processed. It can be used to do some
     * cleanup of static fields, e.g., in companion objects.
     */
    open fun finalCleanup() {}

    /**
     * Checks, if the pass requires a specific [LanguageTrait] and if the current target of the pass
     * has this trait.
     *
     * @return true, if the pass does not require a specific language trait or if it matches the
     *   [RequiresLanguageTrait].
     */
    fun runsWithLanguageTrait(language: Language<*>?): Boolean {
        if (language == null) {
            return true
        }

        val requiresLanguageTraits = this::class.findAnnotations<RequiresLanguageTrait>()
        for (requiresLanguageTrait in requiresLanguageTraits) {
            if (!language::class.isSubclassOf(requiresLanguageTrait.value)) {
                return false
            }
        }

        return true
    }

    /**
     * Checks, if the pass requires a specific [Language] and if the current target of the pass has
     * that language. If multiple [RequiresLanguage] annotations are present, the pass will run if
     * the target's language matches *any* of them (OR logic).
     *
     * @return true, if the pass does not require a specific language or if the target's language
     *   matches any of the [RequiresLanguage] annotations.
     */
    fun runsWithTargetLanguage(language: Language<*>?): Boolean {
        val requiresLanguages = this::class.findAnnotations<RequiresLanguage>()
        if (requiresLanguages.isEmpty()) {
            return true
        }

        if (language == null) {
            return false
        }

        // Return true if the language is one of the required languages - or if it is one of the
        // multiple languages
        return if (language is MultipleLanguages) {
            requiresLanguages.any { language::class.isSubclassOf(it.value) }
        } else {
            requiresLanguages.any { language::class.isSubclassOf(it.value) }
        }
    }

    companion object {
        val log: Logger = LoggerFactory.getLogger(Pass::class.java)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : PassConfiguration> passConfig(): T? {
        return this.config.passConfigurations[this::class] as? T
    }

    override fun toString(): String {
        val builder =
            ToStringBuilder(this, Node.TO_STRING_STYLE).append("pass", this::class.simpleName)

        if (this::class.softDependencies.isNotEmpty()) {
            builder.append("soft dependencies:", this::class.softDependencies.map { it.simpleName })
        }

        if (this::class.hardDependencies.isNotEmpty()) {
            builder.append("hard dependencies:", this::class.hardDependencies.map { it.simpleName })
        }

        if (this::class.softExecuteBefore.isNotEmpty()) {
            builder.append(
                "execute before (soft): ",
                this::class.softExecuteBefore.map { it.simpleName },
            )
        }

        if (this::class.hardExecuteBefore.isNotEmpty()) {
            builder.append(
                "execute before (hard): ",
                this::class.hardExecuteBefore.map { it.simpleName },
            )
        }

        if (this::class.isFirstPass) {
            builder.append("firstPass")
        }

        if (this::class.isLastPass) {
            builder.append("lastPass")
        }

        if (this::class.isLatePass) {
            builder.append("latePass")
        }

        return builder.toString()
    }
}

/**
 * Executes the passes of [ctx] sequentially, driving off [TranslationResult.executionPlan] when one
 * is present. This also takes care of re-running passes using the [markDirty] / [markClean] system.
 *
 * When [TranslationResult.executionPlan] is set, the queue is seeded from the plan's
 * [ExecutionPlan.remainingPassSteps] instead of the full
 * [TranslationConfiguration.registeredPasses]. This is what makes resume work: a plan deserialized
 * from a snapshot already carries [StepState.DONE] markers, so only the not-yet-run passes execute.
 * Each step's [PassStep.state] is updated as it runs, and dirty re-injection appends a new
 * [StepState.PENDING] step for the re-run — so the plan is also an execution log: the number of
 * times a pass ran is the number of its [StepState.DONE] steps.
 *
 * If no execution plan is present (e.g. a [TranslationResult] not created via
 * [TranslationManager.analyze]), one is built from the config so that the pass set and ordering are
 * the same as today.
 */
fun executePassesSequentially(
    ctx: TranslationContext,
    result: TranslationResult,
    executedFrontends: Set<LanguageFrontend<*, *>>,
    callbacks: Collection<TranslationProgressCallback>? = null,
) {
    // Ensure an execution plan exists. When resuming from a serialized snapshot, the plan (with
    // its DONE markers) is already attached; otherwise build a fresh one from the config.
    val plan =
        result.executionPlan
            ?: ExecutionPlan.fromConfig(ctx.config).also { result.executionPlan = it }

    // Seed the queue from the remaining steps. When starting fresh these are all PENDING; when
    // resuming they are the not-yet-DONE suffix of the plan.
    val queue = ArrayDeque<PassStep>()
    queue.addAll(plan.remainingPassSteps)

    while (queue.isNotEmpty()) {
        val step = queue.removeFirst()
        val pass = step.pass

        // Check, if we pass the max executions. Count how many times this pass has already run to
        // completion (its DONE steps); the count is part of the storable plan, so a resumed run
        // keeps counting from where it left off.
        val numExec = plan.executedCount(pass)
        if (numExec >= ctx.config.maxPassExecutions) {
            TranslationManager.log.warn("Pass {} reached max executions, skipping", pass.simpleName)
            step.state = StepState.SKIPPED
            result.assume(
                AssumptionType.CompletenessAssumption,
                "We assume that after $numExec repeated executions of the ${pass.simpleName} no new information is obtained and skip further executions.",
            )
            continue
        }

        // Check if the caller requested a stop *before* this pass occurrence. Unlike cancellation,
        // this is a graceful stop: isCancelled is NOT set, the pass does NOT run, and the result
        // can be serialized and resumed later via
        // [de.fraunhofer.aisec.cpg.TranslationManager.resume]. The step stays PENDING so a resume
        // re-evaluates it.
        val sp = ctx.config.stopPoint
        if (
            sp is TranslationPoint.BeforePass &&
                step.passClassName == sp.pass.java.name &&
                plan.executedCount(step.pass) + 1 == sp.occurrence
        ) {
            TranslationManager.log.info(
                "Translation stopped at requested point: before pass {} (occurrence {})",
                sp.pass.simpleName,
                sp.occurrence,
            )
            break
        }

        // Execute it
        step.state = StepState.RUNNING
        executePass(pass, ctx, result, executedFrontends, callbacks)
        step.state = StepState.DONE

        // After each pass execution, identify "dirty" nodes and identify which passes
        // should be run afterward. This must happen *before* the AfterPass translation point
        // check below:
        // dirty re-injections are appended as PENDING PassSteps to the (persistable) plan, so they
        // survive serialization and are re-evaluated on resume. If we broke before this, the
        // dirty entries (which are @DoNotPersist) would be lost on serialize, and passes that
        // should have been re-scheduled would silently be skipped after resume.
        val scheduledPasses = result.dirtyNodes.values.flatten()
        for (scheduledPass in scheduledPasses) {
            // If the pass is already in the queue, ignore it
            if (queue.any { it.pass == scheduledPass }) {
                continue
            }

            // Append a new execution entry for the re-run (one [PassStep] per execution attempt,
            // so the plan doubles as an execution log). A dirty pass that wasn't part of the
            // configured plan (e.g. an extra pass injected by a tool) simply gets its first entry
            // here.
            val dirtyStep = PassStep(scheduledPass.java.name)
            plan.passSteps.add(dirtyStep)
            queue.addFirst(dirtyStep)
        }

        // Check if the caller requested a stop *after* this pass occurrence. Unlike cancellation,
        // this is a graceful stop: isCancelled is NOT set, so the result can be serialized and
        // resumed later via [de.fraunhofer.aisec.cpg.TranslationManager.resume]. This check is
        // intentionally placed *after* dirty-node processing so that dirty re-injections are
        // already recorded as PENDING steps in the plan and survive serialization.
        val spAfter = ctx.config.stopPoint
        if (
            spAfter is TranslationPoint.AfterPass &&
                step.passClassName == spAfter.pass.java.name &&
                plan.executedCount(step.pass) == spAfter.occurrence
        ) {
            TranslationManager.log.info(
                "Translation stopped at requested point: after pass {} (occurrence {})",
                spAfter.pass.simpleName,
                spAfter.occurrence,
            )
            break
        }

        if (result.isCancelled) {
            TranslationManager.log.warn("Analysis interrupted, stopping Pass evaluation")
            break
        }
    }
}

/**
 * Creates a new [Pass] (based on [cls]) and executes it sequentially on all target nodes of
 * [result].
 *
 * Depending on the type of pass, this will either execute the pass directly on the overall result
 * (in case of a [TranslationUnitPass]) or loop through each component or through each translation
 * unit. The individual loop elements become the "target" of the execution of [consumeTarget].
 */
@Suppress("USELESS_CAST")
fun executePass(
    cls: KClass<out Pass<out Node>>,
    ctx: TranslationContext,
    result: TranslationResult,
    executedFrontends: Collection<LanguageFrontend<*, *>>,
    callbacks: Collection<TranslationProgressCallback>? = null,
) {
    val bench = Benchmark(cls.java, "Executing Pass", false, result)

    // This is a bit tricky but actually better than other reflection magic. We are creating a
    // "prototype" instance of our pass class, so we can deduce certain type information more
    // easily.
    val prototype =
        cls.primaryConstructor?.call(ctx)
            ?: throw TranslationException("Could not create prototype pass")

    // Collect our "targets" based on the type and granularity of the pass and consume them by the
    // pass.
    when (prototype) {
        is TranslationResultPass ->
            consumeTargets(
                (prototype as TranslationResultPass)::class,
                ctx,
                prototype.sort(result),
                result,
                callbacks,
            )
        is ComponentPass ->
            consumeTargets(
                (prototype as ComponentPass)::class,
                ctx,
                prototype.sort(result),
                result,
                callbacks,
            )
        is TranslationUnitPass ->
            consumeTargets(
                (prototype as TranslationUnitPass)::class,
                ctx,
                // Execute them in the "sorted" order (if available)
                prototype.sort(result),
                result,
                callbacks,
            )
        is EOGStarterPass -> {
            consumeTargets(
                (prototype as EOGStarterPass)::class,
                ctx,
                if (prototype.orderDependencies) {
                    orderEOGStartersBasedOnDependencies(prototype.sort(result))
                } else {
                    prototype.sort(result)
                },
                result,
                callbacks,
            )
        }
    }

    prototype.finalCleanup()
    bench.stop()
}

/**
 * This function is a wrapper around [consumeTarget] to apply it to all [targets]. This is primarily
 * needed because of the very delicate type inference work of the Kotlin compiler.
 *
 * The individual targets will be consumed sequentially.
 */
inline fun <reified T : Node> consumeTargets(
    cls: KClass<out Pass<T>>,
    ctx: TranslationContext,
    targets: Collection<T>,
    result: TranslationResult,
    callbacks: Collection<TranslationProgressCallback>? = null,
) {
    targets.forEach { consumeTarget(cls, ctx, it) }
    callbacks?.forEach { callback ->
        runCatching { callback.afterPass(cls, ctx, result, targets) }
            .onFailure {
                log.warn(
                    "Progress callback {} failed after pass {}",
                    callback::class.simpleName ?: callback.javaClass.simpleName,
                    cls.simpleName,
                    it,
                )
            }
    }
}

/**
 * This function creates a new [Pass] object, based on the class specified in [cls] and consumes the
 * [target] with the pass. The target type depends on the type of pass, e.g., a [TranslationUnit] or
 * a whole [Component]. When passes are executed in parallel, different instances of the same [Pass]
 * class are executed at the same time (on different [target] nodes) using this function.
 */
inline fun <reified T : Node> consumeTarget(
    cls: KClass<out Pass<T>>,
    ctx: TranslationContext,
    target: T,
): Pass<T>? {
    val language = target.language

    val realClass = checkForReplacement(cls, language, ctx.config)

    val pass = realClass.primaryConstructor?.call(ctx)
    if (
        pass != null &&
            pass.runsWithLanguageTrait(language) &&
            pass.runsWithTargetLanguage(language)
    ) {
        pass.accept(target)
        pass.cleanup()
        return pass
    }

    return null
}

/**
 * Checks, whether the specified pass has a replacement configured in [config] for the given
 * [language]. Currently, we only allow replacement on translation unit level, as this is the only
 * level which has a single language set.
 */
fun <T : Node> checkForReplacement(
    cls: KClass<out Pass<T>>,
    language: Language<*>?,
    config: TranslationConfiguration,
): KClass<out Pass<T>> {
    if (language == null) {
        return cls
    }

    @Suppress("UNCHECKED_CAST")
    return config.replacedPasses[Pair(cls, language::class)] as? KClass<out Pass<T>> ?: cls
}

val KClass<out Pass<*>>.isFirstPass: Boolean
    get() {
        return this.hasAnnotation<ExecuteFirst>()
    }

val KClass<out Pass<*>>.isLastPass: Boolean
    get() {
        return this.hasAnnotation<ExecuteLast>()
    }

val KClass<out Pass<*>>.isLatePass: Boolean
    get() {
        return this.hasAnnotation<ExecuteLate>()
    }

val KClass<out Pass<*>>.softDependencies: Set<KClass<out Pass<*>>>
    get() {
        return this.findAnnotations<DependsOn>().mapFilteredTo(
            mutableSetOf(),
            { it.softDependency },
        ) {
            it.value
        }
    }

val KClass<out Pass<*>>.hardDependencies: Set<KClass<out Pass<*>>>
    get() {
        return this.findAnnotations<DependsOn>().mapFilteredTo(
            mutableSetOf(),
            { !it.softDependency },
        ) {
            it.value
        }
    }

val KClass<out Pass<*>>.softExecuteBefore: Set<KClass<out Pass<*>>>
    get() {
        return this.findAnnotations<ExecuteBefore>().mapFilteredTo(
            mutableSetOf(),
            { it.softDependency },
        ) {
            it.other
        }
    }

val KClass<out Pass<*>>.briefDescription: String
    get() {
        return this.findAnnotations<Description>().singleOrNull()?.briefDescription ?: ""
    }

val KClass<out Pass<*>>.hardExecuteBefore: Set<KClass<out Pass<*>>>
    get() {
        return this.findAnnotations<ExecuteBefore>().mapFilteredTo(
            mutableSetOf(),
            { !it.softDependency },
        ) {
            it.other
        }
    }

/**
 * Mark the node as dirty for the given pass. This is used to mark nodes that have been changed and
 * need to be re-analyzed by a specific pass. The pass is specified by the type parameter [T].
 */
inline fun <reified T : Pass<*>> Node.markDirty() {
    translationResult?.markDirty(this, T::class)
}

/**
 * Mark the node as clean from the invoked pass. This is used to mark nodes that have been analyzed
 * and do not need to be re-analyzed anymore. The pass is specified by the context parameter.
 */
context(pass: Pass<*>)
fun Node.markClean() {
    translationResult?.markClean(this, pass::class)
}
