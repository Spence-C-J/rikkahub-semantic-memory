package me.rerere.rikkahub.data.memory.semantic

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.db.entity.EpisodicMemoryEntity
import kotlin.math.exp
import kotlin.math.sqrt

private const val TAG = "RecallService"

/**
 * 召回结果
 */
data class RecallResult(
    val memories: List<RecalledMemory>,
    val usedFallback: Boolean,
    val queryEmbeddingDim: Int?,
) {
    val isEmpty get() = memories.isEmpty()
}

data class RecalledMemory(
    val id: Int,
    val content: String,
    val summary: String,
    val importance: Int,
    val isCore: Boolean,
    val score: Float,
)

/**
 * 语义召回服务: 余弦相似度 + 评分排序 + 关键词降级
 */
class RecallService(
    private val repository: SemanticMemoryRepository,
    private val embeddingService: EmbeddingService,
) {
    // 内存缓存: assistantId -> 解码后的记忆向量列表
    private data class CachedEntry(
        val id: Int,
        val content: String,
        val summary: String,
        val importance: Int,
        val isCore: Boolean,
        val embedding: FloatArray?,
        val createdAt: Long,
    )

    private data class Cache(val entries: List<CachedEntry>, val count: Int)

    private val cache = mutableMapOf<String, Cache>()

    fun invalidateCache(assistantId: String) {
        cache.remove(assistantId)
        Log.d(TAG, "invalidateCache: $assistantId")
    }

    fun invalidateAll() {
        cache.clear()
        Log.d(TAG, "invalidateAll")
    }

    /**
     * 语义召回主方法
     * @param query 查询文本 (近期消息拼接)
     * @param assistantId 助手 ID
     * @param config 插件配置
     */
    suspend fun recall(
        query: String,
        assistantId: String,
        config: SemanticMemoryConfig,
    ): RecallResult = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext RecallResult(emptyList(), false, null)

        // 加载记忆 (优先从缓存)
        val cached = getOrLoadMemories(assistantId)
        if (cached.isEmpty()) {
            Log.i(TAG, "recall: no memories for $assistantId")
            return@withContext RecallResult(emptyList(), false, null)
        }

        SemanticMemoryStats.totalMemories = cached.size

        // 核心记忆始终返回
        val coreMemories = cached.filter { it.isCore }

        // 尝试语义召回
        val embedResult = embeddingService.embed(query, config)

        if (embedResult.isSuccess) {
            val queryEmbedding = embedResult.getOrThrow()
            val dim = queryEmbedding.size

            val scored = cached.mapNotNull { entry ->
                val emb = entry.embedding ?: return@mapNotNull null
                if (emb.size != dim) return@mapNotNull null
                val sim = cosineSimilarity(queryEmbedding.toFloatArray(), emb)
                if (sim < config.similarityThreshold) return@mapNotNull null
                val score = 0.60f * sim +
                    0.25f * timeDecay(entry.createdAt) +
                    0.15f * importanceWeight(entry.importance, entry.isCore)
                ScoredMemory(entry, score)
            }.sortedByDescending { it.score }

            val recalled = scored.take(config.topK)
            val recalledIds = recalled.map { it.entry.id }

            // 更新召回统计
            if (recalledIds.isNotEmpty()) {
                repository.updateRecallStats(recalledIds)
            }

            val result = (recalled.map { it.toRecalled() } + coreMemories.map { it.toRecalled() })
                .distinctBy { it.id }

            SemanticMemoryStats.lastRecallCount = result.size
            SemanticMemoryStats.lastRecallQuery = query.take(100)
            SemanticMemoryStats.lastRecallAt = System.currentTimeMillis()
            SemanticMemoryStats.lastRecallFallback = false
            SemanticMemoryStats.recallCount++

            Log.i(TAG, "recall: semantic success, ${result.size} memories (core=${coreMemories.size})")
            return@withContext RecallResult(result, false, dim)
        } else {
            // 降级为关键词匹配
            Log.w(TAG, "recall: embedding failed, falling back to keyword")
            if (!config.enableFallbackKeyword) {
                // 仅返回核心记忆
                val result = coreMemories.map { it.toRecalled() }
                return@withContext RecallResult(result, true, null)
            }

            val keywords = extractKeywords(query)
            val scored = cached.map { entry ->
                val matchCount = keywords.count { kw ->
                    entry.content.contains(kw, ignoreCase = true) ||
                        entry.summary.contains(kw, ignoreCase = true)
                }
                val density = if (keywords.isNotEmpty()) matchCount.toFloat() / keywords.size else 0f
                val score = 0.50f * density +
                    0.10f * timeDecay(entry.createdAt) +
                    0.15f * importanceWeight(entry.importance, entry.isCore) +
                    (if (entry.isCore) 0.10f else 0f)
                ScoredMemory(entry, score)
            }.filter { it.score > 0f || it.entry.isCore }
                .sortedByDescending { it.score }
                .take(config.topK)

            val result = scored.map { it.toRecalled() }.distinctBy { it.id }
            SemanticMemoryStats.lastRecallCount = result.size
            SemanticMemoryStats.lastRecallQuery = query.take(100)
            SemanticMemoryStats.lastRecallAt = System.currentTimeMillis()
            SemanticMemoryStats.lastRecallFallback = true
            SemanticMemoryStats.recallCount++
            Log.i(TAG, "recall: keyword fallback, ${result.size} memories")
            return@withContext RecallResult(result, true, null)
        }
    }

    // ---- 内部方法 ----

    private suspend fun getOrLoadMemories(assistantId: String): List<CachedEntry> {
        val allMemories = repository.getMemories(assistantId)
        val cached = cache[assistantId]
        if (cached != null && cached.count == allMemories.size) {
            return cached.entries
        }
        val entries = allMemories.map { it.toCachedEntry() }
        cache[assistantId] = Cache(entries, allMemories.size)
        Log.d(TAG, "getOrLoadMemories: loaded ${entries.size} memories for $assistantId")
        return entries
    }

    private fun EpisodicMemoryEntity.toCachedEntry(): CachedEntry {
        val emb = embedding?.let { str ->
            runCatching { EmbeddingService.decodeEmbedding(str) }.getOrNull()
        }
        return CachedEntry(
            id = id,
            content = content,
            summary = summary,
            importance = importance,
            isCore = isCore,
            embedding = emb,
            createdAt = createdAt,
        )
    }

    private data class ScoredMemory(val entry: CachedEntry, val score: Float) {
        fun toRecalled() = RecalledMemory(
            id = entry.id,
            content = entry.content,
            summary = entry.summary,
            importance = entry.importance,
            isCore = entry.isCore,
            score = score,
        )
    }

    private fun CachedEntry.toRecalled() = RecalledMemory(
        id = id,
        content = content,
        summary = summary,
        importance = importance,
        isCore = isCore,
        score = if (isCore) 1.0f else 0f,
    )

    companion object {
        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size) return 0f
            var dot = 0f
            var normA = 0f
            var normB = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                normA += a[i] * a[i]
                normB += b[i] * b[i]
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 0f) dot / denom else 0f
        }

        fun timeDecay(createdAt: Long): Float {
            val daysSince = (System.currentTimeMillis() - createdAt) / (1000f * 60 * 60 * 24)
            return exp(-daysSince / 30.0).toFloat()
        }

        fun importanceWeight(importance: Int, isCore: Boolean): Float {
            if (isCore) return 1.0f
            return when (importance) {
                5 -> 0.8f
                4 -> 0.6f
                3 -> 0.4f
                2 -> 0.2f
                else -> 0.4f
            }
        }

        fun extractKeywords(text: String): List<String> {
            return text.split(Regex("[\\s,。.!?,！？;；、（）()\"'\\[\\]{}]+"))
                .filter { it.length >= 2 }
                .map { it.lowercase() }
                .distinct()
        }
    }
}
