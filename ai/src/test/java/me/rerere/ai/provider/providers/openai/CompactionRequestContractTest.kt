package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.*
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.configureSessionHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class CompactionRequestContractTest {
    @Test fun `Qwen compaction honors dedicated settings without chat overrides or runtime metadata`() {
        val provider = ProviderSetting.OpenAI(baseUrl = "http://aitower:8000/v1")
        val model = Model(modelId = "Qwen/Qwen3.8-27B-AWQ-INT4", abilities = listOf(ModelAbility.REASONING))
        val params = TextGenerationParams(model, reasoningLevel = ReasoningLevel.OFF, maxTokens = 32768,
            sessionId = "conversation:compaction:operation:1", requestTimeoutMillis = 1_800_000,
            priority = GenerationPriority.COMPACTION, isCompaction = true,
            customBody = listOf(CustomBody("thinking_token_budget", JsonPrimitive(8192)),
                CustomBody("reasoning_effort", JsonPrimitive("xhigh")),
                CustomBody("max_tokens", JsonPrimitive(16384)),
                CustomBody("max_completion_tokens", JsonPrimitive(8192)),
                CustomBody("chat_template_kwargs", buildJsonObject {
                    put("enable_thinking", true)
                    put("preserve_other_setting", true)
                })))
        val api = ChatCompletionsAPI(OkHttpClient(), KeyRoulette.default())
        val method = ChatCompletionsAPI::class.java.getDeclaredMethod("buildChatCompletionRequest",
            List::class.java, TextGenerationParams::class.java, ProviderSetting.OpenAI::class.java,
            Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val body = method.invoke(api, listOf(UIMessage.user("Summarize this conversation")), params, provider, false) as JsonObject
        assertEquals("none", body["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(32768, body["max_tokens"]?.jsonPrimitive?.int)
        assertFalse(body.containsKey("max_completion_tokens"))
        assertFalse(body["chat_template_kwargs"]!!.jsonObject.containsKey("enable_thinking"))
        assertTrue(body["chat_template_kwargs"]!!.jsonObject["preserve_other_setting"]!!.jsonPrimitive.boolean)
        val highBody = method.invoke(api, listOf(UIMessage.user("Summarize")),
            params.copy(reasoningLevel = ReasoningLevel.HIGH, maxTokens = 98304), provider, false) as JsonObject
        assertEquals("high", highBody["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(98304, highBody["max_tokens"]?.jsonPrimitive?.int)
        assertFalse(body.containsKey("thinking_token_budget"))
        assertFalse(body.containsKey("requestTimeoutMillis"))
        assertFalse(body.containsKey("priority"))
        assertFalse(body.containsKey("sessionId"))
        assertFalse(body.containsKey("isCompaction"))
        val chatBody = method.invoke(api, listOf(UIMessage.user("Hello")), params.copy(isCompaction = false), provider, false) as JsonObject
        assertEquals("xhigh", chatBody["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(16384, chatBody["max_tokens"]?.jsonPrimitive?.int)
        val request = Request.Builder().url(provider.baseUrl)
            .configureSessionHeaders(provider.baseUrl, params.sessionId).build()
        assertEquals("conversation:compaction:operation:1", request.header("X-Session-ID"))
    }
    @Test fun `Responses compaction keeps the selected reasoning and output budget`() {
        val params = TextGenerationParams(
            model = Model(modelId = "qwen", abilities = listOf(ModelAbility.REASONING)),
            reasoningLevel = ReasoningLevel.LOW, maxTokens = 65536, isCompaction = true,
            customBody = listOf(CustomBody("max_output_tokens", JsonPrimitive(16384)),
                CustomBody("reasoning", buildJsonObject { put("effort", "xhigh") })),
        )
        val api = ResponseAPI(OkHttpClient())
        val provider = ProviderSetting.OpenAI(baseUrl = "http://localhost:18451/v1")
        val body = api.buildRequestBody(provider, listOf(UIMessage.user("Summarize")), params, false)
        assertEquals(65536, body["max_output_tokens"]?.jsonPrimitive?.int)
        assertEquals("low", body["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
        val off = api.buildRequestBody(provider, listOf(UIMessage.user("Summarize")),
            params.copy(reasoningLevel = ReasoningLevel.OFF), false)
        assertEquals("none", off["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
    }

}
