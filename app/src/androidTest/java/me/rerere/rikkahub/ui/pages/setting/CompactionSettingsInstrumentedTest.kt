package me.rerere.rikkahub.ui.pages.setting

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File

class CompactionSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun capture(name: String) {
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "trajectory-qa/$name.png").apply {
            parentFile!!.mkdirs()
            outputStream().use {
                requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun manualCompactionBudgetsAndReasoningCanBeEditedAndPersisted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = GlobalContext.get().get<SettingsStore>()
        val vm = GlobalContext.get().get<SettingVM>()
        val before = runBlocking { store.settingsFlow.first { !it.init } }
        try {
            runBlocking { store.update { it.copy(enableAutoCompaction = false,
                compactionMaxOutputTokens = 32768, compactionRetryMaxOutputTokens = 65536,
                compactionReasoningLevel = ReasoningLevel.OFF) } }
            compose.setContent {
                val settings by store.settingsFlow.collectAsState()
                CompositionLocalProvider(LocalSettings provides settings,
                    LocalNavController provides Navigator(mutableListOf())) {
                    RikkahubTheme { Surface {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                            CompactionRuntimeSettingItem(settings, vm)
                        }
                    } }
                }
            }
            compose.onNode(hasText(context.getString(R.string.compaction_output_tokens)) and hasSetTextAction())
                .performScrollTo().performTextReplacement("49152")
            compose.onNode(hasText(context.getString(R.string.compaction_retry_output_tokens)) and hasSetTextAction())
                .performScrollTo().performTextReplacement("98304")
            compose.onNode(hasText(context.getString(R.string.compaction_retry_output_tokens)) and hasSetTextAction())
                .performImeAction()
            compose.waitUntil(5000) { store.settingsFlow.value.let {
                it.compactionMaxOutputTokens == 49152 && it.compactionRetryMaxOutputTokens == 98304
            } }
            compose.onNodeWithTag("compaction-reasoning").performScrollTo().performClick()
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
            compose.waitUntil(5000) { store.settingsFlow.value.compactionReasoningLevel == ReasoningLevel.HIGH }
            capture("pocket-compaction-reasoning")
            // Send Back to the foreground modal window without requiring activity-root focus.
            assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation
                .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            compose.waitUntil(5000) {
                compose.onAllNodesWithText(context.getString(R.string.reasoning_picker_title))
                    .fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(context.getString(R.string.compaction_runtime_title)).performScrollTo()
            compose.waitForIdle()
            capture("pocket-compaction-settings")
            val saved = runBlocking { store.settingsFlowRaw.first() }
            assertEquals(49152, saved.compactionMaxOutputTokens)
            assertEquals(98304, saved.compactionRetryMaxOutputTokens)
            assertEquals(ReasoningLevel.HIGH, saved.compactionReasoningLevel)
            assertFalse(saved.enableAutoCompaction)
            assertEquals(before.fastModelReasoningLevel, saved.fastModelReasoningLevel)
        } finally {
            runBlocking { store.update(before) }
        }
    }
}
