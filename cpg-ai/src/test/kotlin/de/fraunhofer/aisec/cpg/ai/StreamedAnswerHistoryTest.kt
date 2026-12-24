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

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.dsl.extension.nodeExecuteTools
import ai.koog.agents.core.dsl.extension.nodeLLMRequestStreaming
import ai.koog.agents.core.dsl.extension.nodeLLMSendToolResultsStreaming
import ai.koog.agents.core.dsl.extension.onTextMessage
import ai.koog.agents.core.dsl.extension.onToolCalls
import ai.koog.agents.core.tools.SimpleTool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.serialization.typeToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest

class StreamedAnswerHistoryTest {
    /** Streams one canned answer per request and records every prompt it receives. */
    private class StreamingExecutor(private val answers: List<List<StreamFrame>>) :
        PromptExecutor() {
        val prompts = mutableListOf<Prompt>()

        override suspend fun execute(
            prompt: Prompt,
            model: LLModel,
            tools: List<ToolDescriptor>,
        ): Message.Assistant = error("only streaming requests are expected")

        override fun executeStreaming(
            prompt: Prompt,
            model: LLModel,
            tools: List<ToolDescriptor>,
        ): Flow<StreamFrame> {
            prompts += prompt
            return answers[prompts.size - 1].asFlow()
        }

        override suspend fun moderate(prompt: Prompt, model: LLModel): ModerationResult =
            ModerationResult(false, emptyMap())

        override suspend fun models(): List<LLModel> = listOf(model)

        override fun close() {}

        companion object {
            val model = LLModel(provider = LLMProvider("test", "Test"), id = "test-model")
        }
    }

    private class LookupTool :
        SimpleTool<Map<String, String>>(typeToken<Map<String, String>>(), "lookup", "Looks up.") {
        override suspend fun execute(args: Map<String, String>): String = "lookup-result"
    }

    /** The tool-call/tool-result part of the streaming chat strategy in [ChatService]. */
    private val strategy =
        strategy<String, String>("streamed") {
            val requestStream by nodeLLMRequestStreaming()
            val request by nodeCollectStreamedAnswer("collectRequest")
            val executeTools by nodeExecuteTools()
            val sendResultsStream by nodeLLMSendToolResultsStreaming()
            val sendResults by nodeCollectStreamedAnswer("collectSendResults")

            edge(nodeStart forwardTo requestStream)
            edge(requestStream forwardTo request)
            edge(request forwardTo executeTools onToolCalls { true })
            edge(request forwardTo nodeFinish onTextMessage { true })
            edge(executeTools forwardTo sendResultsStream)
            edge(sendResultsStream forwardTo sendResults)
            edge(sendResults forwardTo executeTools onToolCalls { true })
            edge(sendResults forwardTo nodeFinish onTextMessage { true })
        }

    @Test
    fun theNextRequestCarriesTheStreamedToolCallBeforeItsResult() = runTest {
        val executor =
            StreamingExecutor(
                listOf(
                    listOf(
                        StreamFrame.ToolCallComplete("call-1", "lookup", """{"q":"a"}"""),
                        StreamFrame.End("tool_calls"),
                    ),
                    listOf(StreamFrame.TextComplete("done"), StreamFrame.End("stop")),
                )
            )
        val agent =
            AIAgent(
                executor,
                AIAgentConfig(prompt("test") { system("Test.") }, StreamingExecutor.model, 10),
                strategy,
                ToolRegistry { tool(LookupTool()) },
            )

        agent.run("go")

        assertEquals(2, executor.prompts.size)
        val messages = executor.prompts[1].messages
        val callIndex =
            messages.indexOfFirst { message ->
                message is Message.Assistant &&
                    message.parts.any { it is MessagePart.Tool.Call && it.id == "call-1" }
            }
        val resultIndex =
            messages.indexOfFirst { message ->
                message is Message.User && message.parts.any { it is MessagePart.Tool.Result }
            }
        assertEquals(
            true,
            callIndex in 0..<resultIndex,
            "Expected the tool call before its result, got: $messages",
        )
    }
}
