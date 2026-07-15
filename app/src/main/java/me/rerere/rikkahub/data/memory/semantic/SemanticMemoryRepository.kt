package me.rerere.rikkahub.data.memory.semantic

import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.data.db.dao.EpisodicMemoryDAO
import me.rerere.rikkahub.data.db.entity.EpisodicMemoryEntity
import me.rerere.rikkahub.data.db.entity.SemanticMemoryStateEntity

private const val TAG = "SemanticMemoryRepo"

class SemanticMemoryRepository(
    private val dao: EpisodicMemoryDAO,
) {
    // ---- 记忆查询 ----
    fun getMemoriesFlow(assistantId: String): Flow<List<EpisodicMemoryEntity>> =
        dao.getMemoriesFlow(assistantId)

    suspend fun getMemories(assistantId: String): List<EpisodicMemoryEntity> =
        dao.getMemories(assistantId)

    suspend fun getCoreMemories(assistantId: String): List<EpisodicMemoryEntity> =
        dao.getCoreMemories(assistantId)

    suspend fun getMemoriesWithEmbedding(assistantId: String): List<EpisodicMemoryEntity> =
        dao.getMemoriesWithEmbedding(assistantId)

    suspend fun getMemoryById(id: Int): EpisodicMemoryEntity? = dao.getMemoryById(id)

    suspend fun getMemoryCount(assistantId: String): Int = dao.getMemoryCount(assistantId)

    // ---- 记忆写入 ----
    suspend fun addMemory(memory: EpisodicMemoryEntity): Long {
        Log.i(TAG, "addMemory: assistantId=${memory.assistantId}, content=${memory.content.take(50)}")
        return dao.insertMemory(memory)
    }

    suspend fun addMemories(memories: List<EpisodicMemoryEntity>): List<Long> {
        Log.i(TAG, "addMemories: ${memories.size} memories")
        return dao.insertMemories(memories)
    }

    suspend fun updateMemory(memory: EpisodicMemoryEntity) = dao.updateMemory(memory)

    suspend fun updateEmbedding(id: Int, embedding: String, model: String) =
        dao.updateEmbedding(id, embedding, model)

    suspend fun updateRecallStats(ids: List<Int>, timestamp: Long = System.currentTimeMillis()) =
        dao.updateRecallStats(ids, timestamp)

    suspend fun updateImportance(id: Int, importance: Int, isCore: Boolean) =
        dao.updateImportance(id, importance, isCore)

    suspend fun deleteMemory(id: Int) = dao.deleteMemory(id)

    suspend fun deleteMemoriesOfAssistant(assistantId: String) = dao.deleteMemoriesOfAssistant(assistantId)

    suspend fun deleteOldMemories(assistantId: String, maxImportance: Int, limit: Int): Int =
        dao.deleteOldMemories(assistantId, maxImportance, limit)

    // ---- 状态追踪 ----
    suspend fun getState(assistantId: String): SemanticMemoryStateEntity? = dao.getState(assistantId)

    suspend fun updateState(assistantId: String, messageCount: Int) {
        dao.upsertState(
            SemanticMemoryStateEntity(
                assistantId = assistantId,
                lastSummarizedMessageCount = messageCount,
                lastSummarizedAt = System.currentTimeMillis(),
            )
        )
    }

    // ---- 导出/导入 ----
    suspend fun getAllMemories(): List<EpisodicMemoryEntity> = dao.getAllMemories()

    suspend fun replaceAllMemories(memories: List<EpisodicMemoryEntity>) {
        dao.deleteAllMemories()
        if (memories.isNotEmpty()) {
            dao.insertMemories(memories)
        }
    }
}
