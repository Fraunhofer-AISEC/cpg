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

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.*
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.serialization.CallStatus
import de.fraunhofer.aisec.cpg.serialization.status
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json

/** The maximum number of entries of each ranked list in the [CpgOverview]. */
const val OVERVIEW_LIST_LIMIT = 25

fun Server.addOverviewTool() {
    val toolDescription =
        """
        This tool gives a compact, fixed-size overview of the analyzed code. Call it first to get
        oriented before listing or inspecting individual nodes. It contains:
        - the number of functions defined in the code and of external functions (declared, e.g. in
          a header, or called, but without a body in the analyzed code), of records and of calls,
          and the analyzed components,
        - the files containing the most functions,
        - the most-called functions defined in the code,
        - the external functions called by the code, i.e., functions without a body in the graph,
          such as memcpy or recv in C.
        - candidate entry points, i.e., functions defined in the code which are never called.
        Each ranked list is limited to the top $OVERVIEW_LIST_LIMIT entries. The overview is JSON and names functions
        without node ids: look a function up by its name with cpg_list_functions (e.g., with
        'pattern', 'calls' or 'file') to get its id, then use cpg_get_node to dig deeper.

        Example prompts:
        - "What is this code about?"
        - "Give me an overview of the analyzed project"
        """
            .trimIndent()

    this.addTool<CpgProjectPayload>(
        readOnly = true,
        name = "cpg_overview",
        description = toolDescription,
    ) { session: CpgSession, payload: CpgProjectPayload ->
        val projectName =
            payload.projectName
                ?: analysisSessions.entries.firstOrNull { it.value === session }?.key
        CallToolResult(
            content =
                listOf(
                    TextContent(
                        session.translationResult?.overview(projectName)?.let {
                            Json.encodeToString(it)
                        } ?: "No CPG available yet."
                    )
                )
        )
    }
}

/** Computes the [CpgOverview] of this [TranslationResult]. */
fun TranslationResult.overview(projectName: String? = null): CpgOverview {
    val functions = functions.filter { !it.isImplicit }
    val (defined, declared) = functions.partition { it.body != null }
    // A declaration without a body is only external if its definition has none either: the
    // prototype of a function defined in the code is not. A prototype or an inferred function
    // also exists once per translation unit that includes or calls it, so count each name once.
    val external = declared.filter { it.definition?.body == null }.distinctBy { it.name.toString() }
    val calls = calls

    // Calls that do not reach any function with a body, grouped by the name of the callee
    val externalCalls =
        calls
            .filter { it.status != CallStatus.RESOLVED }
            .groupingBy { it.name.localName }
            .eachCount()

    return CpgOverview(
        projectName = projectName,
        components =
            components.map { ComponentOverview(it.name.toString(), it.translationUnits.size) },
        definedFunctions = defined.size,
        externalFunctions = external.size,
        records = records.size,
        calls = calls.size,
        filesWithMostFunctions =
            defined
                .groupingBy { it.location?.artifactLocation?.fileName ?: "<unknown>" }
                .eachCount()
                .toRanked(),
        mostCalledFunctions =
            defined
                .map { NamedCount(it.name.toString(), it.calledBy.size) }
                .filter { it.count > 0 }
                .sortedByDescending { it.count }
                .take(OVERVIEW_LIST_LIMIT),
        externalFunctionsCalled = externalCalls.toRanked(),
        entryPointCandidates =
            defined
                .filter { it.calledBy.isEmpty() }
                .map { NamedCount(it.name.toString(), it.calls.size) }
                .sortedByDescending { it.count }
                .take(OVERVIEW_LIST_LIMIT),
        entryPointCandidatesTotal = defined.count { it.calledBy.isEmpty() },
    )
}

/** Returns the top [OVERVIEW_LIST_LIMIT] entries of this map, ordered by their count. */
private fun Map<String, Int>.toRanked(): List<NamedCount> =
    entries
        .sortedByDescending { it.value }
        .take(OVERVIEW_LIST_LIMIT)
        .map { NamedCount(it.key, it.value) }
