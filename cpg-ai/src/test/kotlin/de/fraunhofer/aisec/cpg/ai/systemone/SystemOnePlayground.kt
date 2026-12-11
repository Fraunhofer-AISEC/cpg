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
package de.fraunhofer.aisec.cpg.ai.systemone

import com.typesafe.config.ConfigFactory
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneClient
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneConfig
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneQuestion
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.http.HttpHeaders
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * A playground for the System One decision model configured in `application.conf` (`systemOne { ...
 * }`): one call through the same [SystemOneClient] the console uses, with the HTTP request and
 * response printed.
 *
 * Run [main] from the IDE, or from the terminal:
 * ```
 * S1_PLAYGROUND=1 ./gradlew :cpg-ai:test --tests "*SystemOnePlayground*" --rerun -i
 * ```
 *
 * Change the state and the questions in step 3 and run again.
 */
fun main() = runBlocking {
    // 1. The configuration: `systemOne { ... }` of application.conf
    val config =
        SystemOneConfig.fromConfig(ConfigFactory.load())
            ?: error("No systemOne block with a baseUrl in application.conf")
    println("=== CONFIG  model=${config.model}  format=${config.wireFormat}  url=${config.baseUrl}")

    // 2. The client of the console, with an HTTP client that prints what goes over the wire
    val http =
        HttpClient(CIO) {
            install(HttpTimeout) { requestTimeoutMillis = config.timeoutMillis }
            install(Logging) {
                level = LogLevel.BODY
                logger =
                    object : Logger {
                        override fun log(message: String) = println("--- HTTP\n$message")
                    }
                // Never print the API key
                sanitizeHeader { it == HttpHeaders.Authorization }
            }
        }

    // 3. One call: the state and all questions go out in a single request
    SystemOneClient(config, http).use { client ->
        val result =
            client.decide(
                // The only text the model sees. It knows nothing else: no code, no graph.
                state = "Is a key ever written to logs without encryption?",
                // The questions about the state:
                // - `noul`: yes/no, the answer is the probability of "yes".
                // - `choice`: one of the given options (name to the description the model
                //   reads); the answer is the chosen option and a probability for every option.
                questions =
                    mapOf(
                        "needs_logging" to
                            SystemOneQuestion(
                                type = "noul",
                                instructions = "Does this question involve logging?",
                            ),
                        "main_class" to
                            SystemOneQuestion(
                                type = "choice",
                                instructions = "Which ontology class does this question need?",
                                criteria =
                                    mapOf(
                                        "Secret" to "a secret such as a key or a password",
                                        "LogWrite" to "writes a message to a log",
                                        "Encrypt" to "encrypts data with a cipher and a key",
                                        "Allocate" to "allocates memory",
                                        "NONE" to "none of these",
                                    ),
                            ),
                    ),
            )

        // 4. What the application gets back after parsing
        println("=== RESULT  model=${result.model}  ${result.latencyMs} ms")
        for ((name, answer) in result.answers) {
            println("$name: probability() = ${"%.3f".format(answer.probability())}")
            answer.choice?.let { println("  choice = $it") }
            answer.probabilities
                ?.entries
                ?.sortedByDescending { it.value }
                ?.forEach { (option, p) ->
                    println("  ${"%-10s".format(option)} ${"%.3f".format(p)}")
                }
        }
    }
}

/** Runs [main] from the terminal; skipped in normal test runs. */
class SystemOnePlayground {
    @Test
    fun run() {
        assumeTrue(System.getenv("S1_PLAYGROUND") != null, "set S1_PLAYGROUND=1 to run")
        main()
    }
}
