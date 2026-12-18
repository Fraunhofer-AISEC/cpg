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
package de.fraunhofer.aisec.cpg.ai

import com.typesafe.config.ConfigFactory
import de.fraunhofer.aisec.cpg.ai.clients.toLlmProviderConfig
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.configureServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.cio.CIO as ServerCIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.net.ServerSocket
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * [ChatService.chat] through a client with `streaming = false`, against a fake OpenAI-compatible
 * server and an MCP server with one tool: no request may be streamed, and the agent loop must still
 * run the tool call, send its result back, answer, and report the task status.
 */
class ChatStreamingModeTest {

    private val model = "test-model"

    /**
     * The model's replies in order, as the `message` of a chat completion: a call of the `lookup`
     * tool, the answer, the reply to the nudge, and the structured task status.
     */
    private val replies =
        listOf(
            """{"role": "assistant", "tool_calls": [{"id": "call-1", "type": "function",
               "function": {"name": "lookup", "arguments": "{}"}}]}""",
            """{"role": "assistant", "content": "The answer is 42."}""",
            """{"role": "assistant", "content": "No further tool calls are needed."}""",
            """{"role": "assistant",
               "content": "{\"done\": true, \"resolvedItems\": [\"42\"]}"}""",
        )

    private fun completion(message: String): String {
        val finishReason = if ("tool_calls" in message) "tool_calls" else "stop"
        return """{"id": "chatcmpl-1", "object": "chat.completion", "created": 0,
            "model": "$model", "choices": [{"index": 0, "message": $message,
            "finish_reason": "$finishReason"}]}"""
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun <T : EmbeddedServer<*, *>> T.started() = apply { start(wait = false) }

    /** An MCP server whose only tool, `lookup`, answers `lookup-result`. */
    private fun mcpServer(port: Int) =
        embeddedServer(ServerCIO, host = "127.0.0.1", port = port) {
                mcpStreamableHttp {
                    configureServer {
                        addTool("lookup", "Looks something up") {
                            CallToolResult(content = listOf(TextContent("lookup-result")))
                        }
                        this
                    }
                }
            }
            .started()

    /**
     * An OpenAI-compatible server answering the n-th chat completion with the n-th of [replies].
     * Records every request body in [requests].
     */
    private fun llmServer(port: Int, requests: MutableList<JsonObject>) =
        embeddedServer(ServerCIO, host = "127.0.0.1", port = port) {
                routing {
                    get("/v1/models") {
                        call.respondText(
                            """{"data":[{"id":"$model","max_model_len":128000}]}""",
                            ContentType.Application.Json,
                        )
                    }
                    post("/v1/chat/completions") {
                        val request = Json.parseToJsonElement(call.receiveText()).jsonObject
                        val turn =
                            synchronized(requests) {
                                requests += request
                                requests.size
                            }
                        val reply =
                            replies.getOrElse(turn - 1) { error("unexpected request $turn") }
                        call.respondText(completion(reply), ContentType.Application.Json)
                    }
                }
            }
            .started()

    private class Run(val events: List<JsonObject>, val requests: List<JsonObject>) {
        fun ofType(type: String) = events.filter { it["type"]?.jsonPrimitive?.content == type }

        fun isStreamed(request: JsonObject) =
            request["stream"]?.jsonPrimitive?.booleanOrNull == true
    }

    /** Chats once through a client named `dgxCluster` with streaming off. */
    private fun run(): Run {
        val requests = Collections.synchronizedList(mutableListOf<JsonObject>())
        val mcpPort = freePort()
        val llmPort = freePort()
        val mcp = mcpServer(mcpPort)
        val llm = llmServer(llmPort, requests)
        try {
            val config =
                ConfigFactory.parseString(
                    """
                    llm.clients.dgxCluster {
                      baseUrl = "http://127.0.0.1:$llmPort"
                      streaming = false
                    }
                    """
                )
            val httpClient =
                HttpClient(CIO) {
                    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                    install(SSE)
                }
            val service =
                ChatService(
                    httpClient = httpClient,
                    llmProviderConfig = config.toLlmProviderConfig(httpClient),
                    mcpServerUrl = "http://127.0.0.1:$mcpPort/mcp",
                )
            val events =
                try {
                    runBlocking {
                        service.connect()
                        service
                            .chat(
                                ChatRequestJSON(
                                    messages =
                                        listOf(ChatMessageJSON("user", "What is the answer?")),
                                    client = "dgxCluster",
                                    model = model,
                                )
                            )
                            .toList()
                    }
                } finally {
                    service.close()
                }
            return Run(events.map { Json.parseToJsonElement(it).jsonObject }, requests.toList())
        } finally {
            llm.stop(0, 0)
            mcp.stop(0, 0)
        }
    }

    @Test
    fun testStreamingOffRunsToolCallAnswerAndStatusWithPlainRequests() {
        val run = run()

        assertTrue(run.ofType("text").none { "Error" in it.toString() }, "${run.events}")
        assertEquals(replies.size, run.requests.size)
        assertTrue(run.requests.none(run::isStreamed), "no streamed request when disabled")

        val toolResult = run.ofType("tool_result").single()
        assertEquals("lookup", toolResult["toolName"]!!.jsonPrimitive.content)
        assertEquals("lookup-result", toolResult["content"]!!.jsonPrimitive.content)
        // The tool result went back to the model with the follow-up request.
        assertTrue("lookup-result" in run.requests[1]["messages"].toString())

        // Each plain answer arrives as one text event, after the tool result.
        val texts = run.ofType("text")
        assertEquals(
            listOf("The answer is 42.", "No further tool calls are needed."),
            texts.map { it["content"]!!.jsonPrimitive.content },
        )
        assertTrue(run.events.indexOf(toolResult) < run.events.indexOf(texts.first()))

        val status = run.ofType("task_status").single()
        assertTrue(status["done"]!!.jsonPrimitive.boolean)
        assertEquals(
            listOf("42"),
            status["resolvedItems"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(1, run.ofType("usage").size)
        assertEquals(1, run.ofType("final_history").size)
    }
}
