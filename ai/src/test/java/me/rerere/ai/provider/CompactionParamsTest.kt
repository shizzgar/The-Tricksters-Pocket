package me.rerere.ai.provider

import kotlinx.serialization.json.*
import me.rerere.ai.core.ReasoningLevel
import org.junit.Assert.*
import org.junit.Test

class CompactionParamsTest {
    @Test fun `provider-specific overrides cannot replace dedicated settings`() {
        val params = TextGenerationParams(model = Model(modelId = "test"),
            reasoningLevel = ReasoningLevel.HIGH, maxTokens = 65536, isCompaction = true,
            customBody = listOf(
                CustomBody("generationConfig", buildJsonObject {
                    put("maxOutputTokens", 1024)
                    put("thinkingConfig", buildJsonObject { put("thinkingBudget", 32768) })
                    put("temperature", 0.3)
                }),
                CustomBody("output_config", buildJsonObject {
                    put("effort", "max")
                    put("format", "text")
                }),
                CustomBody("thinking", buildJsonObject { put("type", "enabled") }),
            ))
        val normalized = params.forCompaction()
        assertEquals(ReasoningLevel.HIGH, normalized.reasoningLevel)
        assertEquals(65536, normalized.maxTokens)
        val body = normalized.customBody.associate { it.key to it.value }
        assertEquals(setOf("temperature"), body["generationConfig"]!!.jsonObject.keys)
        assertEquals(setOf("format"), body["output_config"]!!.jsonObject.keys)
        assertFalse(body.containsKey("thinking"))
        assertEquals(params.copy(isCompaction = false), params.copy(isCompaction = false).forCompaction())
        assertEquals(normalized, normalized.forCompaction())
    }
}
