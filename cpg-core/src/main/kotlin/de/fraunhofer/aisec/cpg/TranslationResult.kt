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
package de.fraunhofer.aisec.cpg

import de.fraunhofer.aisec.cpg.TranslationResult.Companion.DEFAULT_APPLICATION_NAME
import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.frontends.LanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.multiLanguage
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.edges.ast.astEdgesOf
import de.fraunhofer.aisec.cpg.graph.edges.unwrapping
import de.fraunhofer.aisec.cpg.helpers.MeasurementHolder
import de.fraunhofer.aisec.cpg.helpers.StatisticsHolder
import de.fraunhofer.aisec.cpg.helpers.toIdentitySet
import de.fraunhofer.aisec.cpg.passes.ImportDependencies
import de.fraunhofer.aisec.cpg.passes.ImportResolver
import de.fraunhofer.aisec.cpg.passes.Pass
import de.fraunhofer.aisec.cpg.passes.PassExecutionMarks
import de.fraunhofer.aisec.cpg.passes.executePassesSequentially
import de.fraunhofer.aisec.cpg.passes.markClean
import de.fraunhofer.aisec.cpg.passes.markDirty
import de.fraunhofer.aisec.cpg.persistence.Convert
import de.fraunhofer.aisec.cpg.persistence.DoNotPersist
import de.fraunhofer.aisec.cpg.persistence.Relationship
import de.fraunhofer.aisec.cpg.persistence.converters.TranslationStatsConverter
import de.fraunhofer.aisec.cpg.processing.strategy.Strategy
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/**
 * The global (intermediate) result of the translation. A [LanguageFrontend] will initially populate
 * it and a [Pass] can extend it.
 */
class TranslationResult(
    /**
     * A reference to our [TranslationManager]. Exposed so that callers holding only a
     * [TranslationResult] can still reach [TranslationManager.addSource] without separately keeping
     * track of the [TranslationManager] that produced it.
     */
    @DoNotPersist val translationManager: TranslationManager,
    /**
     * The final [TranslationContext] of this translation result. Currently, for parallel
     * processing, we are creating one translation context for each parsed file (containing a
     * dedicated [ScopeManager] each). This property will contain the final, merged context.
     */
    var finalCtx: TranslationContext,
) : AstNode(), StatisticsHolder, ContextProvider {

    @Relationship("COMPONENTS") val componentEdges = astEdgesOf<Component>()
    /**
     * Entry points to the CPG: "SoftwareComponent" refer to programs, application, other "bundles"
     * of software.
     */
    val components by unwrapping(TranslationResult::componentEdges)

    /**
     * The import dependencies of [Component] nodes of this translation result. The preferred way to
     * access this is via [Strategy.COMPONENTS_LEAST_IMPORTS].
     */
    @DoNotPersist
    @PopulatedByPass(ImportResolver::class)
    var componentDependencies: ImportDependencies<Component>? = null

    /** Contains all languages considered in the translation process. */
    @DoNotPersist val usedLanguages = mutableSetOf<Language<*>>()

    /**
     * Scratch storage that can be used by passes to store additional information in this result.
     * Callers must ensure that keys are unique. It is recommended to prefix them with the class
     * name of the Pass.
     *
     * @return the scratch storage
     */
    /** A free-for-use HashMap where passes can store whatever they want. */
    val scratch: MutableMap<String, Any> = ConcurrentHashMap()

    /**
     * A free-for-use collection of unique nodes. Nodes stored here will be exported to Neo4j, too.
     */
    val additionalNodes = mutableSetOf<Node>()

    override val benchmarks: MutableSet<MeasurementHolder> = LinkedHashSet()

    val isCancelled: Boolean
        get() = translationManager.isCancelled()

    /**
     * True if this [TranslationResult] was produced by a [TranslationManager.analyze] run with
     * [TranslationConfiguration.disableCleanup] enabled, meaning [finalCtx] (and its
     * [ScopeManager]) are still live and usable, e.g. by
     * [de.fraunhofer.aisec.cpg.TranslationManager.addSource]. Set by [TranslationManager] itself;
     * not meant to be mutated by callers.
     */
    @DoNotPersist var isLive: Boolean = false

    @Convert(TranslationStatsConverter::class) var stats = TranslationStats()

    /**
     * Checks if only a single software component has been analyzed and returns its translation
     * units. For multiple software components, it aggregates the results.
     *
     * @return the list of all translation units.
     */
    @Deprecated(message = "translation units of individual components should be accessed instead")
    @DoNotPersist
    val translationUnits: List<TranslationUnit>
        get() {
            if (components.size == 1) {
                return Collections.unmodifiableList(components[0].translationUnits)
            }
            val result: MutableList<TranslationUnit> = ArrayList()
            for (sc in components) {
                result.addAll(sc.translationUnits)
            }
            return result
        }

    /**
     * Adds the [tu] to the component with the name of [DEFAULT_APPLICATION_NAME]. If no such
     * component exists, an error is displayed.
     *
     * Note: In general, it is better idea to directly add the translation unit to the specific
     * component.
     *
     * @param tu The translation unit to add.
     */
    @Deprecated(
        """This should not be used anymore. Instead, the corresponding component should be
        selected and the translation unit should be added there."""
    )
    @Synchronized
    fun addTranslationUnit(tu: TranslationUnit) {
        val application = components[DEFAULT_APPLICATION_NAME]
        if (application == null) {
            // No application component exists, but it should be since it is automatically created
            // by the configuration, so something is wrong
            log.error("No application component found. This should not happen.")
        } else {
            application.addTranslationUnit(tu)
        }
    }

    /**
     * Add a [Component] to this translation result in a thread safe way.
     *
     * @param sc The software component to add
     */
    @Synchronized
    fun addComponent(sc: Component) {
        components.add(sc)
    }

    override fun addBenchmark(b: MeasurementHolder) {
        benchmarks.add(b)
    }

    override val translatedFiles: List<String>
        get() {
            val result: MutableList<String> = ArrayList()
            components.forEach { sc: Component ->
                result.addAll(sc.translationUnits.map(TranslationUnit::name).map(Name::toString))
            }
            return result
        }

    override val config: TranslationConfiguration
        get() = finalCtx.config

    override var language: Language<*>
        get() {
            return multiLanguage()
        }
        set(_) {}

    override val ctx: TranslationContext
        get() = finalCtx

    companion object {
        const val SOURCE_LOCATIONS_TO_FRONTEND = "sourceLocationsToFrontend"
        const val DEFAULT_APPLICATION_NAME = "application"
    }

    /**
     * A map of nodes that are dirty for a specific pass. This is used to track which nodes need to
     * be reprocessed again by a specific pass. The function [executePassesSequentially] will use
     * this in order to populate the queue of passes accordingly.
     *
     * Users should not access this directly, but rather use the [markDirty] and [markClean] methods
     * or the [Node.markDirty] and [Node.markClean] extension function.
     */
    @DoNotPersist val dirtyNodes = IdentityHashMap<Node, MutableList<KClass<out Pass<*>>>>()

    /**
     * Marks a node as dirty for a specific pass. This is used to indicate that the node needs to be
     * reprocessed by the specified pass.
     */
    fun markDirty(node: Node, pass: KClass<out Pass<*>>) {
        val passes = dirtyNodes.computeIfAbsent(node) { mutableListOf() }
        // Dedup on insert: multiple, independent call sites may mark the same node dirty for the
        // same pass in one go (e.g. a node that is both newly added and the caller of a
        // just-cleaned-up stale call). Without this, a single markClean call would only remove one
        // of the duplicate entries, leaving the node permanently (and incorrectly) dirty.
        if (pass !in passes) {
            passes.add(pass)
        }
    }

    /**
     * Marks a node as clean for a specific pass. This is used to indicate that the node was
     * reprocessed by the specified pass anymore.
     */
    fun markClean(node: Node, pass: KClass<out Pass<*>>) {
        dirtyNodes.computeIfAbsent(node) { mutableListOf() }.remove(pass)
    }

    /** The [PassExecutionMarks] of the passes currently executing, see [passExecutionMarks]. */
    @DoNotPersist
    private val passExecutionMarks = HashMap<KClass<out Pass<*>>, PassExecutionMarks>()

    /**
     * Returns the [PassExecutionMarks] of the current execution of [pass]. The first call during an
     * execution creates them, so the nodes dirty for [pass] at that point count as processed by it;
     * a pass should therefore call this before it processes its first target. The pass driver
     * applies the marks after the execution (see [startPassExecution], [finishPassExecution]).
     */
    fun passExecutionMarks(pass: KClass<out Pass<*>>): PassExecutionMarks =
        synchronized(passExecutionMarks) {
            passExecutionMarks.getOrPut(pass) {
                PassExecutionMarks(
                    dirtyNodes.entries
                        .filter { (_, passes) -> pass in passes }
                        .map { it.key }
                        .toIdentitySet()
                )
            }
        }

    /**
     * Discards the [PassExecutionMarks] of [pass] that an execution left behind without being
     * finished by [finishPassExecution], e.g., because it threw or ran outside of a pass driver.
     */
    internal fun startPassExecution(pass: KClass<out Pass<*>>) {
        synchronized(passExecutionMarks) { passExecutionMarks.remove(pass) }
    }

    /**
     * Ends the current execution of [pass], if it used [passExecutionMarks]: removes the marks for
     * [pass] that it processed, then sets the ones requested via
     * [PassExecutionMarks.markDirtyAfterwards]. A node in both stays dirty.
     */
    internal fun finishPassExecution(pass: KClass<out Pass<*>>) {
        val marks = synchronized(passExecutionMarks) { passExecutionMarks.remove(pass) } ?: return
        marks.processed.forEach { markClean(it, pass) }
        marks.toMarkDirty.forEach { markDirty(it, pass) }
    }
}
