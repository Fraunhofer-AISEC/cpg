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
import de.fraunhofer.aisec.cpg.ai.mcp.DEFAULT_MCP_HOST
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.configureDefaultServer
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.registerSession
import de.fraunhofer.aisec.cpg.ai.mcp.runHttpMcpServerUsingKtorPlugin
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
 * This function starts the embedded server for the web console. It uses the Netty engine and
 * listens on [host] (default: localhost) at [port] (default: 8080). The server is configured using
 * the [configureWebconsole] function.
 */
fun ConsoleService.startConsole(host: String = "localhost", port: Int = 8080) {
    val chatService: ChatService? = runBlocking { initChatService() }
    embeddedServer(Netty, host = host, port = port) {
            configureWebconsole(this@startConsole, chatService)
        }
        .start(wait = true)
}

private suspend fun ConsoleService.initChatService(): ChatService? {
    val chatService = ChatService.createIfConfigExist() ?: return null

    return try {
        log.info("Starting MCP server with streamable HTTP on port {}...", 8081)
        val mcpServer = configureDefaultServer()
        runHttpMcpServerUsingKtorPlugin(
            port = 8081,
            host = DEFAULT_MCP_HOST,
            server = mcpServer,
            wait = false,
        )

        val analysisResult = getTranslationResult()?.analysisResult
        if (analysisResult != null) {
            registerSession(analysisResult.project.name, analysisResult.translationResult)
        }
        chatService.connect()
        log.info("MCP client connected")

        // Close the MCP server and client before the Ktor plugin's cleanup runs, so the
        // transport transitions cleanly through Operational → ShuttingDown → Stopped.
        // Without this, the plugin's cleanup calls Server.close() on a transport that is
        // already in ShutdownFailed (because the HTTP connection was already torn down),
        // which throws IllegalStateException.
        Runtime.getRuntime()
            .addShutdownHook(
                Thread {
                    runCatching { runBlocking { mcpServer.close() } }
                    runCatching { chatService.close() }
                }
            )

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

    configureRouting(service, chatService)
}

/**
 * This function sets up the routing for the web console. It defines the API routes and static
 * resources (for serving the single-page application frontend).
 */
fun Application.configureRouting(service: ConsoleService, chatService: ChatService? = null) {
    routing {
        apiRoutes(service, chatEnabled = chatService != null)
        // Chat routes are only reachable when an LLM provider is configured (see
        // ChatService.createIfConfigExist), so chatService won't be null.
        if (chatService != null) {
            chatRoutes(chatService)
        }
        frontendRoutes()
    }
}
