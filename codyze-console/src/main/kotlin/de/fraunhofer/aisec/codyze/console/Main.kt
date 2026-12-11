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
package de.fraunhofer.aisec.codyze.console

import de.fraunhofer.aisec.cpg.ai.ChatService
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneClient
import de.fraunhofer.aisec.cpg.ai.mcp.DEFAULT_MCP_HOST
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.configureDefaultServer
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.registerSession
import de.fraunhofer.aisec.cpg.ai.mcp.runHttpMcpServerUsingKtorPlugin
import de.fraunhofer.aisec.cpg.ai.systemone.SystemOneService
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.routing.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("de.fraunhofer.aisec.codyze.console.Main")

/**
 * Instructions for the agent's answers, which the console shows with each cited node as a link to
 * its code (see `MarkdownRenderer.svelte`).
 */
internal const val CITATION_INSTRUCTIONS =
    "Cite the nodes your answer relies on: right after mentioning a piece of code, add " +
        "[[node:<nodeId>]] with the nodeId (or id) of that node from a tool result, e.g. " +
        "\"the key flows into encrypt() [[node:3f2a...]]\". The user interface shows each " +
        "citation as a link to the code. Only cite IDs that appear in tool results and never " +
        "invent them. Every statement about specific code should carry a citation."

/**
 * This function starts the embedded server for the web console. It uses the Netty engine and
 * listens on [host] (default: localhost) at [port] (default: 8080). The server is configured using
 * the [configureWebconsole] function.
 */
fun ConsoleService.startConsole(host: String = "localhost", port: Int = 8080) {
    val chatService: ChatService? = runBlocking { initChatService() }
    val systemOneService: SystemOneService? =
        SystemOneClient.createIfConfigured()?.let { client ->
            log.info("System One decision model configured: {}", client.config.model)
            SystemOneService(client)
        }
    embeddedServer(Netty, host = host, port = port) {
            configureWebconsole(this@startConsole, chatService, systemOneService)
        }
        .start(wait = true)
}

private suspend fun ConsoleService.initChatService(): ChatService? {
    val chatService =
        ChatService.createIfConfigExist(instructions = CITATION_INSTRUCTIONS) ?: return null

    return try {
        log.info("Starting MCP server with streamable HTTP on port {}...", 8081)
        runHttpMcpServerUsingKtorPlugin(
            port = 8081,
            host = DEFAULT_MCP_HOST,
            server = configureDefaultServer(),
            wait = false,
        )

        val analysisResult = getTranslationResult()?.analysisResult
        if (analysisResult != null) {
            registerSession(analysisResult.project.name, analysisResult.translationResult)
        }
        chatService.connect()
        log.info("MCP client connected")
        chatService
    } catch (e: Exception) {
        // Starting the MCP server (e.g. port already in use) or connecting to it (e.g. connection
        // refused, timeout) can fail for reasons outside our control. Since chatService is treated
        // as optional everywhere else in this file, a failure here should disable AI chat, not
        // crash the whole console.
        log.error(
            "Failed to start the MCP server or connect the chat client; AI chat will be disabled: {}",
            e.message,
            e,
        )
        null
    }
}

/**
 * This function takes care of configuring the web console based on the [service]. It sets up the
 * CORS policy, content negotiation, and routing.
 *
 * Note: Currently, the CORS policy allows any host. This should be restricted to specific hosts in
 * a production environment and will be made available as an option later.
 */
fun Application.configureWebconsole(
    service: ConsoleService = ConsoleService(),
    chatService: ChatService? = null,
    systemOneService: SystemOneService? = null,
) {
    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.ContentType)
    }

    install(ContentNegotiation) {
        json(
            Json {
                prettyPrint = true
                isLenient = true
            }
        )
    }

    configureRouting(service, chatService, systemOneService)
}

/**
 * This function sets up the routing for the web console. It defines the API routes and static
 * resources (for serving the single-page application frontend).
 */
fun Application.configureRouting(
    service: ConsoleService,
    chatService: ChatService? = null,
    systemOneService: SystemOneService? = null,
) {
    routing {
        systemOneRoutes(service, systemOneService)
        apiRoutes(service)
        // The chat needs a configured LLM provider (see ChatService.createIfConfigExist)
        if (chatService != null) {
            chatRoutes(chatService)
        } else {
            chatUnavailableRoutes()
        }
        frontendRoutes()
    }
}
