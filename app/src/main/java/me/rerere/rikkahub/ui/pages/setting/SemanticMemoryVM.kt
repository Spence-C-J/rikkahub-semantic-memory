package me.rerere.rikkahub.ui.pages.setting

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.entity.EpisodicMemoryEntity
import me.rerere.rikkahub.data.memory.semantic.EmbeddingService
import me.rerere.rikkahub.data.memory.semantic.RecallService
import me.rerere.rikkahub.data.memory.semantic.SemanticMemoryConfig
import me.rerere.rikkahub.data.memory.semantic.SemanticMemoryManager
import me.rerere.rikkahub.data.memory.semantic.SemanticMemoryRepository
import me.rerere.rikkahub.data.memory.semantic.SemanticMemoryStats
import me.rerere.rikkahub.data.repository.ConversationRepository
import kotlin.uuid.Uuid

private const val TAG = "SemanticMemoryVM"

class SemanticMemoryVM(
    private val settingsStore: SettingsStore,
    private val embeddingService: EmbeddingService,
    private val semanticMemoryManager: SemanticMemoryManager,
    private val repository: SemanticMemoryRepository,
    private val recallService: RecallService,
    private val conversationRepository: ConversationRepository,
) : ViewModel() {

    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Lazily, Settings(init = true))

    private val _testResult = MutableStateFlow<String?>(null)
    val testResult: StateFlow<String?> = _testResult

    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _selectedAssistantId = MutableStateFlow<String?>(null)
    val selectedAssistantId: StateFlow<String?> = _selectedAssistantId

    val memoriesFlow: Flow<List<EpisodicMemoryEntity>> = _selectedAssistantId
        .flatMapLatest { assistantId ->
            if (assistantId != null) {
                repository.getMemoriesFlow(assistantId)
            } else {
                kotlinx.coroutines.flow.flowOf(emptyList())
            }
        }

    private val _evictionCandidates = MutableStateFlow<List<EpisodicMemoryEntity>>(emptyList())
    val evictionCandidates: StateFlow<List<EpisodicMemoryEntity>> = _evictionCandidates

    fun selectAssistant(assistantId: String?) {
        _selectedAssistantId.value = assistantId
    }

    fun updateConfig(config: SemanticMemoryConfig) {
        viewModelScope.launch {
            val settings = settings.value
            settingsStore.update(settings.copy(semanticMemoryConfig = config))
        }
    }

    fun testConnection(config: SemanticMemoryConfig) {
        viewModelScope.launch {
            _isProcessing.value = true
            _testResult.value = null
            val result = embeddingService.testConnection(config)
            _testResult.value = result.fold(
                onSuccess = { "成功: 维度=${it.dimensions}, 模型=${it.model}" },
                onFailure = { "失败: ${it.message ?: "未知错误"}" },
            )
            _isProcessing.value = false
        }
    }

    fun exportData(filePath: String) {
        viewModelScope.launch {
            _isProcessing.value = true
            _message.value = null
            runCatching {
                semanticMemoryManager.exportToFile(filePath)
                _message.value = "导出成功"
            }.onFailure {
                _message.value = "导出失败: ${it.message}"
            }
            _isProcessing.value = false
        }
    }

    fun importData(filePath: String) {
        viewModelScope.launch {
            _isProcessing.value = true
            _message.value = null
            runCatching {
                val count = semanticMemoryManager.importFromFile(filePath)
                _message.value = "导入成功: $count 条记忆"
            }.onFailure {
                _message.value = "导入失败: ${it.message}"
            }
            _isProcessing.value = false
        }
    }

    fun migrateAllOldMemories() {
        viewModelScope.launch {
            _isProcessing.value = true
            _message.value = null
            runCatching {
                val count = semanticMemoryManager.migrateAllOldMemories()
                _message.value = if (count > 0) "迁移成功: $count 条记忆" else "没有旧记忆可迁移"
            }.onFailure {
                _message.value = "迁移失败: ${it.message}"
            }
            _isProcessing.value = false
        }
    }

    // [SemanticMemory Plugin] 手动触发总结 — 从最新对话取 N 条消息
    fun triggerSummarize(assistantId: String, messageCount: Int) {
        viewModelScope.launch {
            _isProcessing.value = true
            _message.value = null
            runCatching {
                val aid = Uuid.parse(assistantId)
                val conversations = conversationRepository.getRecentConversations(aid, limit = 1)
                if (conversations.isEmpty()) {
                    _message.value = "该助手没有对话记录，无法总结"
                    return@runCatching
                }

                val conversation = conversations.first()
                val allMessages = conversation.currentMessages
                if (allMessages.isEmpty()) {
                    _message.value = "没有消息内容可总结"
                    return@runCatching
                }

                val toSummarize = allMessages.takeLast(messageCount.coerceIn(1, allMessages.size))

                _message.value = "正在总结最近 ${toSummarize.size} 条消息..."
                val result = semanticMemoryManager.summarizeNow(
                    messages = toSummarize,
                    assistantId = assistantId,
                    conversationId = conversation.id.toString(),
                )

                _message.value = buildString {
                    append("总结完成: 新增 ${result.newMemories} 条, 更新 ${result.updatedMemories} 条")
                    if (result.errors.isNotEmpty()) {
                        append(" (错误: ${result.errors.first()})")
                    }
                }
            }.onFailure {
                _message.value = "总结失败: ${it.message}"
                Log.e(TAG, "triggerSummarize failed", it)
            }
            _isProcessing.value = false
        }
    }

    // [SemanticMemory Plugin] 一键召回测试
    fun testRecall(assistantId: String) {
        viewModelScope.launch {
            _isProcessing.value = true
            _message.value = null
            runCatching {
                val config = settings.value.semanticMemoryConfig
                val testQuery = "测试查询：你好，最近怎么样？"
                val result = recallService.recall(testQuery, assistantId, config)
                _message.value = buildString {
                    append("召回测试完成:\n")
                    append("- 记忆总数: ${SemanticMemoryStats.totalMemories}\n")
                    append("- 召回数量: ${result.memories.size}\n")
                    append("- 使用降级: ${result.usedFallback}\n")
                    result.queryEmbeddingDim?.let { append("- 向量维度: $it\n") }
                    if (result.memories.isNotEmpty()) {
                        append("- 召回的记忆:\n")
                        result.memories.take(5).forEach { mem ->
                            append("  ★${mem.importance} ${mem.content.take(50)}\n")
                        }
                    }
                    if (result.usedFallback) {
                        append("\n⚠ 使用了关键词降级 (向量API可能未配置或失败)")
                    }
                }
            }.onFailure {
                _message.value = "测试失败: ${it.message}"
            }
            _isProcessing.value = false
        }
    }

    fun addMemory(assistantId: String, content: String, summary: String, importance: Int, isCore: Boolean) {
        viewModelScope.launch {
            runCatching {
                val config = settings.value.semanticMemoryConfig
                val embeddingResult = embeddingService.embed(content, config)
                val embedding = embeddingResult.getOrNull()
                repository.addMemory(
                    EpisodicMemoryEntity(
                        assistantId = assistantId,
                        content = content,
                        summary = summary,
                        importance = importance.coerceIn(2, 5),
                        isCore = isCore,
                        embedding = embedding?.let { EmbeddingService.encodeEmbedding(it.toFloatArray()) },
                        embeddingModel = embedding?.let { config.embeddingModel },
                    )
                )
                recallService.invalidateCache(assistantId)
                _message.value = "已添加记忆"
            }.onFailure {
                _message.value = "添加失败: ${it.message}"
            }
        }
    }

    fun updateMemory(memory: EpisodicMemoryEntity) {
        viewModelScope.launch {
            runCatching {
                repository.updateMemory(memory.copy(updatedAt = System.currentTimeMillis()))
                recallService.invalidateCache(memory.assistantId)
                _message.value = "已更新记忆"
            }.onFailure {
                _message.value = "更新失败: ${it.message}"
            }
        }
    }

    fun deleteMemory(id: Int, assistantId: String) {
        viewModelScope.launch {
            runCatching {
                repository.deleteMemory(id)
                recallService.invalidateCache(assistantId)
                _message.value = "已删除记忆"
            }.onFailure {
                _message.value = "删除失败: ${it.message}"
            }
        }
    }

    fun checkEvictionCandidates(assistantId: String) {
        viewModelScope.launch {
            _evictionCandidates.value = semanticMemoryManager.getEvictionCandidates(assistantId)
        }
    }

    fun confirmEviction(ids: List<Int>, assistantId: String) {
        viewModelScope.launch {
            runCatching {
                ids.forEach { repository.deleteMemory(it) }
                recallService.invalidateCache(assistantId)
                _evictionCandidates.value = emptyList()
                _message.value = "已清理 ${ids.size} 条低重要性记忆"
            }.onFailure {
                _message.value = "清理失败: ${it.message}"
            }
        }
    }

    fun dismissEviction() {
        _evictionCandidates.value = emptyList()
    }

    fun clearMessage() {
        _message.value = null
    }

    fun resetStats() {
        SemanticMemoryStats.reset()
    }

    fun getStats(): SemanticMemoryStats = SemanticMemoryStats
}
