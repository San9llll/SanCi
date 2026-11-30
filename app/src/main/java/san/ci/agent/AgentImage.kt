package san.ci.agent

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 生图。
 *
 * 走 OpenAI 兼容的 `POST {base}/images/generations`，和聊天用的是同一套 key/端点
 * （也可以单独配一个只做图像的网关）。两种返回都吃：
 *
 * ```
 * {"data":[{"b64_json":"iVBORw0..."}]}   ← gpt-image-1 / 多数兼容网关
 * {"data":[{"url":"https://..."}]}       ← dall-e-3 / 部分网关
 * ```
 *
 * 拿到 b64 就直接落盘；拿到 url 会**先尝试下载**再落盘 —— 这样图片在对话里
 * 是本地文件，不依赖那个链接什么时候过期。
 */
object AgentImage {

    data class Outcome(
        val file: File?,
        val note: String,
        val ok: Boolean,
        /** 兜底用：下载失败时把原始链接给出去 */
        val remoteUrl: String? = null,
    )

    private fun endpoint(base: String): String {
        val b = base.trim().trimEnd('/')
        return if (b.endsWith("/images/generations")) b else "$b/images/generations"
    }

    suspend fun generate(
        ctx: Context,
        prefs: AgentPrefs,
        prompt: String,
        sizeOverride: String? = null,
    ): Outcome = withContext(Dispatchers.IO) {
        if (!prefs.ready) {
            return@withContext Outcome(null, "还没配置模型：去 Agent 设置里填端点和 API Key", false)
        }
        if (prompt.isBlank()) {
            return@withContext Outcome(null, "prompt 不能为空", false)
        }

        val model = prefs.imageModel.trim()
        if (model.isEmpty()) {
            return@withContext Outcome(null, "还没配置图像模型：去 Agent 设置里填一个（例如 gpt-image-1 / dall-e-3 / flux.1-schnell）", false)
        }

        val base = prefs.imageBaseUrl.trim().ifBlank { prefs.baseUrl }
        val size = (sizeOverride?.takeIf { it.isNotBlank() } ?: prefs.imageSize).trim()
        val body = JSONObject().apply {
            put("model", model)
            put("prompt", prompt)
            put("n", 1)
            if (size.isNotBlank() && size != "auto") put("size", size)
        }

        val conn = (URL(endpoint(base)).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer " + prefs.imageApiKey.ifBlank { prefs.apiKey })
        }

        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream.bufferedReader().readText()
            } else {
                runCatching { (conn.errorStream ?: conn.inputStream).bufferedReader().readText() }
                    .getOrDefault("")
            }
            if (code !in 200..299) {
                return@withContext Outcome(null, "生图接口返回 HTTP $code：" + text.take(400), false)
            }

            val data = runCatching { JSONObject(text).optJSONArray("data")?.optJSONObject(0) }.getOrNull()
                ?: return@withContext Outcome(null, "返回里没有 data：" + text.take(300), false)

            val b64 = data.optString("b64_json", "")
            val url = data.optString("url", "")

            val dir = File(AgentDocs.dir(ctx), "images").apply { mkdirs() }
            val target = File(dir, "gen_" + System.currentTimeMillis() + ".png")

            if (b64.isNotBlank()) {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                target.writeBytes(bytes)
                return@withContext Outcome(target, "已生成：" + target.absolutePath, true)
            }

            if (url.isNotBlank()) {
                val saved = runCatching { download(url, target) }.getOrNull()
                return@withContext if (saved != null && saved.length() > 0) {
                    Outcome(target, "已生成（下载自远端）：" + target.absolutePath, true, url)
                } else {
                    Outcome(null, "返回的是链接，但下载失败。链接：$url", false, url)
                }
            }

            Outcome(null, "返回里既没有 b64_json 也没有 url：" + text.take(300), false)
        } catch (e: Exception) {
            Outcome(null, "生图失败：" + (e.message ?: e.javaClass.simpleName), false)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun download(url: String, target: File): File? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            setRequestProperty("User-Agent", "SanCi")
        }
        return try {
            if (conn.responseCode !in 200..299) null
            else {
                conn.inputStream.use { input -> target.outputStream().use { input.copyTo(it) } }
                target
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
