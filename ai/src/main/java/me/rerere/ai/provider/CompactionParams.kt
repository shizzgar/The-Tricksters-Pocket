package me.rerere.ai.provider

import kotlinx.serialization.json.JsonObject

/** Keep dedicated compaction settings authoritative over the model's chat overrides.
 * Provider-specific reasoning serialization is retained; no backend-specific extension is injected. */
fun TextGenerationParams.forCompaction(): TextGenerationParams {
    if (!isCompaction) return this
    val protectedKeys = setOf(
        "max_tokens", "max_completion_tokens", "max_output_tokens", "maxOutputTokens",
        "reasoning", "reasoning_effort", "thinking", "thinking_budget", "thinking_token_budget",
        "enable_thinking", "thinkingConfig",
    )
    return copy(
        customBody = customBody.mapNotNull { entry ->
            when {
                entry.key in protectedKeys -> null
                entry.key in setOf("chat_template_kwargs", "generationConfig", "output_config") -> {
                    val fields = (entry.value as? JsonObject)?.filterKeys {
                        it !in protectedKeys && it != "enableThinking" && it != "thinkingBudget" &&
                            !(entry.key == "output_config" && it == "effort")
                    }.orEmpty()
                    fields.takeIf { it.isNotEmpty() }?.let { entry.copy(value = JsonObject(it)) }
                }
                else -> entry
            }
        },
    )
}
