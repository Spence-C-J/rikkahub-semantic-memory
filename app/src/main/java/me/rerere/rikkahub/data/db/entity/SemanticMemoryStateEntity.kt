package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 语义记忆状态追踪: 记录每个 assistant 上次总结时的消息数量
 */
@Entity(tableName = "semantic_memory_state")
data class SemanticMemoryStateEntity(
    @PrimaryKey
    @ColumnInfo("assistant_id")
    val assistantId: String,
    @ColumnInfo("last_summarized_message_count")
    val lastSummarizedMessageCount: Int = 0,
    @ColumnInfo("last_summarized_at")
    val lastSummarizedAt: Long = 0,
)
