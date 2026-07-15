package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 语义记忆实体 (与现有 MemoryEntity 物理隔离)
 *
 * embedding 以 JSON 字符串存储 FloatArray, 如 "[0.12, 0.34, ...]"
 * importance: 2-5, isCore: 核心记忆(始终注入, 不自动淘汰)
 */
@Entity(tableName = "episodic_memory")
data class EpisodicMemoryEntity(
    @PrimaryKey(true)
    val id: Int = 0,
    @ColumnInfo("assistant_id")
    val assistantId: String,
    @ColumnInfo("content")
    val content: String = "",
    @ColumnInfo("summary")
    val summary: String = "",
    @ColumnInfo("importance")
    val importance: Int = 3,
    @ColumnInfo("is_core")
    val isCore: Boolean = false,
    @ColumnInfo("embedding")
    val embedding: String? = null,
    @ColumnInfo("embedding_model")
    val embeddingModel: String? = null,
    @ColumnInfo("created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo("updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo("last_recalled_at")
    val lastRecalledAt: Long? = null,
    @ColumnInfo("recall_count")
    val recallCount: Int = 0,
    @ColumnInfo("source_conversation_id")
    val sourceConversationId: String? = null,
    @ColumnInfo("source_message_index")
    val sourceMessageIndex: Int? = null,
)
