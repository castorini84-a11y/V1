package com.example.data.gemini

import android.util.Log
import com.example.BuildConfig
import com.example.data.model.MessageEntity
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class Part(
    @Json(name = "text") val text: String? = null
)

@JsonClass(generateAdapter = true)
data class Content(
    @Json(name = "parts") val parts: List<Part>
)

@JsonClass(generateAdapter = true)
data class GenerateContentRequest(
    @Json(name = "contents") val contents: List<Content>,
    @Json(name = "systemInstruction") val systemInstruction: Content? = null
)

@JsonClass(generateAdapter = true)
data class Candidate(
    @Json(name = "content") val content: Content?
)

@JsonClass(generateAdapter = true)
data class GenerateContentResponse(
    @Json(name = "candidates") val candidates: List<Candidate>?
)

object GeminiClient {

    private const val TAG = "GeminiClient"
    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent"

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val requestAdapter = moshi.adapter(GenerateContentRequest::class.java)
    private val responseAdapter = moshi.adapter(GenerateContentResponse::class.java)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // CORE ANALYSIS FUNCTION
    suspend fun analyzeChat(
        chatTitle: String,
        messages: List<MessageEntity>,
        analysisType: String, // "summarize", "action_items", "vibe", "custom"
        customPrompt: String? = null
    ): String = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GEMINI_API_KEY
        if (apiKey.isEmpty() || apiKey == "MY_GEMINI_API_KEY") {
            return@withContext "Error: Gemini API key is missing or unset. Please configure it in the Secrets panel."
        }

        // 1. FORMAT MESSAGES FOR CONTEXT (Newest or chronologically sampled)
        // Let's take up to 250 messages to stay within reasonable limits and make processing lightning fast!
        val maxContextMessages = 250
        val sampledMessages = if (messages.size > maxContextMessages) {
            messages.takeLast(maxContextMessages)
        } else {
            messages
        }

        val contextBuilder = StringBuilder()
        contextBuilder.append("Chat History: $chatTitle\n")
        contextBuilder.append("=========================\n")
        for (msg in sampledMessages) {
            val dateStr = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
            ).format(java.util.Date(msg.timestamp))
            contextBuilder.append("[$dateStr] ${msg.senderName}: ${msg.text}\n")
        }

        // 2. FORMULATE PROMPT BASED ON ACTION TYPE
        val instruction = when (analysisType) {
            "summarize" -> "Provide a highly professional executive summary of the following Telegram conversation. Highlight the main topics discussed, key arguments, decisions made, and overall sentiment in a clean, scannable Markdown format."
            "action_items" -> "Carefully extract any action items, tasks, commitments, or assignments from the following Telegram conversation. List who is responsible, what they need to do, and any deadlines mentioned. Output as a clean Markdown list."
            "vibe" -> "Analyze the general sentiment, mood, and relationship dynamics between participants in the following Telegram chat. Describe the communication tone (friendly, hostile, work-focused, collaborative) and provide actionable relationship insights."
            else -> customPrompt ?: "Analyze the following conversation and answer any relevant user questions about it."
        }

        val systemPrompt = "You are a highly capable offline Telegram Export Analyst. Your task is to process user conversations and generate clear, accurate, and deeply helpful summaries, sentiment details, and action-items in perfectly formatted Markdown. Rely ONLY on the provided chat history context. Do not invent details."

        val requestPayload = GenerateContentRequest(
            contents = listOf(
                Content(parts = listOf(Part(text = "System Prompt: $systemPrompt\n\nTask Instructions:\n$instruction\n\nChat Context:\n${contextBuilder.toString()}")))
            )
        )

        try {
            val jsonBody = requestAdapter.toJson(requestPayload)
            val request = Request.Builder()
                .url("$BASE_URL?key=$apiKey")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string() ?: "Unknown error"
                    Log.e(TAG, "Gemini API error: $errBody")
                    return@withContext "Gemini API Error: Code ${response.code}\n$errBody"
                }

                val respBody = response.body?.string()
                if (respBody.isNullOrEmpty()) {
                    return@withContext "Error: Received empty response from Gemini."
                }

                val responseObj = responseAdapter.fromJson(respBody)
                val textResponse = responseObj?.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                return@withContext textResponse ?: "Error: No analysis text generated by Gemini."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception in analyzeChat", e)
            return@withContext "Error performing Gemini AI analysis: ${e.localizedMessage}"
        }
    }
}
