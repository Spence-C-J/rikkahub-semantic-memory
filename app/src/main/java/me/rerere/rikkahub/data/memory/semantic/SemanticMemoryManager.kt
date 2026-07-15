package me.rerere.rikkahub.data.memory.semantic

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.entity.EpisodicMemoryEntity
import me.rerere.rikkahub.data.repository.MemoryRepository
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private const val TAG = "SemanticMemoryManager"

// 导出格式
@Serializable
private data class ExportEntry(
    val id: Int = 0,
    val assistantId: String,
    val content: String,
    val summary: String = "",
    val importance: Int = 3,
    val isCore: Boolean = false,
    val embedding: String? = null,
    val embeddingModel: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val lastRecalledAt: Long? = null,
    val recallCount: Int = 0,
    val sourceConversationId: String? = null,
)

@Serializable
private data class ExportData(
    val version: Int = 1,
    val exportedAt: Long,
    val memories: List<ExportEntry>,
)

/**
 * 语义记忆编排器: 自动/手动触发总结, 导出/导入, 旧数据迁移
 */
class SemanticMemoryManager(
    private val summarizer: MemorySummarizer,
    private val repository: SemanticMemoryRepository,
    private val embeddingService: EmbeddingService,
    private val recallService: RecallService,
    private val oldMemoryRepository: MemoryRepository,
    private val settingsStore: SettingsStore,
    private val json: Json,
) {
    /**
     * 自动检查是否需要总结 (每次生成后调用)
     */
    suspend fun checkAndSummarize(
        messages: List<UIMessage>,
        assistantId: String,
        conversationId: String,
    ): SummarizeResult? = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val config = settings.semanticMemoryConfig
        if (!config.enabled) {
            Log.w(TAG, "checkAndSummarize: semantic memory not enabled, skipping")
            return@withContext null
        }
        if (!config.autoSummarizeEnabled) {
            Log.d(TAG, "checkAndSummarize: auto-summarize disabled by user")
            return@withContext null
        }

        val state = repository.getState(assistantId)
        val lastCount = state?.lastSummarizedMessageCount ?: 0
        val currentCount = messages.count { it.role == MessageRole.USER }

        // [Bug修复] 如果当前对话的消息数 < 上次总结时的总数，说明用户换了新对话
        // 此时应该把上次计数重置为0，让新对话从头开始计数
        val effectiveLastCount = if (currentCount < lastCount) 0 else lastCount
        val turnsSinceLast = currentCount - effectiveLastCount
        Log.i(TAG, "checkAndSummarize: assistantId=$assistantId, userMsgCount=$currentCount, lastSummarized=$lastCount, effectiveLast=$effectiveLastCount, turnsSinceLast=$turnsSinceLast, interval=${config.summarizeInterval}")

        if (turnsSinceLast < config.summarizeInterval) {
            Log.d(TAG, "checkAndSummarize: not enough turns ($turnsSinceLast < ${config.summarizeInterval}), skipping")
            return@withContext null
        }

        // 取最近的消息进行总结 — 只取上次总结后的新消息, 避免重复总结旧消息
        // turnsSinceLast = 新用户消息数, *2 = 含AI回复, +4 = 额外上下文
        val newMsgCount = (turnsSinceLast * 2 + 4).coerceAtMost(config.autoSummarizeMessageCount)
        val messagesToSummarize = messages.takeLast(newMsgCount)
        Log.i(TAG, "checkAndSummarize: triggering summarize with ${messagesToSummarize.size} messages (newMsgCount=$newMsgCount, turnsSinceLast=$turnsSinceLast)")

        SemanticMemoryStats.summarizeStatus = SummarizeStatus.RUNNING
        val result = summarizer.summarize(messagesToSummarize, assistantId, conversationId, settings, config)

        // [Bug修复] 只有总结成功(无错误)时才更新状态, 避免失败后跳过后续总结
        if (result.errors.isEmpty()) {
            repository.updateState(assistantId, currentCount)
            SemanticMemoryStats.summarizeStatus = SummarizeStatus.SUCCESS
        } else {
            Log.w(TAG, "checkAndSummarize: summarize had errors, not updating state: ${result.errors}")
            SemanticMemoryStats.summarizeStatus = SummarizeStatus.FAILED
        }

        result
    }

    /**
     * 手动触发总结
     */
    suspend fun summarizeNow(
        messages: List<UIMessage>,
        assistantId: String,
        conversationId: String,
    ): SummarizeResult = withContext(Dispatchers.IO) {
        Log.i(TAG, "summarizeNow: manual trigger for $assistantId, ${messages.size} messages")
        val settings = settingsStore.settingsFlow.value
        val config = settings.semanticMemoryConfig

        SemanticMemoryStats.summarizeStatus = SummarizeStatus.RUNNING
        val result = summarizer.summarize(messages, assistantId, conversationId, settings, config)

        // 只有成功时才更新状态
        if (result.errors.isEmpty()) {
            val currentCount = messages.count { it.role == MessageRole.USER }
            repository.updateState(assistantId, currentCount)
            SemanticMemoryStats.summarizeStatus = SummarizeStatus.SUCCESS
        } else {
            SemanticMemoryStats.summarizeStatus = SummarizeStatus.FAILED
        }

        result
    }

    /**
     * 导出所有记忆到文件 (gzip 压缩 JSON)
     */
    suspend fun exportToFile(filePath: String) = withContext(Dispatchers.IO) {
        val memories = repository.getAllMemories()
        val export = ExportData(
            exportedAt = System.currentTimeMillis(),
            memories = memories.map { it.toExportEntry() },
        )
        val jsonStr = json.encodeToString(ExportData.serializer(), export)
        File(filePath).outputStream().use { fos ->
            GZIPOutputStream(fos).use { it.write(jsonStr.toByteArray()) }
        }
        Log.i(TAG, "exportToFile: ${memories.size} memories to $filePath")
    }

    /**
     * 从文件导入记忆 (替换现有数据)
     */
    suspend fun importFromFile(filePath: String): Int = withContext(Dispatchers.IO) {
        val jsonStr = File(filePath).inputStream().use { fis ->
            GZIPInputStream(fis).use { it.readBytes().toString(Charsets.UTF_8) }
        }
        val export = json.decodeFromString(ExportData.serializer(), jsonStr)

        val entities = export.memories.map { it.toEntity() }
        repository.replaceAllMemories(entities)
        recallService.invalidateAll()

        Log.i(TAG, "importFromFile: imported ${entities.size} memories")
        entities.size
    }

    /**
     * 从现有 MemoryEntity 迁移旧记忆 (生成 embedding, 存为 episodic memory)
     */
    suspend fun migrateOldMemories(
        assistantId: String,
        useGlobal: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val config = settings.semanticMemoryConfig

        val oldMemories = if (useGlobal) {
            oldMemoryRepository.getGlobalMemories()
        } else {
            oldMemoryRepository.getMemoriesOfAssistant(assistantId)
        }

        if (oldMemories.isEmpty()) {
            Log.i(TAG, "migrateOldMemories: no old memories to migrate")
            return@withContext 0
        }

        Log.i(TAG, "migrateOldMemories: migrating ${oldMemories.size} memories")

        // 批量生成 embedding
        val contents = oldMemories.map { it.content }
        val embeddingResult = embeddingService.embed(contents, config)
        val embeddings: List<List<Float>?> = if (embeddingResult.isSuccess) {
            embeddingResult.getOrThrow()
        } else {
            Log.w(TAG, "migrateOldMemories: embedding failed, migrating without embeddings")
            contents.map { null }
        }

        val entities = oldMemories.mapIndexed { index, mem ->
            EpisodicMemoryEntity(
                assistantId = if (useGlobal) MemoryRepository.GLOBAL_MEMORY_ID else assistantId,
                content = mem.content,
                summary = "",
                importance = 3,
                isCore = false,
                embedding = embeddings[index]?.let { EmbeddingService.encodeEmbedding(it.toFloatArray()) },
                embeddingModel = embeddings[index]?.let { config.embeddingModel },
            )
        }
        repository.addMemories(entities)
        recallService.invalidateCache(assistantId)

        Log.i(TAG, "migrateOldMemories: migrated ${entities.size} memories")
        entities.size
    }

    /**
     * [SemanticMemory Plugin] 迁移所有旧记忆 (全局 + 各助手), 按 assistantId 分组迁移
     */
    suspend fun migrateAllOldMemories(): Int = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val config = settings.semanticMemoryConfig

        val allOldMemories = oldMemoryRepository.getAllMemoriesRaw()
        if (allOldMemories.isEmpty()) {
            Log.i(TAG, "migrateAllOldMemories: no old memories to migrate")
            return@withContext 0
        }

        Log.i(TAG, "migrateAllOldMemories: migrating ${allOldMemories.size} memories from ${allOldMemories.map { it.assistantId }.distinct().size} assistants")

        // 按 assistantId 分组
        val grouped = allOldMemories.groupBy { it.assistantId }

        var totalMigrated = 0
        for ((aid, memories) in grouped) {
            val contents = memories.map { it.content }
            val embeddingResult = embeddingService.embed(contents, config)
            val embeddings: List<List<Float>?> = if (embeddingResult.isSuccess) {
                embeddingResult.getOrThrow()
            } else {
                Log.w(TAG, "migrateAllOldMemories: embedding failed for $aid, migrating without embeddings")
                contents.map { null }
            }

            val entities = memories.mapIndexed { index, mem ->
                EpisodicMemoryEntity(
                    assistantId = aid,
                    content = mem.content,
                    summary = "",
                    importance = 3,
                    isCore = false,
                    embedding = embeddings[index]?.let { EmbeddingService.encodeEmbedding(it.toFloatArray()) },
                    embeddingModel = embeddings[index]?.let { config.embeddingModel },
                )
            }
            repository.addMemories(entities)
            recallService.invalidateCache(aid)
            totalMigrated += entities.size
        }

        Log.i(TAG, "migrateAllOldMemories: total migrated $totalMigrated memories")
        totalMigrated
    }

    /**
     * [SemanticMemory Plugin] 获取淘汰候选记忆 (超过上限的低重要性记忆)
     */
    suspend fun getEvictionCandidates(assistantId: String, limit: Int = 50): List<EpisodicMemoryEntity> = withContext(Dispatchers.IO) {
        val config = settingsStore.settingsFlow.value.semanticMemoryConfig
        val count = repository.getMemoryCount(assistantId)
        if (count <= config.maxMemoriesPerAssistant) return@withContext emptyList()

        val toEvict = count - config.maxMemoriesPerAssistant
        // 查询最老的、非核心的、低重要性的记忆
        val all = repository.getMemories(assistantId)
        all
            .filter { !it.isCore && it.importance <= 3 }
            .sortedWith(compareBy(nullsLast()) { it.lastRecalledAt ?: it.createdAt })
            .take(minOf(toEvict, limit))
    }

    // ---- DTO 转换 ----
    private fun EpisodicMemoryEntity.toExportEntry() = ExportEntry(
        id = id,
        assistantId = assistantId,
        content = content,
        summary = summary,
        importance = importance,
        isCore = isCore,
        embedding = embedding,
        embeddingModel = embeddingModel,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastRecalledAt = lastRecalledAt,
        recallCount = recallCount,
        sourceConversationId = sourceConversationId,
    )

    private fun ExportEntry.toEntity() = EpisodicMemoryEntity(
        id = 0, // 让 Room 自动生成新 ID, 避免冲突
        assistantId = assistantId,
        content = content,
        summary = summary,
        importance = importance,
        isCore = isCore,
        embedding = embedding,
        embeddingModel = embeddingModel,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastRecalledAt = lastRecalledAt,
        recallCount = recallCount,
        sourceConversationId = sourceConversationId,
    )
}
