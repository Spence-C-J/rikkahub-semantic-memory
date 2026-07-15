package me.rerere.rikkahub.data.ai.transformers

import android.util.Log
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.memory.semantic.RecallService
import me.rerere.rikkahub.data.memory.semantic.RecalledMemory

private const val TAG = "SemanticMemoryTransformer"

/**
 * 语义记忆注入器: 生成前召回相关记忆, 注入到 system prompt
 * 通过 InputMessageTransformer 扩展点接入, 不修改 GenerationHandler
 */
class SemanticMemoryTransformer(
    private val recallService: RecallService,
) : InputMessageTransformer {

    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        val config = ctx.settings.semanticMemoryConfig
        if (!config.enabled || !ctx.assistant.enableSemanticMemory) return messages

        // 构建查询: 取最近几条非系统消息的文本
        val query = buildQuery(messages)
        if (query.isBlank()) return messages

        val assistantId = ctx.assistant.id.toString()

        val result = recallService.recall(query, assistantId, config)
        Log.i(TAG, "recall done: ${result.memories.size} memories, fallback=${result.usedFallback}")

        if (result.isEmpty) return messages

        val memoryText = buildRecalledMemoryPrompt(result.memories)

        // 注入到 system message (第一条 SYSTEM 消息)
        return messages.mapIndexed { index, msg ->
            if (index == 0 && msg.role == MessageRole.SYSTEM) {
                msg.copy(parts = msg.parts + UIMessagePart.Text(memoryText))
            } else {
                msg
            }
        }
    }

    private fun buildQuery(messages: List<UIMessage>): String {
        // 取最后 4 条消息 (用户最新输入 + 前几轮), 跳过 system 消息
        val recent = messages
            .filter { it.role != MessageRole.SYSTEM }
            .takeLast(QUERY_MESSAGE_COUNT)
            .joinToString("\n") { it.toText() }
        return recent.take(QUERY_MAX_CHARS)
    }

    companion object {
        private const val QUERY_MESSAGE_COUNT = 4
        private const val QUERY_MAX_CHARS = 2000

        fun buildRecalledMemoryPrompt(memories: List<RecalledMemory>): String = buildString {
            appendLine()
            appendLine("<semantic_memories>")
            appendLine("These are relevant memories recalled from long-term storage based on semantic similarity. Use them as background context. Do not mention them directly unless the user asks.")
            appendLine()
            // 核心记忆在前
            val core = memories.filter { it.isCore }
            val others = memories.filter { !it.isCore }.sortedByDescending { it.score }

            if (core.isNotEmpty()) {
                appendLine("[Core Memories]")
                core.forEach { mem ->
                    appendLine("- ${mem.content}")
                }
                appendLine()
            }

            if (others.isNotEmpty()) {
                appendLine("[Recalled Memories]")
                others.forEach { mem ->
                    val stars = "★".repeat(mem.importance.coerceIn(2, 5))
                    appendLine("- [$stars] ${mem.content}")
                }
            }
            appendLine("</semantic_memories>")
        }
    }
}
