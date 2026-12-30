/*
 * Copyright (c) 2024, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.graph.concepts

import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.OverlayNode

/**
 * Represents a new concept added to the CPG. This is intended for modelling "concepts" like
 * logging, files, databases. The relevant operations on this concept are modeled as [Operation]s
 * and stored in [ops].
 */
abstract class Concept(underlyingNode: Node? = null) : OverlayNode() {
    init {
        this.underlyingNode = underlyingNode
        this::class.simpleName?.let { name = Name(it) }
    }

    /**
     * All [Operation]s belonging to this concept.
     *
     * An operation is added when it is attached to its underlying node, not when it is created: by
     * the `EOGConceptPass`, by [newOperation] with `connect = true` or by [operationBuildHelper].
     */
    val ops: MutableSet<Operation> = mutableSetOf()

    /**
     * This method can be overridden to set the data flow graph (DFG) for this [Concept]. Note that
     * this must hold for all implementations of this node and that it should only use attributes of
     * this [Concept].
     *
     * Note: The default implementation does nothing.
     */
    open fun setDFG() {
        // The default implementation does nothing
    }
}
