package me.rerere.rikkahub.data.memory.semantic

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.db.entity.EpisodicMemoryEntity
import kotlin.uuid.Uuid

private const val TAG = "MemorySummarizer"

@Serializable
private data class MemoryExtraction(
    val content: String = "",
    val summary: String = "",
    val importance: Int = 3,
    val isCore: Boolean = false,
    val date: String? = null, // AI 提取的事件日期 (如 "2025-07-14")
)

data class SummarizeResult(
    val newMemories: Int = 0,
    val updatedMemories: Int = 0,
    val totalProcessed: Int = 0,
    val totalExtracted: Int = 0, // AI 返回的记忆数
    val aiResponseLength: Int = 0, // AI 响应长度
    val errors: List<String> = emptyList(),
)

/**
 * AI 驱动的记忆总结: 从对话中提取带星级的记忆, 生成 embedding, 去重存储
 */
class MemorySummarizer(
    private val providerManager: ProviderManager,
    private val embeddingService: EmbeddingService,
    private val repository: SemanticMemoryRepository,
    private val recallService: RecallService,
    private val json: Json,
) {
    /**
     * @param messages 对话消息 (自上次总结以来的)
     * @param assistantId 助手 ID
     * @param conversationId 对话 ID
     * @param settings 全局设置 (用于获取模型/provider)
     * @param config 语义记忆配置
     */
    suspend fun summarize(
        messages: List<UIMessage>,
        assistantId: String,
        conversationId: String,
        settings: Settings,
        config: SemanticMemoryConfig,
    ): SummarizeResult = withContext(Dispatchers.IO) {
        Log.i(TAG, "summarize: start, ${messages.size} messages for $assistantId")

        // 1. 获取总结用的模型
        val model = config.summarizeModelId?.let { settings.findModelById(it) }
            ?: settings.findModelById(settings.chatModelId)
            ?: return@withContext SummarizeResult(errors = listOf("No model available for summarization"))

        val provider = model.findProvider(settings.providers)
            ?: return@withContext SummarizeResult(errors = listOf("Provider not found for model ${model.modelId}"))
        val providerImpl = providerManager.getProviderByType(provider)

        // 2. 构建对话文本
        val conversationText = formatConversation(messages)
        if (conversationText.isBlank()) {
            return@withContext SummarizeResult()
        }

        // 3. 构建 prompt 并调用 AI
        val prompt = buildSummarizePrompt(conversationText, config)
        val requestMessages = listOf(UIMessage.user(prompt))

        val responseText = runCatching {
            val chunk = providerImpl.generateText(
                providerSetting = provider,
                messages = requestMessages,
                params = TextGenerationParams(
                    model = model,
                    temperature = 0.3f,
                ),
            )
            chunk.choices.firstOrNull()?.message?.toText() ?: ""
        }.getOrElse {
            Log.e(TAG, "summarize: AI call failed", it)
            return@withContext SummarizeResult(errors = listOf("AI call failed: ${it.message}"))
        }

        // 4. 解析 JSON
        val extractions = parseMemoryExtractions(responseText)
        Log.i(TAG, "summarize: AI response length=${responseText.length}, extracted ${extractions.size} memories, preview=${responseText.take(200)}")
        if (extractions.isEmpty()) {
            Log.i(TAG, "summarize: no memories extracted (aiResponseLen=${responseText.length})")
            return@withContext SummarizeResult(
                aiResponseLength = responseText.length,
                totalExtracted = 0,
            )
        }

        Log.i(TAG, "summarize: extracted ${extractions.size} candidate memories")
        val limited = extractions.take(config.maxMemoriesPerSummary)

        // 5. 批量生成 embedding
        val contents = limited.map { it.content }
        val embeddingResult = embeddingService.embed(contents, config)

        val embeddings: List<List<Float>?> = if (embeddingResult.isSuccess) {
            embeddingResult.getOrThrow().map { it }
        } else {
            Log.w(TAG, "summarize: embedding failed, storing without embeddings")
            limited.map { null }
        }

        // 6. 去重 + 存储
        val existingMemories = repository.getMemoriesWithEmbedding(assistantId)
        var newCount = 0
        var updatedCount = 0

        limited.forEachIndexed { index, extraction ->
            val newEmbedding = embeddings.getOrNull(index)
            val newEmbeddingArr = newEmbedding?.toFloatArray()

            // 检查与已有记忆的相似度
            val duplicate = findDuplicate(extraction.content, newEmbeddingArr, existingMemories)

            if (duplicate != null) {
                // 合并: 更新内容, 取更高的重要度
                val merged = duplicate.copy(
                    content = if (extraction.content.length > duplicate.content.length) extraction.content else duplicate.content,
                    summary = extraction.summary.ifBlank { duplicate.summary },
                    importance = maxOf(duplicate.importance, extraction.importance),
                    isCore = duplicate.isCore || extraction.isCore,
                    updatedAt = System.currentTimeMillis(),
                )
                val withEmbedding = newEmbeddingArr?.let {
                    merged.copy(
                        embedding = EmbeddingService.encodeEmbedding(it),
                        embeddingModel = config.embeddingModel,
                    )
                } ?: merged
                repository.updateMemory(withEmbedding)
                updatedCount++
                Log.d(TAG, "summarize: merged memory #${duplicate.id}")
            } else {
                // 新增 — 如有日期则前缀到内容
                val contentWithDate = extraction.date?.let { d -> "[$d] ${extraction.content}" } ?: extraction.content
                val entity = EpisodicMemoryEntity(
                    assistantId = assistantId,
                    content = contentWithDate,
                    summary = extraction.summary,
                    importance = extraction.importance.coerceIn(2, 5),
                    isCore = extraction.isCore,
                    embedding = newEmbeddingArr?.let { EmbeddingService.encodeEmbedding(it) },
                    embeddingModel = newEmbeddingArr?.let { config.embeddingModel },
                    sourceConversationId = conversationId,
                )
                repository.addMemory(entity)
                newCount++
                Log.d(TAG, "summarize: added new memory (importance=${extraction.importance})")
            }
        }

        // 7. 老化淘汰 - 仅记录警告, 不直接删除 (由 UI 确认后删除)
        if (config.autoEvictionEnabled) {
            val count = repository.getMemoryCount(assistantId)
            if (count > config.maxMemoriesPerAssistant) {
                Log.w(TAG, "summarize: memory count $count exceeds limit ${config.maxMemoriesPerAssistant}, eviction candidates pending UI confirmation")
            }
        }

        // 8. 刷新缓存
        recallService.invalidateCache(assistantId)

        val result = SummarizeResult(
            newMemories = newCount,
            updatedMemories = updatedCount,
            totalProcessed = limited.size,
            totalExtracted = extractions.size,
            aiResponseLength = responseText.length,
        )
        Log.i(TAG, "summarize: done, new=$newCount updated=$updatedCount")
        result
    }

    // ---- 内部方法 ----

    private fun formatConversation(messages: List<UIMessage>): String {
        return messages
            .filter { it.role != MessageRole.SYSTEM }
            .mapNotNull { msg ->
                val role = when (msg.role) {
                    MessageRole.USER -> "User"
                    MessageRole.ASSISTANT -> "Assistant"
                    else -> msg.role.name
                }
                val text = msg.toText().take(300)
                if (text.isBlank()) null else "$role: $text"
            }
            .takeLast(50)
            .joinToString("\n")
    }

    companion object {
        const val CONVERSATION_PLACEHOLDER = "{{conversation}}"

        val DEFAULT_PROMPT = buildString {
            appendLine("你是一个记忆提取助手, 负责从用户与AI角色的长期角色扮演对话中提取有价值的记忆。")
            appendLine()
            appendLine("请分析以下对话片段, 提取值得长期记住的人物、事件、关系、偏好等记忆。")
            appendLine()
            appendLine("每条记忆必须包含以下字段:")
            appendLine("- \"content\": 简洁描述发生了什么事 (15-80字, 用对话语言)")
            appendLine("- \"summary\": 简短标题 (3-15字)")
            appendLine("- \"importance\": 2-5 (2=日常闲聊, 3=值得注意的日常事件, 4=重要事件/里程碑, 5=重大关系里程碑)")
            appendLine("- \"isCore\": true 仅限真正定义性的时刻 (初次见面、重大承诺、人生转折), 其余一律 false")
            appendLine("- \"date\": 事件日期 (如 \"2025-07-14\"), 对话中未明确日期时留空 null")
            appendLine()
            appendLine("提取重点:")
            appendLine("- 人物: 对话中提及/出现的角色, 以及他们的特征、身份、关系")
            appendLine("- 事件: 发生了什么具体事件、活动、经历")
            appendLine("- 情感: 重要的情感表达、态度转变、亲密时刻")
            appendLine("- 计划: 未来的计划、约定、承诺")
            appendLine("- 偏好: 用户喜欢/讨厌的事物、习惯、口味")
            appendLine("- 事实: 用户透露的个人信息、背景、生活细节")
            appendLine("- 日期: 如果对话中提及日期/时间, 请在 content 中包含")
            appendLine()
            appendLine("跳过: 无意义的打招呼、重复内容、filler对话")
            appendLine()
            appendLine("只输出JSON数组, 不要其他文字:")
            appendLine("[{\"content\":\"...\",\"summary\":\"...\",\"importance\":4,\"isCore\":false,\"date\":\"2025-07-14\"}]")
            appendLine()
            appendLine("如果没有值得记忆的内容, 输出: []")
            appendLine()
            appendLine("对话内容:")
            appendLine("<conversation>")
            appendLine(CONVERSATION_PLACEHOLDER)
            appendLine("</conversation>")
        }
    }

    private fun buildSummarizePrompt(conversation: String, config: SemanticMemoryConfig): String {
        val template = config.summarizePrompt ?: DEFAULT_PROMPT
        return template.replace(CONVERSATION_PLACEHOLDER, conversation)
    }

    private fun parseMemoryExtractions(text: String): List<MemoryExtraction> {
        // 提取 JSON 数组 (AI 可能包裹 markdown 代码块)
        val jsonStr = extractJsonArray(text) ?: return emptyList()
        return runCatching {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(MemoryExtraction.serializer()),
                jsonStr
            )
        }.getOrElse {
            Log.w(TAG, "parseMemoryExtractions: failed to parse JSON: ${it.message}")
            emptyList()
        }
    }

    private fun extractJsonArray(text: String): String? {
        // 尝试直接解析
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1)
        }
        return null
    }

    private fun findDuplicate(
        content: String,
        newEmbedding: FloatArray?,
        existing: List<EpisodicMemoryEntity>,
    ): EpisodicMemoryEntity? {
        if (newEmbedding == null) return null
        for (mem in existing) {
            val embStr = mem.embedding ?: continue
            val emb = runCatching { EmbeddingService.decodeEmbedding(embStr) }.getOrNull() ?: continue
            if (emb.size != newEmbedding.size) continue
            val sim = RecallService.cosineSimilarity(newEmbedding, emb)
            if (sim > 0.85f) return mem
        }
        return null
    }
}
