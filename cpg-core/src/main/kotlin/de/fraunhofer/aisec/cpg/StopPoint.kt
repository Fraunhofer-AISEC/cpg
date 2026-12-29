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
import kotlin.reflect.KClass

/**
 * A targetable point in the CPG translation pipeline at which translation can stop. When set on a
 * [TranslationConfiguration] via [TranslationConfiguration.Builder.stopAfter] or
 * [TranslationConfiguration.Builder.stopBefore], the translation stops at the specified point:
 * either after a particular [LanguageFrontend] has parsed a software component ([AfterFrontend]),
 * before a particular [Pass] is about to execute ([BeforePass]), or after a particular [Pass] has
 * executed a given number of times ([AfterPass]). The result is returned early (without
 * [TranslationResult.isCancelled] being set), so it can be serialized and later resumed via
 * [TranslationManager.resume].
 *
 * This is a sealed interface for the typed API. For persistence, [TranslationPointHolder] stores
 * the same information as a plain class with a no-arg constructor and `var` fields, so it
 * round-trips through the field-based Jackson serializer (see [ExecutionPlan] for the same
 * pattern).
 */
sealed interface TranslationPoint {
    /**
     * Stop after the frontend has parsed the software component named [componentName]. If
     * [componentName] is `null`, stop after the entire frontend/parsing phase has completed.
     */
    data class AfterFrontend(val componentName: String? = null) : TranslationPoint

    /**
     * Stop before [pass] is about to execute for the [occurrence]-th time (i.e. before the
     * [occurrence]-th PENDING step for [pass] in the [ExecutionPlan] runs). Defaults to the first
     * execution ([occurrence] = 1). The pass itself does NOT run; the result reflects the graph
     * state as of just before [pass] would have executed.
     */
    data class BeforePass(val pass: KClass<out Pass<*>>, val occurrence: Int = 1) :
        TranslationPoint

    /**
     * Stop after [pass] has executed [occurrence] times (i.e. after the [occurrence]-th DONE step
     * for [pass] in the [ExecutionPlan]). Defaults to the first execution ([occurrence] = 1).
     */
    data class AfterPass(val pass: KClass<out Pass<*>>, val occurrence: Int = 1) : TranslationPoint
}

/**
 * Persistable holder for a [TranslationPoint]. Stored on [TranslationConfiguration] so that the
 * translation point round-trips through JSON serialization. Follows the same pattern as [PassStep]:
 * a plain class with a no-arg constructor and `var` fields, with the pass class stored by its
 * fully-qualified JVM name ([passClassName]) and resolved back via [Class.forName].
 *
 * The typed [TranslationPoint] is accessed via [translationPoint], which is [JsonIgnore]'d because
 * the sealed hierarchy itself is not directly serializable by the field-based Jackson reader.
 */
class TranslationPointHolder {
    /**
     * The kind of translation point: `"AfterFrontend"`, `"BeforePass"`, or `"AfterPass"`. Empty
     * means no translation point.
     */
    var type: String = ""

    /**
     * Component name for [TranslationPoint.AfterFrontend]; `null` means the whole frontend phase.
     */
    var componentName: String? = null

    /** Fully-qualified JVM name of the pass class for [TranslationPoint.AfterPass]. */
    var passClassName: String = ""

    /** Which occurrence of the pass to stop at (1-based). */
    var occurrence: Int = 1

    constructor()

    constructor(translationPoint: TranslationPoint) {
        when (translationPoint) {
            is TranslationPoint.AfterFrontend -> {
                type = "AfterFrontend"
                componentName = translationPoint.componentName
            }
            is TranslationPoint.BeforePass -> {
                type = "BeforePass"
                passClassName = translationPoint.pass.java.name
                occurrence = translationPoint.occurrence
            }
            is TranslationPoint.AfterPass -> {
                type = "AfterPass"
                passClassName = translationPoint.pass.java.name
                occurrence = translationPoint.occurrence
            }
        }
    }

    /**
     * Converts this holder back to a typed [TranslationPoint], or `null` if [type] is empty/unknown
     * or the referenced pass class cannot be found on the classpath.
     */
    @get:JsonIgnore
    val translationPoint: TranslationPoint?
        get() =
            try {
                when (type) {
                    "AfterFrontend" -> TranslationPoint.AfterFrontend(componentName)
                    "BeforePass" ->
                        @Suppress("UNCHECKED_CAST")
                        TranslationPoint.BeforePass(
                            Class.forName(passClassName).kotlin as KClass<out Pass<out Node>>,
                            occurrence,
                        )
                    "AfterPass" ->
                        @Suppress("UNCHECKED_CAST")
                        TranslationPoint.AfterPass(
                            Class.forName(passClassName).kotlin as KClass<out Pass<out Node>>,
                            occurrence,
                        )
                    else -> null
                }
            } catch (e: ClassNotFoundException) {
                org.slf4j.LoggerFactory.getLogger(TranslationPointHolder::class.java)
                    .warn(
                        "Could not resolve pass class {} for translation point type {}; ignoring translation point",
                        passClassName,
                        type,
                        e,
                    )
                null
            }
}
