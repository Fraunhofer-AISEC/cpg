/*
 * Copyright (c) 2023, Fraunhofer AISEC. All rights reserved.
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

import com.fasterxml.jackson.annotation.JsonIdentityInfo
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonMerge
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.ObjectIdGenerators
import de.fraunhofer.aisec.cpg.TranslationManager.AdditionalSource
import de.fraunhofer.aisec.cpg.TranslationManager.Companion.log
import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.frontends.LanguageFrontend
import de.fraunhofer.aisec.cpg.graph.Component
import de.fraunhofer.aisec.cpg.graph.ContextProvider
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.persistence.DoNotPersist
import java.io.File
import java.util.IdentityHashMap

/**
 * The translation context holds all necessary managers and configurations needed during the
 * translation process.
 */
@DoNotPersist
@JsonIdentityInfo(generator = ObjectIdGenerators.UUIDGenerator::class, property = "@id")
open class TranslationContext(

    /** The configuration for this translation. */
    @JsonMerge val config: TranslationConfiguration = TranslationConfiguration.builder().build(),

    /**
     * The type manager is responsible for managing type information. Currently, we have one
     * instance of a [TypeManager] for the overall [TranslationResult].
     */
    val typeManager: TypeManager = TypeManager(),
) : ContextProvider {
    /**
     * Some frontends need access to the current [Component] we are currently processing. Note: for
     * the [TranslationResult.finalCtx] this may either be null or the last component analyzed.
     */
    var currentComponent: Component? = null
    /**
     * The scope manager which comprises the complete translation result. In case of sequential
     * parsing, this scope manager is passed to the individual frontends one after another. In case
     * of sequential parsing, individual scope managers will be passed to each language frontend
     * (through individual contexts) and then finally merged into a final one.
     */
    var scopeManager: ScopeManager = ScopeManager(this)

    /** Backing store of [callNameOccurrences], populated lazily, one entry per [Component]. */
    private val componentCallNameOccurrences = IdentityHashMap<Component, Map<Name, Int>>()

    /**
     * How many [Call] nodes with the given [name] exist anywhere in [component]. Used by the
     * inference heuristics (see [de.fraunhofer.aisec.cpg.passes.inference.tryMethodInference]) to
     * answer "is this name called from more than one place?", which is a hint that it is a global
     * function rather than a method invoked on an implicit receiver.
     *
     * The per-component histogram is computed on first access and then reused. This matters a great
     * deal: the question is asked once per unresolved call, and answering it by walking the
     * component's AST every time (which is what the callers used to do) is quadratic in the size of
     * the program - on a large C/C++ code base, with its many unresolvable calls into headers that
     * were never parsed, that single lookup dominated the entire
     * [de.fraunhofer.aisec.cpg.passes.SymbolResolver] in both runtime and allocation.
     *
     * The histogram is a snapshot taken when the first question for [component] is asked, so [Call]
     * nodes created *afterwards* (e.g. an [de.fraunhofer.aisec.cpg.graph.expressions.OperatorCall]
     * replacing an operator during symbol resolution) are not reflected in it. That is deliberate
     * and harmless here: the heuristic only distinguishes "called from one place" from "called from
     * several", and the calls synthesized during resolution carry operator names that this
     * particular heuristic is never consulted for.
     */
    fun callNameOccurrences(component: Component?, name: Name): Int {
        if (component == null) {
            return 0
        }

        // Guarded because this [TranslationContext] is shared: passes run sequentially today, but
        // the pass infrastructure explicitly provides for running them in parallel, and a racing
        // `getOrPut` on a plain [IdentityHashMap] does not merely return a stale count - it can
        // corrupt the table. Building the histogram twice under contention would be wasteful but
        // harmless, so holding the lock across it keeps this simple.
        val occurrences =
            synchronized(componentCallNameOccurrences) {
                componentCallNameOccurrences.getOrPut(component) {
                    val counts = mutableMapOf<Name, Int>()
                    for (call in component.calls) {
                        counts[call.name] = (counts[call.name] ?: 0) + 1
                    }
                    counts
                }
            }

        return occurrences[name] ?: 0
    }

    /**
     * Set of files, that are available for additional analysis. They are not the primary subjects
     * of analysis but are available to the language frontend. The files are obtained by expanding
     * the paths in [TranslationConfiguration.includePaths]. This is done by
     * [TranslationManager.runFrontends].
     *
     * The frontend can decide to add some of the contained files to [importedSources] which will
     * get them translated into the final graph by the [TranslationManager].
     */
    var additionalSources: MutableSet<AdditionalSource> = mutableSetOf()

    /**
     * The additional sources from the [additionalSources] chosen to be analyzed along with the code
     * under analysis. The language frontends are supposed to fill this list, e.g. by analyzing the
     * import statements of the analyzed code and deciding which sources contain relevant symbols.
     */
    var importedSources: MutableSet<AdditionalSource> = mutableSetOf()

    /**
     * The set of languages available in this translation context. We store this information here
     * because we want to ensure that we only have one instance of a language per
     * [TranslationResult].
     */
    val availableLanguages: List<Language<*>> = createAvailableLanguages()

    /**
     * Returns the single available language of the given type [T] or null if no such language is
     * available.
     */
    inline fun <reified T : Language<*>> availableLanguage(): T? {
        return availableLanguages.filterIsInstance<T>().singleOrNull()
    }

    /**
     * Creates a list of available [Language] nodes based on the registered languages in the
     * [TranslationConfiguration.languages].
     */
    private fun createAvailableLanguages(): List<Language<*>> {
        // We need to initialize the available languages out of the context
        return config.languages.mapNotNull {
            val language = it.constructors.firstOrNull()?.call()
            if (language == null) {
                log.error("Could not create language instance for {}", it.simpleName)
            } else {
                language.profileTypes = buildMap {
                    config.profiles.forEach { profile -> putAll(profile.builtInTypes(language)) }
                }
            }
            language
        }
    }

    /**
     * This extension function returns an appropriate [Language] for this [File] based on the
     * [availableLanguages], which in turn are based on the registered file extensions of
     * [TranslationConfiguration.languages]. It will emit a warning if multiple languages are
     * registered for the same extension (and the first one that was registered will be returned).
     */
    internal val File.language: Language<*>?
        get() {
            val languages = availableLanguages.filter { it.handlesFile(this) }

            // Two languages can legitimately claim the same file extension when one of them *is*
            // the other, extended: the prime example is C and C++, where CPPLanguage derives from
            // CLanguage and `.h` is a valid header extension for both. Picking whichever happens to
            // be registered first would be arbitrary, and in that particular case usually wrong:
            // a `.h` file in a project that also contains C++ is in practice a C++ header, and
            // treating it as plain C robs it of the traits that distinguish the two (function
            // overloading, templates, classes, implicit receivers, ...) even though it is parsed
            // with the C++ parser anyway. We therefore let the most specific (most derived)
            // language win, which degrades gracefully: if only CLanguage is registered, a `.h`
            // file still gets it.
            val mostSpecific =
                languages.filter { candidate ->
                    languages.none { other ->
                        other !== candidate && candidate.javaClass.isAssignableFrom(other.javaClass)
                    }
                }

            if (mostSpecific.size > 1) {
                log.warn(
                    "Multiple unrelated languages match for file extension ${this.extension}, the first registered language will be used."
                )
            }
            return mostSpecific.firstOrNull()
        }

    @get:JsonIgnore
    override val ctx: TranslationContext
        get() = this

    /**
     * This is a special [TranslationContext] that is used when no translation context is available.
     * This MUST only be used internally. It primarily serves one use-case: We need to gather
     * certain metadata information about a [Language] inside the [TranslationConfiguration].
     * Therefore, we need to instantiate the language, but we do not have a translation context
     * available at that point. This is why we use this special [EmptyTranslationContext] in the
     * [TranslationConfiguration] to instantiate the language. This language instance is then not
     * used after the config is built.
     */
    internal object EmptyTranslationContext : TranslationContext()

    /**
     * The set of language frontends that were executed during translation. These hold parsing state
     * (handlers, dialects, AST caches) that is not graph metadata and cannot be round-tripped
     * through JSON (some frontends depend on third-party parser libraries such as Eclipse CDT).
     * Instead, only the frontend's [Language] is persisted (see [executedFrontendLanguages]) and
     * the frontend is reinstantiated on deserialization via [Language.newFrontend].
     */
    @get:JsonIgnore val executedFrontends = mutableSetOf<LanguageFrontend<*, *>>()

    /**
     * The [Language] nodes of [executedFrontends], serialized as `@id` references so the frontends
     * can be reinstantiated on deserialization. Each [Language] is already a [Node] in the graph,
     * so Jackson emits a bare object-id string rather than a full object. The read path resolves
     * these ids and calls [Language.newFrontend] (see [relinkTranslationContext]).
     */
    @get:JsonProperty("executedFrontendLanguages")
    val executedFrontendLanguages: List<Language<*>>
        get() = executedFrontends.map { it.language }
}
