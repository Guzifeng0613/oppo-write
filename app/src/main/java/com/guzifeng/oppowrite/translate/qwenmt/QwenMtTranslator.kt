package com.guzifeng.oppowrite.translate.qwenmt

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 用户尚未填写 API Key 时抛出，宿主捕获后弹出「去填密钥」引导对话框 */
class QwenMtMissingKeyException : IllegalStateException("尚未填写阿里云百炼 API Key")

object QwenMtTranslator {

    /** 直接按给定参数发请求（供「测试连接」在保存前用输入框内容验证） */
    suspend fun translateWith(
        baseUrl: String,
        apiKey: String,
        model: String,
        text: String,
        domains: String = "",
        onPartial: ((String) -> Unit)? = null
    ): String {
        val body = QwenMtRequestBuilder.buildRequestJson(model, text, emptyList(), emptyList(), domains)
        return translateRaw(baseUrl, apiKey, model, body, onPartial)
    }

    internal suspend fun translateRaw(
        baseUrl: String,
        apiKey: String,
        model: String,
        requestBodyJson: String,
        onPartial: ((String) -> Unit)?
    ): String = withContext(Dispatchers.IO) {
        require(baseUrl == QwenMtConfig.DEFAULT_BASE_URL)
        if (apiKey.isBlank()) throw QwenMtMissingKeyException()
        val endpoint = buildEndpoint(baseUrl)
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        val job = coroutineContext[kotlinx.coroutines.Job]
        val handle = job?.invokeOnCompletion { runCatching { conn.disconnect() } }
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 45_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Accept", if (QwenMtRequestBuilder.isStreamingModel(model)) "text/event-stream" else "application/json")

            val payload = requestBodyJson.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload); it.flush() }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errText = runCatching {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use(BufferedReader::readText)
                }.getOrNull().orEmpty()
                throw IOException(parseHttpError(code, errText))
            }

            val rawCapture = StringBuilder()
            var firstMeaningfulLine: String? = null
            var sawDataLine = false
            val sb = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    coroutineContext.ensureActive()
                    val line = reader.readLine() ?: break
                    if (rawCapture.length < 512 * 1024) rawCapture.append(line).append('\n')
                    val trimmedLine = line.trim()
                    if (trimmedLine.isEmpty()) continue
                    if (firstMeaningfulLine == null) firstMeaningfulLine = trimmedLine
                    if (trimmedLine.startsWith(":")) continue
                    if (!trimmedLine.startsWith("data:")) continue
                    sawDataLine = true
                    val data = trimmedLine.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    if (data.contains("\"error\"") && !data.contains("\"choices\"")) {
                        try {
                            val obj = JSONObject(data)
                            val errObj = obj.optJSONObject("error")
                            val msg = errObj?.optString("message") ?: obj.optString("message")
                            if (!msg.isNullOrBlank()) throw IOException("Qwen-MT 服务返回错误，请检查模型设置")
                        } catch (io: IOException) {
                            throw io
                        } catch (_: Throwable) {
                        }
                    }
                    val piece = QwenMtRequestBuilder.extractContentFromJsonPayload(data)
                    if (!piece.isNullOrEmpty()) {
                        sb.append(piece)
                        onPartial?.invoke(sb.toString())
                    }
                }
            }
            val out = when {
                sawDataLine -> sb.toString().trim()
                firstMeaningfulLine != null -> {
                    val fallback = QwenMtRequestBuilder.extractTranslationFromRawResponse(rawCapture.toString())
                    if (fallback.isNotBlank()) onPartial?.invoke(fallback)
                    fallback
                }
                else -> ""
            }
            if (out.isBlank()) {
                throw IOException("Qwen-MT 返回了空白译文，请检查网络或稍后重试")
            }
            out
        } finally {
            handle?.dispose()
            runCatching { conn.disconnect() }
        }
    }

    fun buildEndpoint(baseUrl: String): String {
        val b = baseUrl.trim().trimEnd('/')
        return when {
            b.endsWith("/chat/completions") -> b
            b.endsWith("/compatible-mode/v1") || b.endsWith("/v1") -> "$b/chat/completions"
            b.endsWith("/compatible-mode") -> "$b/v1/chat/completions"
            else -> "$b/chat/completions"
        }
    }

    internal fun parseHttpError(code: Int, errBody: String): String {
        var apiMsg = ""
        var apiCode = ""
        if (errBody.isNotBlank()) {
            runCatching {
                val obj = JSONObject(errBody)
                val err = obj.optJSONObject("error")
                apiMsg = err?.optString("message", "") ?: obj.optString("message", "")
                apiCode = err?.optString("code", "") ?: obj.optString("code", "")
            }
        }
        val combined = "$apiCode $apiMsg".lowercase()
        val hint = when {
            code == 401 || "invalid_api_key" in combined || "invalidapikey" in combined ->
                "API Key 无效或已过期，请检查是否完整复制了百炼控制台的 sk-... 密钥"
            "arrearage" in combined ->
                "阿里云百炼账户存在欠费，请到阿里云控制台充值后再试"
            code == 403 || "accessdenied" in combined || "access denied" in combined ->
                "访问被拒绝（未开通百炼服务、无模型权限或不在支持地域），请确认已开通阿里云百炼"
            code == 404 ->
                "接口地址或模型名不存在，请确认 Base URL 为 https://dashscope.aliyuncs.com/compatible-mode/v1"
            code == 429 || "throttling" in combined || "insufficient_quota" in combined ->
                "触发限流或免费额度已用完，请稍候重试或检查百炼额度"
            code == 400 || "invalidparameter" in combined || "invalid parameter" in combined ->
                "请求参数有误，请检查模型设置"
            else -> "请稍后重试"
        }
        return "Qwen-MT 请求失败 (HTTP $code)：$hint"
    }
}
