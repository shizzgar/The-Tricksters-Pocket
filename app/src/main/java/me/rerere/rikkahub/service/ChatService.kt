package me.rerere.rikkahub.service

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.coroutineContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.forCompaction
import me.rerere.rikkahub.data.ai.CompactionRequestBudget
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.canResumeToolExecution
import me.rerere.ai.ui.finishPendingTools
import me.rerere.ai.ui.finishReasoning
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.ai.ui.limitContext
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import me.rerere.rikkahub.CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.utils.cancelNotification
import me.rerere.rikkahub.utils.sendNotification
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.applyAndAcknowledge
import me.rerere.rikkahub.data.ai.GenerationChunk
import me.rerere.rikkahub.data.ai.AgentTaskRecord
import me.rerere.rikkahub.data.ai.AgentTaskCycleState
import me.rerere.rikkahub.data.ai.GenerationSliceOutcome
import me.rerere.rikkahub.data.ai.GenerationStopReason
import me.rerere.rikkahub.data.ai.SessionJournal
import me.rerere.rikkahub.data.ai.conversationCheckpoint
import me.rerere.rikkahub.data.ai.shouldContinueTask
import me.rerere.rikkahub.data.ai.canContinueAutomatically
import me.rerere.rikkahub.data.ai.GenerationLoop
import me.rerere.rikkahub.data.ai.CompactionRuntimeLimits
import me.rerere.rikkahub.data.ai.ContextBudgetPlanner
import me.rerere.rikkahub.data.ai.ContextCompactionPlanner
import me.rerere.rikkahub.data.ai.ContextCompactionPresentation
import me.rerere.rikkahub.data.ai.CompactedMessageView
import me.rerere.rikkahub.data.ai.ContextCompactionView
import me.rerere.rikkahub.data.ai.TranslationHandler
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.InvalidMcpServerNamesException
import me.rerere.rikkahub.data.ai.tools.LocalTools
import me.rerere.rikkahub.data.ai.tools.createSearchTools
import me.rerere.rikkahub.data.ai.tools.createSkillTools
import me.rerere.rikkahub.data.ai.tools.createWorkspaceTools
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.rikkahub.data.preferences.isWorkspaceToolName
import me.rerere.rikkahub.data.files.SkillManager
import me.rerere.rikkahub.data.ai.transformers.Base64ImageToLocalFileTransformer
import me.rerere.rikkahub.data.ai.transformers.DocumentAsPromptTransformer
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import me.rerere.rikkahub.data.ai.transformers.PlaceholderTransformer
import me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformer
import me.rerere.rikkahub.data.ai.transformers.RegexOutputTransformer
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformer
import me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformer
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.compactionRuntimeLimits
import me.rerere.rikkahub.data.datastore.AutoCompactionThresholdMode
import me.rerere.rikkahub.data.datastore.DEFAULT_AUTO_MODEL_ID
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCompactionContextLength
import me.rerere.rikkahub.data.datastore.getContextCompactionTargetTokens
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationCompaction
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.data.model.copyLocalAttachments
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.ai.tools.termuxContext
import me.rerere.rikkahub.data.ai.tools.isScopedWorkspaceTool
import me.rerere.workspace.WorkspaceShellStatus
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException
import me.rerere.rikkahub.utils.applyPlaceholders
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.uuid.Uuid

private const val TAG = "ChatService"
private const val MAX_FULL_CONTEXT_MAP_GROUPS = 8
/**
 * Cap the automatic-compaction raw tail at half of the trigger threshold (after reserving room
 * for the summary itself). Landing right at the trigger means the very next tool result crosses
 * it again, forcing a brand-new summary - a new request prefix and therefore a full cache miss -
 * on almost every turn. Leaving this much headroom lets several turns reuse the same cached
 * prefix before compaction has to fire again.
 */
private const val COMPACTION_TAIL_BUDGET_PERCENT = 50
private const val MIN_AUTOMATIC_TAIL_BUDGET_TOKENS = 512
/**
 * Streaming chunks can arrive once per token. Persisting every chunk rewrites all message nodes
 * and can throttle the provider, while persisting only at the end loses the visible response when
 * the user changes screens or the process is killed. Keep the durable snapshot reasonably fresh
 * without turning Room into the stream's bottleneck.
 */
private const val STREAMING_PERSIST_INTERVAL_MS = 500L

private fun Throwable.isContextLimitError(): Boolean {
    val markers = listOf(
        "context length",
        "context window",
        "maximum context",
        "max context",
        "context length exceeded",
        "maximum tokens",
        "prompt is too long",
        "prompt too long",
        "too many tokens",
        "token limit",
        "input is too long",
        "exceeds the model",
        "exceed.*context",
    )
    return generateSequence(this) { it.cause }
        .take(8)
        .any { cause ->
            val text = (cause.message.orEmpty() + " " + cause.toString())
                .lowercase()
                .replace('_', ' ')
            markers.any { marker ->
                if (marker.contains(".*")) Regex(marker).containsMatchIn(text) else marker in text
            }
        }
}

internal fun backgroundTextGenerationParams(
    model: Model,
    reasoningLevel: ReasoningLevel = ReasoningLevel.OFF,
    sessionId: String? = null,
    priority: me.rerere.ai.provider.GenerationPriority = me.rerere.ai.provider.GenerationPriority.BACKGROUND,
): TextGenerationParams = TextGenerationParams(
    model = model,
    reasoningLevel = reasoningLevel,
    sessionId = sessionId,
    priority = priority,
    customHeaders = model.customHeaders,
    customBody = model.customBodies,
)

/**
 * Resolve the compression model's usable context ceiling. The token-threshold setting is an
 * explicit user-controlled limit when that mode is selected, which also covers providers such
 * as Codex whose model list does not publish context metadata.
 */
internal fun compactionContextLength(settings: Settings, model: Model): Int? =
    settings.getCompactionContextLength(model)

/**
 * Resolve the model to compress against. `settings.compressModelId` defaults to (and is
 * user-selectable as) the "Auto" placeholder, a literal [Model] owned by the built-in
 * "RikkaHub" provider, which ships disabled — so resolving it as a real model and then
 * discovering its provider is disabled used to surface as an opaque failure. Falls through, in
 * order: the configured model (unless it's the Auto placeholder or its provider is disabled),
 * the current chat model (same guard), then the first model belonging to any enabled provider.
 * Returns null only when none of those is usable.
 */
internal fun resolveCompressionModel(settings: Settings): Model? {
    fun Model.takeIfUsable(): Model? {
        if (id == DEFAULT_AUTO_MODEL_ID) return null
        val provider = findProvider(settings.providers) ?: return null
        return if (provider.enabled) this else null
    }

    settings.findModelById(settings.compressModelId)?.takeIfUsable()?.let { return it }
    settings.getCurrentChatModel()?.takeIfUsable()?.let { return it }
    return settings.providers
        .filter { it.enabled }
        .flatMap { it.models }
        .firstNotNullOfOrNull { it.takeIfUsable() }
}

/** Message for the compression failure thrown when [resolveCompressionModel] finds nothing
 *  usable, naming the setting so the resulting error card is actionable. */
internal fun compressionModelUnavailableMessage(): String =
    "No enabled provider is available for compression. Set a different model under " +
        "\"Compress Model\" in Settings."

/**
 * Locates the [UIMessagePart.Tool] with [toolCallId] anywhere in [conversation]'s message
 * nodes, across every message version in each node (not just the currently-selected
 * branch) - the same scope [ChatService.handleToolApproval] mutates. Returns null if no
 * such part exists.
 */
internal fun findToolCallPart(conversation: Conversation, toolCallId: String): UIMessagePart.Tool? =
    conversation.messageNodes.asSequence()
        .flatMap { it.messages.asSequence() }
        .flatMap { it.parts.asSequence() }
        .filterIsInstance<UIMessagePart.Tool>()
        .firstOrNull { it.toolCallId == toolCallId }

/**
 * Returns [conversation] with the [UIMessagePart.Tool] matching [toolCallId] replaced by
 * [transform]'s result, wherever it appears (see [findToolCallPart]). Returns [conversation]
 * unchanged if no matching part exists.
 */
internal fun replaceToolCallPart(
    conversation: Conversation,
    toolCallId: String,
    transform: (UIMessagePart.Tool) -> UIMessagePart.Tool,
): Conversation {
    var found = false
    val updatedNodes = conversation.messageNodes.map { node ->
        node.copy(
            messages = node.messages.map { msg ->
                msg.copy(
                    parts = msg.parts.map { part ->
                        if (part is UIMessagePart.Tool && part.toolCallId == toolCallId) {
                            found = true
                            transform(part)
                        } else part
                    }
                )
            }
        )
    }
    return if (found) conversation.copy(messageNodes = updatedNodes) else conversation
}

/**
 * Result for a non-advancing automatic-compaction boundary (see
 * [ChatService.createAutomaticCompaction]): keep the existing compaction as a no-op rather
 * than aborting the turn, unless there is none to fall back to. Pure so the no-op-vs-throw
 * split is unit-testable without constructing a [ChatService].
 */
internal fun automaticCompactionNoOpResult(existingCompaction: ConversationCompaction?): ConversationCompaction =
    existingCompaction
        ?: throw IllegalStateException("No new messages available for automatic compaction")

/**
 * Records [compaction] via [onCreated] only when it is non-null, then returns it unchanged.
 * [ChatService.createAutomaticCompaction] returns null for a no-op boundary rather than the
 * pre-existing compaction (see its kdoc), specifically so its callers can tell a no-op apart
 * from a freshly created compaction when populating
 * [me.rerere.rikkahub.data.ai.CompactedMessageView.newlyCreatedAutoCompaction] -- recording a
 * no-op there would attach a "context compacted" tool card announcing a compaction that never
 * happened. Pure so the capture rule is unit-testable without constructing a [ChatService].
 */
internal fun recordAutoCompactionIfCreated(
    compaction: ConversationCompaction?,
    onCreated: (ConversationCompaction) -> Unit,
): ConversationCompaction? {
    compaction?.let(onCreated)
    return compaction
}

/**
 * A turn "stalled" when it ended without producing text the user can read: a hard failure
 * (any error, including retry exhaustion), or a success whose final assistant message carries
 * only reasoning/tool parts (or a blank text part) with no non-blank [UIMessagePart.Text].
 * Deliberate non-goal: detecting mid-sentence truncation of a turn that DID produce text -
 * there is no reliable signal for that, so it is treated as not stalled.
 */
internal fun isStalledTurn(succeeded: Boolean, lastMessage: UIMessage?): Boolean {
    if (!succeeded) return true
    if (lastMessage == null || lastMessage.role != MessageRole.ASSISTANT) return false
    return lastMessage.parts.filterIsInstance<UIMessagePart.Text>().none { it.text.isNotBlank() }
}

internal fun createForkConversation(
    source: Conversation,
    messageNodes: List<MessageNode>,
    existingTitles: Set<String> = emptySet(),
): Conversation = Conversation(
    id = Uuid.random(),
    assistantId = source.assistantId,
    title = generateSequence(1) { it + 1 }
        .map { "${source.title}($it)" }
        .first { it !in existingTitles },
    messageNodes = messageNodes,
    customSystemPrompt = source.customSystemPrompt,
    modeInjectionIds = source.modeInjectionIds,
    lorebookIds = source.lorebookIds,
    workspaceCwd = source.workspaceCwd,
    folderId = source.folderId,
)

data class ChatError(
    val id: Uuid = Uuid.random(),
    val title: String? = null,
    val error: Throwable,
    val conversationId: Uuid? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val solution: ChatErrorSolution? = null,
)

enum class ChatErrorSolution {
    CheckFastModelSettings,
}

private val inputTransformers by lazy {
    listOf(
        TimeReminderTransformer,
        PromptInjectionTransformer,
        PlaceholderTransformer,
        DocumentAsPromptTransformer,
        OcrTransformer,
    )
}

private val outputTransformers by lazy {
    listOf(
        ThinkTagTransformer,
        Base64ImageToLocalFileTransformer,
        RegexOutputTransformer,
    )
}

class ChatService(
    private val context: Application,
    private val appScope: AppScope,
    private val appEventBus: AppEventBus,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val memoryRepository: MemoryRepository,
    private val generationLoop: GenerationLoop,
    private val translationHandler: TranslationHandler,
    private val templateTransformer: TemplateTransformer,
    private val providerManager: ProviderManager,
    private val localTools: LocalTools,
    private val chatToolFactory: ChatToolFactory,
    val mcpManager: McpManager,
    private val filesManager: FilesManager,
    private val skillManager: SkillManager,
    private val toolApprovalPreferences: me.rerere.rikkahub.data.preferences.ToolApprovalPreferences,
    private val workspaceRepository: WorkspaceRepository,
    private val folderRepository: FolderRepository,
    private val projectRepository: me.rerere.rikkahub.data.repository.ProjectRepository? = null,
) {
    private val hookRuntimeStore = me.rerere.rikkahub.data.ai.hooks.HookRuntimeStore.at(context.filesDir)
    private val hookContentResolver = me.rerere.rikkahub.data.ai.hooks.ToolHookContentResolver(skillManager)

    private suspend fun toolHookRuntime(
        conversation: Conversation,
        assistant: Assistant,
    ): me.rerere.rikkahub.data.ai.hooks.ToolHookRuntime {
        hookRuntimeStore.reconcileHistory(conversation.id.toString(), conversation.currentMessages)
        val settings = settingsStore.settingsFlow.value
        val ancestors = mutableSetOf<Uuid>()
        val parentAssistants = mutableSetOf<Uuid>()
        val parentWorkspaces = mutableSetOf<String>()
        var parentId = conversation.parentConversationId
        while (parentId != null && ancestors.size < 32 && ancestors.add(parentId)) {
            val parent = conversationRepo.getConversationById(parentId) ?: break
            parentAssistants += parent.assistantId
            settings.assistants.firstOrNull { it.id == parent.assistantId }?.let { configured ->
                val effective = projectRepository?.effectiveAssistant(parent.id, configured, settings) ?: configured
                effective.workspaceId?.toString()?.let(parentWorkspaces::add)
            }
            parentId = parent.parentConversationId
        }
        return me.rerere.rikkahub.data.ai.hooks.ToolHookRuntime(
            store = hookRuntimeStore,
            conversationId = conversation.id.toString(),
            turnId = conversation.currentMessages.lastOrNull { it.role == MessageRole.USER }?.id?.toString()
                ?: conversation.id.toString(),
            rules = { settingsStore.settingsFlow.value.toolHooks },
            scope = me.rerere.rikkahub.data.ai.hooks.ToolHookScopeContext(
                assistantId = assistant.id,
                workspaceId = assistant.workspaceId?.toString(),
                conversationId = conversation.id,
                isSubagent = conversation.parentConversationId != null || conversation.subAgentRunId != null,
                parentAssistantIds = parentAssistants,
                parentWorkspaceIds = parentWorkspaces,
                ancestorConversationIds = ancestors,
            ),
            resolveContent = hookContentResolver::resolve,
        )
    }

    // workspace 系统提示注入 (依赖 workspaceRepository, 故在类内构造)
    private val workspaceReminderTransformer = WorkspaceReminderTransformer(workspaceRepository)

    // 统一会话管理
    private val sessions = ConcurrentHashMap<Uuid, ConversationSession>()
    private val _sessionsVersion = MutableStateFlow(0L)

    /**
     * Per-conversation mutex serialising state-mutating operations: handleToolApproval,
     * stopGeneration, the chunk-handling save path, and explicit DB writes. Without this
     * the audit reports identified multiple write races where a fresh approval mutation
     * gets clobbered by a concurrent write from a stale snapshot. Generation chunks
     * themselves are NOT held under this mutex — only the persist boundaries.
     */
    private val sessionMutexes = ConcurrentHashMap<Uuid, Mutex>()
    private fun mutexFor(conversationId: Uuid): Mutex =
        sessionMutexes.getOrPut(conversationId) { Mutex() }

    private val compactionMutexes = ConcurrentHashMap<Uuid, Mutex>()
    private val manualCompactionJobs = ConcurrentHashMap<Uuid, Deferred<Result<Unit>>>()
    private fun compactionMutexFor(conversationId: Uuid): Mutex =
        compactionMutexes.getOrPut(conversationId) { Mutex() }

    /** Serialises full conversation rewrites, including periodic streaming snapshots. */
    private val persistenceMutexes = ConcurrentHashMap<Uuid, Mutex>()
    private fun persistenceMutexFor(conversationId: Uuid): Mutex =
        persistenceMutexes.getOrPut(conversationId) { Mutex() }

    /**
     * A monotonically increasing marker lets a flush tell whether a newer stream chunk arrived
     * while the Room transaction was in progress. Removing only the marker we observed avoids
     * dropping that newer dirty state.
     */
    private val streamingPersistenceSequence = AtomicLong(0L)
    private val pendingStreamingPersistence = ConcurrentHashMap<Uuid, Long>()
    private val lastStreamingPersistAt = ConcurrentHashMap<Uuid, Long>()

    // This starts before the chat coroutine is dispatched, so a user can background the app
    // immediately after pressing Send without racing the foreground-service promotion.
    private val foregroundWorkTracker = ForegroundWorkTracker(
        onFirstAcquire = { ChatGenerationForegroundService.start(context) },
        onLastRelease = { ChatGenerationForegroundService.stop(context) },
    )

    /**
     * Per-conversation notification id / PendingIntent request-code allocator.
     *
     * conversationId.hashCode() (the previous scheme) can collide across different
     * conversationIds, which would let one conversation's live-update notification refresh
     * clobber another's, or let a stale PendingIntent's FLAG_UPDATE_CURRENT silently repoint
     * at the wrong conversation. This registry hands out a distinct, stable sequence number
     * per conversationId instead: stable so repeated calls keep landing on the same
     * notification/PendingIntent (update-in-place, no stacking), collision-free since two
     * different conversationIds can never share a slot.
     */
    private val conversationNotificationSequence = ConcurrentHashMap<Uuid, Int>()
    private val nextConversationNotificationSequence = AtomicInteger(0)

    private fun notificationSequenceFor(conversationId: Uuid): Int =
        conversationNotificationSequence.computeIfAbsent(conversationId) {
            nextConversationNotificationSequence.incrementAndGet()
        }

    /**
     * Hydrate the in-memory session for [conversationId] from disk if it's currently
     * blank. Used by entry points (callback handlers, approval handlers) that may be hit
     * after a process restart with an empty session map — without this they read an
     * empty Conversation, mutate it, and `saveConversation` then OVERWRITES the persisted
     * state with empty content (silent data loss). Idempotent and cheap when the session
     * is already populated.
     */
    suspend fun ensureHydrated(conversationId: Uuid) {
        val session = getOrCreateSession(conversationId)
        if (session.state.value.messageNodes.isEmpty()) {
            val fromDb = conversationRepo.getConversationById(conversationId) ?: return
            if (fromDb.messageNodes.isNotEmpty()) {
                session.state.value = fromDb
            }
        }
    }

    // 错误状态
    private val _errors = MutableStateFlow<List<ChatError>>(emptyList())
    val errors: StateFlow<List<ChatError>> = _errors.asStateFlow()

    fun addError(
        error: Throwable,
        conversationId: Uuid? = null,
        title: String? = null,
        solution: ChatErrorSolution? = null,
    ) {
        if (error is CancellationException) return
        _errors.update { it + ChatError(title = title, error = error, conversationId = conversationId, solution = solution) }
    }

    fun dismissError(id: Uuid) {
        _errors.update { list -> list.filter { it.id != id } }
    }

    fun clearAllErrors() {
        _errors.value = emptyList()
    }

    // 生成完成流
    private val _generationDoneFlow = MutableSharedFlow<Uuid>()
    val generationDoneFlow: SharedFlow<Uuid> = _generationDoneFlow.asSharedFlow()

    // 前台状态管理
    private val journal = SessionJournal.at(context.filesDir)
    init {
        me.rerere.rikkahub.data.ai.AgentTaskPolicy.initialize(context.filesDir)
        me.rerere.rikkahub.costguards.AuxiliaryTokenUsageStore.initialize(context.filesDir)
    }
    private val subAgentEngine: me.rerere.rikkahub.subagent.SubAgentEngine by lazy {
        org.koin.java.KoinJavaComponent.getKoin().get<me.rerere.rikkahub.subagent.SubAgentEngine>()
    }
    private val activeAgentTasks = ConcurrentHashMap<Uuid, AgentTaskRecord>()
    private val taskMutexes = ConcurrentHashMap<Uuid, Mutex>()
    private val recoveryStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun updateAgentTask(id: Uuid, expectedRunId: String? = null, transform: (AgentTaskRecord) -> AgentTaskRecord) {
        taskMutexes.getOrPut(id) { Mutex() }.withLock {
            val old = activeAgentTasks[id] ?: journal.task(id.toString()) ?: return@withLock
            if (expectedRunId != null && old.runId != expectedRunId) return@withLock
            val updated = transform(old).copy(updatedAt = System.currentTimeMillis())
            journal.saveTask(updated)
            if (activeAgentTasks.containsKey(id)) activeAgentTasks[id] = updated
        }
    }

    /** Recovery runs only when the Android application is running again, never bypassing force-stop. */
    private fun restoreAgentTasks() {
        if (!recoveryStarted.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.IO) {
            subAgentEngine.recover()
            if (!settingsStore.settingsFlow.first().networkSetting.generationRuntime.resumeTasksAfterRestart) return@launch
            journal.unfinished().forEach { task ->
                val id = runCatching { Uuid.parse(task.conversationId) }.getOrNull() ?: return@forEach
                if (getOrCreateSession(id).getJob() != null) return@forEach
                ensureHydrated(id)
                val current = getConversationFlow(id).value
                if (current.subAgentRunId != null) {
                    // Child execution needs an explicit recovery decision; never replay uncertain tools.
                    journal.saveTask(task.copy(status = "paused", reason = GenerationStopReason.PROCESS_LOST,
                        detail = "Child run interrupted. Review tool outcomes and resume explicitly; original policy and deadline remain."))
                    return@forEach
                }
                if (task.checkpoint == null || task.checkpoint != conversationCheckpoint(current.currentMessages)) {
                    journal.saveTask(task.copy(status = "paused", reason = GenerationStopReason.PROCESS_LOST,
                        detail = "Saved conversation differs from the task checkpoint; review before resuming."))
                } else {
                    resumeAgentTask(id, automatically = true)
                }
            }
        }
    }

    suspend fun agentTaskState(id: Uuid): AgentTaskRecord? = journal.task(id.toString())

    fun resumeAgentTask(id: Uuid, automatically: Boolean = false) {
        val session = getOrCreateSession(id)
        synchronized(session) {
            if (session.getJob() != null) return
            val job = launchGenerationJob(id) {
                ensureHydrated(id)
                val saved = journal.task(id.toString())
                if (automatically && !me.rerere.rikkahub.data.ai.mayRestoreAgentTask(saved,
                    conversationCheckpoint(getConversationFlow(id).value.currentMessages),
                    settingsStore.settingsFlow.first().networkSetting.generationRuntime.resumeTasksAfterRestart)) return@launchGenerationJob
                ensureReviewPolicy(id, resumeStopped = !automatically)
                handleMessageComplete(id, resumed = if (automatically) saved else saved?.copy(
                    loopGuardTrips = 0, startedAt = System.currentTimeMillis(),
                ))
            }
            session.setJob(job)
            job.start()
        }
    }

    private val _isForeground = MutableStateFlow(false)
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> { _isForeground.value = true; restoreAgentTasks() }
            Lifecycle.Event.ON_STOP -> {
                _isForeground.value = false
                // A user leaving the app does not cancel AppScope generation. Flush the latest
                // in-memory stream state while the process is still alive so returning to the
                // conversation (or an imminent process kill) never falls behind the UI.
                appScope.launch(Dispatchers.IO) {
                    runCatching { flushStreamingPersistence() }
                        .onFailure { Log.w(TAG, "flushStreamingPersistence on stop failed", it) }
                }
            }
            else -> {}
        }
    }

    private var agentOverlayJob: Job? = null

    init {
        me.rerere.ai.provider.GenerationTrace.sink = { id, source, payload -> journal.append(id, source, payload); Unit }
        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
        agentOverlayJob = AgentOverlayMonitor(context, settingsStore.settingsFlow, conversationRepo).start(
            appScope, getConversationJobs().map { jobs -> jobs.keys.mapNotNull { sessions[it] } },
        )
    }

    fun cleanup() = runCatching {
        agentOverlayJob?.cancel()
        agentOverlayJob = null
        AgentOverlay.hide(context)
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lifecycleObserver)
        manualCompactionJobs.values.forEach { it.cancel() }
        manualCompactionJobs.clear()
        sessions.values.forEach { it.cleanup() }
        sessions.clear()
        sessionMutexes.clear()
        compactionMutexes.clear()
        persistenceMutexes.clear()
        pendingStreamingPersistence.clear()
        lastStreamingPersistAt.clear()
    }.onFailure {
        // Don't let a teardown hiccup escape, but don't swallow it silently either —
        // a failure here can leave the lifecycle observer registered (slow leak).
        Log.w(TAG, "cleanup failed", it)
    }

    // ---- Session 管理 ----

    private fun getOrCreateSession(conversationId: Uuid): ConversationSession {
        var created = false
        val session = sessions.computeIfAbsent(conversationId) { id ->
            val settings = settingsStore.settingsFlow.value
            ConversationSession(
                id = id,
                initial = Conversation.ofId(
                    id = id,
                    assistantId = settings.getCurrentAssistant().id
                ),
                scope = appScope,
                onIdle = { removeSession(it) },
                onGenerationFinished = { id, cause ->
                    val session = sessions[id]
                    if (cause != null) session?.messageQueue?.pause()
                    if (session?.state?.value?.currentMessages?.any { message ->
                            message.parts.any { it is UIMessagePart.Tool && it.isPending }
                        } == true) {
                        session.messageQueue.failReplyWaiters(context.getString(R.string.chat_page_voice_tool_approval))
                    }
                    appScope.launch { dispatchNextQueuedMessage(id) }
                },
            ).also {
                created = true
            }
        }
        // Publish only after computeIfAbsent inserts the session. Background flow collectors
        // can otherwise observe the version before the session exists and miss its whole job.
        if (created) {
            _sessionsVersion.update { it + 1 }
            Log.i(TAG, "createSession: $conversationId (total: ${sessions.size})")
        }
        return session
    }

    private fun removeSession(conversationId: Uuid) {
        val session = sessions[conversationId] ?: return
        if (session.isInUse) {
            Log.d(TAG, "removeSession: skipped $conversationId (still in use)")
            return
        }
        if (sessions.remove(conversationId, session)) {
            session.cleanup()
            // Evict the per-conversation mutex so it doesn't accumulate forever.
            // dropSession() already removes it; removeSession() (idle eviction path)
            // was previously missing this cleanup, causing a slow leak on heavy-use
            // sessions where many conversations cycle in and out of memory.
            sessionMutexes.remove(conversationId)
            compactionMutexes.remove(conversationId)
            if (!pendingStreamingPersistence.containsKey(conversationId)) {
                persistenceMutexes.remove(conversationId)
                lastStreamingPersistAt.remove(conversationId)
            }
            _sessionsVersion.value++
            Log.i(TAG, "removeSession: $conversationId (remaining: ${sessions.size})")
        }
    }

    /**
     * Force-drop the in-memory session for [conversationId] regardless of refcount /
     * generation status. Used by /new in TelegramBotService to make sure a straggler
     * coroutine writing back to the session can't resurrect the conversation after the
     * user reset it. Safe to call when no session exists — no-op.
     */
    fun dropSession(conversationId: Uuid) {
        val manualCompaction = manualCompactionJobs.remove(conversationId)
        val session = sessions.remove(conversationId)
        manualCompaction?.cancel()
        if (session == null) return
        session.cleanup()
        sessionMutexes.remove(conversationId)
        compactionMutexes.remove(conversationId)
        pendingStreamingPersistence.remove(conversationId)
        lastStreamingPersistAt.remove(conversationId)
        persistenceMutexes.remove(conversationId)
        _sessionsVersion.value++
        Log.i(TAG, "dropSession: $conversationId (remaining: ${sessions.size})")
    }

    // ---- 引用管理 ----

    fun addConversationReference(conversationId: Uuid) {
        getOrCreateSession(conversationId).acquire()
    }

    fun removeConversationReference(conversationId: Uuid) {
        sessions[conversationId]?.release()
    }

    private fun launchWithConversationReference(
        conversationId: Uuid,
        block: suspend () -> Unit
    ): Job = appScope.launch {
        addConversationReference(conversationId)
        try {
            block()
        } finally {
            removeConversationReference(conversationId)
        }
    }

    // ---- 对话状态访问 ----

    fun getConversationFlow(conversationId: Uuid): StateFlow<Conversation> {
        return getOrCreateSession(conversationId).state
    }

    fun getGenerationJobStateFlow(conversationId: Uuid): Flow<Job?> {
        val session = sessions[conversationId] ?: return flowOf(null)
        return session.generationJob
    }

    fun getGenerationProgressFlow(conversationId: Uuid) = getOrCreateSession(conversationId).generationProgress.state

    fun getProcessingStatusFlow(conversationId: Uuid): StateFlow<String?> {
        return getOrCreateSession(conversationId).processingStatus
    }

    fun getConversationJobs(): Flow<Map<Uuid, Job?>> {
        return _sessionsVersion.flatMapLatest {
            val currentSessions = sessions.values.toList()
            if (currentSessions.isEmpty()) {
                flowOf(emptyMap())
            } else {
                combine(currentSessions.map { s ->
                    s.generationJob.map { job -> s.id to job }
                }) { pairs ->
                    pairs.filter { it.second != null }.toMap()
                }
            }
        }
    }

    private fun launchGenerationJob(
        conversationId: Uuid,
        keepAliveInBackground: Boolean = true,
        block: suspend () -> Unit,
    ): Job {
        if (!keepAliveInBackground) return appScope.launch(start = CoroutineStart.LAZY) { block() }

        val releaseForegroundWork = foregroundWorkTracker.acquire()
        return appScope.launch(start = CoroutineStart.LAZY) {
            try {
                awaitForegroundWorkReady()
                block()
            } finally {
                releaseForegroundWork()
            }
        }
    }


    // ---- 初始化对话 ----

    suspend fun initializeConversation(conversationId: Uuid, selectAssistant: Boolean = true) {
        val session = getOrCreateSession(conversationId)
        val before = session.state.value
        // Opening a live child chat must never replace streamed state with an older DB snapshot.
        if (session.getJob() != null || before.messageNodes.isNotEmpty()) {
            if (selectAssistant) settingsStore.updateAssistant(before.assistantId)
            return
        }
        val saved = conversationRepo.getConversationById(conversationId)
        if (saved != null) {
            session.state.compareAndSet(before, saved)
            if (selectAssistant) settingsStore.updateAssistant(session.state.value.assistantId)
        } else {
            val currentSettings = settingsStore.settingsFlowRaw.first()
            val assistant = currentSettings.getCurrentAssistant()
            val initial = Conversation.ofId(
                id = conversationId, assistantId = assistant.id, newConversation = true,
            ).updateCurrentMessages(assistant.presetMessages)
            // A send or live update that happened during the read wins over initialization.
            session.state.compareAndSet(before, initial)
        }
    }

    // ---- 发送消息 ----

    fun getMessageQueueFlow(conversationId: Uuid): StateFlow<MessageQueueState> =
        getOrCreateSession(conversationId).messageQueue.state

    fun removeQueuedMessage(conversationId: Uuid, messageId: Uuid) {
        sessions[conversationId]?.messageQueue?.remove(messageId)?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    fun beginEditQueuedMessage(conversationId: Uuid, messageId: Uuid): QueuedMessage? =
        sessions[conversationId]?.messageQueue?.beginEdit(messageId)

    fun finishEditQueuedMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>? = null
    ) {
        sessions[conversationId]?.messageQueue?.finishEdit(messageId, parts)
            ?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    private fun cleanupQueuedAttachments(previous: QueuedMessage) {
        val candidates = previous.parts.localFileUrls()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                // 未打开的会话及未选中的分支也可能引用同一附件。
                val persistedReferences =
                    candidates.filter { conversationRepo.hasFileReference(it) }.toSet()
                // 数据库查询挂起期间队列可能已推进，删除前重新读取内存引用。
                val currentSessions = sessions.values.toList()
                val unusedFiles = unreferencedQueuedAttachmentUrls(
                    previous = previous,
                    conversations = currentSessions.map { it.state.value },
                    pendingMessages = currentSessions.flatMap {
                        it.messageQueue.state.value.messages + listOfNotNull(it.submittingMessage)
                    },
                ) - persistedReferences
                if (unusedFiles.isNotEmpty()) {
                    filesManager.deleteChatFiles(unusedFiles.map { it.toUri() })
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 无法确认引用时保留文件，避免误删。
                Log.w(TAG, "Failed to clean queued attachments", e)
            }
        }
    }

    fun resumeMessageQueue(conversationId: Uuid) {
        sessions[conversationId]?.messageQueue?.resume()
        dispatchNextQueuedMessage(conversationId)
    }

    fun sendMessage(conversationId: Uuid, content: List<UIMessagePart>, answer: Boolean = true) {
        if (content.isEmptyInputMessage()) return
        val session = getOrCreateSession(conversationId)
        synchronized(session) {
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            session.messageQueue.enqueue(content, answer, steerActiveTask = session.getJob() != null, explicitUserTurn = true)
            dispatchNextQueuedMessage(conversationId)
        }
    }

    /** Durable run outbox supplies a stable id; crash/retry cannot duplicate the parent message. */
    suspend fun enqueueAgentCompletion(conversationId: Uuid, deliveryId: Uuid, text: String): Boolean {
        if (conversationRepo.getConversationById(conversationId)?.messageNodes?.any { node -> node.messages.any { it.id == deliveryId } } == true) return true
        ensureHydrated(conversationId)
        val session = getOrCreateSession(conversationId)
        synchronized(session) {
            if (session.state.value.messageNodes.any { node -> node.messages.any { it.id == deliveryId } }) return false
            if (session.submittingMessage?.id != deliveryId) {
                session.messageQueue.enqueue(listOf(UIMessagePart.Text(text)), answer = true,
                    steerActiveTask = session.getJob() != null, id = deliveryId)
                dispatchNextQueuedMessage(conversationId)
            }
        }
        // Acknowledgement is checked on the next recovery too; the durable outbox remains
        // pending until the exact message id is present in the persisted conversation.
        return conversationRepo.getConversationById(conversationId)?.messageNodes?.any { node ->
            node.messages.any { it.id == deliveryId }
        } == true
    }

    /** Enqueue immediately; the result belongs to this item even after edits or later turns. */
    fun enqueueVoiceMessage(conversationId: Uuid, text: String): Deferred<String?> {
        val session = getOrCreateSession(conversationId)
        val reply = CompletableDeferred<String?>()
        synchronized(session) {
            check(text.isNotBlank()) { context.getString(R.string.chat_page_voice_empty) }
            check(!session.messageQueue.state.value.paused || session.messageQueue.state.value.messages.isEmpty()) {
                context.getString(R.string.chat_page_voice_resume_queue)
            }
            check(session.state.value.currentMessages.none { message ->
                message.parts.any { it is UIMessagePart.Tool && it.isPending }
            }) { context.getString(R.string.chat_page_voice_tools_before_resume) }
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            session.messageQueue.enqueue(listOf(UIMessagePart.Text(text)), reply = reply, explicitUserTurn = true)
            dispatchNextQueuedMessage(conversationId)
        }
        return reply
    }

    private fun dispatchNextQueuedMessage(conversationId: Uuid): Job? {
        val session = sessions[conversationId] ?: return null
        synchronized(session) {
            // A pending tool approval is still part of the current turn.
            if (session.getJob() != null || session.state.value.currentMessages.any { message ->
                    message.parts.any { it is UIMessagePart.Tool && it.isPending }
                }) return null
            val next = session.messageQueue.takeNext() ?: return null
            session.submittingMessage = next
            return sendQueuedMessage(session, next)
        }
    }

    private fun sendQueuedMessage(session: ConversationSession, queued: QueuedMessage): Job {
        val conversationId = session.id
        val content = queued.parts
        val answer = queued.answer
        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = answer,
        ) {
            try {
                finishInterruptedPendingTools(conversationId)

                // The chat screen can be recreated before its asynchronous initialization
                // finishes. Load the durable conversation before taking the snapshot used for
                // the new user message, otherwise that message can be appended to an empty
                // in-memory session and visually replace the recovered history.
                ensureHydrated(conversationId)
                ensureReviewPolicy(conversationId, resumeStopped = answer && queued.explicitUserTurn)
                val currentConversation = session.state.value
                // Resolve the assistant from the conversation's own assistantId, not the
                // global current-assistant pointer — otherwise switching assistants mid-
                // generation makes one conversation preprocess input with another's config.
                val settings = settingsStore.settingsFlow.first()
                val assistant = settings.getAssistantById(currentConversation.assistantId)
                    ?: settings.getCurrentAssistant()
                val processedContent = preprocessUserInputParts(content, assistant)

                // 添加消息到列表
                val withUser = if (currentConversation.currentMessages.any { it.id == queued.id }) currentConversation else currentConversation.copy(
                    messageNodes = currentConversation.messageNodes + UIMessage(
                        id = queued.id,
                        role = MessageRole.USER,
                        parts = processedContent,
                    ).toMessageNode(),
                )
                saveConversation(conversationId, withUser)
                session.submittingMessage = null

                // Phase 16 — fast-path router. If the assistant has it enabled and the user's
                // message matches a deterministic intent, run the matching tool and inject the
                // result as a synthetic assistant message — skipping the LLM entirely.
                // Conservative: any match failure (tool throws, no result) falls back to the
                // normal LLM path. Headless conversations and non-text messages are skipped.
                val routedHandled = if (answer)
                    tryFastPathRoute(conversationId, processedContent, withUser, assistant)
                else false

                // 开始补全 — only if router didn't handle the turn
                if (answer && !routedHandled) {
                    handleMessageComplete(conversationId)
                }

                queued.reply?.completeWith(runCatching {
                    val messages = session.state.value.currentMessages
                    check(!session.messageQueue.state.value.paused) { context.getString(R.string.chat_page_voice_generation_failed) }
                    check(messages.none { message -> message.parts.any { it is UIMessagePart.Tool && it.isPending } }) {
                        context.getString(R.string.chat_page_voice_tool_approval)
                    }
                    val previousIds = currentConversation.currentMessages.map { it.id }.toSet()
                    messages.filter { it.id !in previousIds && it.role == MessageRole.ASSISTANT }
                        .joinToString("\n") { it.toText() }
                })
                // Voice owns playback, including when its observer has already left the page.
                // The ordinary autoplay collector must not read a late voice reply again.
                if (queued.reply == null) _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                queued.reply?.completeExceptionally(e)
                e.printStackTrace()
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_send_message))
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) queued.reply?.completeExceptionally(cause)
            synchronized(session) {
                if (session.submittingMessage?.id == queued.id) session.submittingMessage = null
            }
        }
        session.setJob(job)
        return job
    }

    /**
     * Phase 16 — fast-path router entry. Returns `true` if the router successfully handled
     * the turn (synthesised an assistant message and stored it) so the caller knows to skip
     * the normal LLM dispatch. Returns `false` to fall through.
     */
    private suspend fun tryFastPathRoute(
        conversationId: Uuid,
        userParts: List<UIMessagePart>,
        afterUserSave: me.rerere.rikkahub.data.model.Conversation,
        assistant: Assistant,
    ): Boolean {
        // Headless paths (cron / sub-agent / external-automation / workflow) must always go
        // through the LLM — the fast-path is a per-user-turn optimisation, not a system-flow.
        if (afterUserSave.subAgentRunId != null || me.rerere.rikkahub.data.ai.tools.HeadlessConversations.isHeadless(conversationId)) return false
        // Reviews need the scoped workspace and budget guard of the normal execution path.
        if (me.rerere.rikkahub.data.ai.AgentTaskPolicy.get(conversationId.toString())?.readOnly == true) return false

        // assistant is resolved from the conversation's own assistantId by the caller — do NOT
        // re-read the global getCurrentAssistant() here or a mid-turn assistant switch makes the
        // router read fastPathRouterEnabled / localTools off the wrong assistant.
        if (!assistant.fastPathRouterEnabled) return false

        val userText = userParts.filterIsInstance<UIMessagePart.Text>().joinToString(" ") { it.text }.trim()
        if (userText.isBlank()) return false

        val match = me.rerere.rikkahub.skills.FastPathRouter.route(userText) ?: return false

        // Tool list construction is non-trivial on assistants with many enabled categories
        // (allocates a fresh List<Tool> each call). Defer until AFTER a router match so the
        // common no-match path stays at a single regex scan + an early return.
        // Fast-path is gated on !isHeadless above; pass the caller context so any tools the
        // router fires inherit the right assistant id (workflows / sub-agents / etc).
        val tools = localTools.getTools(
            assistant.localTools,
            me.rerere.rikkahub.data.ai.tools.ToolInvocationContext(
                callerAssistantId = assistant.id.toString(),
                callerConversationId = conversationId.toString(),
                isHeadless = false,  // gated above
            ),
        ).let { me.rerere.rikkahub.data.ai.AgentToolPolicy.filter(it, conversationId.toString(), assistant.readOnlyTools) }
        val tool = tools.firstOrNull { it.name == match.toolName } ?: run {
            android.util.Log.d("FastPathRouter", "matched intent=${match.intent} but tool=${match.toolName} not registered for assistant; falling through")
            return false
        }

        // Defence-in-depth — even though v1's intent set is read-only, run HARDLINE here so
        // that adding a side-effecting intent later (e.g. "set brightness 50%") can't bypass
        // the floor by routing around the LLM-tool-call path that normally enforces it.
        val hardlineReason = me.rerere.rikkahub.data.ai.tools.HardlineCommandGuard
            .checkTool(match.toolName, match.args.toString())
        if (hardlineReason != null) {
            android.util.Log.w("FastPathRouter", "hardline-blocked intent=${match.intent} tool=${match.toolName}: $hardlineReason; falling through to LLM")
            return false
        }

        val rendered: String = try {
            val out = tool.execute(match.args)
            val rawText = out.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
            val parsed = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(rawText).jsonObject
            }.getOrNull()
            val formatted = if (match.format != null && parsed != null) {
                runCatching { match.format.invoke(parsed) }
                    .onFailure { Log.w("FastPathRouter", "formatter for intent=${match.intent} threw; falling back to raw text", it) }
                    .getOrNull()
            } else null
            // Fall back to raw text if formatter throws or produces nothing.
            formatted?.takeIf { it.isNotBlank() } ?: rawText
        } catch (t: Throwable) {
            android.util.Log.w("FastPathRouter", "tool ${match.toolName} threw, falling back to LLM", t)
            me.rerere.rikkahub.skills.FastPathRouterLog.record(
                me.rerere.rikkahub.skills.FastPathRouterLog.Entry(
                    whenMs = System.currentTimeMillis(),
                    intent = match.intent,
                    toolName = match.toolName,
                    userText = userText.take(120),
                    resultPreview = "tool threw: ${t.message?.take(80)}",
                    skippedLlm = false,
                )
            )
            return false
        }

        // Inject synthetic assistant message into the conversation.
        val withAssistant = afterUserSave.copy(
            messageNodes = afterUserSave.messageNodes + UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Text(rendered)),
            ).toMessageNode(),
        )
        saveConversation(conversationId, withAssistant)
        me.rerere.rikkahub.skills.FastPathRouterLog.record(
            me.rerere.rikkahub.skills.FastPathRouterLog.Entry(
                whenMs = System.currentTimeMillis(),
                intent = match.intent,
                toolName = match.toolName,
                userText = userText.take(120),
                resultPreview = rendered.take(200),
                skippedLlm = true,
            )
        )
        return true
    }

    private fun preprocessUserInputParts(
        parts: List<UIMessagePart>,
        assistant: Assistant,
    ): List<UIMessagePart> {
        return parts.map { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    part.copy(
                        text = part.text.replaceRegexes(
                            assistant = assistant,
                            scope = AssistantAffectScope.USER,
                            visual = false
                        )
                    )
                }

                else -> part
            }
        }
    }

    // ---- 重新生成消息 ----

    fun regenerateAtMessage(
        conversationId: Uuid,
        message: UIMessage,
        regenerateAssistantMsg: Boolean = true
    ) = synchronized(getOrCreateSession(conversationId)) {
        val session = getOrCreateSession(conversationId)
        val previousJob = session.getJob()

        val releaseForegroundWork = foregroundWorkTracker.acquire()
        val job = appScope.launch {
            try {
                awaitForegroundWorkReady()
                previousJob?.join()
                val conversation = session.state.value

                // Locate the message's node up front. indexOf returns -1 when the node is no
                // longer in the conversation (e.g. it was edited or removed between the tap and
                // here). Both branches index off this: the USER branch would subList(0, 0) and
                // silently wipe the conversation, and the regenerate branch builds `0..<-1`,
                // whose endInclusive is -2, which handleMessageComplete turns into
                // subList(0, -1) and crashes ("fromIndex(0) > toIndex(-1)"). Bail on not-found.
                val node = conversation.getMessageNodeByMessage(message)
                val indexAt = conversation.messageNodes.indexOf(node)
                if (indexAt < 0) {
                    Log.w(TAG, "regenerateAtMessage: node for message ${message.id} not in conversation; skipping")
                    return@launch
                }
                if (message.role == MessageRole.USER || regenerateAssistantMsg) {
                    ensureReviewPolicy(conversationId, resumeStopped = true)
                }
                if (message.role == MessageRole.USER) {
                    // 如果是用户消息，则截止到当前消息
                    val newConversation = conversation.copy(
                        messageNodes = conversation.messageNodes.subList(0, indexAt + 1)
                    )
                    clearCompactionIfPrefixChanged(
                        conversationId,
                        before = conversation.messageNodes,
                        after = newConversation.messageNodes,
                        reason = "regenerate from user message",
                    )
                    saveConversation(conversationId, newConversation)
                    handleMessageComplete(conversationId)
                } else {
                    if (regenerateAssistantMsg) {
                        clearCompactionIfPrefixChanged(
                            conversationId,
                            before = conversation.messageNodes,
                            after = conversation.messageNodes.take(indexAt),
                            reason = "regenerate assistant message",
                        )
                        handleMessageComplete(conversationId, messageRange = 0..<indexAt)
                    } else {
                        saveConversation(conversationId, conversation)
                    }
                }

                _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_regenerate_message))
            } finally {
                releaseForegroundWork()
            }
        }

        session.setJob(job)
    }

    // ---- 处理工具调用审批 ----

    /** Scope of an "approve" decision. Once = this single tool call only. ChatScope =
     *  every future call of the same tool name in this conversation (until /new). Always =
     *  every future call of this tool name across the whole app, persisted to disk. */
    enum class ApprovalScope { Once, ChatScope, Always }

    fun handleToolApproval(
        conversationId: Uuid,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
        answer: String? = null,
        scope: ApprovalScope = ApprovalScope.Once,
        toolName: String? = null,
    ) {
        val session = getOrCreateSession(conversationId)
        val convMutex = mutexFor(conversationId)

        // Snapshot the prior generation job BEFORE the appScope.launch below replaces it
        // via setJob. session.setJob runs synchronously after launch returns; the launched
        // body is dispatched and runs LATER (Dispatchers.Main posts to the looper). So
        // calling session.getJob() inside the body would return THIS very job — and
        // cancelAndJoin would self-cancel the resume coroutine: saveConversation's first
        // suspend then throws CancellationException, the tool stays Pending, and the
        // generation never resumes. The YOLO toggle masked this because auto-approval
        // skips the Pending → handleToolApproval path entirely.
        val priorGenerationJob = session.getJob()

        val releaseForegroundWork = foregroundWorkTracker.acquire()
        val job = appScope.launch {
            var changedPendingApproval = false
            try {
                awaitForegroundWorkReady()
                // Join before acquiring the write mutex: the predecessor may need that
                // mutex to persist its final tool result. Double taps never start a new turn.
                afterPreviousGeneration(priorGenerationJob) {
                    convMutex.withLock {
                        ensureHydrated(conversationId)
                        val conversation = session.state.value
                        val pending = conversation.currentMessages.flatMap { it.getTools() }
                            .firstOrNull { it.toolCallId == toolCallId && it.isPending } ?: return@withLock
                        val newApprovalState = when {
                            answer != null -> ToolApprovalState.Answered(answer)
                            approved -> ToolApprovalState.Approved
                            else -> ToolApprovalState.Denied(reason)
                        }
                        val updatedNodes = conversation.messageNodes.map { node ->
                            node.copy(messages = node.messages.map { msg ->
                                msg.copy(parts = msg.parts.map { part ->
                                    if (part is UIMessagePart.Tool && part.toolCallId == toolCallId && part.isPending)
                                        part.copy(approvalState = newApprovalState) else part
                                })
                            })
                        }
                        withContext(NonCancellable) {
                            saveConversation(conversationId, conversation.copy(messageNodes = updatedNodes))
                            if (approved && scope != ApprovalScope.Once && (toolName == null || pending.toolName == toolName)) {
                                when (scope) {
                                    ApprovalScope.ChatScope -> me.rerere.rikkahub.data.ai.tools.ToolApprovalAllowList.grantForChat(conversationId, pending.toolName)
                                    ApprovalScope.Always -> grantAlwaysScope(conversationId, pending.toolName)
                                    ApprovalScope.Once -> Unit
                                }
                            }
                        }
                        changedPendingApproval = true
                    }
                }
                // Outside the mutex: kick off the resume generation if no tools remain pending.
                // (handleMessageComplete is a long-running flow collect; holding the mutex
                // through generation would block every subsequent state mutation for the turn.)
                val pendingNow = session.state.value.messageNodes.any { node ->
                    node.currentMessage.parts.any { part ->
                        part is UIMessagePart.Tool && part.isPending
                    }
                }
                if (changedPendingApproval && !pendingNow) {
                    handleMessageComplete(conversationId, approvalContinuation = true)
                }
                _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_tool_approval))
            } finally {
                releaseForegroundWork()
            }
        }

        session.setJob(job, cancelPrevious = false)
    }

    /** Always-scope grant for [toolName]. Workspace tools (the "workspace_" prefix,
     *  reserved by createWorkspaceTools) must NOT land in the global always-allow set -
     *  that set is checked in every workspace, so a global grant would silently override
     *  each workspace's own per-tool toggle. Route those through a per-workspace override
     *  instead, resolving the workspace the same way createWorkspaceToolsIfReady does
     *  (via the conversation's assistant). Fall back to a ChatScope-style grant (this
     *  conversation only) when no workspace is resolvable, never the global set. */
    private suspend fun grantAlwaysScope(conversationId: Uuid, toolName: String) {
        ensureReviewPolicy(conversationId)
        val conversation = conversationRepo.getConversationById(conversationId)
        val settings = settingsStore.settingsFlow.first()
        val assistant = conversation?.let { settings.getAssistantById(it.assistantId) }?.let {
            projectRepository?.effectiveAssistant(conversationId, it, settings) ?: it
        }
        val workspaceId = assistant?.workspaceId?.toString()
        val workspace = workspaceId?.let { workspaceRepository.getById(it) }
        if (isScopedWorkspaceTool(toolName, workspace?.termuxPath != null)) {
            val granted = workspaceId != null &&
                workspaceRepository.setToolApproval(workspaceId, toolName, needsApproval = false)
            if (!granted) {
                // Workspace row missing (delete/grant race) or unresolvable - fall back to
                // the chat-scoped grant so the user's Always tap never silently does nothing.
                if (workspaceId != null) {
                    Log.w(TAG, "setToolApproval found no workspace row for '$workspaceId', falling back to chat-scoped grant for '$toolName'")
                }
                me.rerere.rikkahub.data.ai.tools
                    .ToolApprovalAllowList.grantForChat(conversationId, toolName)
            }
        } else {
            toolApprovalPreferences.grantAlways(toolName)
        }
    }

    /** Outcome of [rerunTool]. [Failure.message] is a short, non-localized diagnostic
     *  meant to be interpolated into a localized wrapper string in the UI, matching
     *  DirectModeActionRunner.StepResult.Failed's error strings. */
    sealed class RerunToolResult {
        data object Success : RerunToolResult()
        data class Failure(val message: String) : RerunToolResult()
    }

    /**
     * Re-executes the already-executed [UIMessagePart.Tool] identified by [toolCallId] in
     * [conversationId] and replaces its output in place. Modeled on the two existing
     * outside-the-generation-loop precedents: tryFastPathRoute's tool lookup + execute
     * above, and DirectModeActionRunner's guard + 60s timeout wrapping.
     *
     * Refuses while a generation job is active for the conversation so this can't race the
     * normal loop's own read-modify-write of the same message (same class of race
     * handleToolApproval's priorGenerationJob comment documents).
     *
     * Runs on [appScope] rather than the caller's coroutine - like sendMessage,
     * handleToolApproval, and regenerateAtMessage - so the up-to-60s tool.execute() and the
     * persist step below survive the caller (the sheet's button scope) being cancelled by a
     * dismiss/navigate-away instead of losing the result silently.
     */
    suspend fun rerunTool(conversationId: Uuid, toolCallId: String): RerunToolResult =
        appScope.async { rerunToolInternal(conversationId, toolCallId) }.await()

    private suspend fun rerunToolInternal(conversationId: Uuid, toolCallId: String): RerunToolResult {
        val session = getOrCreateSession(conversationId)
        if (session.isGenerating) {
            return RerunToolResult.Failure("a generation is already running for this conversation")
        }
        // Pin the session for the rest of this function. handleToolApproval keeps its
        // session alive across its own async work by setting the generation job
        // (isGenerating implies isInUse); rerunTool must NOT do that - setting a job would
        // flip `loading`/`isGenerating` for the whole conversation just because a tool is
        // being re-run, hiding regenerate buttons and other rerun buttons for no reason.
        // acquire()/release() pins the same way addConversationReference does (refCount),
        // without touching isGenerating. Without this, the 5s idle-eviction timer
        // (ConversationSession.IDLE_TIMEOUT_MS) can remove the session out from under the
        // up-to-60s tool.execute() below the moment the user navigates away (that drops
        // ChatVM's reference), and the write-back at the end would silently land in a
        // freshly-recreated blank session instead. The fallback below still covers the
        // remaining edge case where the session is gone anyway (e.g. dropSession(), which
        // explicitly ignores refcount).
        session.acquire()
        try {
            // Only the fast lookup/validation below runs under the mutex - matching the
            // class doc's "persist boundaries only" contract. tool.execute() (up to 60s)
            // below runs UNLOCKED so a concurrent handleToolApproval/stopGeneration on this
            // conversation doesn't block on this rerun.
            val (toolPart, tool) = mutexFor(conversationId).withLock {
                // Re-resolve the session under the lock instead of trusting `session`
                // pinned above: dropSession() (e.g. /new) removes it from the map
                // regardless of refcount, so a racing caller could have dropped it and
                // had a fresh session recreated for the same conversationId while we
                // waited for this lock. Checking/reading through the stale object would
                // miss a generation that started on the replacement session.
                val liveSession = getOrCreateSession(conversationId)
                if (liveSession.isGenerating) {
                    return RerunToolResult.Failure("a generation is already running for this conversation")
                }

                ensureHydrated(conversationId)
                val conversation = liveSession.state.value
                val toolPart = findToolCallPart(conversation, toolCallId)
                    ?: return RerunToolResult.Failure("tool call not found")
                if (!toolPart.isExecuted) {
                    return RerunToolResult.Failure("tool has not completed its first run yet")
                }

                val hardlineReason = me.rerere.rikkahub.data.ai.tools.HardlineCommandGuard
                    .checkTool(toolPart.toolName, toolPart.input)
                if (hardlineReason != null) {
                    return RerunToolResult.Failure("blocked: $hardlineReason")
                }

                val settings = settingsStore.settingsFlow.first()
                val assistant = settings.getAssistantById(conversation.assistantId) ?: settings.getCurrentAssistant()
                val model = settings.findModelById(
                    conversation.chatModelId ?: assistant.chatModelId ?: settings.chatModelId
                ) ?: return RerunToolResult.Failure("no chat model selected")

                val tools = buildToolsForRerun(assistant, conversationId, conversation, model, settings)
                val tool = tools.firstOrNull { it.name == toolPart.toolName }
                    ?: return RerunToolResult.Failure("tool '${toolPart.toolName}' is not available")

                toolPart to tool
            }

            checkExecutionBudget(conversationId, reserveStep = false)?.let {
                return RerunToolResult.Failure("Execution stopped: ${it.name}")
            }
            val startedAt = System.currentTimeMillis()
            val executionTimer = me.rerere.ai.ui.ToolExecutionTimer()
            val executionAttemptId = java.util.UUID.randomUUID().toString()
            val output = try {
                if (toolPart.toolName.startsWith("termux_")) {
                    tool.execute(toolPart.inputAsJson())
                } else {
                    withTimeoutOrNull(60_000L) { tool.execute(toolPart.inputAsJson()) }
                        ?: return RerunToolResult.Failure("timed out after 60s; execution outcome is unknown")
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Log.w(TAG, "rerunTool: tool=${toolPart.toolName} threw", t)
                return RerunToolResult.Failure("${t::class.simpleName}: ${t.message.orEmpty()}".take(500))
            } finally {
                executionTimer.finish()
            }

            // Apply against the LATEST state, not the pre-execute snapshot captured above -
            // sendMessage/handleToolApproval etc. can mutate the conversation during the
            // up-to-60s tool.execute() call. updateConversationState's atomic
            // StateFlow.update re-applies replaceToolCallPart against whatever is current
            // at write time, so a concurrent write in the meantime isn't silently reverted
            // the way overwriting with this function's stale `conversation` snapshot would.
            val currentConversation = sessions[conversationId]?.state?.value
                ?: conversationRepo.getConversationById(conversationId)
                ?: return RerunToolResult.Failure("conversation no longer exists")
            val currentSettings = settingsStore.settingsFlow.value
            val configuredAssistant = currentSettings.getAssistantById(currentConversation.assistantId) ?: currentSettings.getCurrentAssistant()
            val currentAssistant = projectRepository?.effectiveAssistant(conversationId, configuredAssistant, currentSettings) ?: configuredAssistant
            val hookTool = toolHookRuntime(currentConversation, currentAssistant).completed(toolPart.copy(
                output = output, executionStartedAt = startedAt, executionAttemptId = executionAttemptId,
                executionDurationMs = executionTimer.elapsedMillis(), executionTimer = null,
            ))
            var applied = false
            val toolReplacer: (UIMessagePart.Tool) -> UIMessagePart.Tool = {
                applied = true
                it.copy(output = output, executionStartedAt = startedAt, executionAttemptId = executionAttemptId,
                    executionDurationMs = executionTimer.elapsedMillis(), executionTimer = null,
                    hookNotices = (it.hookNotices + hookTool.hookNotices).distinctBy { notice -> notice.id })
            }
            val sessionStillTracked = mutexFor(conversationId).withLock {
                if (!sessions.containsKey(conversationId)) return@withLock false
                updateConversationState(conversationId) { current ->
                    replaceToolCallPart(current, toolCallId, toolReplacer)
                }
                true
            }
            if (sessionStillTracked) {
                if (!applied) {
                    return RerunToolResult.Failure("tool call not found")
                }
                // Re-resolve the session rather than reading through `session` pinned at
                // the top of this function: updateConversationState() above applied the
                // update to whatever session is CURRENTLY in the map, which can be a
                // different object than `session` if dropSession() replaced it
                // mid-execute. Saving the old object's state here would silently revert
                // the update just made.
                saveConversation(conversationId, getOrCreateSession(conversationId).state.value)
            } else {
                // The session is gone despite the pin above (e.g. an explicit
                // dropSession() elsewhere ignores refcount). updateConversationState
                // would silently recreate a blank one and drop this result into it, so
                // instead apply straight to the repository-loaded conversation and
                // persist it there - mirrors renameConversation's sync-memory-then-persist
                // rule - so a completed re-run is never discarded.
                val stored = conversationRepo.getConversationById(conversationId)
                    ?: return RerunToolResult.Failure("conversation no longer exists")
                val updated = replaceToolCallPart(stored, toolCallId, toolReplacer)
                if (!applied) {
                    return RerunToolResult.Failure("tool call not found")
                }
                saveConversation(conversationId, updated)
            }
            return RerunToolResult.Success
        } finally {
            session.release()
        }
    }

    /**
     * Builds the tool list available to [assistant] in [conversationId]/[conversation] for
     * [rerunTool], outside the generation loop. Mirrors the components handleMessageComplete's
     * inline tool assembly uses (local tools, workspace tools, skill tools, namespaced MCP
     * tools) rather than duplicating that list literal. Unlike that inline assembly, an
     * MCP server with an invalid name is simply skipped here (no addError/abort - a rerun
     * targeting such a tool just reports "not available" like any other missing tool, since
     * this path never sends tool schemas to a model).
     */
    private suspend fun buildToolsForRerun(
        assistant: Assistant,
        conversationId: Uuid,
        conversation: Conversation,
        model: Model,
        settings: Settings,
        includeDisabled: Boolean = false,
    ): List<Tool> = buildList {
        ensureReviewPolicy(conversationId)
        val effectiveAssistant = projectRepository?.effectiveAssistant(conversationId, assistant, settings) ?: assistant
        if (me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch(effectiveAssistant, model)) {
            addAll(createSearchTools(settings))
        }
        val invocationCtx = me.rerere.rikkahub.data.ai.tools.ToolInvocationContext(
            callerAssistantId = assistant.id.toString(),
            callerConversationId = conversationId.toString(),
            isHeadless = me.rerere.rikkahub.data.ai.tools.HeadlessConversations.isHeadless(conversationId),
            isSubAgent = conversation.subAgentRunId != null,
            modelCanSeeImages = Modality.IMAGE in model.inputModalities,
            termuxWorkspace = effectiveAssistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }?.termuxContext(conversation.workspaceCwd),
        )
        addAll(localTools.getTools(effectiveAssistant.localTools, invocationCtx, includeDisabled = includeDisabled))
        addAll(createWorkspaceToolsIfReady(effectiveAssistant.workspaceId?.toString(), conversation.workspaceCwd))
        addAll(me.rerere.rikkahub.data.ai.tools.TaskArtifactTools.create(conversationId, effectiveAssistant,
            workspaceRepository, me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir)))
        projectRepository?.let { addAll(me.rerere.rikkahub.data.ai.tools.ProjectReferenceTools.create(conversationId, it, context.filesDir)) }
        mcpManager.getAllAvailableTools().forEach { (serverId, serverName, mcpTool) ->
            if (serverName.isEmpty() || !serverName.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) return@forEach
            val mcpToolName = me.rerere.rikkahub.data.ai.mcp.buildMcpToolName(serverId, serverName, mcpTool.name)
            add(
                Tool(
                    name = mcpToolName,
                    description = mcpTool.description ?: "",
                    parameters = { mcpTool.inputSchema },
                    needsApproval = {
                        me.rerere.rikkahub.data.ai.tools
                            .ToolApprovalDefaults.requiresApproval(mcpToolName) || mcpTool.needsApproval
                    },
                    execute = { mcpManager.callTool(serverId, mcpTool.name, it.jsonObject) },
                )
            )
        }
    }.let { tools ->
        if (includeDisabled) tools else me.rerere.rikkahub.data.ai.AgentToolPolicy.filter(
            me.rerere.rikkahub.data.ai.tools.filterLocalTools(tools, assistant.disabledLocalTools),
            conversationId.toString(), assistant.readOnlyTools,
        )
    }

    /** Chat Jobs uses the same inherited workspace and durable owner as the assistant's tools. */
    suspend fun requestTermuxJobs(conversationId: Uuid, request: JsonObject): JsonObject {
        ensureReviewPolicy(conversationId)
        val settings = settingsStore.settingsFlow.value
        val chat = getConversationFlow(conversationId).value
        val configured = settings.getAssistantById(chat.assistantId) ?: settings.getCurrentAssistant()
        val assistant = projectRepository?.effectiveEnvironment(conversationId, configured, settings, chat)?.assistant ?: configured
        val workspace = assistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }
        val termux = workspace?.termuxContext(chat.workspaceCwd)
        return me.rerere.rikkahub.data.ai.tools.local.termuxJobRequest(
            context, termux?.owner ?: conversationId.toString(), request,
            legacyOwner = termux?.root?.let { "workspace:$it" },
        )
    }

    /** Builds declarations only: this inspection never executes a tool or probes a remote backend. */
    suspend fun inspectEnvironment(conversationId: Uuid): me.rerere.rikkahub.data.model.ChatEnvironmentSnapshot {
        ensureReviewPolicy(conversationId)
        val settings = settingsStore.settingsFlow.value
        val chat = getConversationFlow(conversationId).value
        val configured = settings.getAssistantById(chat.assistantId) ?: settings.getCurrentAssistant()
        val environment = projectRepository?.effectiveEnvironment(conversationId, configured, settings, chat)
            ?: me.rerere.rikkahub.data.repository.EffectiveChatEnvironment(
                configured,
                if (configured.workspaceId == null) me.rerere.rikkahub.data.repository.WorkspaceSource.NONE
                else me.rerere.rikkahub.data.repository.WorkspaceSource.ASSISTANT,
                null, null, configured.readOnlyTools,
            )
        val assistant = environment.assistant
        val workspace = environment.workspaceId?.let { workspaceRepository.getById(it.toString()) }
        val installed = skillManager.listSkills().map { it.name }.toSet()
        val model = settings.findModelById(chat.chatModelId ?: assistant.chatModelId ?: settings.chatModelId)
        var readiness = me.rerere.rikkahub.data.model.assistantReadiness(
            assistant.copy(chatModelId = chat.chatModelId ?: assistant.chatModelId, readOnlyTools = environment.readOnly),
            settings, listOfNotNull(workspace), installed,
        )
        val declaredTools = if (model == null) emptyList() else buildToolsForRerun(
            assistant, conversationId, chat, model, settings, includeDisabled = true,
        )
        // Memory is added by GenerationLoop immediately before filtering the request's tools.
        // Reuse its declarations without binding any executable repository operation here.
        val memoryTools = if (!assistant.enableMemory) emptyList() else
            me.rerere.rikkahub.data.ai.tools.buildMemoryTools(
                json = me.rerere.rikkahub.utils.JsonInstant,
                onCreation = { error("Inspection only") },
                onUpdate = { _, _ -> error("Inspection only") },
                onDelete = { error("Inspection only") },
            )
        val catalog = declaredTools + memoryTools
        if (catalog.isNotEmpty() && model != null && ModelAbility.TOOL !in model.abilities &&
            me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_TOOLS !in readiness.issues) {
            readiness = readiness.copy(issues = readiness.issues + me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_TOOLS)
        }
        val policyBlocked = catalog.filterNot {
            me.rerere.rikkahub.data.ai.AgentToolPolicy.permits(it.name, conversationId.toString(), environment.readOnly)
        }.map { it.name }.distinct().sorted()
        val modelReady = model != null && ModelAbility.TOOL in model.abilities && readiness.issues.none { it in setOf(
            me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_MISSING,
            me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_DISABLED,
            me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_NOT_CHAT,
            me.rerere.rikkahub.data.model.AssistantReadinessIssue.MODEL_TOOLS,
        ) }
        val tools = if (!modelReady) emptyList() else me.rerere.rikkahub.data.ai.AgentToolPolicy.filter(
            me.rerere.rikkahub.data.ai.tools.filterLocalTools(catalog, assistant.disabledLocalTools),
            conversationId.toString(), environment.readOnly,
        ).map { it.name }.distinct().sorted()
        val cwd = workspace?.termuxContext(chat.workspaceCwd)?.workingDirectory ?: workspace?.let {
            val relative = chat.workspaceCwd.orEmpty().removePrefix("/workspace/").removePrefix("/workspace")
            me.rerere.workspace.rootfsWorkingDirectory(relative)
        } ?: if (me.rerere.rikkahub.data.ai.tools.LocalToolOption.Termux in assistant.localTools)
            me.rerere.rikkahub.data.ai.tools.resolveTermuxWorkingDirectory(null) else null
        return me.rerere.rikkahub.data.model.ChatEnvironmentSnapshot(
            environment, readiness, cwd, tools, assistant.disabledLocalTools.sorted(), policyBlocked,
            (assistant.enabledSkills intersect installed).sorted(), "use_skill" in tools,
        )
    }

    private suspend fun ensureReviewPolicy(id: Uuid, resumeStopped: Boolean = false) {
        val scope = me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir).reviewScope(id.toString()) ?: return
        val execution = currentCoroutineContext()
        withContext(Dispatchers.IO) {
            // Stop and an explicit resume share the same session lock. A cancelled pending
            // send can never clear a Stop that arrived while its metadata was loading.
            synchronized(getOrCreateSession(id)) {
                execution.ensureActive()
                me.rerere.rikkahub.data.ai.AgentTaskPolicy.ensureReview(id.toString(), scope.workspaceId, resumeStopped)
            }
        }
    }

    private suspend fun checkExecutionBudget(id: Uuid, reserveStep: Boolean): GenerationStopReason? {
        ensureReviewPolicy(id)
        val policy = me.rerere.rikkahub.data.ai.AgentTaskPolicy.get(id.toString())
        if (policy?.stopped == true) return GenerationStopReason.CANCELLED
        if (policy != null && System.currentTimeMillis() >= policy.deadlineAtMs) return GenerationStopReason.TASK_DEADLINE
        val live = getConversationFlow(id).value
        var root = live
        val visited = mutableSetOf(root.id)
        while (root.parentConversationId != null && visited.add(root.parentConversationId!!)) {
            root = conversationRepo.getConversationById(root.parentConversationId!!) ?: break
        }
        val settings = settingsStore.settingsFlow.value
        val owner = settings.getAssistantById(root.assistantId)
        val snapshot = me.rerere.rikkahub.costguards.TokenBudgetTracker.taskSnapshot(live, conversationRepo,
            owner?.tokenBudgetSoftCap, owner?.tokenBudgetHardCap)
        if (snapshot.status == me.rerere.rikkahub.costguards.TokenBudgetTracker.BudgetStatus.OVER_HARD)
            return GenerationStopReason.BUDGET_LIMIT
        return if (reserveStep) me.rerere.rikkahub.data.ai.AgentTaskPolicy.reserveStep(id.toString()) else null
    }

    // ---- 处理消息补全 ----

    private suspend fun applySteeringInput(
        session: ConversationSession,
        input: List<QueuedMessage>,
        runId: String,
        boundary: String,
    ) {
        val settings = settingsStore.settingsFlow.first()
        val assistant = settings.getAssistantById(session.state.value.assistantId) ?: settings.getCurrentAssistant()
        val additions = input.map { queued ->
            UIMessage(id = queued.id, role = MessageRole.USER, parts = preprocessUserInputParts(queued.parts, assistant))
        }
        currentCoroutineContext().ensureActive()
        // Commit the accepted prefix as one operation. A Stop during preprocessing leaves
        // the reserved messages in the queue; a Stop after commit retains them in history.
        withContext(NonCancellable) {
            val current = session.state.value
            val knownIds = current.currentMessages.map { it.id }.toSet()
            val added = additions.filter { it.id !in knownIds }
            val updated = current.copy(messageNodes = current.messageNodes + added.map { it.toMessageNode() })
            // Retain stable IDs in memory even if the durable write reports an error after
            // committing; retrying the reserved input cannot duplicate a user message.
            updateConversation(session.id, updated)
            markStreamingPersistence(session.id)
            persistStreamingStateNow(session.id, requireSuccess = true)
            session.messageQueue.finishSteering(input.map { it.id }.toSet(), accepted = true)
            journal.append(session.id.toString(), "input.applied", buildJsonObject {
                put("run_id", runId); put("boundary", boundary)
                put("messages", Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(UIMessage.serializer()), additions))
            })
        }
    }

    private suspend fun handleMessageComplete(
        conversationId: Uuid,
        messageRange: ClosedRange<Int>? = null,
        allowContextRetry: Boolean = true,
        resumed: AgentTaskRecord? = null,
        approvalContinuation: Boolean = false,
    ) {
        val config = settingsStore.settingsFlow.first().networkSetting.generationRuntime.normalized()
        val headless = me.rerere.rikkahub.data.ai.tools.HeadlessConversations.isHeadless(conversationId)
        val autonomous = config.autonomousContinuation && messageRange == null && !headless
        val steeringEnabled = messageRange == null && !headless
        val taskOwnsUi = autonomous || steeringEnabled
        val session = getOrCreateSession(conversationId)
        var reservedInput = emptyList<QueuedMessage>()
        var steeringBoundary = "before_model_request"
        val current = getConversationFlow(conversationId).value
        if (current.subAgentRunId != null) subAgentEngine.ensureChildTurn(current)
        val previous = if (current.subAgentRunId != null) journal.task(conversationId.toString()) else null
        val task = (resumed ?: previous?.takeIf { it.reason == GenerationStopReason.WAITING_APPROVAL || it.reason == GenerationStopReason.PROCESS_LOST }
            ?: AgentTaskRecord(conversationId.toString())).copy(
            status = "running", reason = null, detail = null,
            checkpoint = conversationCheckpoint(current.currentMessages),
            recoverAutomatically = autonomous && config.resumeTasksAfterRestart,
        )
        taskMutexes.getOrPut(conversationId) { Mutex() }.withLock {
            journal.saveTask(task)
            activeAgentTasks[conversationId] = task
        }
        var networkFailures = 0
        var preserveApprovalBatch = approvalContinuation
        val cycleState = AgentTaskCycleState(task.loopGuardTrips)
        try {
            if (taskOwnsUi) generationLoop.beginTaskUi()
            journal.append(conversationId.toString(), if (resumed == null) "task.started" else "task.resumed", buildJsonObject {
                put("run_id", task.runId); put("autonomous", autonomous); put("recovery_enabled", task.recoverAutomatically)
            })
            while (true) {
                val latest = requireNotNull(activeAgentTasks[conversationId])
                if (config.taskTimeoutMinutes > 0 && System.currentTimeMillis() - latest.startedAt >= config.taskTimeoutMinutes * 60_000L) {
                    updateAgentTask(conversationId, task.runId) { it.copy(status = "paused", reason = GenerationStopReason.TASK_DEADLINE) }
                    break
                }
                val before = conversationCheckpoint(getConversationFlow(conversationId).value.currentMessages)
                val result = runGenerationSlice(conversationId, messageRange, allowContextRetry, autonomous, cycleState,
                    manageUiLifecycle = !taskOwnsUi,
                    approvalContinuation = preserveApprovalBatch,
                    claimSteeringInput = { boundary ->
                        if (!steeringEnabled) false else synchronized(session) {
                            check(reservedInput.isEmpty())
                            reservedInput = session.messageQueue.claimSteering()
                            steeringBoundary = boundary
                            reservedInput.isNotEmpty()
                        }
                    },
                )
                preserveApprovalBatch = false
                val steered = result.reason == GenerationStopReason.USER_MESSAGE && reservedInput.isNotEmpty()
                if (steered) {
                    applySteeringInput(session, reservedInput, task.runId, steeringBoundary)
                    reservedInput = emptyList()
                }
                val after = conversationCheckpoint(getConversationFlow(conversationId).value.currentMessages)
                val liveConfig = settingsStore.settingsFlow.first().networkSetting.generationRuntime.normalized()
                val waitingForNetwork = autonomous && liveConfig.autonomousContinuation && liveConfig.waitForNetworkRecovery && result.reason == GenerationStopReason.NETWORK_WAIT
                val continueTask = steered || waitingForNetwork || shouldContinueTask(autonomous && liveConfig.autonomousContinuation, result, before != after)
                val reason = if (autonomous && result.reason.canContinueAutomatically() && before == after)
                    GenerationStopReason.NO_PROGRESS else result.reason
                updateAgentTask(conversationId, task.runId) { it.copy(
                    status = if (waitingForNetwork) "waiting_network" else if (continueTask) "running" else if (reason == GenerationStopReason.COMPLETED) "completed" else "paused",
                    reason = reason, cycles = it.cycles + 1, loopGuardTrips = cycleState.loopGuardTrips, steps = me.rerere.rikkahub.data.ai.AgentTaskPolicy.get(conversationId.toString())?.usedSteps?.toLong() ?: (it.steps + result.steps), checkpoint = after,
                ) }
                journal.append(conversationId.toString(), "task.checkpoint", buildJsonObject {
                    put("run_id", task.runId); put("reason", reason.name); put("continuing", continueTask)
                    put("steps", result.steps); put("checkpoint", after)
                })
                if (!continueTask) {
                    subAgentEngine.childTurnSettled(getConversationFlow(conversationId).value, reason)
                    break
                }
                if (waitingForNetwork) {
                    networkFailures++
                    val delayMs = minOf(300_000L, 5_000L * (1L shl networkFailures.coerceAtMost(6)))
                    getOrCreateSession(conversationId).processingStatus.value = context.getString(R.string.agent_network_wait, delayMs / 1000)
                    // Network backoff is between operations; new input need not wait out
                    // a five-minute retry timer before reaching the next boundary.
                    withTimeoutOrNull(delayMs) {
                        session.messageQueue.state.first { queue ->
                            !queue.paused && queue.messages.firstOrNull()?.let {
                                it.steerActiveTask && !it.isEditing && !it.isApplying
                            } == true
                        }
                    }
                    updateAgentTask(conversationId, task.runId) { it.copy(status = "running") }
                } else networkFailures = 0
                // Yield fairly without adding synthetic user messages or discarding approval state.
                kotlinx.coroutines.yield()
            }
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                updateAgentTask(conversationId, task.runId) { it.copy(status = if (cancel is kotlinx.coroutines.TimeoutCancellationException) "paused" else "cancelled",
                    reason = if (cancel is kotlinx.coroutines.TimeoutCancellationException) GenerationStopReason.FAILED else GenerationStopReason.CANCELLED,
                    detail = if (cancel is kotlinx.coroutines.TimeoutCancellationException) "Operation deadline exceeded" else null) }
                journal.append(conversationId.toString(), if (cancel is kotlinx.coroutines.TimeoutCancellationException) "task.deadline" else "task.cancelled", buildJsonObject { put("run_id", task.runId) })
            }
            throw cancel
        } catch (error: Exception) {
            updateAgentTask(conversationId, task.runId) { it.copy(status = "paused", reason = GenerationStopReason.FAILED, detail = error.message?.take(500)) }
            journal.append(conversationId.toString(), "task.failed", buildJsonObject { put("run_id", task.runId); put("error", error.message?.take(500)) })
            throw error
        } finally {
            session.messageQueue.finishSteering(reservedInput.map { it.id }.toSet(), accepted = false)
            if (taskOwnsUi && activeAgentTasks[conversationId]?.runId == task.runId) generationLoop.endTaskUi()
            if (activeAgentTasks[conversationId]?.runId == task.runId) sessions[conversationId]?.processingStatus?.value = null
            activeAgentTasks.computeIfPresent(conversationId) { _, record -> record.takeUnless { it.runId == task.runId } }
        }
    }

    private suspend fun runGenerationSlice(
        conversationId: Uuid,
        messageRange: ClosedRange<Int>? = null,
        allowContextRetry: Boolean = true,
        autonomousCycle: Boolean = false,
        cycleState: AgentTaskCycleState = AgentTaskCycleState(),
        manageUiLifecycle: Boolean = !autonomousCycle,
        approvalContinuation: Boolean = false,
        claimSteeringInput: suspend (String) -> Boolean = { false },
    ): GenerationSliceOutcome {
        ensureReviewPolicy(conversationId)
        var outcome = GenerationSliceOutcome(GenerationStopReason.FAILED)
        val settings = settingsStore.settingsFlow.first()
        // Resolve the assistant from this conversation's own assistantId — the global
        // current-assistant pointer can have moved if the user switched assistants while
        // this generation was queued (multi-assistant crosstalk). Everything downstream
        // (model, memories, tools, sender name) keys off this resolved assistant.
        val initialConversation = getConversationFlow(conversationId).value
        val project = projectRepository?.projectForConversation(conversationId)
        val baseAssistant = settings.getAssistantById(initialConversation.assistantId)
            ?: settings.getCurrentAssistant()
        val assistant = projectRepository?.effectiveAssistant(conversationId, baseAssistant, settings) ?: baseAssistant
        val taskRoot = projectRepository?.taskRoot(conversationId) ?: conversationId
        val taskBrief = me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir).brief(taskRoot.toString())
        val model = settings.findModelById(
            initialConversation.chatModelId ?: assistant.chatModelId ?: settings.chatModelId
        )
            ?: throw IllegalStateException(
                "No chat model selected. Pick one in Settings → Default models, or send /model in Telegram."
            )
        // Defence against an upstream-Settings bug where disabling all providers can leave
        // the assistant's chatModelId pointing at a model whose provider has enabled=false:
        // the model lookup walks every provider regardless of state, so without this gate
        // inference fires (and bills) against the "disabled" provider's API key. Surface
        // the disabled state clearly instead of silently spending tokens.
        val resolvedProvider = model.findProvider(settings.providers)
        if (resolvedProvider == null) {
            throw IllegalStateException(
                "Selected model '${model.displayName.ifBlank { model.modelId }}' has no matching provider. " +
                    "Pick a different model in Settings or with /model."
            )
        }
        if (!resolvedProvider.enabled) {
            throw IllegalStateException(
                "Provider '${resolvedProvider.name}' is disabled — refusing to send. " +
                    "Re-enable it in Settings → Providers, or pick a different model with /model."
            )
        }

        val senderName = if (assistant.useAssistantAvatar) {
            assistant.name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
        } else {
            model.displayName
        }
        val useExternalWebSearch = shouldUseExternalWebSearch(assistant, model)

        checkExecutionBudget(conversationId, reserveStep = false)?.let { return GenerationSliceOutcome(it) }
        val generationResult = runCatching {
            // reset suggestions
            updateConversation(conversationId, initialConversation.copy(chatSuggestions = emptyList()))

            // memory tool
            if (!model.abilities.contains(ModelAbility.TOOL)) {
                if (useExternalWebSearch || mcpManager.getAllAvailableTools().isNotEmpty()) {
                    addError(
                        IllegalStateException(context.getString(R.string.tools_warning)),
                        conversationId,
                        title = context.getString(R.string.error_title_tool_unavailable)
                    )
                }
            }

            // check invalid messages
            checkInvalidMessages(conversationId, approvalContinuation)
            val conversation = getConversationFlow(conversationId).value

            try {
                chatToolFactory.validateMcpServerNames()
            } catch (error: InvalidMcpServerNamesException) {
                sessions[conversationId]?.messageQueue?.pause()
                addError(
                    error = IllegalStateException(
                        context.getString(
                            R.string.error_mcp_invalid_server_name,
                            error.names.joinToString(", "),
                        )
                    ),
                    conversationId = conversationId,
                )
                return outcome
            }

            // start generating
            val session = getOrCreateSession(conversationId)
            var compactedMessageView = if (messageRange == null) {
                prepareMessagesForGeneration(
                    conversation = conversation,
                    settings = settings,
                    assistant = assistant,
                    model = model,
                    processingStatus = session.processingStatus,
                )
            } else {
                // Regenerating an assistant message: request the compacted view clipped to this
                // range so the request matches what a normal turn would have sent, instead of
                // the full raw history (RC1). loadCompactedMessageView resolves and, if stale,
                // clears the stored compaction exactly as the normal path does - reused here
                // rather than duplicated.
                ContextCompactionView.buildForRange(
                    conversation = conversation,
                    compaction = loadCompactedMessageView(conversation).compaction,
                    endExclusive = messageRange.endInclusive + 1,
                )
            }
            val messagesForGeneration = if (messageRange != null) {
                compactedMessageView?.messages
                    ?: ContextCompactionPresentation.stripDisplayTools(conversation.currentMessages.subList(
                        messageRange.start,
                        messageRange.endInclusive + 1,
                    ))
            } else {
                compactedMessageView!!.messages
            }
            session.generationProgress.prepare()
            val hooks = toolHookRuntime(conversation, assistant)
            generationLoop.generateText(
                toolHookRuntime = hooks,
                generationProgress = session.generationProgress,
                autonomousCycle = autonomousCycle,
                manageUiLifecycle = manageUiLifecycle,
                maxSteps = me.rerere.rikkahub.data.ai.limits.ToolRuntimeLimits.maxToolSteps,
                executionGuard = { reserveStep -> checkExecutionBudget(conversationId, reserveStep) },
                cycleState = cycleState,
                onStopped = { outcome = it },
                shouldYieldToQueuedMessage = {
                    val queue = session.messageQueue.state.value
                    autonomousCycle && !queue.paused && queue.messages.firstOrNull()?.isEditing == false
                },
                claimSteeringInput = claimSteeringInput,
                settings = settings,
                model = model,
                processingStatus = session.processingStatus,
                // Read once per call so the surface that wrote the addendum (Telegram bot,
                // anything else) gets its runtime context into the system prompt without
                // having to plumb a parameter all the way through sendMessage. Returns null
                // for in-app conversations that didn't register one.
                systemAddendum = listOfNotNull(
                    me.rerere.rikkahub.data.ai.tools.ConversationSystemAddendum.get(conversationId),
                    project?.promptContext(),
                    taskBrief.takeIf { it.isActive && (it.goal.isNotBlank() || it.acceptanceCriteria.isNotBlank()) }?.let {
                        "Task goal: ${it.goal}\nAcceptance criteria: ${it.acceptanceCriteria}"
                    },
                ).joinToString("\n\n").ifBlank { null },
                isToolAutoApproved = { toolName ->
                    // YOLO mode ("I AM STUPID" toggle in Settings → Tool approvals): every
                    // tool auto-approves. User opted into this explicitly. HARDLINE still
                    // blocks rm -rf / et al — that check runs BEFORE auto-approval in
                    // GenerationLoop, so YOLO can't smuggle one through.
                    //
                    // Headless conversations (cron-driven) also auto-approve EVERY tool;
                    // the user pre-authorised the schedule itself at job-creation time
                    // and there's no UI surface to prompt at fire time.
                    //
                    // Otherwise: "Allow for this chat" (in-memory, per-conversation) OR
                    // "Always Allow" (DataStore-backed, across the whole app). The
                    // Once-grant lives in the message itself as
                    // ToolApprovalState.Approved, so it's already handled by the regular
                    // Pending → Approved transition.
                    //
                    // ask_user is a human-input request, NOT a permission gate. It must pause
                    // for the user whenever there's a surface to ask on (the in-app question card
                    // or the Telegram clarify flow), so it ignores YOLO and the allow-lists —
                    // otherwise it auto-executes its placeholder body and returns
                    // ask_user_unavailable. In a headless run (cron / sub-agent) there's nobody to
                    // answer, so it still auto-approves there and falls through to that graceful
                    // envelope instead of hanging the turn.
                    if (toolName == "ask_user") {
                        me.rerere.rikkahub.data.ai.tools.HeadlessConversations
                            .shouldAutoApprove(conversationId)
                    } else {
                        toolApprovalPreferences.currentYolo() ||
                            me.rerere.rikkahub.data.ai.tools.HeadlessConversations
                                .shouldAutoApprove(conversationId) ||
                            me.rerere.rikkahub.data.ai.tools.ToolApprovalAllowList
                                .isAllowedForChat(conversationId, toolName) ||
                            // The global always-allow set must never auto-approve a
                            // workspace tool (it is per-app, not per-workspace) - this
                            // guard also covers any stale "workspace_" entry left over
                            // from before ToolApprovalPreferences started filtering them.
                            (!isScopedWorkspaceTool(toolName, assistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }?.termuxPath != null) &&
                                toolApprovalPreferences.current().contains(toolName))
                    }
                },
                awaitToolResultPersistence = true,
                onAfterToolExecution = { generatedMessages ->
                    try {
                        me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir).captureToolOutputs(
                            getConversationFlow(conversationId).value, assistant,
                            generatedMessages.lastOrNull()?.parts.orEmpty(), workspaceRepository)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { addError(e, conversationId) }
                    if (messageRange != null || !settings.enableAutoCompaction) {
                        null
                    } else {
                        // The same per-request estimate drives gauges and the actual trigger.
                        // Prior rounds in a merged assistant message must not be counted twice.
                        val usage = me.rerere.rikkahub.data.ai.ContextUsageCalculator.snapshot(
                            getConversationFlow(conversationId).value, assistant, settings, model,
                            compactedMessageView?.compaction,
                        )
                        val actualPromptTokens = usage.latestPromptTokens
                        val nextRequestTokens = usage.usedTokens
                        val triggerTokens = usage.compactionTrigger
                        if (actualPromptTokens == null ||
                            triggerTokens == null ||
                            nextRequestTokens < triggerTokens
                        ) {
                            null
                        } else {
                            Log.i(
                                TAG,
                                "Actual prompt usage reached compaction threshold after tool execution: " +
                                    "$actualPromptTokens reported, $nextRequestTokens including tool results " +
                                    ">= $triggerTokens",
                            )
                            val compacted = prepareMessagesForGeneration(
                                conversation = getConversationFlow(conversationId).value,
                                settings = settings,
                                assistant = assistant,
                                model = model,
                                processingStatus = session.processingStatus,
                                force = true,
                            )
                            compactedMessageView = compacted
                            compacted.messages
                        }
                    }
                },
                onBeforeModelRequest = {
                    awaitForegroundWorkReady()
                },
                messages = messagesForGeneration,
                assistant = assistant,
                conversationId = conversationId,
                conversationSystemPrompt = conversation.customSystemPrompt,
                conversationModeInjectionIds = conversation.modeInjectionIds,
                conversationLorebookIds = conversation.lorebookIds,
                workspaceCwd = conversation.workspaceCwd,
                memories = (if (assistant.useGlobalMemory) {
                    memoryRepository.getGlobalMemories()
                } else {
                    memoryRepository.getMemoriesOfAssistant(assistant.id.toString())
                }) + (project?.let { memoryRepository.getMemoriesOfAssistant(MemoryRepository.projectScope(it.id)) } ?: emptyList()),
                inputTransformers = buildList {
                    addAll(inputTransformers)
                    add(templateTransformer)
                    add(workspaceReminderTransformer)
                },
                outputTransformers = outputTransformers,
                refreshTools = {
                    val liveSettings = settingsStore.settingsFlow.value
                    val liveAssistant = liveSettings.assistants.firstOrNull { it.id == assistant.id }
                    if (liveAssistant == null) emptyList() else buildToolsForRerun(
                        liveAssistant, conversationId, getConversationFlow(conversationId).value, model, liveSettings,
                    )
                },
                tools = buildList {
                    if (useExternalWebSearch) {
                        addAll(createSearchTools(settings))
                    }
                    // Pass the caller context so context-aware tools (subagent_dispatch
                    // recursion guard, workflow_create authoring-id) can read the
                    // calling conversation + assistant. isHeadless is read from
                    // HeadlessConversations — true iff this is a cron / sub-agent /
                    // workflow / external-automation flow.
                    val invocationCtx = me.rerere.rikkahub.data.ai.tools.ToolInvocationContext(
                        callerAssistantId = assistant.id.toString(),
                        callerConversationId = conversationId.toString(),
                        isHeadless = me.rerere.rikkahub.data.ai.tools.HeadlessConversations
                            .isHeadless(conversationId),
                        // show_image keys its result envelope off this — a text-only model
                        // gets told it cannot see the image instead of confabulating one.
                        isSubAgent = conversation.subAgentRunId != null,
            modelCanSeeImages = Modality.IMAGE in model.inputModalities,
                        termuxWorkspace = assistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }?.termuxContext(conversation.workspaceCwd),
                    )
                    addAll(localTools.getTools(assistant.localTools, invocationCtx))
                    addAll(createWorkspaceToolsIfReady(assistant.workspaceId?.toString(), conversation.workspaceCwd))
        addAll(me.rerere.rikkahub.data.ai.tools.TaskArtifactTools.create(conversationId, assistant,
            workspaceRepository, me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir)))
        projectRepository?.let { addAll(me.rerere.rikkahub.data.ai.tools.ProjectReferenceTools.create(conversationId, it, context.filesDir)) }
                    mcpManager.getAllAvailableTools().also { allTools ->
                        // Upstream name validation: a server name that isn't pure
                        // English+digits would produce an invalid `mcp__<name>__tool`
                        // surface, so surface it as an error rather than emit a tool the
                        // model can't address.
                        val invalidNames = allTools
                            .map { it.second }
                            .distinct()
                            .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
                        if (invalidNames.isNotEmpty()) {
                            addError(
                                error = IllegalStateException(
                                    context.getString(
                                        R.string.error_mcp_invalid_server_name,
                                        invalidNames.joinToString(", ")
                                    )
                                ),
                                conversationId = conversationId,
                            )
                            return outcome
                        }
                    }.forEach { (serverId, serverName, tool) ->
                        // Namespace MCP tools by a server-id slug so two enabled servers that
                        // each expose a tool of the same name don't collide (which would 400 or
                        // mis-route to whichever server registered last). Built by the same
                        // buildMcpToolName helper mcp_list_tools uses to advertise this name to
                        // the model (#88), so the two can never drift. The execute lambda below
                        // still calls callTool with the REAL tool.name, since the namespacing
                        // exists only on the model-facing surface.
                        val mcpToolName = me.rerere.rikkahub.data.ai.mcp.buildMcpToolName(serverId, serverName, tool.name)
                        add(
                            Tool(
                                name = mcpToolName,
                                description = tool.description ?: "",
                                parameters = { tool.inputSchema },
                                // MCP servers' tool surfaces are opaque to us — we can't
                                // tell read from write or safe from destructive — so
                                // every MCP call is approval-gated by default. The user
                                // can grant Always-Allow per-tool to suppress prompts on
                                // a known-safe MCP server. The HARDLINE floor still
                                // applies via HardlineCommandGuard's `mcp__*` branch,
                                // which scans every string arg for shell-content
                                // patterns (rm -rf /, mkfs, shutdown, encoded payloads).
                                needsApproval = {
                                    me.rerere.rikkahub.data.ai.tools
                                        .ToolApprovalDefaults.requiresApproval(mcpToolName) ||
                                        tool.needsApproval
                                },
                                execute = {
                                    mcpManager.callTool(serverId, tool.name, it.jsonObject)
                                },
                            )
                        )
                    }
                }.let { me.rerere.rikkahub.data.ai.tools.filterLocalTools(it, assistant.disabledLocalTools) },
            ).onCompletion { completionCause ->
                // 取消 Live Update 通知
                cancelLiveUpdateNotification(conversationId)

                // 可能被取消了，或者意外结束，兜底更新
                val updatedConversation = getConversationFlow(conversationId).value.copy(
                    messageNodes = getConversationFlow(conversationId).value.messageNodes.map { node ->
                        node.copy(messages = node.messages.map { it.finishReasoning() })
                    },
                    updateAt = Instant.now()
                )
                updateConversation(conversationId, updatedConversation)
                // The stream may end because it is waiting for approval, because the user
                // stopped it, or because transport failed. All three cases must leave the latest
                // partial assistant message and tool calls on disk.
                markStreamingPersistence(conversationId)
                // onCompletion also runs for cancellation. Keep this final write alive after a
                // user presses Stop so a cancelled job cannot discard its last partial chunk.
                withContext(NonCancellable) {
                    persistStreamingStateNow(conversationId, updateSearchIndex = true)
                }

                // A Pending tool is an intentional pause, not a completed response. Surface the
                // approval request when the UI is backgrounded so the foreground-service chip
                // disappearing is not mistaken for the turn finishing. Transport failures and
                // cancellation are reported by their existing error paths and must not emit a
                // misleading completion notification here.
                if (
                    completionCause == null && !outcome.reason.canContinueAutomatically() && outcome.reason != GenerationStopReason.USER_MESSAGE &&
                    !isForeground.value &&
                    settings.displaySetting.enableNotificationOnMessageGeneration
                ) {
                    val pendingTool = updatedConversation.currentMessages
                        .asReversed()
                        .asSequence()
                        .flatMap { it.parts.asReversed().asSequence() }
                        .filterIsInstance<UIMessagePart.Tool>()
                        .firstOrNull { it.isPending }
                    if (pendingTool != null) {
                        sendToolApprovalRequiredNotification(
                            conversationId = conversationId,
                            senderName = senderName,
                            pendingTool = pendingTool,
                        )
                    } else {
                        sendGenerationDoneNotification(conversationId, senderName)
                    }
                }
            }.collect { chunk ->
                when (chunk) {
                    is GenerationChunk.Messages -> chunk.applyAndAcknowledge {
                        val currentConversation = getConversationFlow(conversationId).value
                        val updatedConversation = if (compactedMessageView?.compaction != null) {
                            ContextCompactionView.mergeGeneratedMessages(
                                conversation = currentConversation,
                                view = compactedMessageView,
                                generatedMessages = chunk.messages,
                            )
                        } else {
                            currentConversation.updateCurrentMessages(chunk.messages.map { replacement ->
                                currentConversation.currentMessages.firstOrNull { it.id == replacement.id }
                                    ?.let { ContextCompactionPresentation.preserveDisplayTools(it, replacement) }
                                    ?: replacement
                            })
                        }
                        updateConversation(conversationId, updatedConversation)
                        markStreamingPersistence(conversationId)
                        if (chunk.persistenceReceipt != null) {
                            persistStreamingStateNow(conversationId, requireSuccess = true)
                        } else {
                            persistStreamingStateIfDue(conversationId)
                        }

                        // Persist immediately when a tool transitions to "execution
                        // started but no output yet" — this writes the executionStartedAt
                        // breadcrumb to disk so a process kill mid-execute leaves a clear
                        // signal for the next replay (see GenerationLoop.kt's replay
                        // safety pass: Approved + executionStartedAt + empty → Denied
                        // interrupted_unknown_outcome). Without this, the marker stays in
                        // memory only and replay can't distinguish "freshly approved,
                        // never tried" from "interrupted mid-execute" → silent re-run.
                        val needsImmediatePersist = chunk.messages.lastOrNull()?.parts?.any { p ->
                            p is UIMessagePart.Tool &&
                                p.executionStartedAt != null &&
                                p.output.isEmpty() &&
                                p.approvalState is ToolApprovalState.Approved
                        } ?: false
                        if (needsImmediatePersist) {
                            persistStreamingStateNow(conversationId)
                        }

                        // 如果应用不在前台，发送 Live Update 通知
                        if (!isForeground.value && settings.displaySetting.enableNotificationOnMessageGeneration && settings.displaySetting.enableLiveUpdateNotification) {
                            sendLiveUpdateNotification(conversationId, chunk.messages, senderName)
                        }
                    }
                }
            }
        }

        val generationFailure = generationResult.exceptionOrNull()
        val lastMessage = getConversationFlow(conversationId).value.currentMessages.lastOrNull()
        // A tool round normally ends with an ASSISTANT message containing executed
        // tool calls. That message is still a valid point for a context-limit retry:
        // compact the conversation and retry after the tool results have been stored.
        val canRetryAfterContextLimit =
            lastMessage?.role != MessageRole.ASSISTANT ||
                lastMessage.getTools().any { it.isExecuted }
        if (
            allowContextRetry &&
            messageRange == null &&
            settings.enableAutoCompaction &&
            generationFailure != null &&
            generationFailure.isContextLimitError() &&
            canRetryAfterContextLimit
        ) {
            // Some providers omit context_length metadata or reject requests because their
            // system/tool schema overhead is larger than the local estimate. Force one
            // compaction pass and retry the same user turn once before surfacing the provider
            // error. The partial-output guard above prevents duplicating an already-streamed
            // assistant response.
            val session = getOrCreateSession(conversationId)
            val forcedView = runCatching {
                prepareMessagesForGeneration(
                    conversation = getConversationFlow(conversationId).value,
                    settings = settings,
                    assistant = assistant,
                    model = model,
                    processingStatus = session.processingStatus,
                    force = true,
                    compactEntireContext = true,
                )
            }.onFailure {
                Log.w(TAG, "Context-limit retry compaction failed", it)
            }.getOrNull()
            if (forcedView?.compaction != null) {
                return runGenerationSlice(
                    conversationId = conversationId,
                    messageRange = null,
                    allowContextRetry = false,
                    autonomousCycle = autonomousCycle,
                    cycleState = cycleState,
                    manageUiLifecycle = manageUiLifecycle,
                    claimSteeringInput = claimSteeringInput,
                )
            }
        }

        val progressAtFailure = getOrCreateSession(conversationId).generationProgress.state.value
        if (autonomousCycle && settings.networkSetting.enableAutoRetry && settings.networkSetting.generationRuntime.waitForNetworkRecovery &&
            generationFailure != null && progressAtFailure?.phase == me.rerere.ai.provider.GenerationPhase.FAILED &&
            me.rerere.rikkahub.data.ai.canWaitForNetwork(generationFailure, progressAtFailure.firstContentAt != null)) {
            persistStreamingStateNow(conversationId, requireSuccess = true)
            return GenerationSliceOutcome(GenerationStopReason.NETWORK_WAIT, outcome.steps)
        }

        // Retry status is transient. Clear it before surfacing the final result so a failed
        // stream does not leave the conversation stuck on “retrying” after the error card appears.
        getOrCreateSession(conversationId).processingStatus.value = null

        generationResult.onFailure {
            if (it is CancellationException) throw it
            sessions[conversationId]?.messageQueue?.pause()

            // 取消 Live Update 通知
            cancelLiveUpdateNotification(conversationId)

            // Persist the in-memory snapshot so the Auto/Pending → Denied transitions
            // GenerationLoop did inside its try/catch (the "generation_failed" recovery
            // path) survive a process restart. Without this, the failure path only
            // updates memory and the persisted DB row keeps the stale Pending state
            // forever — replay would re-run the loop against unrecoverable shape.
            runCatching {
                // A failed turn is always "stalled" (see isStalledTurn) - surface the continue
                // chip via the same chatSuggestions field generateSuggestion writes, so
                // ChatSuggestionsRow shows it even when enableSuggestion is off.
                val final = getConversationFlow(conversationId).value.copy(
                    chatSuggestions = listOf(context.getString(R.string.chat_suggestion_continue))
                )
                saveConversation(conversationId, final)
            }.onFailure { saveErr ->
                Log.w(TAG, "handleMessageComplete: failure-path save failed", saveErr)
            }

            it.printStackTrace()
            addError(it, conversationId, title = context.getString(R.string.error_title_generation))
            Logging.log(TAG, "handleMessageComplete: $it")
            Logging.log(TAG, it.stackTraceToString())
        }.onSuccess {
            if (outcome.reason != GenerationStopReason.COMPLETED ||
                autonomousCycle && outcome.reason.canContinueAutomatically()) return@onSuccess
            val finalConversation = getConversationFlow(conversationId).value

            if (isStalledTurn(succeeded = true, lastMessage = finalConversation.currentMessages.lastOrNull())) {
                // A stalled success (reasoning/tool-only turn) needs a way forward, not topic
                // suggestions - set the continue chip directly and skip generateSuggestion.
                saveConversation(
                    conversationId,
                    finalConversation.copy(
                        chatSuggestions = listOf(context.getString(R.string.chat_suggestion_continue))
                    )
                )
            } else {
                saveConversation(conversationId, finalConversation)
                launchWithConversationReference(conversationId) {
                    generateSuggestion(conversationId, finalConversation)
                }
            }

            launchWithConversationReference(conversationId) {
                generateTitle(conversationId, finalConversation)
            }
        }
        val executionLimit = generationResult.exceptionOrNull() as? me.rerere.rikkahub.data.ai.AgentExecutionLimitException
        return if (generationResult.isFailure) GenerationSliceOutcome(executionLimit?.stopReason ?: GenerationStopReason.FAILED, outcome.steps) else outcome
    }

    private suspend fun createWorkspaceToolsIfReady(workspaceId: String?, cwd: String? = null): List<Tool> {
        if (workspaceId.isNullOrBlank()) return emptyList()
        val workspace = workspaceRepository.getById(workspaceId) ?: return emptyList()
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(
                TAG,
                "createWorkspaceToolsIfReady: skip workspace tools, workspace=$workspaceId, status=${workspace.shellStatus}"
            )
            return emptyList()
        }
        return createWorkspaceTools(workspaceId, workspaceRepository, cwd)
    }

    // ---- 检查无效消息 ----

    private suspend fun checkInvalidMessages(conversationId: Uuid, approvalContinuation: Boolean = false) {
        val conversation = getConversationFlow(conversationId).value
        var messagesNodes = conversation.messageNodes

        // Close unresolved Auto/Pending tools left by a killed process, but keep the assistant
        // message itself. Removing the whole node here made the recovered tool call disappear as
        // soon as the user sent a follow-up message, and the next request then appeared to have
        // no trace of the interrupted turn. Approved/Denied/Answered tools remain resumable and
        // are handled by GenerationLoop's normal replay path.
        messagesNodes = messagesNodes.map { node ->
            val currentMessage = node.currentMessage
            val repairedMessage = repairInterruptedToolBatch(
                currentMessage,
                approvalContinuation = approvalContinuation && node.id == messagesNodes.lastOrNull()?.id,
                cancelTool = ::cancelToolByRecovery,
            )
            if (repairedMessage == currentMessage) {
                node
            } else {
                node.copy(
                    messages = node.messages.map { message ->
                        if (message.id == currentMessage.id) repairedMessage else message
                    }
                )
            }
        }

        // 更新index
        messagesNodes = messagesNodes.map { node ->
            if (node.messages.isNotEmpty() && node.selectIndex !in node.messages.indices) {
                node.copy(selectIndex = 0)
            } else {
                node
            }
        }

        // 移除无效消息
        messagesNodes = messagesNodes.filter { it.messages.isNotEmpty() }

        if (messagesNodes != conversation.messageNodes) {
            clearCompactionIfPrefixChanged(
                conversationId,
                before = conversation.messageNodes,
                after = messagesNodes,
                reason = "invalid message repair",
            )
            // Persist the repair before the model request starts. If the process is killed again
            // during the continuation, the historical tool call remains visible and replayable.
            saveConversation(conversationId, conversation.copy(messageNodes = messagesNodes))
        }
    }

    private fun cancelToolByUser(tool: UIMessagePart.Tool): UIMessagePart.Tool {
        return tool.copy(
            executionDurationMs = tool.executionDurationMs ?: tool.executionTimer?.finish(),
            output = listOf(
                UIMessagePart.Text(
                    """{"status":"cancelled","error":"Generation cancelled by user before tool execution completed."}"""
                )
            )
        )
    }

    private fun cancelToolByRecovery(tool: UIMessagePart.Tool): UIMessagePart.Tool {
        return tool.copy(
            executionDurationMs = tool.executionDurationMs ?: tool.executionTimer?.finish(),
            output = listOf(
                UIMessagePart.Text(
                    """{"status":"interrupted","error":"The previous generation ended before this tool completed. No tool execution was resumed automatically."}"""
                )
            ),
            approvalState = ToolApprovalState.Denied(
                "Previous generation interrupted before tool execution completed"
            )
        )
    }

    private suspend fun finishInterruptedPendingTools(conversationId: Uuid) {
        val currentConversation = getConversationFlow(conversationId).value
        val lastNode = currentConversation.messageNodes.lastOrNull() ?: return
        val lastMessage = lastNode.currentMessage
        val updatedMessage = lastMessage.finishPendingTools(::cancelToolByUser)
        if (updatedMessage == lastMessage) {
            return
        }

        // The newest user send can interrupt only the latest generation. Keep every older
        // node byte-for-byte intact so historical pending/failed tool records are not
        // rewritten as if the user cancelled them now.
        val updatedConversation = currentConversation.copy(
            messageNodes = currentConversation.messageNodes.dropLast(1) + lastNode.copy(
                messages = lastNode.messages.map { message ->
                    if (message.id == lastMessage.id) updatedMessage else message
                }
            )
        )
        saveConversation(conversationId, updatedConversation)
    }

    // ---- 生成标题 ----

    suspend fun generateTitle(
        conversationId: Uuid,
        conversation: Conversation,
        force: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (conversation.subAgentRunId != null) return@withContext
        val shouldGenerate = when {
            force -> true
            conversation.title.isBlank() -> true
            else -> false
        }
        if (!shouldGenerate) return@withContext

        val fallback = titleFallbackFrom(conversation.currentMessages)

        suspend fun applyTitle(title: String?) {
            if (title.isNullOrBlank()) return
            // 生成完，conversation可能不是最新了，因此需要重新获取
            conversationRepo.getConversationById(conversation.id)?.let {
                if (shouldWriteTitle(force, it.title)) {
                    saveConversation(conversationId, it.copy(title = title))
                }
            }
        }

        runCatching {
            val settings = settingsStore.settingsFlow.first()
            val model = settings.findModelById(settings.fastModelId)
                ?: run { applyTitle(fallback); return@runCatching }
            val provider = model.findProvider(settings.providers)
                ?: run { applyTitle(fallback); return@runCatching }
            // Same defence as handleLlmTurn: don't burn tokens on a disabled provider.
            if (!provider.enabled) {
                applyTitle(fallback)
                return@runCatching
            }

            if (checkExecutionBudget(conversationId, reserveStep = true) != null) { applyTitle(fallback); return@runCatching }
            val providerHandler = providerManager.getProviderByType(provider)
            val result = providerHandler.generateText(
                providerSetting = provider,
                messages = listOf(
                    UIMessage.user(
                        prompt = settings.titlePrompt.applyPlaceholders(
                            "locale" to Locale.getDefault().displayName,
                            "content" to conversation.currentMessages
                                .takeLast(4).joinToString("\n\n") { it.summaryAsText(maxLength = 500) })
                    ),
                ),
                params = backgroundTextGenerationParams(model, settings.fastModelReasoningLevel,
                    sessionId = "$conversationId:title:${conversation.currentMessages.lastOrNull()?.id ?: Uuid.random()}",
                    priority = me.rerere.ai.provider.GenerationPriority.TITLE),
            )

            me.rerere.rikkahub.costguards.AuxiliaryTokenUsageStore.record(conversationId.toString(), Uuid.random().toString(), result.usage ?: result.message.usage)
            applyTitle(result.message.toText().trim().ifBlank { fallback })
        }.onFailure {
            if (it is CancellationException) throw it
            // Title generation is auxiliary — a failure here doesn't block the chat
            // and surfaces visibly as a blank conversation title in the list. Don't
            // push it onto the user-facing error stream: when the title model 429s,
            // the next message sees title.isBlank()==true, tries again, 429s again,
            // and the user gets a popup per message until they switch models. Match
            // the generateSuggestion pattern (log only) to keep the surface quiet.
            Log.w(TAG, "generateTitle failed", it)
            runCatching { applyTitle(fallback) }
                .onFailure { e -> Log.w(TAG, "generateTitle fallback apply failed", e) }
        }
    }

    // ---- 生成建议 ----

    suspend fun generateSuggestion(
        conversationId: Uuid,
        conversation: Conversation,
    ) = withContext(Dispatchers.IO) {
        if (conversation.subAgentRunId != null) return@withContext
        runCatching {
            val settings = settingsStore.settingsFlow.first()
            if (!settings.enableSuggestion) return@runCatching
            val model = settings.findModelById(settings.fastModelId)
                ?: return@runCatching
            val provider = model.findProvider(settings.providers) ?: return@runCatching
            // Same defence as handleLlmTurn: don't burn tokens on a disabled provider.
            if (!provider.enabled) return@runCatching

            sessions[conversationId]?.let { session ->
                updateConversation(
                    conversationId,
                    session.state.value.copy(chatSuggestions = emptyList())
                )
            }

            if (checkExecutionBudget(conversationId, reserveStep = true) != null) return@runCatching
            val providerHandler = providerManager.getProviderByType(provider)
            val result = providerHandler.generateText(
                providerSetting = provider,
                messages = listOf(
                    UIMessage.user(
                        settings.suggestionPrompt.applyPlaceholders(
                            "locale" to Locale.getDefault().displayName,
                            "content" to conversation.currentMessages
                                .takeLast(8).joinToString("\n\n") { it.summaryAsText(maxLength = 500) }),
                    )
                ),
                params = backgroundTextGenerationParams(model, settings.fastModelReasoningLevel,
                    sessionId = "$conversationId:suggestions:${conversation.currentMessages.lastOrNull()?.id ?: Uuid.random()}"),
            )
            me.rerere.rikkahub.costguards.AuxiliaryTokenUsageStore.record(conversationId.toString(), Uuid.random().toString(), result.usage ?: result.message.usage)
            val suggestions =
                result.message.toText().split("\n").map { it.trim() }
                    .filter { it.isNotBlank() }

            val latestConversation = conversationRepo.getConversationById(conversationId)
                ?: sessions[conversationId]?.state?.value
                ?: conversation
            saveConversation(
                conversationId,
                latestConversation.copy(
                    chatSuggestions = suggestions.take(
                        10
                    )
                )
            )
        }.onFailure {
            if (it is CancellationException) throw it
            // Suggestion generation is auxiliary — log only, don't push onto the
            // user-facing error stream (mirrors the generateTitle failure handling).
            Log.w(TAG, "generateSuggestion failed", it)
        }
    }

    // ---- 压缩对话历史 ----

    private suspend fun prepareMessagesForGeneration(
        conversation: Conversation,
        settings: Settings,
        assistant: Assistant,
        model: Model,
        processingStatus: MutableStateFlow<String?>,
        force: Boolean = false,
        compactEntireContext: Boolean = false,
    ): CompactedMessageView {
        var view = loadCompactedMessageView(conversation)
        if (!settings.enableAutoCompaction) {
            return if (view.compaction?.isAuto == true) {
                ContextCompactionView.build(conversation, null)
            } else {
                view
            }
        }

        // Automatic compaction is deliberately driven by provider-reported usage after a
        // tool result, or by an actual context-limit error. Do not estimate the history here
        // and compact before the model has had a chance to execute its tools.
        if (!force) return view

        Log.i(
            TAG,
            "Auto compaction starting for ${conversation.id}: " +
                "provider usage reached the configured threshold or context limit, " +
                "modelContext=${model.contextLength}",
        )
        processingStatus.value = context.getString(R.string.chat_page_compressing)
        try {
            var newlyCreatedAutoCompaction: ConversationCompaction? = null
            val compaction = compactionMutexFor(conversation.id).withLock {
                val latestConversation = getConversationFlow(conversation.id).value
                view = loadCompactedMessageView(latestConversation)
                // A previous compaction may already cover every raw message. This can
                // happen when the provider reports another boundary before a new message
                // is appended. There is no further source material to summarize, so keep
                // the existing summary and continue with the compacted request view.
                if (
                    view.compaction != null &&
                    view.rawTailStartIndex >= latestConversation.messageNodes.size
                ) {
                    Log.i(TAG, "Auto compaction skipped: no new raw messages after existing summary")
                    view.compaction
                } else {
                    val targetTokens = settings.getContextCompactionTargetTokens(
                        compactionContextLength(settings, model),
                    )
                    val triggerTokens = automaticCompactionTriggerTokens(settings, model, assistant)
                    // Choose the tail boundary so the post-compaction request already lands
                    // comfortably below the trigger, instead of accepting a tail that sits right
                    // at it and re-summarizing on the next turn (see COMPACTION_TAIL_BUDGET_PERCENT).
                    val maxTailTokens = triggerTokens?.let {
                        (it.toLong() * COMPACTION_TAIL_BUDGET_PERCENT / 100 - targetTokens)
                            .coerceAtLeast(MIN_AUTOMATIC_TAIL_BUDGET_TOKENS.toLong()).toInt()
                    }
                    val firstCompaction = recordAutoCompactionIfCreated(
                        createAutomaticCompaction(
                            conversation = latestConversation,
                            currentView = view,
                            settings = settings,
                            targetTokens = targetTokens,
                            // A provider-reported context overflow means the local estimate
                            // missed provider overhead (often a very large tool result or
                            // schema). Drop the raw tail for this recovery pass so the
                            // continuation cannot immediately submit the same oversized request
                            // again. The deterministic tool ledger and the prose summary
                            // preserve the completed execution history, while the original
                            // messages remain stored in the conversation.
                            keepRecentToolCalls = if (compactEntireContext) {
                                0
                            } else {
                                settings.autoCompactionKeepRecentToolCalls
                            },
                            maxTailTokens = maxTailTokens,
                        ),
                    ) { newlyCreatedAutoCompaction = it }
                    val firstView = firstCompaction?.let {
                        ContextCompactionView.build(latestConversation, it)
                    } ?: view
                    if (
                        triggerTokens != null &&
                        firstView.rawTailStartIndex < latestConversation.messageNodes.size &&
                        ContextBudgetPlanner.estimateContextTokens(firstView.messages) >= triggerTokens
                    ) {
                        Log.i(
                            TAG,
                            "Automatic compaction tail still exceeds threshold; compacting the full active context",
                        )
                        recordAutoCompactionIfCreated(
                            createAutomaticCompaction(
                                conversation = latestConversation,
                                currentView = firstView,
                                settings = settings,
                                targetTokens = targetTokens,
                                keepRecentToolCalls = 0,
                            ),
                        ) { newlyCreatedAutoCompaction = it } ?: firstView.compaction
                    } else {
                        firstCompaction ?: view.compaction
                    }
                }
            }
            val latestConversation = getConversationFlow(conversation.id).value
            return ContextCompactionView.build(latestConversation, compaction).copy(
                newlyCreatedAutoCompaction = newlyCreatedAutoCompaction,
            )
        } finally {
            processingStatus.value = null
        }
    }

    private suspend fun loadCompactedMessageView(conversation: Conversation): CompactedMessageView {
        val compaction = conversationRepo.getCompaction(conversation.id)
            ?: return CompactedMessageView(
                messages = ContextCompactionPresentation.stripDisplayTools(conversation.currentMessages),
                compaction = null,
                rawTailStartIndex = 0,
            )
        val view = ContextCompactionView.build(conversation, compaction)
        if (view.compaction == null) {
            Log.w(
                TAG,
                "Compaction for ${conversation.id} no longer resolves " +
                    "(sourceEnd=${compaction.sourceEndNodeId}, tailStart=${compaction.tailStartNodeId}, " +
                    "nodes=${conversation.messageNodes.size}); clearing",
            )
            conversationRepo.clearCompaction(conversation.id)
        }
        return view
    }

    /**
     * Drops the stored compaction only when [after] no longer carries the compacted prefix
     * that [before] had. Mutations confined to the raw tail keep the compaction.
     */
    private suspend fun clearCompactionIfPrefixChanged(
        conversationId: Uuid,
        before: List<MessageNode>,
        after: List<MessageNode>,
        reason: String,
    ) {
        val compaction = conversationRepo.getCompaction(conversationId) ?: return
        if (ContextCompactionView.compactedPrefixUnchanged(compaction, before, after)) return
        Log.i(TAG, "Clearing compaction for $conversationId: compacted prefix changed ($reason)")
        conversationRepo.clearCompaction(conversationId)
    }

    /**
     * Returns the freshly created compaction, or `null` when the tail boundary did not
     * advance (a no-op -- see the check below). `null` lets callers tell a no-op apart from a
     * real compaction, which matters for [CompactedMessageView.newlyCreatedAutoCompaction]:
     * that field must stay unset for a no-op, or the UI attaches a "context compacted" card
     * for a compaction that never happened.
     */
    private suspend fun createAutomaticCompaction(
        conversation: Conversation,
        currentView: CompactedMessageView,
        settings: Settings,
        targetTokens: Int,
        keepRecentToolCalls: Int,
        maxTailTokens: Int? = null,
    ): ConversationCompaction? {
        if (conversation.messageNodes.size < 2) {
            throw IllegalStateException(context.getString(R.string.chat_page_compress_not_enough_messages))
        }

        val rawTailStartIndex = ContextCompactionPlanner.automaticTailStartIndex(
            messages = conversation.currentMessages,
            rawTailStartIndex = currentView.rawTailStartIndex,
            keepRecentToolCalls = keepRecentToolCalls,
            maxTailTokens = maxTailTokens,
        )

        // A subsequent compaction may legitimately consume the final raw tail message,
        // leaving the persisted summary as the only request-context prefix. The summary
        // entity uses a null tailStartNodeId to represent this boundary at messageNodes.size.
        if (rawTailStartIndex !in 1..conversation.messageNodes.size) {
            throw IllegalStateException(context.getString(R.string.chat_page_compress_not_enough_messages))
        }
        // The boundary can fail to advance even after the skip-guard one level up in
        // handleAutomaticCompaction (e.g. a provider-reported boundary racing a tool result
        // that has not been appended yet). That is a no-op, not a failure: keep the existing
        // compaction unchanged instead of aborting the whole turn with an exception that
        // propagates out of onAfterToolExecution. automaticCompactionNoOpResult still throws
        // when there is no existing compaction to fall back to -- unreachable in practice (it
        // would require rawTailStartIndex == 0 in a conversation that already passed the
        // messageNodes.size < 2 guard above), but the return type demands a decision. Return
        // null rather than that existing compaction: the caller cannot otherwise tell this
        // no-op apart from a freshly created compaction (see the kdoc above).
        if (rawTailStartIndex <= currentView.rawTailStartIndex) {
            Log.i(
                TAG,
                "Automatic compaction no-op for ${conversation.id}: rawTailStartIndex=$rawTailStartIndex " +
                    "did not advance past currentView.rawTailStartIndex=${currentView.rawTailStartIndex}",
            )
            automaticCompactionNoOpResult(currentView.compaction)
            return null
        }

        val messagesToCompress = buildList {
            currentView.compaction?.let { add(ContextCompactionView.summaryMessage(it)) }
            addAll(
                conversation.currentMessages.subList(
                    currentView.rawTailStartIndex,
                    rawTailStartIndex,
                )
            )
        }
        return generateAndStoreCompaction(
            conversation = conversation,
            settings = settings,
            messagesToCompress = messagesToCompress,
            rawTailStartIndex = rawTailStartIndex,
            additionalPrompt = "",
            targetTokens = targetTokens.coerceAtLeast(1),
            isAuto = true,
        )
    }

    private fun automaticCompactionTriggerTokens(settings: Settings, model: Model, assistant: Assistant): Int? =
        me.rerere.rikkahub.data.ai.ContextUsageCalculator.budget(assistant, settings, model).compactionTrigger

    suspend fun compressConversation(
        conversationId: Uuid,
        conversation: Conversation,
        additionalPrompt: String,
        targetTokens: Int,
        keepRecentMessages: Int = 32
    ): Result<Unit> {
        val releaseForegroundWork = foregroundWorkTracker.acquire()
        return runCatching {
            awaitForegroundWorkReady()
            compactionMutexFor(conversationId).withLock {
                val latestConversation = getConversationFlow(conversationId).value
                    .takeIf { it.messageNodes.isNotEmpty() }
                    ?: conversation
                val allMessages = latestConversation.currentMessages
                if (allMessages.isEmpty()) {
                    throw IllegalStateException(
                        context.getString(R.string.chat_page_compress_not_enough_messages)
                    )
                }

                val currentView = loadCompactedMessageView(latestConversation)
                // The retained-message setting is an upper bound. If a short conversation has
                // fewer nodes than the requested tail but still overflowed because of a huge tool
                // result, compact every node instead of rejecting the manual operation.
                val requestedTailStart = if (keepRecentMessages in 1 until allMessages.size) {
                    allMessages.size - keepRecentMessages
                } else {
                    allMessages.size
                }
                // Existing compactions already cover the raw prefix. Advance their boundary only;
                // regenerating from all raw history is both needlessly expensive and can overflow
                // the compression model before it gets a chance to summarize anything.
                val rawTailStartIndex = maxOf(
                    currentView.rawTailStartIndex,
                    requestedTailStart,
                )
                val messagesToCompress = buildList {
                    currentView.compaction?.let { add(ContextCompactionView.summaryMessage(it)) }
                    addAll(
                        allMessages.subList(
                            currentView.rawTailStartIndex,
                            rawTailStartIndex,
                        )
                    )
                }

                generateAndStoreCompaction(
                    conversation = latestConversation,
                    settings = settingsStore.settingsFlow.first(),
                    messagesToCompress = messagesToCompress,
                    rawTailStartIndex = rawTailStartIndex,
                    additionalPrompt = additionalPrompt,
                    targetTokens = targetTokens.coerceAtLeast(1),
                    isAuto = false,
                )
                Unit
            }
        }.also {
            releaseForegroundWork()
        }.onFailure {
            if (it is CancellationException) throw it
        }
    }

    private suspend fun awaitForegroundWorkReady() {
        // Reassert the service for every model round. This is cheap when it is already running,
        // and recovers when an OEM reclaimed it between a tool result and the next request.
        ChatGenerationForegroundService.start(context)
        if (!ChatGenerationForegroundService.awaitReady()) {
            // Keep the operation usable on devices that reject FGS promotion, while making the
            // degraded path explicit in logs. Normal interactive sends wait only until the
            // service confirms startForeground() and wake-lock acquisition.
            Log.w(TAG, "Chat foreground service was not ready before work started")
        }
    }

    /**
     * Manual compression can outlive the chat screen. Keep it on [AppScope] so removing the
     * activity from recents does not cancel an in-progress multi-pass compression request.
     */
    @Synchronized
    fun compressConversationAsync(
        conversationId: Uuid,
        conversation: Conversation,
        additionalPrompt: String,
        targetTokens: Int,
        keepRecentMessages: Int = 32,
    ): Deferred<Result<Unit>> {
        manualCompactionJobs[conversationId]?.takeUnless { it.isCompleted }?.let { return it }
        val job = appScope.async(start = CoroutineStart.LAZY) {
            compressConversation(
                conversationId = conversationId,
                conversation = conversation,
                additionalPrompt = additionalPrompt,
                targetTokens = targetTokens,
                keepRecentMessages = keepRecentMessages,
            ).onFailure {
                addError(
                    it,
                    conversationId = conversationId,
                    title = context.getString(R.string.error_title_compress_conversation),
                )
            }
        }
        manualCompactionJobs[conversationId] = job
        job.invokeOnCompletion { manualCompactionJobs.remove(conversationId, job) }
        job.start()
        return job
    }

    private suspend fun generateAndStoreCompaction(
        conversation: Conversation,
        settings: Settings,
        messagesToCompress: List<UIMessage>,
        rawTailStartIndex: Int,
        additionalPrompt: String,
        targetTokens: Int,
        isAuto: Boolean,
        runtimeLimits: CompactionRuntimeLimits = settings.compactionRuntimeLimits(),
    ): ConversationCompaction = coroutineScope {
        val messageId = conversation.currentMessages.lastOrNull()?.id
            ?: error("No messages selected for compression")
        val session = getOrCreateSession(conversation.id)
        val started = SystemClock.elapsedRealtime()
        var event = ContextCompactionPresentation.startTool(
            isAuto, System.currentTimeMillis(), started,
            ContextBudgetPlanner.estimateContextTokens(messagesToCompress), targetTokens,
        )
        val operationId = event.toolCallId
        session.acquire()
        ContextCompactionPresentation.register(operationId, coroutineContext[Job]!!)
        suspend fun publish(next: UIMessagePart.Tool) {
            journal.append(conversation.id.toString(), "compaction.event", buildJsonObject {
                put("operation_id", operationId)
                put("event", kotlinx.serialization.json.Json.encodeToJsonElement(UIMessagePart.Tool.serializer(), next))
            })
            event = next
            // Use the captured session. A reset/deletion must not resurrect it through
            // getOrCreateSession while cancellation writes its final UI state.
            session.state.update { current ->
                if (sessions[conversation.id] !== session) current else ContextCompactionPresentation.attachToMessage(
                    if (current.messageNodes.isEmpty()) conversation else current, messageId, next,
                )
            }
            if (sessions[conversation.id] !== session) return
            try {
                persistenceMutexFor(conversation.id).withLock {
                    if (sessions[conversation.id] === session) {
                        persistConversationSnapshot(conversation.id, session.state.value, updateSearchIndex = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not persist compression event", e)
            }
        }
        try {
            publish(event)
            val result = generateCompactionContent(
                conversation, settings, messagesToCompress, rawTailStartIndex,
                additionalPrompt, targetTokens, isAuto, runtimeLimits,
            ) { fields -> publish(ContextCompactionPresentation.update(event, fields)) }
            // Once committed, cancellation of a caller must not turn a completed event into
            // "cancelled". Persist the final duration even if its details sheet was closed.
            withContext(NonCancellable) {
                publish(ContextCompactionPresentation.completeTool(event, result, SystemClock.elapsedRealtime() - started))
            }
            result
        } catch (e: Exception) {
            withContext(NonCancellable) {
                publish(ContextCompactionPresentation.update(event, buildJsonObject {
                    put("state", if (e is CancellationException) "cancelled" else "failed")
                    put("elapsed_ms", (SystemClock.elapsedRealtime() - started).coerceAtLeast(0))
                    put("finished_at_ms", System.currentTimeMillis())
                    if (e !is CancellationException) put("error", e.message.orEmpty().take(2000))
                }, output = ""))
            }
            throw e
        } finally {
            ContextCompactionPresentation.unregister(operationId)
            session.release()
        }
    }

    private suspend fun generateCompactionContent(
        conversation: Conversation,
        settings: Settings,
        messagesToCompress: List<UIMessage>,
        rawTailStartIndex: Int,
        additionalPrompt: String,
        targetTokens: Int,
        isAuto: Boolean,
        runtimeLimits: CompactionRuntimeLimits,
        onProgress: suspend (JsonObject) -> Unit,
    ): ConversationCompaction = runtimeLimits.operation {
        require(messagesToCompress.isNotEmpty()) { "No messages selected for compression" }
        require(rawTailStartIndex in 1..conversation.messageNodes.size) {
            "Invalid compaction boundary"
        }

        val model = resolveCompressionModel(settings)
            ?: throw IllegalStateException(compressionModelUnavailableMessage())
        val provider = model.findProvider(settings.providers)
            ?: throw IllegalStateException("Provider not found")
        // Same defence as handleLlmTurn — refuse to compress against a disabled provider.
        // resolveCompressionModel already skips disabled providers, so this only guards against
        // a provider being disabled between resolution and this point.
        if (!provider.enabled) {
            throw IllegalStateException(
                "Provider '${provider.name}' is disabled — cannot compress. " +
                    "Re-enable it in Settings → Providers, or set a different compression model."
            )
        }

        val providerHandler = providerManager.getProviderByType(provider)
        onProgress(buildJsonObject {
            put("model", model.modelId)
            put("request_timeout_ms", runtimeLimits.requestTimeoutMs)
            put("operation_timeout_ms", runtimeLimits.totalTimeoutMs)
            put("parallel_requests", runtimeLimits.parallelRequests)
        })
        // A manual working budget may narrow the compression request but must never exceed
        // known model capacity. Without either value the planner uses its safe fallback.
        val compressionContextLength = compactionContextLength(settings, model)
        val hasExplicitCompressionContext = settings.autoCompactionThresholdMode ==
            AutoCompactionThresholdMode.TOKENS
        fun requestBudget(target: Int, attempt: Int) = CompactionRequestBudget.forAttempt(
            targetTokens = target,
            contextLength = compressionContextLength,
            attempt = attempt,
            outputTokens = settings.compactionMaxOutputTokens,
            retryOutputTokens = settings.compactionRetryMaxOutputTokens,
        )
        val retryOutputReserve = requestBudget(targetTokens, 1).maxOutputTokens
        val promptOverhead = ContextCompactionPlanner.estimateTokens(
            ContextCompactionPlanner.requiredToolRetentionInstructions().repeat(2) +
                settings.compressPrompt.applyPlaceholders(
                    "content" to "",
                    "target_tokens" to "65536",
                    "additional_context" to additionalPrompt,
                    "locale" to Locale.getDefault().displayName,
                )
        ) + 512 // Role framing, scope note and retry instruction.
        val inputBudgetTokens = ContextCompactionPlanner.inputBudgetTokens(
            contextLength = compressionContextLength,
            targetTokens = retryOutputReserve,
            allowFullContext = hasExplicitCompressionContext,
            promptOverheadTokens = promptOverhead,
        )
        check(inputBudgetTokens + retryOutputReserve + promptOverhead <=
            (compressionContextLength?.takeIf { it > 0 } ?: 8_192)) {
            "Compaction instructions leave no room for source and output; shorten the compression prompt"
        }
        val mapInputBudgetTokens = ContextCompactionPlanner.mapInputBudgetTokens(
            inputBudgetTokens = inputBudgetTokens,
            allowLargeContext = hasExplicitCompressionContext,
        )
        val rawContextRetentionReport = ContextCompactionPlanner.rawContextRetentionReport(
            conversation.currentMessages.drop(rawTailStartIndex)
        )
        // Rebuild deterministic evidence from originals, never from an already truncated digest.
        val originalPrefix = conversation.currentMessages.take(rawTailStartIndex)
        val toolDigest = ContextCompactionPlanner.mandatoryToolExecutionDigest(
            messages = originalPrefix,
            maxTokens = (targetTokens / 4).coerceAtLeast(1),
        )
        val userRequests = me.rerere.rikkahub.data.ai.CompactionEvidence.recentUserRequests(
            originalPrefix, (targetTokens / 6).coerceAtMost(1600),
        )
        val fixedContext = listOf(toolDigest, userRequests, rawContextRetentionReport)
            .filter { it.isNotBlank() }.joinToString("\n\n")
        val modelSummaryTargetTokens = (targetTokens -
            ContextCompactionPlanner.estimateTokens(fixedContext) - 128).coerceAtLeast(256)

        val compactionOperationId = Uuid.random()
        val compactionPart = java.util.concurrent.atomic.AtomicInteger()
        suspend fun compressSources(
            sources: List<String>,
            requestedTargetTokens: Int,
        ): String {
            val contentToCompress = sources.joinToString("\n\n")
            repeat(2) { attempt ->
                val budget = requestBudget(requestedTargetTokens, attempt)
                val prompt = buildString {
                    // Put this before the editable prompt and the source material so it remains a
                    // top-level instruction even when a user wrote a minimal custom template.
                    append(ContextCompactionPlanner.requiredToolRetentionInstructions())
                    if (rawContextRetentionReport.isNotBlank()) {
                        appendLine()
                        appendLine()
                        appendLine(
                            "SCOPE NOTE: This request summarizes only a prefix of the conversation. " +
                                "Completed tool calls remain verbatim after the generated summary. " +
                                "Do not claim that the whole conversation has no tool calls."
                        )
                    }
                    appendLine()
                    appendLine()
                    append(
                        settings.compressPrompt.applyPlaceholders(
                            "content" to contentToCompress,
                            "target_tokens" to budget.summaryTargetTokens.toString(),
                            "additional_context" to if (additionalPrompt.isNotBlank()) {
                                "Additional instructions from user: $additionalPrompt"
                            } else "",
                            "locale" to Locale.getDefault().displayName
                        )
                    )
                }

                val result = runtimeLimits.request {
                    checkExecutionBudget(conversation.id, reserveStep = true)?.let {
                        throw me.rerere.rikkahub.data.ai.AgentExecutionLimitException(it)
                    }
                    providerHandler.generateText(
                        providerSetting = provider,
                        messages = listOf(
                            UIMessage.system(ContextCompactionPlanner.requiredToolRetentionInstructions()),
                            UIMessage.user(prompt + if (attempt == 0) "" else
                                "\n\nThe previous attempt exhausted its output allowance. Produce a shorter COMPLETE handoff; keep current scope, material evidence and next action. Omit routine history."),
                        ),
                        params = backgroundTextGenerationParams(model,
                            reasoningLevel = settings.compactionReasoningLevel,
                            sessionId = "${conversation.id}:compaction:$compactionOperationId:${compactionPart.incrementAndGet()}",
                            priority = if (isAuto) me.rerere.ai.provider.GenerationPriority.COMPACTION
                                else me.rerere.ai.provider.GenerationPriority.BACKGROUND,
                        ).copy(
                            maxTokens = budget.maxOutputTokens,
                            requestTimeoutMillis = runtimeLimits.requestTimeoutMs,
                            isCompaction = true,
                        ).forCompaction(),
                    )
                }

                me.rerere.rikkahub.costguards.AuxiliaryTokenUsageStore.record(conversation.id.toString(), Uuid.random().toString(), result.usage ?: result.message.usage)
                val finishKind = me.rerere.ai.provider.classifyGenerationFinish(result.finishReason)
                if (attempt == 0 && finishKind == me.rerere.ai.provider.GenerationFinishKind.OUTPUT_LIMIT) return@repeat
                check(finishKind == me.rerere.ai.provider.GenerationFinishKind.COMPLETE) {
                    "Compaction answer was cut off (${result.finishReason}); original context has been preserved"
                }
                return result.message.toText().trim()
                    .takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Failed to generate compressed summary")
            }
            error("Failed to produce a complete compaction handoff; original context has been preserved")
        }

        // Ordinary compression is a map pass over a small number of large groups. The full
        // source is used whenever it fits within a reasonable request count. Providers that omit
        // context metadata can otherwise turn one large tool result into dozens of tiny serial
        // requests, so switch to the bounded per-tool preview only for that pathological plan.
        val fullSources = messagesToCompress.map(ContextCompactionPlanner::sourceText)
        val fullSourceGroups = ContextCompactionPlanner.partitionSources(
            sources = fullSources,
            maxInputTokens = mapInputBudgetTokens,
        )
        var sourceGroups = fullSourceGroups
        var usingMapPreviews = false
        if (fullSourceGroups.size > MAX_FULL_CONTEXT_MAP_GROUPS) {
            val previewSources = messagesToCompress.map(ContextCompactionPlanner::mapSourceText)
            val previewGroups = ContextCompactionPlanner.partitionSources(
                sources = previewSources,
                maxInputTokens = mapInputBudgetTokens,
            )
            if (previewGroups.size < fullSourceGroups.size) {
                sourceGroups = previewGroups
                usingMapPreviews = true
            }
        }
        check(sourceGroups.isNotEmpty()) { "No usable messages selected for compression" }
        Log.i(
            TAG,
            "Compaction plan: model=${model.modelId}, contextLimit=" +
                "${compressionContextLength ?: "default"}, inputBudget=$mapInputBudgetTokens, " +
                "fullGroups=${fullSourceGroups.size}, selectedGroups=${sourceGroups.size}, " +
                "parallelism=${runtimeLimits.parallelRequests}, " +
                "requestTimeoutMs=${runtimeLimits.requestTimeoutMs}, " +
                "totalTimeoutMs=${runtimeLimits.totalTimeoutMs}, mapPreviews=$usingMapPreviews",
        )

        suspend fun compressGroups(
            groups: List<List<String>>,
            requestedTargetTokens: Int,
        ): List<String> = groups
            .chunked(runtimeLimits.parallelRequests)
            .flatMap { batch ->
                coroutineScope {
                    batch.map { group ->
                        async(Dispatchers.IO) {
                            compressSources(group, requestedTargetTokens)
                        }
                    }.awaitAll()
                }
            }

        var reductionPasses = 0
        var finalRequestCap = requestBudget(modelSummaryTargetTokens, 0).summaryTargetTokens
        var finalSummary: String? = null
        while (finalSummary == null) {
            val passTargetTokens = if (sourceGroups.size == 1) {
                finalRequestCap
            } else {
                ContextCompactionPlanner.mapOutputTargetTokens(
                    finalTargetTokens = ContextCompactionPlanner.intermediateTargetTokens(
                        finalTargetTokens = modelSummaryTargetTokens,
                        inputBudgetTokens = mapInputBudgetTokens,
                    ),
                    groupCount = sourceGroups.size,
                    maxPerRequestTokens = requestBudget(modelSummaryTargetTokens, 0).summaryTargetTokens,
                )
            }
            Log.i(
                TAG,
                "Compaction pass ${reductionPasses + 1}: groups=${sourceGroups.size}, " +
                    "targetTokens=$passTargetTokens",
            )
            onProgress(buildJsonObject {
                put("phase", if (reductionPasses == 0) "summarizing" else "merging")
                put("pass", reductionPasses + 1)
                put("parts", sourceGroups.size)
            })
            val summaries = compressGroups(sourceGroups, passTargetTokens)
            val combinedSummary = summaries.joinToString("\n\n")
            if (summaries.size == 1 &&
                ContextCompactionPlanner.estimateTokens(combinedSummary) <= modelSummaryTargetTokens
            ) {
                finalSummary = combinedSummary
                continue
            }
            if (summaries.size == 1) {
                val measured = ContextCompactionPlanner.estimateTokens(combinedSummary)
                finalRequestCap = (finalRequestCap.toLong() * modelSummaryTargetTokens * 3 / (measured.toLong() * 4))
                    .toInt().coerceAtLeast(256)
            }
            // Even two map summaries that fit the input window require a reduce pass: a plain
            // concatenation retains contradictory interim diagnoses and duplicate next steps.
            // An over-budget final answer is re-summarized, never cut in the middle of evidence.

            sourceGroups = ContextCompactionPlanner.partitionSources(
                sources = summaries,
                maxInputTokens = mapInputBudgetTokens,
            )
            reductionPasses++
            check(reductionPasses <= 4) {
                "Compression model did not reduce the conversation enough to merge its summaries"
            }
        }

        onProgress(buildJsonObject { put("phase", "saving") })
        val compaction = ConversationCompaction(
            conversationId = conversation.id,
            summary = listOfNotNull(
                "[Summary of previous conversation]\n$finalSummary",
                userRequests.takeIf { it.isNotBlank() },
                toolDigest.takeIf { it.isNotBlank() },
                rawContextRetentionReport.takeIf { it.isNotBlank() },
            )
                .joinToString("\n\n"),
            tailStartNodeId = conversation.messageNodes.getOrNull(rawTailStartIndex)?.id,
            sourceEndNodeId = conversation.messageNodes[rawTailStartIndex - 1].id,
            summaryModelId = model.id,
            isAuto = isAuto,
            sourceTokenEstimate = ContextBudgetPlanner.estimateContextTokens(messagesToCompress),
            createdAt = Instant.now(),
        )
        check(ContextCompactionPlanner.estimateTokens(compaction.summary) < compaction.sourceTokenEstimate) {
            "Compaction did not reduce context size; original context has been preserved"
        }
        check(ContextCompactionPlanner.estimateTokens(compaction.summary) <= targetTokens + 64) {
            "Compaction exceeded the complete handoff budget; original context has been preserved"
        }
        // Serialize with conversation writes, and validate again after Room returns: an
        // in-memory edit can occur while the database call is suspended. Never leave a stale
        // replacement active when the selected source really changed.
        persistenceMutexFor(conversation.id).withLock {
            fun verifySource() {
                val reason = ContextCompactionPresentation.sourcePrefixChangeReason(
                    conversation, getConversationFlow(conversation.id).value, rawTailStartIndex,
                )
                check(reason == null) { "Conversation changed while context was being compressed ($reason)" }
            }
            verifySource()
            conversationRepo.upsertCompaction(compaction)
            try {
                verifySource()
            } catch (error: IllegalStateException) {
                withContext(NonCancellable) { conversationRepo.clearCompaction(conversation.id) }
                throw error
            }
        }
        compaction
    }

    // ---- 通知 ----

    private fun sendGenerationDoneNotification(conversationId: Uuid, senderName: String) {
        // 先取消 Live Update 通知
        cancelLiveUpdateNotification(conversationId)

        val conversation = getConversationFlow(conversationId).value
        context.sendNotification(
            channelId = CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
            notificationId = 1
        ) {
            title = senderName
            content = conversation.currentMessages.lastOrNull()?.toText()?.take(50)?.trim() ?: ""
            autoCancel = true
            useDefaults = true
            category = NotificationCompat.CATEGORY_MESSAGE
            contentIntent = getPendingIntent(context, conversationId)
        }
    }

    private fun sendToolApprovalRequiredNotification(
        conversationId: Uuid,
        senderName: String,
        pendingTool: UIMessagePart.Tool,
    ) {
        val toolName = pendingTool.toolName
            .removePrefix("mcp__")
            .substringAfter("__", missingDelimiterValue = pendingTool.toolName.removePrefix("mcp__"))
        context.sendNotification(
            channelId = CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
            notificationId = 1,
        ) {
            title = senderName
            content = "${context.getString(R.string.setting_mcp_page_needs_approval)}: $toolName"
            autoCancel = true
            useDefaults = true
            category = NotificationCompat.CATEGORY_MESSAGE
            contentIntent = getPendingIntent(context, conversationId)
        }
    }

    private fun getLiveUpdateNotificationId(conversationId: Uuid): Int {
        // +10000 keeps this space clear of the other fixed notification ids this app uses
        // (generation-done = 1; WebServerService FGS = 2001; MediaPlaybackService FGS = 7001;
        // TelegramBotService FGS = 0xA1B2 = 41394): the sequence would need >31,394 concurrently
        // tracked conversations to reach the nearest of those, which never happens in practice.
        return notificationSequenceFor(conversationId) + 10000
    }

    private fun sendLiveUpdateNotification(
        conversationId: Uuid,
        messages: List<UIMessage>,
        senderName: String
    ) {
        val lastMessage = messages.lastOrNull() ?: return
        val parts = lastMessage.parts

        // 确定当前状态
        val (chipText, statusText, contentText) = determineNotificationContent(parts)

        context.sendNotification(
            channelId = CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID,
            notificationId = getLiveUpdateNotificationId(conversationId)
        ) {
            title = senderName
            content = contentText
            subText = statusText
            ongoing = true
            onlyAlertOnce = true
            category = NotificationCompat.CATEGORY_PROGRESS
            useBigTextStyle = true
            contentIntent = getPendingIntent(context, conversationId)
            requestPromotedOngoing = true
            shortCriticalText = chipText
        }
    }

    private fun determineNotificationContent(parts: List<UIMessagePart>): Triple<String, String, String> {
        // 检查最近的 part 来确定状态
        val lastReasoning = parts.filterIsInstance<UIMessagePart.Reasoning>().lastOrNull()
        val lastTool = parts.filterIsInstance<UIMessagePart.Tool>().lastOrNull()
        val lastText = parts.filterIsInstance<UIMessagePart.Text>().lastOrNull()

        return when {
            // 正在执行工具
            lastTool != null && !lastTool.isExecuted -> {
                // MCP tools are exposed as `mcp__<serverSlug>_<serverName>__<toolName>`; strip
                // both the prefix and the server segment so the notification shows the bare tool
                // name. Non-MCP tool names (no `mcp__` prefix) fall through unchanged via the
                // missingDelimiterValue, instead of being truncated at an embedded `__`.
                val toolName = lastTool.toolName
                    .removePrefix("mcp__")
                    .substringAfter("__", missingDelimiterValue = lastTool.toolName.removePrefix("mcp__"))
                Triple(
                    context.getString(R.string.notification_live_update_chip_tool),
                    context.getString(R.string.notification_live_update_tool, toolName),
                    lastTool.input.take(100)
                )
            }
            // 正在思考（Reasoning 未结束）
            lastReasoning != null && lastReasoning.finishedAt == null -> {
                Triple(
                    context.getString(R.string.notification_live_update_chip_thinking),
                    context.getString(R.string.notification_live_update_thinking),
                    lastReasoning.reasoning.takeLast(200)
                )
            }
            // 正在写回复
            lastText != null -> {
                Triple(
                    context.getString(R.string.notification_live_update_chip_writing),
                    context.getString(R.string.notification_live_update_writing),
                    lastText.text.takeLast(200)
                )
            }
            // 默认状态
            else -> {
                Triple(
                    context.getString(R.string.notification_live_update_chip_writing),
                    context.getString(R.string.notification_live_update_title),
                    ""
                )
            }
        }
    }

    private fun cancelLiveUpdateNotification(conversationId: Uuid) {
        context.cancelNotification(getLiveUpdateNotificationId(conversationId))
    }

    private fun getPendingIntent(context: Context, conversationId: Uuid): PendingIntent {
        val intent = Intent(context, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("conversationId", conversationId.toString())
        }
        return PendingIntent.getActivity(
            context,
            // +1_000_000 keeps this request-code space clear of NotificationTool.kt's own
            // per-conversation sequence (also small ints starting at 1): both target the same
            // RouteActivity with no action/data/categories set, so those intents are
            // Intent.filterEquals-equal aside from extras, meaning the request code is the only
            // thing that tells two PendingIntents apart. Sharing a small-int range would risk a
            // notification-tool PendingIntent for one conversation overwriting a chat
            // PendingIntent for a different one via FLAG_UPDATE_CURRENT.
            notificationSequenceFor(conversationId) + 1_000_000,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    // ---- 对话状态更新 ----

    private fun updateConversation(conversationId: Uuid, conversation: Conversation) {
        if (conversation.id != conversationId) return
        val session = getOrCreateSession(conversationId)
        checkFilesDelete(conversation, session.state.value)
        session.state.value = conversation
    }

    fun updateConversationState(conversationId: Uuid, update: (Conversation) -> Conversation) {
        // Atomic compare-and-set via StateFlow.update so two concurrent writers can't
        // race on read-modify-write (each reading the SAME pre-state and overwriting
        // each other). Also routes through checkFilesDelete so attached files keep
        // being garbage-collected when removed from the conversation.
        val session = getOrCreateSession(conversationId)
        session.state.update { current ->
            val next = update(current)
            if (next.id != conversationId) current
            else {
                checkFilesDelete(next, current)
                next
            }
        }
    }

    /**
     * 移动会话到文件夹（folderId 为 null 表示移出到未归类）。
     *
     * 若该会话当前有活跃 session（正在查看或后台生成），先同步内存态再落库：
     * 否则仅改数据库 folder_id，而内存里那份 Conversation 仍是旧 folderId，
     * 后续任意 saveConversation(id, state.value) 会用整对象把 folder_id 覆盖回旧值，导致移动丢失。
     * 先改内存可确保这段窗口内的整对象保存也带上新 folderId。
     */
    suspend fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        if (sessions.containsKey(conversationId)) {
            updateConversationState(conversationId) { it.copy(folderId = folderId) }
        }
        conversationRepo.updateConversationFolderId(conversationId, folderId)
    }

    /**
     * 重命名会话。若该会话当前有活跃 session，先同步内存态再落库：
     * 否则仅改数据库标题，内存里那份 Conversation 仍是旧标题，
     * 后续任意 saveConversation(id, state.value) 会用整对象把标题覆盖回旧值，导致重命名丢失。
     */
    suspend fun renameConversation(conversationId: Uuid, title: String) {
        if (sessions.containsKey(conversationId)) {
            updateConversationState(conversationId) { it.copy(title = title) }
        }
        conversationRepo.renameConversation(conversationId, title)
    }

    /**
     * 文件夹内是否存在正在生成回复的会话。
     * 仅活跃 session 可能在生成；内存态 folderId 为权威（移动会先同步内存态）。
     */
    fun hasGeneratingConversationInFolder(folderId: Uuid): Boolean {
        return sessions.values.any { it.isGenerating && it.state.value.folderId == folderId }
    }

    /**
     * 删除文件夹（folder_id 归属会被清空，会话本身保留）。
     *
     * 先把内存中归属该文件夹的活跃 session folderId 置空，再删库：
     * 否则 clearFolder 只改了数据库，而活跃 session 内存态仍指向该文件夹，
     * 后续整对象保存会写回一个已被删除的 folder_id，导致会话在列表中悬空。
     */
    suspend fun deleteFolder(folderId: Uuid) {
        sessions.values
            .filter { it.state.value.folderId == folderId }
            .forEach { updateConversationState(it.id) { c -> c.copy(folderId = null) } }
        folderRepository.deleteFolder(folderId)
    }

    private fun checkFilesDelete(newConversation: Conversation, oldConversation: Conversation) {
        val candidates = oldConversation.files.toSet() - newConversation.files.toSet()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                val persistedReferences = candidates.filter {
                    conversationRepo.hasFileReference(it.toString(), excludingConversationId = newConversation.id)
                }.toSet()
                // Re-read after the database suspension: edits, forks and queued sends may
                // have acquired a reference while we were checking unopened conversations.
                val currentSessions = sessions.values.toList()
                val liveReferences = currentSessions.flatMap { session ->
                    session.state.value.files + (session.messageQueue.state.value.messages +
                        listOfNotNull(session.submittingMessage)).flatMap { it.parts }
                        .localFileUrls().map { it.toUri() }
                }.toSet()
                filesManager.deleteChatFiles((candidates - persistedReferences - liveReferences).toList())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to check removed attachment references; retaining files", e)
            }
        }
    }

    private fun markStreamingPersistence(conversationId: Uuid) {
        pendingStreamingPersistence[conversationId] = streamingPersistenceSequence.incrementAndGet()
    }

    /** Persist a stream snapshot at most twice per second while keeping the collector ordered. */
    private suspend fun persistStreamingStateIfDue(conversationId: Uuid) {
        val now = SystemClock.elapsedRealtime()
        val last = lastStreamingPersistAt[conversationId]
        if (last == null || now - last >= STREAMING_PERSIST_INTERVAL_MS) {
            persistStreamingStateNow(conversationId)
        }
    }

    /**
     * Persist the newest in-memory state. The snapshot is read while the persistence mutex is
     * held, so a user edit/approval racing with a stream flush cannot be overwritten by an older
     * chunk. A failed write leaves the dirty marker in place for the next chunk or lifecycle flush.
     */
    private suspend fun persistStreamingStateNow(
        conversationId: Uuid,
        updateSearchIndex: Boolean = false,
        requireSuccess: Boolean = false,
    ) {
        val observedMarker = pendingStreamingPersistence[conversationId] ?: return
        val result = runCatching {
            persistenceMutexFor(conversationId).withLock {
                persistConversationSnapshot(
                    conversationId = conversationId,
                    conversation = getConversationFlow(conversationId).value,
                    updateSearchIndex = updateSearchIndex,
                )
            }
        }.onFailure {
            Log.w(TAG, "persistStreamingStateNow failed for $conversationId", it)
        }
        // Periodic writes can retry at the next chunk. A compaction checkpoint cannot:
        // its source must include the completed tool result before the producer resumes.
        val persisted = if (requireSuccess) result.getOrThrow() else result.getOrDefault(false)
        if (requireSuccess) check(persisted) { "Could not persist tool result before context compression" }

        if (persisted) {
            lastStreamingPersistAt[conversationId] = SystemClock.elapsedRealtime()
            // Keep a marker that arrived while the transaction was running.
            pendingStreamingPersistence.remove(conversationId, observedMarker)
        }
    }

    private suspend fun flushStreamingPersistence() {
        val ids = buildSet {
            addAll(pendingStreamingPersistence.keys)
            sessions.values
                .filter { it.isGenerating }
                .mapTo(this) { it.id }
        }
        ids.forEach { persistStreamingStateNow(it) }
    }

    suspend fun saveConversation(conversationId: Uuid, conversation: Conversation) {
        persistenceMutexFor(conversationId).withLock {
            val updatedConversation = conversation.copy()
            if (!persistConversationSnapshot(conversationId, updatedConversation)) return@withLock
            updateConversation(conversationId, updatedConversation)
        }
    }

    /** Room write shared by explicit saves and stream snapshots. Caller holds the persistence mutex. */
    private suspend fun persistConversationSnapshot(
        conversationId: Uuid,
        conversation: Conversation,
        updateSearchIndex: Boolean = true,
    ): Boolean {
        val exists = conversationRepo.existsConversationById(conversation.id)
        if (!exists && conversation.title.isBlank() && conversation.messageNodes.isEmpty()) {
            return false // 新会话且为空时不保存
        }
        // Refuse to overwrite a non-empty stored row with an empty in-memory snapshot.
        // This is the silent-data-loss guard: handleToolApproval / stopGeneration / etc.
        // could be called against an unhydrated session (post-restart), build an empty
        // updatedConversation, and call saveConversation. Without this guard we'd wipe
        // the Pending tool the user was trying to approve.
        if (exists && conversation.messageNodes.isEmpty()) {
            val storedHasContent = runCatching {
                conversationRepo.getConversationById(conversation.id)?.messageNodes?.isNotEmpty() == true
            }.getOrDefault(false)
            if (storedHasContent) {
                Log.w(TAG, "saveConversation: refusing to overwrite non-empty $conversationId with empty snapshot — likely an unhydrated session")
                return false
            }
        }

        if (!exists) {
            conversationRepo.insertConversation(
                conversation = conversation,
                updateSearchIndex = updateSearchIndex,
            )
        } else {
            conversationRepo.updateConversation(
                conversation = conversation,
                updateSearchIndex = updateSearchIndex,
            )
        }

        if (activeAgentTasks.containsKey(conversationId)) {
            updateAgentTask(conversationId) { it.copy(checkpoint = conversationCheckpoint(conversation.currentMessages)) }
        }
        // 删除消息或切换分支也可能解除工具审批阻塞，保存成功后重新检查队列。
        // 调度器仍会检查当前生成任务、待审批工具、暂停状态及编辑占位。
        dispatchNextQueuedMessage(conversationId)
        return true
    }

    // ---- 翻译消息 ----

    fun translateMessage(
        conversationId: Uuid,
        message: UIMessage,
        targetLanguage: Locale
    ) {
        appScope.launch(Dispatchers.IO) {
            try {
                val settings = settingsStore.settingsFlow.first()

                val messageText = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()

                if (messageText.isBlank()) return@launch

                // Set loading state for translation
                val loadingText = context.getString(R.string.translating)
                updateTranslationField(conversationId, message.id, loadingText)

                translationHandler.translateText(
                    settings = settings,
                    sourceText = messageText,
                    targetLanguage = targetLanguage
                ) { translatedText ->
                    // Update translation field in real-time
                    updateTranslationField(conversationId, message.id, translatedText)
                }.collect { /* Final translation already handled in onStreamUpdate */ }

                // Save the conversation after translation is complete
                saveConversation(conversationId, getConversationFlow(conversationId).value)
            } catch (e: Exception) {
                // Clear translation field on error
                clearTranslationField(conversationId, message.id)
                addError(e, conversationId, title = context.getString(R.string.error_title_translate_message))
            }
        }
    }

    private fun updateTranslationField(
        conversationId: Uuid,
        messageId: Uuid,
        translationText: String
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.messages.any { it.id == messageId }) {
                val updatedMessages = node.messages.map { msg ->
                    if (msg.id == messageId) {
                        msg.copy(translation = translationText)
                    } else {
                        msg
                    }
                }
                node.copy(messages = updatedMessages)
            } else {
                node
            }
        }

        updateConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    // ---- 消息操作 ----

    suspend fun editMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>
    ) {
        if (parts.isEmptyInputMessage()) return

        val currentConversation = getConversationFlow(conversationId).value
        val settings = settingsStore.settingsFlow.first()
        val assistant = settings.getAssistantById(currentConversation.assistantId)
            ?: settings.getCurrentAssistant()
        val processedParts = preprocessUserInputParts(parts, assistant)
        var edited = false

        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (!node.messages.any { it.id == messageId }) {
                return@map node
            }
            edited = true

            node.copy(
                messages = node.messages + UIMessage(
                    role = node.role,
                    parts = processedParts,
                ),
                selectIndex = node.messages.size
            )
        }

        if (!edited) return

        clearCompactionIfPrefixChanged(
            conversationId,
            before = currentConversation.messageNodes,
            after = updatedNodes,
            reason = "edit message",
        )
        saveConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    private val projectContextMutex = Mutex()

    suspend fun saveProjectContext(project: me.rerere.rikkahub.data.repository.PocketProject) = changeProjectContext(
        roots = { it.firstOrNull { saved -> saved.id == project.id }?.conversationIds.orEmpty().map(Uuid::parse) },
        preview = { current ->
            require(project.name.isNotBlank()) { "Project name is required" }
            val existing = current.firstOrNull { it.id == project.id }
            current.filterNot { it.id == project.id } + project.copy(conversationIds = existing?.conversationIds ?: project.conversationIds)
        },
        apply = { it.save(project) },
    )

    suspend fun removeProjectContext(projectId: String) = changeProjectContext(
        roots = { it.firstOrNull { saved -> saved.id == projectId }?.conversationIds.orEmpty().map(Uuid::parse) },
        preview = { current -> current.filterNot { it.id == projectId } },
        apply = { it.remove(projectId) },
    )

    suspend fun bindProjectContext(projectId: String?, conversationId: Uuid) = changeProjectContext(
        roots = { listOf(conversationId) },
        preview = { current ->
            require(projectId == null || current.any { it.id == projectId }) { "Project no longer exists" }
            current.map { it.copy(conversationIds = if (it.id == projectId) it.conversationIds + conversationId.toString() else it.conversationIds - conversationId.toString()) }
        },
        apply = { it.bindConversation(projectId, conversationId) },
    )

    /** Explicit project changes stop only chats whose effective workspace changes. */
    private suspend fun changeProjectContext(
        roots: (List<me.rerere.rikkahub.data.repository.PocketProject>) -> List<Uuid>,
        preview: (List<me.rerere.rikkahub.data.repository.PocketProject>) -> List<me.rerere.rikkahub.data.repository.PocketProject>,
        apply: suspend (me.rerere.rikkahub.data.repository.ProjectRepository) -> Unit,
    ) = projectContextMutex.withLock {
        val projects = requireNotNull(projectRepository)
        val before = projects.projects.value
        val after = preview(before)
        val settings = settingsStore.settingsFlow.first()
        val visited = mutableSetOf<Uuid>()
        suspend fun prepare(id: Uuid) {
            if (!visited.add(id)) return
            val chat = sessions[id]?.state?.value ?: conversationRepo.getConversationById(id)
            if (chat != null) {
                val assistant = settings.getAssistantById(chat.assistantId) ?: settings.getCurrentAssistant()
                val previous = projects.effectiveEnvironment(id, assistant, settings, chat, before).workspaceId
                val next = projects.effectiveEnvironment(id, assistant, settings, chat, after).workspaceId
                if (previous != next) {
                    if (sessions[id]?.getJob() != null || chat.currentMessages.any { message -> message.parts.any { it is UIMessagePart.Tool && it.isPending } }) {
                        stopGeneration(id)
                    }
                    val latest = sessions[id]?.state?.value ?: conversationRepo.getConversationById(id)
                    if (latest?.workspaceCwd != null) saveConversation(id, latest.copy(workspaceCwd = null))
                }
            }
            conversationRepo.observeChildConversations(id).first().forEach { prepare(it.id) }
        }
        roots(before).forEach { prepare(it) }
        apply(projects)
    }

    suspend fun forkConversationAtMessage(
        conversationId: Uuid,
        messageId: Uuid
    ): Conversation {
        val currentConversation = getConversationFlow(conversationId).value
        val targetNodeIndex = currentConversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        if (targetNodeIndex == -1) {
            throw NotFoundException("Message not found")
        }

        val copiedNodes = currentConversation.messageNodes
            .subList(0, targetNodeIndex + 1)
            .map { node ->
                node.copy(
                    id = Uuid.random(),
                    messages = node.messages.map { message ->
                        message.copy(
                            parts = message.parts.map { part ->
                                part.copyWithForkedFileUrl()
                            }
                        )
                    }
                )
            }

        val existingTitles = conversationRepo
            .getConversationsOfAssistant(currentConversation.assistantId)
            .first()
            .mapTo(mutableSetOf()) { it.title }
        var forkConversation = createForkConversation(currentConversation, copiedNodes, existingTitles)
        projectRepository?.inheritProject(conversationId, forkConversation.id)

        val taskStore = me.rerere.rikkahub.data.task.TaskArtifactStore.at(context.filesDir)
        taskStore.reviewScope(conversationId.toString())?.let { scope ->
            // A fork of a review keeps its review identity, including through backup/restore.
            ensureReviewPolicy(conversationId)
            taskStore.markReview(forkConversation.id.toString(), scope)
            withContext(Dispatchers.IO) {
                me.rerere.rikkahub.data.ai.AgentTaskPolicy.get(conversationId.toString())?.let {
                    me.rerere.rikkahub.data.ai.AgentTaskPolicy.set(forkConversation.id.toString(), it)
                }
            }
        }
        if (forkConversation.workspaceCwd != null && projectRepository != null) {
            val settings = settingsStore.settingsFlow.first()
            val configured = settings.getAssistantById(currentConversation.assistantId)
                ?: settings.getCurrentAssistant()
            val sourceWorkspace = projectRepository.effectiveEnvironment(conversationId, configured, settings, currentConversation).workspaceId
            val forkWorkspace = projectRepository.effectiveEnvironment(forkConversation.id, configured, settings, forkConversation).workspaceId
            if (forkWorkspace == null || sourceWorkspace != forkWorkspace) {
                forkConversation = forkConversation.copy(workspaceCwd = null)
            }
        }
        saveConversation(forkConversation.id, forkConversation)
        journal.append(forkConversation.id.toString(), "conversation.forked", buildJsonObject {
            put("parent_conversation", currentConversation.id.toString())
            put("copied_message_count", forkConversation.currentMessages.size)
        })
        return forkConversation
    }

    suspend fun selectMessageNode(
        conversationId: Uuid,
        nodeId: Uuid,
        selectIndex: Int
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val targetNode = currentConversation.messageNodes.firstOrNull { it.id == nodeId }
            ?: throw NotFoundException("Message node not found")

        if (selectIndex !in targetNode.messages.indices) {
            throw BadRequestException("Invalid selectIndex")
        }

        if (targetNode.selectIndex == selectIndex) {
            return
        }

        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.id == nodeId) {
                node.copy(selectIndex = selectIndex)
            } else {
                node
            }
        }

        clearCompactionIfPrefixChanged(
            conversationId,
            before = currentConversation.messageNodes,
            after = updatedNodes,
            reason = "select branch",
        )
        saveConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        messageId: Uuid,
        failIfMissing: Boolean = true,
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedConversation = buildConversationAfterMessageDelete(currentConversation, messageId)

        if (updatedConversation == null) {
            if (failIfMissing) {
                throw NotFoundException("Message not found")
            }
            return
        }

        clearCompactionIfPrefixChanged(
            conversationId,
            before = currentConversation.messageNodes,
            after = updatedConversation.messageNodes,
            reason = "delete message",
        )
        saveConversation(conversationId, updatedConversation)
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        message: UIMessage,
    ) {
        deleteMessage(conversationId, message.id, failIfMissing = false)
    }

    private fun buildConversationAfterMessageDelete(
        conversation: Conversation,
        messageId: Uuid,
    ): Conversation? {
        val targetNodeIndex = conversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        if (targetNodeIndex == -1) {
            return null
        }

        val updatedNodes = conversation.messageNodes.mapIndexedNotNull { index, node ->
            if (index != targetNodeIndex) {
                return@mapIndexedNotNull node
            }

            val nextMessages = node.messages.filterNot { it.id == messageId }
            if (nextMessages.isEmpty()) {
                return@mapIndexedNotNull null
            }

            val nextSelectIndex = node.selectIndex.coerceAtMost(nextMessages.lastIndex)
            node.copy(
                messages = nextMessages,
                selectIndex = nextSelectIndex,
            )
        }

        return conversation.copy(messageNodes = updatedNodes)
    }

    private fun UIMessagePart.copyWithForkedFileUrl(): UIMessagePart {
        return copyLocalAttachments { url ->
            val copied = filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()
            checkNotNull(copied) { "Cannot copy attachment for fork: $url" }.toString()
        }
    }

    fun clearTranslationField(conversationId: Uuid, messageId: Uuid) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.messages.any { it.id == messageId }) {
                val updatedMessages = node.messages.map { msg ->
                    if (msg.id == messageId) {
                        msg.copy(translation = null)
                    } else {
                        msg
                    }
                }
                node.copy(messages = updatedMessages)
            } else {
                node
            }
        }

        updateConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    /** Stop the chosen task and every durable descendant, including paused approvals/follow-ups. */
    suspend fun stopTaskTree(conversationId: Uuid): Int {
        val visited = mutableSetOf<Uuid>()
        suspend fun stop(id: Uuid) {
            if (!visited.add(id)) return
            me.rerere.rikkahub.data.ai.AgentTaskPolicy.stop(id.toString())
            subAgentEngine.stopChildrenForParent(id.toString())
            subAgentEngine.stopSupervision(id.toString())
            stopGeneration(id)
            conversationRepo.observeChildConversations(id).first().forEach { stop(it.id) }
        }
        stop(conversationId)
        return visited.size
    }

    // 停止当前会话生成任务（不清理会话缓存）
    suspend fun stopGeneration(conversationId: Uuid) {
        val session = getOrCreateSession(conversationId)
        val jobs = synchronized(session) {
            me.rerere.rikkahub.data.ai.AgentTaskPolicy.stop(conversationId.toString())
            session.messageQueue.pause()
            session.cancelJobs()
        }
        // Persist Stop even when a recovery coroutine has not acquired its in-memory task yet.
        runCatching {
            updateAgentTask(conversationId) { if (it.status == "completed") it else it.copy(status = "cancelled", reason = GenerationStopReason.CANCELLED) }
        }.onFailure { Log.w(TAG, "Could not persist Stop; cancelling the live job anyway", it) }
        // Cancellation already happened under the same lock as review resumption; join
        // before taking the persistence mutex so cancelled writers can drain safely.
        jobs.forEach { it.join() }

        val convMutex = mutexFor(conversationId)
        convMutex.withLock {
            // Hydrate from disk so we mark Pending tools cancelled even when the user
            // hits /stop after a process restart (sessions map is empty post-restart;
            // the old code returned early on the !sessions[id]?.getJob() check, leaving
            // the persisted Pending tool stranded forever).
            ensureHydrated(conversationId)

            val currentConversation = getConversationFlow(conversationId).value
            // Walk EVERY node, not just the last — Pending tools can appear on a non-last
            // node after branching / regenerate. finishPendingTools is now scoped to
            // tools that are NOT already in a terminal state, so a hardline-blocked
            // Denied tool keeps its original reason rather than being relabeled as
            // "cancelled by user".
            var changed = false
            val updatedNodes = currentConversation.messageNodes.map { node ->
                node.copy(
                    messages = node.messages.map { msg ->
                        val updated = msg.finishPendingTools(::cancelToolByUser)
                        if (updated !== msg) changed = true
                        updated
                    }
                )
            }
            if (!changed) return@withLock

            val updatedConversation = currentConversation.copy(messageNodes = updatedNodes)
            saveConversation(conversationId, updatedConversation)
        }
    }
}
