package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesStoreTest {
    @Test fun `compaction budgets and reasoning survive backups independently of chat settings`() {
        val settings = Settings(compactionMaxOutputTokens = 49152, compactionRetryMaxOutputTokens = 98304,
            compactionReasoningLevel = ReasoningLevel.HIGH, fastModelReasoningLevel = ReasoningLevel.LOW)
        val restored = JsonInstant.decodeFromString<Settings>(JsonInstant.encodeToString(settings))
        assertEquals(49152, restored.compactionMaxOutputTokens)
        assertEquals(98304, restored.compactionRetryMaxOutputTokens)
        assertEquals(ReasoningLevel.HIGH, restored.compactionReasoningLevel)
        assertEquals(ReasoningLevel.LOW, restored.fastModelReasoningLevel)
        val legacy = JsonObject(JsonInstant.parseToJsonElement(JsonInstant.encodeToString(settings)).jsonObject.filterKeys {
            it !in setOf("compactionMaxOutputTokens", "compactionRetryMaxOutputTokens", "compactionReasoningLevel")
        })
        val migrated = JsonInstant.decodeFromString<Settings>(legacy.toString())
        assertEquals(32768, migrated.compactionMaxOutputTokens)
        assertEquals(65536, migrated.compactionRetryMaxOutputTokens)
        assertEquals(ReasoningLevel.OFF, migrated.compactionReasoningLevel)
    }

    @Test fun `hooks default empty in existing backups`() {
        val legacy = JsonObject(JsonInstant.parseToJsonElement(JsonInstant.encodeToString(Settings())).jsonObject.filterKeys { it != "toolHooks" })
        assertTrue(JsonInstant.decodeFromString<Settings>(legacy.toString()).toolHooks.isEmpty())
    }

    @Test fun `hooks survive settings backup with scopes and skill action`() {
        val hook = me.rerere.rikkahub.data.model.ToolHook(
            name = "JADX reference",
            scope = me.rerere.rikkahub.data.model.ToolHookScope(workspaceIds = setOf("workspace-id"), inheritToSubagents = true),
            condition = me.rerere.rikkahub.data.model.ToolHookCondition(commandExecutable = "jadx", stderrContains = "unknown option"),
            action = me.rerere.rikkahub.data.model.ToolHookAction(type = me.rerere.rikkahub.data.model.ToolHookActionType.SKILL, skillName = "android-re", skillSection = "JADX"),
        )
        val settings = Settings(toolHooks = listOf(hook))
        assertEquals(settings.toolHooks, JsonInstant.decodeFromString<Settings>(JsonInstant.encodeToString(settings)).toolHooks)
    }

    @Test fun `generation runtime persists without changing legacy network settings`() {
        val legacy = JsonInstant.decodeFromString<NetworkSetting>("""{"proxyUrl":"http://proxy","enableAutoRetry":false}""")
        assertEquals(30, legacy.generationRuntime.readTimeoutMinutes)
        assertEquals(2, legacy.generationRuntime.parallelRequests)
        val custom = legacy.copy(generationRuntime = legacy.generationRuntime.copy(readTimeoutMinutes = 45, parallelRequests = 1))
        val restored = JsonInstant.decodeFromString<NetworkSetting>(JsonInstant.encodeToString(custom))
        assertEquals(custom, restored)
    }
    @Test
    fun `old backups inherit shared compaction runtime defaults`() {
        val fullJson = JsonInstant.encodeToString(Settings())
        val legacy = JsonObject(JsonInstant.parseToJsonElement(fullJson).jsonObject.filterKeys {
            it !in setOf("compactionRequestTimeoutMinutes", "compactionTotalTimeoutMinutes", "compactionParallelRequests")
        })
        val restored = JsonInstant.decodeFromString<Settings>(legacy.toString()).compactionRuntimeLimits()
        assertEquals(30 * 60_000L, restored.requestTimeoutMs)
        assertEquals(90 * 60_000L, restored.totalTimeoutMs)
        assertEquals(2, restored.parallelRequests)
    }

    @Test
    fun `custom compaction limits survive settings backup roundtrip`() {
        val settings = Settings(
            compactionRequestTimeoutMinutes = 30,
            compactionTotalTimeoutMinutes = 90,
            compactionParallelRequests = 1,
        )
        val restored = JsonInstant.decodeFromString<Settings>(JsonInstant.encodeToString(settings))
        assertEquals(settings.compactionRuntimeLimits(), restored.compactionRuntimeLimits())
    }

    @Test
    fun `compression target defaults to one percent of the active context`() {
        val settings = Settings()

        assertEquals(3_720, settings.getContextCompactionTargetTokens(372_000))
    }

    @Test
    fun `compression target uses a safe fallback without model metadata`() {
        val settings = Settings(contextCompactionTargetTokensK = null)

        assertEquals(2_000, settings.getContextCompactionTargetTokens(null))
        assertEquals(2_000, settings.getContextCompactionTargetTokens(0))
    }

    @Test
    fun `token threshold supplies context metadata for the one percent default`() {
        val settings = Settings(
            contextCompactionTargetTokensK = null,
            autoCompactionThresholdMode = AutoCompactionThresholdMode.TOKENS,
            autoCompactionThresholdTokensK = 372,
        )

        assertEquals(372_000, settings.getCompactionContextLength(null))
        assertEquals(3_720, settings.getContextCompactionTargetTokens(
            settings.getCompactionContextLength(null),
        ))
    }

    @Test fun `compression working budget never exceeds advertised model capacity`() {
        val settings = Settings(autoCompactionThresholdMode = AutoCompactionThresholdMode.TOKENS,
            autoCompactionThresholdTokensK = 372)
        assertEquals(128_000, settings.getCompactionContextLength(me.rerere.ai.provider.Model(contextLength = 128_000)))
        assertEquals(372_000, settings.getCompactionContextLength(me.rerere.ai.provider.Model(contextLength = 1_000_000)))
    }

    @Test
    fun `explicit compression target overrides the fixed default`() {
        val settings = Settings(contextCompactionTargetTokensK = 30)

        assertEquals(30_000, settings.getContextCompactionTargetTokens(372_000))
    }

    /**
     * #36: `subAgents` is a new field on [Settings]. An install that predates it wrote
     * JSON with no "subAgents" key at all - reproduced here by stripping the key from a fresh
     * encode - and it MUST still decode, defaulting to an empty list, the same way the
     * `mcpServers` / `assistants` list fields already do.
     */
    @Test
    fun `settings decodes when the subAgents key is absent, as in a pre-existing install`() {
        val fullJson = JsonInstant.encodeToString(Settings())
        val withoutSubAgents = JsonObject(
            JsonInstant.parseToJsonElement(fullJson).jsonObject.filterKeys { it != "subAgents" }
        )

        val decoded = JsonInstant.decodeFromString<Settings>(withoutSubAgents.toString())

        assertTrue(decoded.subAgents.isEmpty())
    }

    /**
     * Upstream RikkaHub added `MAX` (@SerialName "max") to `ReasoningLevel` on 2026-08-14. An
     * assistant JSON exported by upstream (or by this app after the level was added) carries
     * that literal string, so it MUST decode back to [ReasoningLevel.MAX] instead of failing
     * with an unknown-enum-constant error.
     */
    @Test
    fun `assistant decodes a reasoningLevel of max, as exported by upstream RikkaHub`() {
        val fullJson = JsonInstant.encodeToString(Assistant())
        val withMaxReasoning = JsonObject(
            JsonInstant.parseToJsonElement(fullJson).jsonObject.toMutableMap().apply {
                put("reasoningLevel", JsonPrimitive("max"))
            }
        )

        val decoded = JsonInstant.decodeFromString<Assistant>(withMaxReasoning.toString())

        assertEquals(ReasoningLevel.MAX, decoded.reasoningLevel)
    }
}
