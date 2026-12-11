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
package de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools

import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgApplyConceptsPayload
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.CpgSession
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.NoArguments
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.addTool
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.addToolWithoutCpg
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.constructorArgumentsFor
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.findNodeById
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.getAvailableConcepts
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.getAvailableOperations
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.linkedConceptClass
import de.fraunhofer.aisec.cpg.graph.AccessValues
import de.fraunhofer.aisec.cpg.graph.OverlayNode
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.conceptBuildHelper
import de.fraunhofer.aisec.cpg.graph.concepts.ontology.LogWrite
import de.fraunhofer.aisec.cpg.graph.concepts.operationBuildHelper
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.add

/** Provides a tool to list all available concepts which can be used to tag nodes in the CPG. */
fun Server.addListAvailableConceptsTool() {
    val availableConcepts = getAvailableConcepts()
    val toolDescription =
        """
        This tool provides a list of all concepts (a special node marking 'what something IS') that can be applied to nodes in the CPG.
        
        Example prompts:
        - "What concepts are available for tagging nodes?"
        - "Show me all available concepts"
        """
            .trimIndent()
    this.addToolWithoutCpg<NoArguments>(
        name = "cpg_list_available_concepts",
        readOnly = true,
        description = toolDescription,
    ) { _ ->
        CallToolResult(content = availableConcepts.map { TextContent(it.name) })
    }
}

/** Provides a tool to list all available operations which can be used to tag nodes in the CPG. */
fun Server.addListAvailableOperationsTool() {
    val availableOperations = getAvailableOperations()
    val toolDescription =
        """
        This tool provides a list of all operations (a special node marking 'what something DOES') that can be applied to nodes in the CPG.
        
        Example prompts:
        - "What operations are available for tagging nodes?"
        - "Show me all available operations"
        """
            .trimIndent()
    this.addToolWithoutCpg<NoArguments>(
        name = "cpg_list_available_operations",
        readOnly = true,
        description = toolDescription,
    ) { _ ->
        CallToolResult(content = availableOperations.map { TextContent(it.name) })
    }
}

/**
 * Adds a tool to the server that allows applying concepts or operations to specific nodes in the
 * CPG.
 *
 * This tool can be used to create and attach concepts or operations to nodes identified by their
 * IDs.
 */
fun Server.addApplyConceptsTool() {
    val availableConcepts = getAvailableConcepts()
    val availableOperations = getAvailableOperations()
    val toolDescription =
        """
            Apply concepts (a special node marking 'what something IS') or operations (a special node marking 'what something DOES') to specific nodes in the CPG.
            
            This tool creates and attaches concepts or operations using their 
            fully qualified class names (FQN) to specific nodes in the graph.
            
            Example usage:
            - "Apply concepts to the nodes you identified"
            - "Tag the node with identifier <nodeId> with concept <overlay>"
              
            Available concepts:
            ${availableConcepts.joinToString("\n") { "- ${it.name}" }}
            
            Available operations:
            ${availableOperations.joinToString("\n") { "- ${it.name}" }}
        """
            .trimIndent()

    this.addTool<CpgApplyConceptsPayload>(
        readOnly = false,
        name = "cpg_apply_concepts",
        description = toolDescription,
    ) { session: CpgSession, payload: CpgApplyConceptsPayload ->
        val applied = mutableListOf<String>()

        payload.assignments.forEach { assignment ->
            try {
                val node = session.findNodeById(assignment.nodeId)
                if (node == null) {
                    applied.add("Node ${assignment.nodeId} not found")
                    return@forEach
                }

                val givenArguments = assignment.arguments.orEmpty().associate { it.key to it.value }
                val overlayClass = Class.forName(assignment.overlay).kotlin
                when (assignment.overlayType?.lowercase()) {
                    "concept" -> {
                        val concept =
                            session.translationResult?.conceptBuildHelper(
                                name = assignment.overlay,
                                underlyingNode = node,
                                constructorArguments =
                                    session.constructorArgumentsFor(overlayClass, givenArguments),
                                connectDFGUnderlyingNodeToConcept = true,
                                connectDFGConceptToUnderlyingNode = true,
                            )
                        // In languages like Python where PointsToPass routes DFG directly between
                        // Reference usages rather than through the Variable declaration, connect
                        // the concept to non-write usages so forward dataflow queries can leave it.
                        if (
                            concept != null &&
                                node is ValueDeclaration &&
                                node.nextDFG.none { it !is OverlayNode }
                        ) {
                            concept.nextDFG +=
                                node.usages.filter { it.access != AccessValues.WRITE }
                        }
                        applied.add(
                            "Applied concept ${assignment.overlay} to node ${assignment.nodeId} (${node::class.simpleName})"
                        )
                    }
                    "operation" -> {
                        val conceptNodeId = assignment.conceptNodeId
                        if (conceptNodeId == null) {
                            applied.add(
                                "Cannot apply operation ${assignment.overlay} to node ${assignment.nodeId}: conceptNodeId is required for operations"
                            )
                            return@forEach
                        }

                        val conceptNode = session.findNodeById(conceptNodeId)
                        // The concept the operation needs, e.g. a Logging for a LogWrite, so that
                        // the operation finds it on a node that also carries other concepts
                        val linkedConceptClass = overlayClass.linkedConceptClass()
                        val conceptsOnNode =
                            conceptNode?.overlays?.filterIsInstance<Concept>()?.filter {
                                linkedConceptClass?.isInstance(it) ?: true
                            }
                        val concept =
                            when (conceptsOnNode?.size) {
                                null,
                                0 -> null
                                1 -> conceptsOnNode.first()
                                else -> {
                                    // Multiple concepts on one node: picking the first would
                                    // silently attach the operation to the wrong concept. Fail
                                    // explicitly so the caller can disambiguate.
                                    applied.add(
                                        "Cannot apply operation ${assignment.overlay} to node ${assignment.nodeId}: node $conceptNodeId carries multiple concepts (${conceptsOnNode.joinToString { it::class.simpleName ?: "?" }}); apply the operation to the concept's own node instead."
                                    )
                                    null
                                }
                            }
                        if (concept == null) {
                            if (conceptsOnNode.isNullOrEmpty()) {
                                applied.add(
                                    "Cannot apply operation ${assignment.overlay} to node ${assignment.nodeId}: No concept found on node $conceptNodeId"
                                )
                            }
                            return@forEach
                        }

                        val operation =
                            session.translationResult?.operationBuildHelper(
                                name = assignment.overlay,
                                underlyingNode = node,
                                concept = concept,
                                constructorArguments =
                                    session.constructorArgumentsFor(
                                        overlayClass,
                                        givenArguments,
                                        concept,
                                    ),
                                connectDFGUnderlyingNodeToConcept = true,
                                connectDFGConceptToUnderlyingNode = true,
                            )
                        // Mirror LoggingBuilder.newLogWrite and ensure call arguments flow into
                        // Call-backed operations even when the callee is a defined void function.
                        if (operation is LogWrite) {
                            operation.prevDFG += operation.logArguments.filterNotNull()
                            operation.nextDFG += concept
                        } else if (operation != null && node is Call) {
                            operation.prevDFG += node.arguments
                        }
                        applied.add(
                            "Applied operation ${assignment.overlay} to node ${assignment.nodeId} with concept ${concept::class.simpleName}"
                        )
                    }
                    else -> {
                        applied.add(
                            "Unknown overlay type '${assignment.overlayType}' for node ${assignment.nodeId}"
                        )
                    }
                }
            } catch (e: Exception) {
                applied.add(
                    "Failed to create ${assignment.overlayType} ${assignment.overlay} for node ${assignment.nodeId}: ${e.message}"
                )
            }
        }

        val summary =
            "Applied ${payload.assignments.size} concept(s):\n" + applied.joinToString("\n")

        CallToolResult(content = listOf(TextContent(summary)))
    }
}
