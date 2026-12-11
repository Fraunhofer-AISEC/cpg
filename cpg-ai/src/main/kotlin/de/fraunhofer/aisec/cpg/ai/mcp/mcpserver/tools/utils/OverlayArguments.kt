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
package de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils

import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.isSuperclassOf

/**
 * The names of the constructor parameter of an operation that takes the concept it belongs to, in
 * both generated ontology classes and hand-written ones.
 */
internal val LINKED_CONCEPT_PARAMETERS = setOf("linkedConcept", "concept")

/** The class of the concept an operation class belongs to, from its single constructor. */
internal fun KClass<*>.linkedConceptClass(): KClass<*>? =
    constructors
        .singleOrNull()
        ?.parameters
        ?.firstOrNull { it.name in LINKED_CONCEPT_PARAMETERS }
        ?.type
        ?.classifier as? KClass<*>

/**
 * Builds the complete constructor arguments of the concept or operation class [cls] (except
 * `underlyingNode`) from the textual [given] arguments:
 * - the concept of an operation ([concept]) is passed to its `linkedConcept`/`concept` parameter,
 * - nodes are given by their ID, lists of nodes as comma-separated IDs,
 * - concepts by the ID of the node they are attached to (the concept of the parameter's type on
 *   it),
 * - enum constants by their name, and numbers and booleans as text.
 *
 * Parameters that are not given keep their default value or, if they are nullable, become `null`.
 *
 * @throws IllegalArgumentException if a required parameter is missing or a value does not fit.
 */
fun CpgSession.constructorArgumentsFor(
    cls: KClass<*>,
    given: Map<String, String>,
    concept: Concept? = null,
): Map<String, Any?> {
    val constructor =
        cls.constructors.singleOrNull()
            ?: throw IllegalArgumentException(
                "${cls.simpleName} does not have exactly one constructor"
            )
    val arguments = mutableMapOf<String, Any?>()
    for (parameter in constructor.parameters) {
        val name = parameter.name ?: continue
        if (name == "underlyingNode") continue
        val value = given[name]
        when {
            value != null -> arguments[name] = convert(value, parameter.type, name)
            name in LINKED_CONCEPT_PARAMETERS && concept != null -> arguments[name] = concept
            parameter.isOptional -> {}
            parameter.type.isMarkedNullable -> arguments[name] = null
            parameter.type.classifier == List::class ||
                parameter.type.classifier == MutableList::class ->
                arguments[name] = mutableListOf<Any?>()
            else ->
                throw IllegalArgumentException(
                    "${cls.simpleName} needs the argument '$name' (${parameter.type})"
                )
        }
    }
    return arguments
}

private fun CpgSession.convert(value: String, type: KType, name: String): Any? {
    val classifier =
        type.classifier as? KClass<*>
            ?: throw IllegalArgumentException("Unsupported type of argument '$name': $type")
    return when {
        classifier == String::class -> value
        classifier == Int::class -> value.toInt()
        classifier == Long::class -> value.toLong()
        classifier == Double::class -> value.toDouble()
        classifier == Boolean::class -> value.toBooleanStrict()
        classifier.java.isEnum ->
            classifier.java.enumConstants.firstOrNull { (it as Enum<*>).name.equals(value, true) }
                ?: throw IllegalArgumentException(
                    "'$value' is not a value of ${classifier.simpleName}"
                )
        Concept::class.isSuperclassOf(classifier) ->
            findNodeById(value)?.overlays?.firstOrNull { classifier.isInstance(it) }
                ?: throw IllegalArgumentException(
                    "No ${classifier.simpleName} on node $value for argument '$name'"
                )
        Node::class.isSuperclassOf(classifier) ->
            findNodeById(value)
                ?: throw IllegalArgumentException("Node $value for argument '$name' not found")
        classifier == List::class || classifier == MutableList::class ->
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { findNodeById(it) }
        else -> throw IllegalArgumentException("Unsupported type of argument '$name': $type")
    }
}
