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
package de.fraunhofer.aisec.codyze.console

import de.fraunhofer.aisec.cpg.sarif.Region
import de.fraunhofer.aisec.cpg.serialization.DependenceGraph
import de.fraunhofer.aisec.cpg.serialization.NodePaths
import de.fraunhofer.aisec.cpg.serialization.SliceCountsJSON
import de.fraunhofer.aisec.cpg.serialization.SliceDirection
import de.fraunhofer.aisec.cpg.serialization.StatementGraphJSON
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * The region of [text] in [file]: of its first occurrence in the file, or in [line] if it is given.
 * Lines and columns start at 1.
 */
fun regionOf(file: File, text: String, line: Int? = null): Region {
    val lines = file.readLines()
    val index = line?.minus(1) ?: lines.indexOfFirst { text in it }
    val column = lines.getOrNull(index)?.indexOf(text) ?: -1
    assertTrue(column >= 0, "${file.name} has no '$text'" + (line?.let { " in line $it" } ?: ""))
    return Region(index + 1, column + 1, index + 1, column + 1 + text.length)
}

/**
 * The endpoints of the console that the integration tests call, so that their URLs are in one
 * place.
 */
class ConsoleApi(private val client: HttpClient) {
    private fun unit(component: String, unit: Uuid) =
        "/api/components/$component/translation-units/$unit"

    suspend fun functions(component: String, unit: Uuid): List<FunctionCallStatsJSON> =
        client.get("${unit(component, unit)}/functions").body()

    /** The innermost node of the translation unit that contains [region]. */
    suspend fun nodeAt(component: String, unit: Uuid, region: Region): NodeDetailsJSON {
        val response =
            client.get(
                "${unit(component, unit)}/node-at?line=${region.startLine}" +
                    "&column=${region.startColumn}&endLine=${region.endLine}" +
                    "&endColumn=${region.endColumn}"
            )
        assertEquals(HttpStatusCode.OK, response.status, "No node at $region")
        return response.body()
    }

    suspend fun pdg(node: Uuid, direction: SliceDirection, hops: Int): StatementGraphJSON =
        slice(node, DependenceGraph.PDG, direction, hops)

    /** The graph of the dependences of one kind, e.g. of the dataflow only. */
    suspend fun slice(
        node: Uuid,
        graph: DependenceGraph,
        direction: SliceDirection,
        hops: Int,
        scope: String = "interprocedural",
    ): StatementGraphJSON =
        client
            .get(
                "/api/nodes/$node/${graph.name.lowercase()}" +
                    "?direction=${direction.name.lowercase()}&hops=$hops&scope=$scope"
            )
            .body()

    suspend fun pathsGraph(paths: NodePaths): StatementGraphJSON =
        client
            .post("/api/graphs/paths") {
                contentType(ContentType.Application.Json)
                setBody(paths)
            }
            .body()

    suspend fun sliceCounts(node: Uuid, hops: Int): SliceCountsJSON =
        client.get("/api/nodes/$node/slice-counts?hops=$hops").body()

    suspend fun diagnostics(nodes: List<Uuid>): List<EvidenceDiagnosticJSON> =
        client
            .post("/api/diagnostics") {
                contentType(ContentType.Application.Json)
                setBody(nodes.map { it.toString() })
            }
            .body()
}
