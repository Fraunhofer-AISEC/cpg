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
package de.fraunhofer.aisec.cpg.test

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import kotlin.test.assertEquals

/**
 * Summary statistics for a CPG graph: total node count, total (deduplicated) edge count, and a
 * per-type histogram of node counts. Used to compare two graphs for structural similarity.
 */
data class GraphMetrics(
    val nodeCount: Int,
    val edgeCount: Int,
    val nodeTypeCounts: Map<String, Int>,
)

/**
 * Computes [GraphMetrics] for this [TranslationResult]. Nodes are gathered via
 * [allChildrenWithOverlays]. Edges are collected from every node via [edges] into an [IdentitySet]
 * so that an edge appearing on both its start and end node is counted only once.
 */
fun TranslationResult.metrics(): GraphMetrics {
    val nodes = allChildrenWithOverlays<Node>()
    val edges = IdentitySet<Edge<*>>()
    nodes.forEach { node -> edges.addAll(node.edges<Edge<*>>()) }
    val typeCounts = nodes.groupingBy { it::class.simpleName ?: "Unknown" }.eachCount()
    return GraphMetrics(nodes.size, edges.size, typeCounts)
}

/**
 * Asserts that [expected] and [actual] have the same node count, edge count, and per-type node
 * distribution. This is a structural comparison — it does not check edge semantics, but it is
 * sufficient to verify that a stopped-and-resumed translation produces the same graph as a one-shot
 * translation.
 */
fun assertGraphSimilar(expected: GraphMetrics, actual: GraphMetrics, message: String? = null) {
    val prefix = if (message != null) "$message: " else ""
    assertEquals(expected.nodeCount, actual.nodeCount, "${prefix}node count mismatch")
    assertEquals(expected.edgeCount, actual.edgeCount, "${prefix}edge count mismatch")
    assertEquals(
        expected.nodeTypeCounts,
        actual.nodeTypeCounts,
        "${prefix}node type counts mismatch",
    )
}
