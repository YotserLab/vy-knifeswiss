package com.example.ecoscan

import android.content.Context
import com.example.utils.crypto.SecurePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Multi-provider AI Automotive Specialist client (Groq, Mistral, DeepSeek, Gemini)
 * using BYOK keys persisted in Android Keystore-backed [SecurePrefs], with deterministic offline fallback.
 * // ECO-R12, ECO-R13, ECO-R14
 */
object EcoScanAiClient {

    private const val PREF_SELECTED_PROVIDER = "ecoscan_ai_selected_provider"
    private const val PREF_KEY_PREFIX = "ecoscan_ai_key_"

    const val SYSTEM_PROMPT =
        "Você é um engenheiro especialista em injeção eletrônica e eficiência energética automotiva. " +
        "Analise os dados telemétricos coletados via OBD2 abaixo. Explique em linguagem simples para o motorista: " +
        "(1) Qual o diagnóstico principal que está causando perda de rendimento ou aumento de consumo; " +
        "(2) Quais peças ou ajustes devem ser verificados em ordem de prioridade e custo-benefício; " +
        "(3) O que o motorista pode fazer imediatamente."

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    // ── Secure Key Management (BYOK via SecurePrefs / Keystore) ───────────────

    fun getSelectedProvider(context: Context): AiProvider {
        val raw = SecurePrefs.getString(context, PREF_SELECTED_PROVIDER, AiProvider.GEMINI.name)
        return AiProvider.entries.firstOrNull { it.name == raw } ?: AiProvider.GEMINI
    }

    fun setSelectedProvider(context: Context, provider: AiProvider) {
        SecurePrefs.putString(context, PREF_SELECTED_PROVIDER, provider.name)
    }

    fun getApiKey(context: Context, provider: AiProvider): String {
        return SecurePrefs.getString(context, "$PREF_KEY_PREFIX${provider.name}", "") ?: ""
    }

    fun setApiKey(context: Context, provider: AiProvider, apiKey: String) {
        val trimmed = apiKey.trim()
        SecurePrefs.putString(context, "$PREF_KEY_PREFIX${provider.name}", trimmed.ifEmpty { null })
    }

    fun hasConfiguredKey(context: Context, provider: AiProvider): Boolean {
        return getApiKey(context, provider).isNotBlank()
    }

    // ── External chat fallback (ECO-R14) ─────────────────────────────────────

    /**
     * Prompt completo (system + telemetria) para o usuário colar num chat web
     * (ChatGPT, Gemini, etc.) quando nenhuma chave BYOK está configurada.
     */
    fun buildExternalPrompt(analysis: EcoScanAnalysisResult): String {
        val telemetryJson = EcoScanCalculator.buildTelemetryJson(analysis)
        return "$SYSTEM_PROMPT\n\nDados telemétricos OBD2 coletados em marcha lenta (60s):\n$telemetryJson"
    }

    // ── Inference Dispatch ────────────────────────────────────────────────────

    /**
     * Requests specialist diagnosis from the selected LLM provider or falls back to offline rules if
     * no key is configured or the network request fails.
     * // ECO-R12, ECO-R13, ECO-R14
     */
    suspend fun requestExpertAdvice(
        context: Context,
        provider: AiProvider,
        analysis: EcoScanAnalysisResult
    ): Result<AiExpertAdvice> = withContext(Dispatchers.IO) {
        val apiKey = getApiKey(context, provider).trim()
        if (apiKey.isEmpty()) {
            // ECO-R14: sem chave configurada, fallback determinístico offline
            return@withContext Result.success(EcoScanCalculator.generateOfflineExpertFallback(analysis))
        }

        val telemetryJson = EcoScanCalculator.buildTelemetryJson(analysis)
        val userMessage = "Dados telemétricos OBD2 coletados em marcha lenta (60s):\n$telemetryJson"

        return@withContext runCatching {
            val responseText = when (provider) {
                AiProvider.GROQ, AiProvider.MISTRAL, AiProvider.DEEPSEEK ->
                    callOpenAiCompatible(provider, apiKey, userMessage)
                AiProvider.GEMINI ->
                    callGemini(provider, apiKey, userMessage)
            }
            AiExpertAdvice(
                providerName = provider.displayName,
                modelName = provider.defaultModel,
                text = responseText.trim(),
                generatedAtUtcMs = System.currentTimeMillis(),
                isOfflineFallback = false
            )
        }.recoverCatching { err ->
            // ECO-R14: falha de rede ou API degrada graciosamente mantendo o laudo offline
            val offline = EcoScanCalculator.generateOfflineExpertFallback(analysis)
            offline.copy(
                text = "[Aviso: falha ao consultar ${provider.displayName} (${err.message ?: "sem conexão"}). Exibindo parecer offline]\n\n${offline.text}"
            )
        }
    }

    private fun callOpenAiCompatible(provider: AiProvider, apiKey: String, userMessage: String): String {
        val bodyJson = JSONObject().apply {
            put("model", provider.defaultModel)
            put("temperature", 0.3)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", SYSTEM_PROMPT)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userMessage)
                })
            })
        }

        val request = Request.Builder()
            .url(provider.endpointUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                error("HTTP ${response.code} em ${provider.displayName}")
            }
            val parsed = JSONObject(raw)
            val content = parsed.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
            if (content.isBlank()) error("Resposta vazia de ${provider.displayName}")
            return content
        }
    }

    private fun callGemini(provider: AiProvider, apiKey: String, userMessage: String): String {
        val bodyJson = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", SYSTEM_PROMPT))
                })
            })
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", userMessage))
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
            })
        }

        val request = Request.Builder()
            .url(provider.endpointUrl)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                error("HTTP ${response.code} em ${provider.displayName}")
            }
            val parsed = JSONObject(raw)
            val content = parsed.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            if (content.isBlank()) error("Resposta vazia do Gemini")
            return content
        }
    }
}
