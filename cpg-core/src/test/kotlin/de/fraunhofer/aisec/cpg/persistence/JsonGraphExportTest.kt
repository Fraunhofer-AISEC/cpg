/*
 * Copyright (c) 2025, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.frontends.TestLanguage
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.test.GraphExamples
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Tests for the Neo4j-style JSON export ([createJsonGraph] / [persistJson]) and the OGM property
 * helpers in [Common.kt] ([properties], [labels], [connectedNodes], [collectRelationships]).
 *
 * These functions are used by the Neo4j persistence path ([pushToNeo4j]) but are never exercised by
 * the Jackson round-trip tests, which use [serializeToJson] / [deserializeFromJson] instead.
 */
class JsonGraphExportTest {

    private fun buildResult(): TranslationResult =
        GraphExamples.getShortcutClass(
            TranslationConfiguration.builder().registerLanguage<TestLanguage>().build()
        )

    @Test
    fun testCreateJsonGraphProducesNodesAndEdges() {
        val result = buildResult()
        val graph = result.createJsonGraph()

        assertTrue(graph.nodes.isNotEmpty(), "JsonGraph must contain nodes")
        assertTrue(graph.edges.isNotEmpty(), "JsonGraph must contain edges")

        // Each node must have a non-negative legacy id, labels, and a properties map.
        for (node in graph.nodes) {
            assertTrue(node.id >= 0, "Node legacy id must be non-negative")
            assertTrue(node.labels.isNotEmpty(), "Node must have at least one label (class name)")
            // The "id" property (Uuid) is filtered out by createJsonGraph.
            assertFalse("id" in node.properties, "Node 'id' property must be filtered out")
        }

        // Each edge must have a type, non-negative ids, and a properties map.
        for (edge in graph.edges) {
            assertTrue(edge.type.isNotEmpty(), "Edge must have a type")
            assertTrue(edge.startNode >= 0, "Edge startNode must be non-negative")
            assertTrue(edge.endNode >= 0, "Edge endNode must be non-negative")
        }
    }

    @Test
    fun testCreateJsonGraphNodeCountMatchesAst() {
        val result = buildResult()
        val graph = result.createJsonGraph()

        // The JSON graph includes AST nodes + connected non-AST nodes (scopes, types, languages).
        // The AST node count must be <= total node count.
        val astNodes = result.allChildrenWithOverlays<Node>().size
        assertTrue(
            graph.nodes.size >= astNodes,
            "JsonGraph node count (${graph.nodes.size}) must be >= AST node count ($astNodes)",
        )
    }

    @Test
    fun testPersistJsonWritesValidJsonFile() {
        val result = buildResult()
        val tmpFile = File.createTempFile("cpg-test", ".json")
        try {
            result.persistJson(tmpFile)
            assertTrue(tmpFile.exists(), "persistJson must create the file")
            assertTrue(tmpFile.length() > 0, "persistJson file must not be empty")

            // Read back and verify it's valid JSON with nodes and edges arrays.
            val content = tmpFile.readText()
            val mapper = ObjectMapper()
            val tree = mapper.readTree(content)
            assertNotNull(tree.get("nodes"), "JSON must have a 'nodes' array")
            assertNotNull(tree.get("edges"), "JSON must have an 'edges' array")
            assertTrue(
                tree.get("nodes").isArray && tree.get("nodes").size() > 0,
                "nodes must be a non-empty array",
            )
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun testNodeLabelsIncludeClassName() {
        val result = buildResult()
        val graph = result.createJsonGraph()

        // The ShortcutClass record must appear as a node with label "Record"
        // (its class simple name), not just any label containing "Record".
        val recordNode = graph.nodes.find { "Record" in it.labels }
        assertNotNull(recordNode, "JsonGraph must contain a Record node with label 'Record'")
    }

    @Test
    fun testNodePropertiesExcludeRelationships() {
        val result = buildResult()
        val graph = result.createJsonGraph()

        // Check ALL nodes, not just the first.
        for (node in graph.nodes) {
            assertFalse(
                "astChildren" in node.properties,
                "astChildren must be a relationship, not a property",
            )
            for ((_, value) in node.properties) {
                assertFalse(
                    value is Node,
                    "Property value must not be a Node (that's a relationship)",
                )
                assertFalse(
                    value is Collection<*>,
                    "Property value must not be a Collection (that's a relationship)",
                )
            }
        }
    }

    @Test
    fun testConnectedNodesReturnsScopeAndTypeNodes() {
        val result = buildResult()
        val astNodes = result.allChildrenWithOverlays<Node>()
        val connected = astNodes.flatMapTo(mutableSetOf()) { it.connectedNodes }

        // connectedNodes must include at least some non-AST nodes (scopes, types, languages).
        assertTrue(connected.isNotEmpty(), "connectedNodes must not be empty")
        val nonAst = connected.filter { it !in astNodes }
        assertTrue(nonAst.isNotEmpty(), "connectedNodes must include non-AST nodes (scopes, types)")
    }

    @Test
    fun testCollectRelationshipsProducesValidEntries() {
        val result = buildResult()
        val astNodes = result.allChildrenWithOverlays<Node>().toList()
        val relationships = astNodes.collectRelationships()

        assertTrue(relationships.isNotEmpty(), "collectRelationships must produce entries")

        for (rel in relationships) {
            assertNotNull(rel["startId"], "Relationship must have a startId")
            assertNotNull(rel["endId"], "Relationship must have an endId")
            assertNotNull(rel["type"], "Relationship must have a type")
            assertNotNull(rel["startLegacyId"], "Relationship must have a startLegacyId")
            assertNotNull(rel["endLegacyId"], "Relationship must have an endLegacyId")
        }
    }

    @Test
    fun testLabelsAreCached() {
        val result = buildResult()
        val firstNode = result.allChildrenWithOverlays<Node>().first()

        // First call populates the cache, second call reads from cache.
        val labels1 = firstNode::class.labels
        val labels2 = firstNode::class.labels
        assertEquals(labels1, labels2, "Labels must be consistent across calls")
        assertTrue(labels1.isNotEmpty(), "Node must have at least one label")

        // The cache must contain the entry.
        assertTrue(
            labelCache.containsKey(firstNode::class),
            "labelCache must contain the class after first access",
        )
    }

    @Test
    fun testSchemaPropertiesExcludesRelationships() {
        val result = buildResult()
        val firstNode = result.allChildrenWithOverlays<Node>().first()

        val props = firstNode.properties()
        // properties() must not include relationship fields (edges, node references).
        // It should include scalar fields like "name", "isImplicit", etc.
        assertTrue(props.isNotEmpty(), "Node must have at least one simple property")
        assertNotNull(props["name"], "Node must have a 'name' property")
        // Verify that edge properties are excluded.
        assertFalse("astChildren" in props, "astChildren must be a relationship, not a property")
        assertFalse("nextDFGEdges" in props, "nextDFGEdges must be a relationship, not a property")
        assertFalse("nextEOGEdges" in props, "nextEOGEdges must be a relationship, not a property")
        // No property value should be a Node or a Collection.
        for ((_, value) in props) {
            assertFalse(value is Node, "Property value must not be a Node")
            assertFalse(value is Collection<*>, "Property value must not be a Collection")
        }
    }

    @Test
    fun testSchemaRelationshipsIncludesEdges() {
        val result = buildResult()
        val firstNode = result.allChildrenWithOverlays<Node>().first()

        val rels = firstNode::class.schemaRelationships
        // Every Node has at least astChildren (AST) and some EOG/DFG edge collections.
        assertTrue(rels.isNotEmpty(), "Node must have at least one relationship property")
    }

    @Test
    fun testToUpperSnakeCase() {
        assertEquals("FOO", "foo".toUpperSnakeCase())
        assertEquals("FOO_BAR", "fooBar".toUpperSnakeCase())
        assertEquals("FOO_BAR_BAZ", "fooBarBaz".toUpperSnakeCase())
        assertEquals("", "".toUpperSnakeCase())
    }

    @Test
    fun testRelationshipNameStripsEdgeSuffix() {
        val result = buildResult()
        val firstNode = result.allChildrenWithOverlays<Node>().first()

        val rels = firstNode::class.schemaRelationships
        // The relationship name for "astChildren" must be exactly "AST" (via @Relationship
        // annotation).
        assertTrue("AST" in rels.keys, "astChildren must map to 'AST' relationship name")
        assertEquals(
            "astChildren",
            rels["AST"]?.name,
            "The 'AST' relationship must come from astChildren",
        )
        // No relationship name should contain "Edge".
        assertTrue(
            rels.keys.none { it.contains("Edge") },
            "No relationship name should contain 'Edge' after stripping",
        )
    }
}
