package me.rerere.rikkahub.data.memory.semantic

import kotlinx.serialization.Serializable

/**
 * 语义记忆插件配置 (独立于现有 provider, 单独配 baseUrl + apiKey + model)
 */
@Serializable
data class SemanticMemoryConfig(
    val enabled: Boolean = false,
    // Embedding API 配置
    val embeddingBaseUrl: String = "https://api.siliconflow.cn/v1",
    val embeddingApiKey: String = "",
    val embeddingModel: String = "BAAI/bge-m3",
    val embeddingDimensions: Int? = null,
    // 召回参数
    val topK: Int = 10,
    val similarityThreshold: Float = 0.3f,
    val enableFallbackKeyword: Boolean = true,
    // 总结参数
    val summarizeInterval: Int = 50,
    val autoSummarizeEnabled: Boolean = true, // 自动总结开关
    val autoSummarizeMessageCount: Int = 20, // 自动总结时从最新往上取多少条消息
    val maxMemoriesPerSummary: Int = 5,
    val summarizeModelId: kotlin.uuid.Uuid? = null,
    val summarizePrompt: String? = null, // null=用默认提示词
    // 老化淘汰
    val maxMemoriesPerAssistant: Int = 2000,
    val autoEvictionEnabled: Boolean = true,
)

/**
 * 总结运行状态
 */
enum class SummarizeStatus {
    IDLE,       // 空闲
    RUNNING,    // 正在总结
    SUCCESS,    // 上次成功
    FAILED,     // 上次失败
}

/**
 * 调试统计 (运行时可观测, 不持久化)
 */
object SemanticMemoryStats {
    @Volatile var embeddingCallCount: Int = 0
    @Volatile var embeddingSuccessCount: Int = 0
    @Volatile var embeddingFailCount: Int = 0
    @Volatile var lastEmbeddingError: String? = null
    @Volatile var lastEmbeddingDim: Int? = null
    @Volatile var lastRecallCount: Int = 0
    @Volatile var lastRecallQuery: String? = null
    @Volatile var totalMemories: Int = 0

    // 自动总结追踪
    @Volatile var lastAutoSummarizeAt: Long = 0
    @Volatile var lastAutoSummarizeNew: Int = 0
    @Volatile var lastAutoSummarizeUpdated: Int = 0
    @Volatile var lastAutoSummarizeError: String? = null
    @Volatile var autoSummarizeCount: Int = 0
    @Volatile var summarizeStatus: SummarizeStatus = SummarizeStatus.IDLE

    // 召回追踪
    @Volatile var lastRecallAt: Long = 0
    @Volatile var lastRecallFallback: Boolean = false
    @Volatile var recallCount: Int = 0

    fun reset() {
        embeddingCallCount = 0
        embeddingSuccessCount = 0
        embeddingFailCount = 0
        lastEmbeddingError = null
        lastEmbeddingDim = null
        lastRecallCount = 0
        lastRecallQuery = null
        totalMemories = 0
        lastAutoSummarizeAt = 0
        lastAutoSummarizeNew = 0
        lastAutoSummarizeUpdated = 0
        lastAutoSummarizeError = null
        autoSummarizeCount = 0
        summarizeStatus = SummarizeStatus.IDLE
        lastRecallAt = 0
        lastRecallFallback = false
        recallCount = 0
    }
}
