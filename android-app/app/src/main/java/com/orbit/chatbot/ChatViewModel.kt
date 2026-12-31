package com.orbit.chatbot

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orbit.chatbot.data.ChatMessage
import com.orbit.chatbot.data.SettingsRepository
import com.orbit.chatbot.network.GeminiChatService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val chatService = GeminiChatService()

    private fun welcomeMessages() = listOf(
        ChatMessage(
            role = "model",
            text = "### Hi, I'm Orbit!\n\nI'm your everyday AI helper. I can help you write messages, plan your day, explain ideas simply, or brainstorm something new.\n\nPick a suggestion below or just start typing.",
            model = null
        )
    )

    private val _messages = MutableStateFlow(welcomeMessages())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _isSignedIn = MutableStateFlow(false)
    val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()

    private val _accountEmail = MutableStateFlow("")
    val accountEmail: StateFlow<String> = _accountEmail.asStateFlow()

    private val _authReady = MutableStateFlow(false)
    val authReady: StateFlow<Boolean> = _authReady.asStateFlow()

    init {
        viewModelScope.launch {
            combine(settingsRepo.isSignedInFlow, settingsRepo.accountEmailFlow) { signedIn, email ->
                signedIn to email
            }.collect { (signedIn, email) ->
                _isSignedIn.value = signedIn
                _accountEmail.value = email
                _authReady.value = true
            }
        }
    }

    suspend fun createAccount(email: String, password: String): String? {
        return settingsRepo.createAccount(email, password)
    }

    suspend fun signIn(email: String, password: String): String? {
        return settingsRepo.signIn(email, password)
    }

    fun signOut() {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.signOut()
            _messages.value = welcomeMessages()
        }
    }

    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _isGenerating.value) return

        val userMsg = ChatMessage(role = "user", text = trimmed)
        val assistantMsgId = UUID.randomUUID().toString()

        _messages.value = _messages.value + userMsg
        _isGenerating.value = true

        viewModelScope.launch(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()
            val myGeminiKey = settingsRepo.myGeminiKeyFlow.first()
            val gatewayUrl = settingsRepo.gatewayUrlFlow.first()
            val selectedModel = settingsRepo.selectedModelFlow.first()

            var accumulatedText = ""
            val placeholder = ChatMessage(
                id = assistantMsgId,
                role = "model",
                text = "...",
                model = selectedModel,
                isStreaming = true
            )
            _messages.value = _messages.value + placeholder

            try {
                if (myGeminiKey.isBlank()) {
                    try {
                        accumulatedText = chatService.sendBackendMessage(
                            prompt = trimmed,
                            gatewayUrl = gatewayUrl,
                            myGeminiApiKey = "",
                            model = selectedModel
                        )
                    } catch (_: Exception) {
                        accumulatedText = "Cloud AI isn't reachable right now. Please check your connection or add your own Gemini API key in Settings."
                    }
                } else {
                    try {
                        val backendReply = chatService.sendBackendMessage(
                            prompt = trimmed,
                            gatewayUrl = gatewayUrl,
                            myGeminiApiKey = myGeminiKey,
                            model = selectedModel
                        )
                        if (backendReply.isNotEmpty()) {
                            accumulatedText = backendReply
                        }
                    } catch (_: Exception) {
                    }

                    if (accumulatedText.isEmpty()) {
                        chatService.sendMessageStream(trimmed, listOf(myGeminiKey), selectedModel)
                            .collect { chunk ->
                                accumulatedText += chunk
                                _messages.value = _messages.value.map { msg ->
                                    if (msg.id == assistantMsgId) {
                                        msg.copy(
                                            text = accumulatedText,
                                            latencyMs = System.currentTimeMillis() - startTime
                                        )
                                    } else msg
                                }
                            }
                    }
                }
            } catch (e: Exception) {
                accumulatedText = "Something went wrong. Please try again in a moment."
            } finally {
                val totalLatency = System.currentTimeMillis() - startTime
                _messages.value = _messages.value.map { msg ->
                    if (msg.id == assistantMsgId) {
                        msg.copy(
                            text = if (accumulatedText.isBlank()) "No response received. Please try again." else accumulatedText,
                            latencyMs = totalLatency,
                            isStreaming = false
                        )
                    } else msg
                }
                _isGenerating.value = false
            }
        }
    }

    fun clearChat() {
        _messages.value = welcomeMessages()
    }
}
