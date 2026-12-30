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
package de.fraunhofer.aisec.cpg.graph

import com.fasterxml.jackson.annotation.JsonIgnore
import de.fraunhofer.aisec.cpg.frontends.NoLanguage
import de.fraunhofer.aisec.cpg.graph.edges.overlay.OverlayEdge
import de.fraunhofer.aisec.cpg.graph.edges.overlay.OverlaySingleEdge
import de.fraunhofer.aisec.cpg.graph.edges.unwrapping
import de.fraunhofer.aisec.cpg.persistence.Relationship
import java.util.Objects

/**
 * Represents an extra node added to the CPG. These nodes can live next to the regular nodes,
 * typically having shared edges to extend the original graph.
 */
abstract class OverlayNode() : Node() {

    init {
        this.language = NoLanguage
    }

    @Relationship(value = "OVERLAY", direction = Relationship.Direction.INCOMING)
    /** All [OverlayNode]s nodes are connected to an original cpg [Node] by this. */
    var underlyingNodeEdge: OverlaySingleEdge =
        OverlaySingleEdge(
            this,
            of = null,
            mirrorProperty = Node::overlayEdges,
            outgoing = false,
            onChange = this::propagateNodePropertiesFromUnderlyingNode,
        )

    @get:JsonIgnore var underlyingNode by unwrapping(OverlayNode::underlyingNodeEdge)

    /**
     * Propagates information from the [underlyingNode] into this [OverlayNode], when setting an
     * [underlyingNode] as part of an [OverlaySingleEdge.onChanged] callback in our delegated
     * property [underlyingNodeEdge].
     *
     * Note: The new [underlyingNode] is the start node of [newEdge], because our
     * [underlyingNodeEdge] is not outgoing.
     */
    private fun propagateNodePropertiesFromUnderlyingNode(
        oldEdge: OverlayEdge?,
        newEdge: OverlayEdge?,
    ) {
        val newUnderlyingNode = newEdge?.start

        code = newUnderlyingNode?.code
        location = newUnderlyingNode?.location
    }

    /**
     * Compares this [OverlayNode] to another object. We also include the [underlyingNode] in this
     * process, meaning that two overlay nodes with the equal properties will not be equal if they
     * have different underlying nodes.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        // Code and location are copied from the underlying node when it is set (see
        // propagateNodePropertiesFromUnderlyingNode), so we only compare them if both overlays
        // have them: an attached overlay is equal to an unattached one with the same properties.
        return other is OverlayNode &&
            name == other.name &&
            (code == null || other.code == null || code == other.code) &&
            (location == null || other.location == null || location == other.location) &&
            comment == other.comment &&
            isImplicit == other.isImplicit &&
            // If the underlying node is null, we don't care about it.
            (this.underlyingNode == null ||
                other.underlyingNode == null ||
                // If both have an underlying node, it should be the same one.
                this.underlyingNode == other.underlyingNode)
    }

    /**
     * Returns the hash code of this [OverlayNode].
     *
     * See [equals] for the properties that are included in this process.
     *
     * This deliberately breaks the contract of [Any.hashCode] that equal objects have equal hash
     * codes: unlike [equals], it includes the [underlyingNode] (and the location copied from it)
     * even if the other overlay has none, because [Node.id] is derived from the hash code and must
     * tell overlays of different nodes apart. An unattached overlay and an equal attached one
     * therefore have different hash codes, so compare overlays that may not be attached yet with
     * `==` and not via hash-based collections.
     */
    override fun hashCode(): Int {
        return Objects.hash(super.hashCode(), underlyingNode)
    }

    override fun startingPrevEOG(): Collection<Node> {
        return setOf()
    }
}
