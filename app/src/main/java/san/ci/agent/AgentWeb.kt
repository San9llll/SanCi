package san.ci.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 联网搜索。
 *
 * 走 Bing，不需要任何 key。**先用 `format=rss`**（结构化的 XML，比扒 HTML 稳得多），
 * 拿不到结果再退回解析 HTML 那条老路 —— 两条都空才告诉模型"没搜到"，
 * 这样换了版式也还有兜底。
 */
object AgentWeb {

    data class Hit(val title: String, val url: String, val snippet: String)

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"

    suspend fun bing(query: String, count: Int): List<Hit> = withContext(Dispatchers.IO) {
        val n = count.coerceIn(1, 10)
        val q = URLEncoder.encode(query, "UTF-8")

        val rss = runCatching {
            fetch("https://www.bing.com/search?q=$q&format=rss&count=$n")
        }.getOrNull()
        if (rss != null) {
            val hits = parseRss(rss)
            if (hits.isNotEmpty()) return@withContext hits.take(n)
        }

        val html = fetch("https://www.bing.com/search?q=$q&count=$n&setlang=zh-Hans")
        parseHtml(html).take(n)
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Bing 返回 HTTP $code")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /* ---------------- RSS（首选） ---------------- */

    private fun parseRss(xml: String): List<Hit> =
        Regex("""<item>([\s\S]*?)</item>""").findAll(xml).mapNotNull { m ->
            val block = m.groupValues[1]
            val title = tag(block, "title")
            val link = tag(block, "link")
            val desc = tag(block, "description")
            if (title.isBlank() || !link.startsWith("http")) null else Hit(title, link, desc)
        }.toList()

    private fun tag(block: String, name: String): String {
        val raw = Regex("""<$name[^>]*>([\s\S]*?)</$name>""").find(block)?.groupValues?.get(1) ?: return ""
        val noCdata = Regex("""<!\[CDATA\[([\s\S]*?)]]>""").replace(raw) { it.groupValues[1] }
        return clean(noCdata)
    }

    /* ---------------- HTML（兜底） ---------------- */

    private fun parseHtml(html: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        Regex("""<li class="b_algo"[\s\S]*?</li>""").findAll(html).forEach { b ->
            val s = b.value
            val link = Regex("""<h2[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""").find(s) ?: return@forEach
            val href = link.groupValues[1]
            val title = clean(link.groupValues[2])
            val snippet = Regex("""<p[^>]*>([\s\S]*?)</p>""").find(s)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
            if (title.isNotBlank() && href.startsWith("http")) hits += Hit(title, href, snippet)
        }
        if (hits.isNotEmpty()) return hits

        // 版式又变了的最后兜底：只要能捞到 <h2><a href> 就当结果
        Regex("""<h2[^>]*>\s*<a[^>]*href="(https?://[^"]+)"[^>]*>([\s\S]*?)</a>""").findAll(html).forEach { m ->
            val title = clean(m.groupValues[2])
            if (title.isNotBlank()) hits += Hit(title, m.groupValues[1], "")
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
