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
package de.fraunhofer.aisec.cpg.ai.clients

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import io.ktor.client.*
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlin.time.measureTimedValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger(SystemOneClient::class.java)

enum class SystemOneWireFormat {
    /** The `/v1/systemone` wire format (e.g. Clef). */
    SYSTEM_ONE,
    /** OpenAI Decisions API (`POST /v1/decisions`, e.g. `gpt-6-luna`). */
    OPENAI_DECISIONS,
}

/**
 * Configuration for a System One decision model backend speaking either the `/v1/systemone` wire
 * protocol (e.g. Clef) or OpenAI's `/v1/decisions` API (`gpt-6-luna`).
 */
data class SystemOneConfig(
    val baseUrl: String,
    val model: String = "clef-flash",
    val apiKey: String? = null,
    val timeoutMillis: Long = 10_000L,
    val wireFormat: SystemOneWireFormat = inferWireFormat(baseUrl),
) {
    companion object {
        /** Selects the OpenAI Decisions API for `api.openai.com` and `/v1/systemone` otherwise. */
        fun inferWireFormat(baseUrl: String): SystemOneWireFormat =
            if (baseUrl.lowercase().contains("openai.com")) SystemOneWireFormat.OPENAI_DECISIONS
            else SystemOneWireFormat.SYSTEM_ONE

        /**
         * Loads `systemOne { ... }` from HOCON [config] (defaults to [ConfigFactory.load]). Returns
         * `null` when no `systemOne` block is configured.
         */
        fun fromConfig(config: Config = ConfigFactory.load()): SystemOneConfig? {
            if (!config.hasPath("systemOne")) return null
            val sub = config.getConfig("systemOne")
            if (!sub.hasPath("baseUrl")) return null
            val baseUrl = sub.getString("baseUrl").trim()
            if (baseUrl.isEmpty()) return null
            val wireFormat =
                if (sub.hasPath("provider")) {
                    when (sub.getString("provider").trim().lowercase()) {
                        "openai",
                        "openai_decisions" -> SystemOneWireFormat.OPENAI_DECISIONS
                        else -> SystemOneWireFormat.SYSTEM_ONE
                    }
                } else {
                    inferWireFormat(baseUrl)
                }
            val defaultModel =
                if (wireFormat == SystemOneWireFormat.OPENAI_DECISIONS) "gpt-6-luna"
                else "clef-flash"
            val model = if (sub.hasPath("model")) sub.getString("model") else defaultModel
            val apiKey =
                when {
                    sub.hasPath("apiKey") -> sub.getString("apiKey").takeIf { it.isNotBlank() }
                    sub.hasPath("apiKeyEnv") ->
                        System.getenv(sub.getString("apiKeyEnv"))?.takeIf { it.isNotBlank() }
                    else -> null
                }
            val timeoutMillis =
                if (sub.hasPath("timeoutMillis")) sub.getLong("timeoutMillis") else 10_000L
            return SystemOneConfig(
                baseUrl = baseUrl,
                model = model,
                apiKey = apiKey,
                timeoutMillis = timeoutMillis,
                wireFormat = wireFormat,
            )
        }
    }
}

/**
 * A typed question evaluated by a System One decision model in a single non-autoregressive pass.
 * - `type = "noul"`: Yes/No proposition returning a probability in `[0.0, 1.0]` (mapped to
 *   `"predicate"` for OpenAI's Decisions API).
 * - `type = "choice"`: Categorical selection over [criteria] (option key -> description).
 * - `type = "score"`: Ordinal rating.
 */
@Serializable
data class SystemOneQuestion(
    val type: String,
    val instructions: String,
    val criteria: Map<String, String>? = null,
)

@Serializable
data class SystemOneRequest(
    val model: String,
    val state: String,
    val questions: Map<String, SystemOneQuestion>,
)

@Serializable
data class SystemOneAnswer(
    val type: String? = null,
    val noul: Double? = null,
    val choice: String? = null,
    val confidence: Double? = null,
    val probabilities: Map<String, Double>? = null,
    val score: Double? = null,
) {
    /**
     * The probability of this answer: the probability of the chosen option for `choice` questions
     * ([confidence] if the backend sends no [probabilities]) and [noul] for yes/no questions. An
     * ordinal [score] is not a probability and therefore yields `0.0`.
     */
    fun probability(): Double = choice?.let { probabilities?.get(it) ?: confidence } ?: noul ?: 0.0
}

@Serializable
data class SystemOneWireResponse(
    val model: String? = null,
    val answers: Map<String, SystemOneAnswer> = emptyMap(),
)

@Serializable
private data class OpenAiDecisionChoice(val value: String, val description: String? = null)

@Serializable
private data class OpenAiDecisionQuestion(
    val type: String,
    val name: String,
    val instructions: String,
    val choices: List<OpenAiDecisionChoice>? = null,
)

@Serializable
private data class OpenAiDecisionRequest(
    val model: String,
    val input: String,
    val questions: List<OpenAiDecisionQuestion>,
)

@Serializable
private data class OpenAiDecisionProbability(val value: String, val probability: Double)

@Serializable
private data class OpenAiDecisionAnswer(
    val name: String,
    val type: String? = null,
    val choice: String? = null,
    val value: String? = null,
    val probability: Double? = null,
    val confidence: Double? = null,
    val probabilities: List<OpenAiDecisionProbability>? = null,
    val score: Double? = null,
)

@Serializable
private data class OpenAiDecisionResponse(
    val model: String? = null,
    val answers: List<OpenAiDecisionAnswer> = emptyList(),
)

data class SystemOneDecisionResult(
    val model: String,
    val answers: Map<String, SystemOneAnswer>,
    val latencyMs: Long,
)

/**
 * Lightweight Ktor HTTP client for System One decision models speaking `/v1/systemone` (e.g. Clef)
 * or OpenAI's `/v1/decisions` API.
 */
class SystemOneClient(
    val config: SystemOneConfig,
    private val httpClient: HttpClient = defaultHttpClient(config.timeoutMillis),
) : AutoCloseable {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    /**
     * The POST URL: [SystemOneConfig.baseUrl] with `/v1/decisions` (OpenAI) or `/v1/systemone`
     * appended, unless it already ends with that path.
     */
    private val endpointUrl: String =
        config.baseUrl.trimEnd('/').let { url ->
            val path =
                when (config.wireFormat) {
                    SystemOneWireFormat.OPENAI_DECISIONS -> "/v1/decisions"
                    SystemOneWireFormat.SYSTEM_ONE -> "/v1/systemone"
                }
            if (url.endsWith(path)) url else url + path
        }

    /**
     * Evaluates [questions] against [state] in a single forward pass and returns the calibrated
     * answers together with the measured round-trip latency in milliseconds.
     */
    suspend fun decide(
        state: String,
        questions: Map<String, SystemOneQuestion>,
    ): SystemOneDecisionResult {
        val requestBody =
            when (config.wireFormat) {
                SystemOneWireFormat.OPENAI_DECISIONS -> {
                    val oaiQuestions =
                        questions.map { (name, q) ->
                            OpenAiDecisionQuestion(
                                type = if (q.type == "noul") "predicate" else q.type,
                                name = name,
                                instructions = q.instructions,
                                choices = q.criteria?.map { (v, d) -> OpenAiDecisionChoice(v, d) },
                            )
                        }
                    json.encodeToString(
                        OpenAiDecisionRequest.serializer(),
                        OpenAiDecisionRequest(
                            model = config.model,
                            input = state,
                            questions = oaiQuestions,
                        ),
                    )
                }
                SystemOneWireFormat.SYSTEM_ONE -> {
                    json.encodeToString(
                        SystemOneRequest.serializer(),
                        SystemOneRequest(model = config.model, state = state, questions = questions),
                    )
                }
            }

        val (body, duration) =
            measureTimedValue {
                val response =
                    httpClient.post(endpointUrl) {
                        contentType(ContentType.Application.Json)
                        config.apiKey?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                        setBody(requestBody)
                    }
                val text = response.bodyAsText()
                if (!response.status.isSuccess()) {
                    throw IllegalStateException(
                        "System One request failed (${response.status.value}): ${text.take(300)}"
                    )
                }
                text
            }

        log.debug("System One raw response: {}", body.take(1200))
        val parsed = parseResponse(body)
        val latencyMs = duration.inWholeMilliseconds
        log.debug(
            "System One ({}) answered {} questions in {} ms: {}",
            parsed.model ?: config.model,
            parsed.answers.size,
            latencyMs,
            parsed.answers,
        )
        return SystemOneDecisionResult(
            model = parsed.model ?: config.model,
            answers = parsed.answers,
            latencyMs = latencyMs,
        )
    }

    /**
     * Parses OpenAI `/v1/decisions` responses (`answers` array) and `/v1/systemone` responses
     * (`answers` map).
     */
    private fun parseResponse(raw: String): SystemOneWireResponse {
        if (config.wireFormat == SystemOneWireFormat.OPENAI_DECISIONS) {
            val oai = json.decodeFromString(OpenAiDecisionResponse.serializer(), raw)
            val mapped =
                oai.answers.associate { ans ->
                    ans.name to
                        SystemOneAnswer(
                            type = if (ans.type == "predicate") "noul" else ans.type,
                            noul = ans.probability,
                            choice = ans.choice ?: ans.value,
                            confidence = ans.confidence,
                            probabilities =
                                ans.probabilities?.associate { it.value to it.probability },
                            score = ans.score,
                        )
                }
            return SystemOneWireResponse(model = oai.model, answers = mapped)
        }
        return json.decodeFromString(SystemOneWireResponse.serializer(), raw)
    }

    override fun close() {
        httpClient.close()
    }

    companion object {
        fun createIfConfigured(config: Config = ConfigFactory.load()): SystemOneClient? =
            SystemOneConfig.fromConfig(config)?.let { SystemOneClient(it) }

        private fun defaultHttpClient(timeoutMillis: Long): HttpClient =
            HttpClient(CIO) {
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                        }
                    )
                }
                install(HttpTimeout) {
                    requestTimeoutMillis = timeoutMillis
                    connectTimeoutMillis = minOf(timeoutMillis, 5_000L)
                    socketTimeoutMillis = timeoutMillis
                }
            }
    }
}
