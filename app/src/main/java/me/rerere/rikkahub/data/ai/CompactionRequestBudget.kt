package me.rerere.rikkahub.data.ai

/** Reserve the retry ceiling before partitioning input. The prose target is separate from
 * the generation allowance, which also pays for reasoning on providers that count it. */
internal data class CompactionRequestBudget(
    val summaryTargetTokens: Int,
    val maxOutputTokens: Int,
) {
    companion object {
        const val DEFAULT_OUTPUT_TOKENS = 32_768
        const val DEFAULT_RETRY_OUTPUT_TOKENS = 65_536
        val OUTPUT_RANGE = 1_024..1_048_576

        fun forAttempt(
            targetTokens: Int,
            contextLength: Int?,
            attempt: Int,
            outputTokens: Int = DEFAULT_OUTPUT_TOKENS,
            retryOutputTokens: Int = DEFAULT_RETRY_OUTPUT_TOKENS,
        ): CompactionRequestBudget {
            require(targetTokens > 0)
            require(attempt in 0..1)
            val context = contextLength?.takeIf { it > 0 } ?: 8_192
            require(context >= 2_048) { "Compression model needs at least 2048 context tokens" }
            val first = outputTokens.coerceIn(OUTPUT_RANGE).coerceAtMost(context / 2)
            val retry = retryOutputTokens.coerceIn(OUTPUT_RANGE).coerceAtLeast(first)
                .coerceAtMost(context / 2)
            val target = targetTokens.coerceIn(256, first / 2)
            return CompactionRequestBudget(
                summaryTargetTokens = if (attempt == 0) target else (target / 2).coerceAtLeast(256),
                maxOutputTokens = if (attempt == 0) first else retry,
            )
        }
    }
}
