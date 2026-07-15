<div align="center">
  <img src="docs/icon.png" alt="App Icon" width="100" />
  <h1>RikkaHub - Semantic Memory Edition</h1>

A Fork of [RikkaHub](https://github.com/rikkahub/rikkahub) with Semantic Memory System

</div>

## Overview

This is a modified version of [RikkaHub](https://github.com/rikkahub/rikkahub), an Android LLM chat client. This fork adds a **Semantic Memory System** that enables long-term memory across conversations using vector embeddings and AI-driven summarization.

## What's New

### Semantic Memory System

A complete memory management system that works **independently** from RikkaHub's built-in memory feature:

- **Vector Embedding Recall** — Uses embedding models to find semantically relevant memories, not just keyword matching
- **AI-Driven Summarization** — Automatically extracts memories from conversations using a configurable AI model
- **Memory Importance Levels** — Each memory has a star rating (2-5) plus a "core memory" flag for defining moments
- **Per-Assistant Memory** — Each AI assistant has its own memory space; multiple chat windows with the same assistant share memories
- **Memory Browser** — View, edit, add, and delete individual memories through a dedicated UI
- **Auto Summarize** — Automatically triggers summarization at configurable intervals (every N user messages)
- **Manual Summarize** — Manually trigger summarization with customizable message count
- **Customizable Prompt** — Edit the AI summarization prompt; reset to default anytime
- **Summarize Status Indicator** — Shows idle / running / success / failed in settings
- **Auto Eviction** — When memory count exceeds the limit, low-importance memories are flagged for user confirmation before deletion
- **Data Export/Import** — Export and import memory data as compressed files
- **Old Memory Migration** — Migrate existing RikkaHub memories to the new semantic memory system
- **One-Click Recall Test** — Test the recall functionality with a debug panel

## Usage Guide

### 1. Configure Embedding API

Go to **Settings > Semantic Memory Settings** and configure:
- **Embedding Base URL** — Your embedding API endpoint (OpenAI-compatible)
- **Embedding API Key** — Your API key
- **Embedding Model** — e.g., `text-embedding-3-small`

### 2. Enable Semantic Memory

- In **Semantic Memory Settings**, toggle "Enable Semantic Memory"
- In each **Assistant's detail page**, enable "Semantic Memory" for that assistant

### 3. Configure Summarization

- **Summarize Interval** — How many user messages before auto-summarize triggers (default: 50)
- **Auto Summarize Message Count** — How many recent messages to include in each summary (4-100)
- **Summarize Model** — Choose which AI model performs summarization (can be different from chat model)
- **Summarize Prompt** — Optionally customize the extraction prompt (use `{{conversation}}` as placeholder)

### 4. Browse & Manage Memories

Go to **Settings > Semantic Memory Settings > Memory Browser** to:
- View all memories for each assistant
- See star ratings and core memory flags
- Edit memory content, summary, and importance
- Add new memories manually
- Delete unwanted memories

## Important Notes

- **Cache Breaking** — Because recalled memories are dynamically injected into the AI's input context, each message's input differs from the cached version. This means RikkaHub's response caching will not work when semantic memory is enabled for an assistant. You may notice slightly longer response times.
- **API Costs** — Each user message triggers an embedding API call (for recall). Each summarization triggers an additional AI call. Use a cheap embedding model (e.g., `text-embedding-3-small`) and a cheap summarization model to minimize costs.
- **Context Window** — Recalled memories are injected into the AI's context prompt. You may want to reduce the assistant's "max context messages" setting to avoid exceeding the context window, since recalled memories take up additional token space.
- **Independent System** — Semantic memory works independently from RikkaHub's built-in memory. You can disable the built-in memory and still use semantic memory.
- **Per-Assistant Scope** — Memories are scoped per assistant, not per conversation. All conversations with the same assistant share the same memory space.
- **Backup** — Use the export feature regularly to backup your memory data.

## Build

```bash
# Prerequisites
# - Android Studio (Giraffe or newer)
# - Android SDK (API 26+)
# - JDK 17+

# Clone and build
git clone https://github.com/Spence-C-J/rikkahub-semantic-memory.git
cd rikkahub-semantic-memory
./gradlew :app:assembleDebug
```

## Credits

Based on [RikkaHub](https://github.com/rikkahub/rikkahub) and its author.

## License

This project is a derivative work of RikkaHub. Please refer to the original project for licensing terms.
