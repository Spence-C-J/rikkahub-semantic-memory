package me.rerere.rikkahub.data.memory.semantic

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.EmbeddingGenerationParams
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import kotlin.uuid.Uuid

private const val TAG = "EmbeddingService"

/**
 * 封装 ProviderManager 的 embedding 调用, 使用独立配置 (baseUrl + apiKey + model)
 */
class EmbeddingService(
    private val providerManager: ProviderManager,
    private val json: Json,
) {
    /**
     * 批量生成 embedding
     * @return Result<List<List<Float>>> 每条文本一个向量
     */
    suspend fun embed(
        texts: List<String>,
        config: SemanticMemoryConfig,
    ): Result<List<List<Float>>> = withContext(Dispatchers.IO) {
        if (config.embeddingApiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Embedding API key is empty"))
        }
        if (texts.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty input"))
        }

        runCatching {
            SemanticMemoryStats.embeddingCallCount++
            Log.i(TAG, "embed: calling ${config.embeddingModel} for ${texts.size} texts")

            val providerSetting = ProviderSetting.OpenAI(
                id = EMBEDDING_PROVIDER_ID,
                name = "SemanticMemory Embedding",
                apiKey = config.embeddingApiKey,
                baseUrl = config.embeddingBaseUrl,
            )
            val provider = providerManager.getProviderByType(providerSetting)
            val model = Model(
                modelId = config.embeddingModel,
                displayName = config.embeddingModel,
                type = ModelType.EMBEDDING,
            )

            val result = provider.generateEmbedding(
                providerSetting = providerSetting,
                params = EmbeddingGenerationParams(
                    model = model,
                    input = texts,
                    dimensions = config.embeddingDimensions,
                )
            )

            val dim = result.embeddings.firstOrNull()?.size
            SemanticMemoryStats.embeddingSuccessCount++
            SemanticMemoryStats.lastEmbeddingDim = dim
            Log.i(TAG, "embed: success, dim=$dim, count=${result.embeddings.size}")
            result.embeddings
        }.onFailure {
            SemanticMemoryStats.embeddingFailCount++
            SemanticMemoryStats.lastEmbeddingError = it.message
            Log.e(TAG, "embed: failed", it)
        }
    }

    /**
     * 单条文本 embedding
     */
    suspend fun embed(text: String, config: SemanticMemoryConfig): Result<List<Float>> {
        return embed(listOf(text), config).map { it.first() }
    }

    /**
     * 测试连接: 发送一条测试文本, 返回维度信息
     */
    suspend fun testConnection(config: SemanticMemoryConfig): Result<TestConnectionResult> {
        return embed("hello", config).map { embedding ->
            TestConnectionResult(
                success = true,
                dimensions = embedding.size,
                model = config.embeddingModel,
            )
        }
    }

    data class TestConnectionResult(
        val success: Boolean,
        val dimensions: Int,
        val model: String,
    )

    companion object {
        // 固定 UUID 用于 key roulette 缓存隔离, 避免每次构造随机 UUID 导致缓存失效
        val EMBEDDING_PROVIDER_ID: Uuid = Uuid.parse("a1b2c3d4-e5f6-7890-abcd-ef1234567890")

        // 独立 JSON 实例, 用于 embedding 序列化 (companion object 无法访问类实例的 json)
        private val embeddingJson = Json { ignoreUnknownKeys = true }

        // ---- FloatArray <-> String 序列化 ----
        fun encodeEmbedding(arr: FloatArray): String {
            return embeddingJson.encodeToString(arr.toList())
        }

        fun decodeEmbedding(str: String): FloatArray {
            return embeddingJson.decodeFromString<List<Float>>(str).toFloatArray()
        }
    }
}
