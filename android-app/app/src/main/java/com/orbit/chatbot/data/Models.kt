package com.orbit.chatbot.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val model: String? = null,
    val latencyMs: Long? = null,
    val isStreaming: Boolean = false
)

data class ModelInfo(
    val id: String,
    val name: String,
    val badge: String,
    val description: String
)

val AVAILABLE_MODELS = listOf(
    ModelInfo("gemini-3.5-flash", "Gemini 3.5 Flash", "Default", "Balanced and fast for everyday questions"),
    ModelInfo("gemini-3.8-flash", "Gemini 3.8 Flash", "Fast", "Quick answers with the latest model"),
    ModelInfo("gemini-2.5-pro", "Gemini 2.5 Pro", "Smart", "Deeper thinking for harder questions"),
    ModelInfo("gemini-2.5-flash", "Gemini 2.5 Flash", "Light", "Simple, speedy everyday responses")
)

val QUICK_PROMPTS = listOf(
    "Draft a quick reply",
    "Explain a concept simply",
    "Plan my weekend",
    "Brainstorm ideas"
)
