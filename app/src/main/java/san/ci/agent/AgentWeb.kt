package san.ci.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 联网搜索。
 *
 * 走 Bing 的网页结果页，不用任何 API key —— 用户不需要再注册一家服务。
 * 只抓结果列表（标题 / 链接 / 摘要），不抓正文：正文由模型按需用 `shell` + `curl`
 * 或者直接把链接给用户。
 */
object AgentWeb {

    data class Hit(val title: String, val url: String, val snippet: String)

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"

    suspend fun bing(query: String, count: Int): List<Hit> = withContext(Dispatchers.IO) {
        val n = count.coerceIn(1, 10)
        val q = URLEncoder.encode(query, "UTF-8")
        val url = URL("https://www.bing.com/search?q=$q&count=$n&setlang=zh-Hans")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Bing 返回 HTTP $code")
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            parse(html).take(n)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun parse(html: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        val blocks = Regex("""<li class="b_algo"[\s\S]*?</li>""").findAll(html)
        for (b in blocks) {
            val s = b.value
            val link = Regex("""<h2[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""").find(s) ?: continue
            val href = link.groupValues[1]
            val title = clean(link.groupValues[2])
            val snippet = Regex("""<p[^>]*>([\s\S]*?)</p>""").find(s)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
            if (title.isNotBlank() && href.startsWith("http")) hits += Hit(title, href, snippet)
        }
        return hits
    }

    private fun clean(s: String): String = s
        .replace(Regex("""<[^>]+>"""), "")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("""\s+"""), " ")
        .trim()
}
