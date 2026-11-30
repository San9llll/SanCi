package san.ci.agent

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAI 兼容的 `/chat/completions` 客户端。
 *
 * 只做三件事：
 *  1. 把 messages + tools 发出去
 *  2. 按 SSE 逐块读回来，正文边读边交给界面（`onDelta`）
 *  3. 把 `tool_calls` 按 index 拼成完整的调用（流式返回会把 JSON 片段切开）
 *
 * 没用 okhttp：这个工程原本就没引它，HttpURLConnection 足够，
 * 而且少一个依赖就少一处 CI 上可能解析失败的地方。
 */
class LlmClient(private val prefs: AgentPrefs) {

    /** 模型要求调用一个工具 */
    data class ToolCall(val id: String, val name: String, val args: String)

    /** 一轮模型输出的结果 */
    data class Result(val text: String, val toolCalls: List<ToolCall>)

    /** 流式读的过程中被取消（用户点了停止），上层据此收尾 */
    class Cancelled : Exception("cancelled")

    private fun endpoint(): String {
        val base = prefs.baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    private fun body(messages: JSONArray, tools: JSONArray?): String {
        val root = JSONObject()
        root.put("model", prefs.model)
        root.put("messages", messages)
        root.put("stream", true)
        if (prefs.temperature > 0f) root.put("temperature", prefs.temperature.toDouble())
        if (tools != null && tools.length() > 0) {
            root.put("tools", tools)
            root.put("tool_choice", "auto")
        }
        return root.toString()
    }

    suspend fun stream(
        messages: JSONArray,
        tools: JSONArray?,
        onDelta: (String) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val conn = (URL(endpoint()).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Authorization", "Bearer " + prefs.apiKey)
        }

        try {
            conn.outputStream.use { it.write(body(messages, tools).toByteArray()) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = runCatching {
                    (conn.errorStream ?: conn.inputStream).bufferedReader().readText()
                }.getOrDefault("")
                throw IllegalStateException("HTTP $code " + err.take(600))
            }

            val text = StringBuilder()
            val calls = LinkedHashMap<Int, MutableToolCall>()

            conn.inputStream.bufferedReader().use { reader: BufferedReader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || !trimmed.startsWith("data:")) continue
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload == "[DONE]") break

                    val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: continue

                    // 流式是 delta，少数服务在最后一块给完整 message，两种都认
                    val delta = choice.optJSONObject("delta")
                    val message = choice.optJSONObject("message")
                    val piece = delta?.optString("content", "")?.takeIf { it.isNotEmpty() }
                        ?: message?.optString("content", "")?.takeIf { it.isNotEmpty() }
                    if (piece != null) {
                        text.append(piece)
                        onDelta(piece)
                    }

                    val rawCalls = delta?.optJSONArray("tool_calls") ?: message?.optJSONArray("tool_calls")
                    if (rawCalls != null) {
                        for (i in 0 until rawCalls.length()) {
                            val c = rawCalls.optJSONObject(i) ?: continue
                            val idx = c.optInt("index", i)
                            val acc = calls.getOrPut(idx) { MutableToolCall() }
                            c.optString("id", "").takeIf { it.isNotEmpty() }?.let { acc.id = it }
                            val fn = c.optJSONObject("function") ?: continue
                            fn.optString("name", "").takeIf { it.isNotEmpty() }?.let { acc.name = it }
                            fn.optString("arguments", "").takeIf { it.isNotEmpty() }?.let { acc.args.append(it) }
                        }
                    }
                }
            }

            val list = calls.values
                .filter { it.name.isNotBlank() }
                .mapIndexed { i, c ->
                    ToolCall(
                        id = c.id.ifBlank { "call_$i" },
                        name = c.name,
                        args = c.args.toString().ifBlank { "{}" },
                    )
                }
            Result(text.toString(), list)
        } catch (e: Exception) {
            Log.w("SanCiAgent", "llm stream failed: " + e.message)
            throw e
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private class MutableToolCall {
        var id: String = ""
        var name: String = ""
        val args = StringBuilder()
    }
}
