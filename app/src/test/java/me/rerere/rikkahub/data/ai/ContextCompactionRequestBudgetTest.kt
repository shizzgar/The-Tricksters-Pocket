package me.rerere.rikkahub.data.ai

import org.junit.Assert.*
import org.junit.Test

class ContextCompactionRequestBudgetTest {
    @Test fun `retry requests a shorter complete summary with a larger generation allowance`() {
        val first = CompactionRequestBudget.forAttempt(16_384, 262_144, 0)
        val retry = CompactionRequestBudget.forAttempt(16_384, 262_144, 1)
        assertEquals(32_768, first.maxOutputTokens)
        assertEquals(65_536, retry.maxOutputTokens)
        assertTrue(first.summaryTargetTokens < first.maxOutputTokens)
        assertTrue(retry.summaryTargetTokens < first.summaryTargetTokens)
    }

    @Test fun `custom budgets are honored and do not limit summaries to the old 16k cap`() {
        val first = CompactionRequestBudget.forAttempt(32_768, 262_144, 0, 98_304, 131_072)
        val retry = CompactionRequestBudget.forAttempt(32_768, 262_144, 1, 98_304, 131_072)
        assertEquals(32_768, first.summaryTargetTokens)
        assertEquals(98_304, first.maxOutputTokens)
        assertEquals(131_072, retry.maxOutputTokens)
    }

    @Test fun `both attempts fit the same partitioned sources including a custom prompt`() {
        val overhead = 4096
        val context = 262_144
        val retry = CompactionRequestBudget.forAttempt(16_384, context, 1)
        val input = ContextCompactionPlanner.inputBudgetTokens(context, retry.maxOutputTokens,
            allowFullContext = true, promptOverheadTokens = overhead)
        val source = "code evidence ".repeat(90_000)
        val groups = ContextCompactionPlanner.partitionSources(listOf(source), input)
        assertTrue(groups.size > 1)
        for (attempt in 0..1) {
            val budget = CompactionRequestBudget.forAttempt(16_384, context, attempt)
            assertTrue(groups.all {
                ContextCompactionPlanner.estimateTokens(it.joinToString("\n\n")) +
                    overhead + budget.maxOutputTokens <= context
            })
        }
        assertEquals(source.filterNot(Char::isWhitespace), groups.flatten().joinToString("").filterNot(Char::isWhitespace))
    }

    @Test fun `small unknown contexts and malformed imported budgets stay bounded`() {
        for (context in listOf(null, 0, 8192, 2048)) {
            for (attempt in 0..1) {
                val budget = CompactionRequestBudget.forAttempt(Int.MAX_VALUE, context, attempt,
                    Int.MAX_VALUE, -1)
                assertTrue(budget.maxOutputTokens <= (context?.takeIf { it > 0 } ?: 8192) / 2)
                assertTrue(budget.summaryTargetTokens < budget.maxOutputTokens)
            }
        }
        val first = CompactionRequestBudget.forAttempt(2000, 262144, 0, 65536, 1024)
        val retry = CompactionRequestBudget.forAttempt(2000, 262144, 1, 65536, 1024)
        assertTrue(retry.maxOutputTokens >= first.maxOutputTokens)
    }
}
