package san.ci.agent

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import san.ci.sys.Privilege
import java.io.File

/**
 * Agent 的工具箱。
 *
 * 设计原则：**宁可少，不可含糊**。每个工具的参数都要能被模型猜对，
 * 返回的文本要能直接读 —— 不要让它为了"看个目录"先猜三条命令。
 *
 * 目前 8 个：
 * ```
 * shell        跑命令（内置终端，root/Shizuku 自动升级）
 * list_dir     列目录
 * read_file    读文本
 * write_file   写/追加文件
 * list_apps    列应用（可按名字搜）
 * open_app     打开应用
 * web_search   Bing 搜索
 * read_image   读图片元数据（可选内联 base64）
 * ```
 *
 * 安全判定不在这里做 —— [AgentGuard] 在引擎层拦，工具本身只管执行。
 */
object AgentTools {

    data class ToolResult(
        val output: String,
        val ok: Boolean,
        val summary: String,
        /** 工具产出的图片（本地绝对路径）；界面直接把它画出来 */
        val imagePath: String? = null,
    )

    /* ---------------- 给模型看的文档 ---------------- */

    /**
     * 工具说明。拼进 system prompt，和 [specs] 必须保持一致 ——
     * 模型同时看到"声明"和"用法"，才不会把参数拼错。
     */
    fun promptDoc(): String = """
| 工具 | 参数 | 干什么 |
|---|---|---|
| shell | command | 在内置终端里执行一条命令。可用 bash / pkg / apt / git / python；需要 root 的操作会自动走 su |
| list_dir | path | 列目录，返回「类型 大小 名字」 |
| read_file | path, max_bytes? | 读文本文件（默认 32KB，超了截断） |
| write_file | path, content, append? | 写文件；append=true 时追加。父目录自动创建 |
| list_apps | query?, include_system?, limit? | 列已安装应用；query 按名称或包名模糊搜 |
| open_app | package | 按包名打开应用 |
| web_search | query, count? | Bing 搜索，返回标题/链接/摘要 |
| read_image | path, inline? | 读图片信息（尺寸/格式/大小）；inline=true 才回 base64（别随便开） |
| image_gen | prompt, size? | 按文字生成图片，生成完**直接显示在对话里** |

调用要点：
- 路径一律用**绝对路径**。
- 想知道"装了什么"，先 `list_apps`，别用 `pm list packages` 再自己数。
- 查资料先 `web_search`，需要正文再 `shell` 里 `curl`，或者把链接给用户。
- 用户要图（配图、画一张、海报、头像、示意图）时：先用一句话说清你要画什么，
  再调 `image_gen`，prompt 写成**画面描述**而不是分镜脚本；一次一张，不要连发。
- 一次只调一个工具，看到结果再决定下一步；不要一口气发五个调用。
""".trim()

    /* ---------------- 工具声明 ---------------- */

    fun specs(): JSONArray {
        val arr = JSONArray()
        arr.put(
            fn(
                "shell",
                "在内置终端（$PREFIX 环境）里执行一条 shell 命令，返回标准输出（错误也合并进来）。需要更高权限时自动使用 root 或 Shizuku。不要用它去启动 Termux。",
                JSONObject().put("command", JSONObject().put("type", "string").put("description", "整条命令，不要带 su -c 前缀，也不要带解释")),
                listOf("command"),
            ),
        )
        arr.put(
            fn(
                "list_dir",
                "列出一个目录下的文件和子目录，返回「d/f + 大小 + 名字」。",
                JSONObject().put("path", JSONObject().put("type", "string").put("description", "绝对路径，例如 /sdcard/Download")),
                listOf("path"),
            ),
        )
        arr.put(
            fn(
                "read_file",
                "读取文本文件的内容。二进制/图片请用 read_image。",
                JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径"))
                    .put("max_bytes", JSONObject().put("type", "integer").put("description", "最多读多少字节，默认 32768")),
                listOf("path"),
            ),
        )
        arr.put(
            fn(
                "write_file",
                "把内容写入文件，会覆盖原文件；append=true 时追加到末尾。父目录不存在会自动创建。",
                JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径"))
                    .put("content", JSONObject().put("type", "string").put("description", "要写入的完整内容"))
                    .put("append", JSONObject().put("type", "boolean").put("description", "true = 追加，默认覆盖")),
                listOf("path", "content"),
            ),
        )
        arr.put(
            fn(
                "list_apps",
                "列出设备上已安装的应用（默认不含系统应用），可按名称或包名搜索。",
                JSONObject()
                    .put("query", JSONObject().put("type", "string").put("description", "关键词，可空"))
                    .put("include_system", JSONObject().put("type", "boolean").put("description", "是否包含系统应用，默认 false"))
                    .put("limit", JSONObject().put("type", "integer").put("description", "最多返回多少条，默认 40")),
                emptyList(),
            ),
        )
        arr.put(
            fn(
                "open_app",
                "按包名打开一个应用。包名不知道就先 list_apps 搜。",
                JSONObject().put("package", JSONObject().put("type", "string").put("description", "包名，如 com.android.settings")),
                listOf("package"),
            ),
        )
        arr.put(
            fn(
                "web_search",
                "用 Bing 搜索网页，返回标题、链接和摘要。需要最新信息或你自己不知道的事就查。",
                JSONObject()
                    .put("query", JSONObject().put("type", "string").put("description", "搜索词"))
                    .put("count", JSONObject().put("type", "integer").put("description", "返回几条，1~10，默认 5")),
                listOf("query"),
            ),
        )
        arr.put(
            fn(
                "read_image",
                "读取图片文件的信息：尺寸、格式、字节数、修改时间。inline=true 时额外返回 base64（只在图片很小时用）。",
                JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径"))
                    .put("inline", JSONObject().put("type", "boolean").put("description", "是否内联 base64，默认 false")),
                listOf("path"),
            ),
        )
        arr.put(
            fn(
                "image_gen",
                "根据文字描述生成一张图片。生成结果会直接显示在对话里，不需要再告诉用户文件在哪。",
                JSONObject()
                    .put("prompt", JSONObject().put("type", "string").put("description", "画面描述：主体、风格、光线、构图；不要写成分镜脚本"))
                    .put("size", JSONObject().put("type", "string").put("description", "可选，如 1024x1024 / 1024x1536 / 1536x1024；不填用设置里的默认")),
                listOf("prompt"),
            ),
        )
        return arr
    }

    private fun fn(name: String, description: String, props: JSONObject, required: List<String>): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", props)
                            .put("required", JSONArray(required)),
                    ),
            )

    /* ---------------- 摘要（界面上工具卡片的标题） ---------------- */

    fun summary(name: String, argsJson: String): String {
        val a = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "shell" -> a.optString("command").lineSequence().firstOrNull().orEmpty().take(120)
            "list_dir", "read_file", "write_file", "read_image" -> a.optString("path").take(120)
            "list_apps" -> a.optString("query").ifBlank { "全部应用" }
            "open_app" -> a.optString("package")
            "web_search" -> a.optString("query")
            "image_gen" -> a.optString("prompt").take(120)
            else -> name
        }
    }

    /* ---------------- 执行 ---------------- */

    suspend fun run(ctx: Context, prefs: AgentPrefs, name: String, argsJson: String): ToolResult {
        val args = runCatching { JSONObject(argsJson) }.getOrElse {
            return ToolResult("参数不是合法 JSON：${it.message}", false, name)
        }
        return runCatching {
            when (name) {
                "shell" -> shell(ctx, prefs, args)
                "list_dir" -> listDir(ctx, prefs, args)
                "read_file" -> readFile(ctx, prefs, args)
                "write_file" -> writeFile(ctx, prefs, args)
                "list_apps" -> listApps(ctx, prefs, args)
                "open_app" -> openApp(ctx, args)
                "web_search" -> webSearch(ctx, prefs, args)
                "read_image" -> readImage(ctx, prefs, args)
                "image_gen" -> imageGen(ctx, prefs, args)
                else -> ToolResult("没有这个工具：$name", false, name)
            }
        }.getOrElse { e ->
            ToolResult("工具执行出错：" + (e.message ?: e.javaClass.simpleName), false, name)
        }
    }

    private suspend fun shell(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val cmd = args.optString("command").trim()
        if (cmd.isEmpty()) return ToolResult("command 不能为空", false, "shell")
        val out = AgentShell.run(ctx, cmd, prefs.shellTimeoutMs.toLong())
        val body = truncate(out.output, prefs.toolOutputLimit)
        val head = "[" + out.via + (out.exitCode?.let { " · 退出码 $it" } ?: "") + "]"
        return ToolResult("$head\n$body", out.exitCode == null || out.exitCode == 0, cmd)
    }

    private suspend fun listDir(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val path = args.optString("path").trim()
        if (path.isEmpty()) return ToolResult("path 不能为空", false, "list_dir")
        val entries = withContext(Dispatchers.IO) { Privilege.listDir(ctx, path) }
        if (entries.isEmpty()) return ToolResult("（空目录，或者没有权限读）", true, path)
        val text = entries.joinToString("\n") { e ->
            if (e.isDir) "d            ${e.name}/" else "f ${e.size.toString().padStart(10)} ${e.name}"
        }
        return ToolResult(truncate(text, prefs.toolOutputLimit), true, path)
    }

    private suspend fun readFile(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val path = args.optString("path").trim()
        if (path.isEmpty()) return ToolResult("path 不能为空", false, "read_file")
        val max = args.optInt("max_bytes", 32 * 1024).coerceIn(1, 256 * 1024)
        val text = Privilege.readText(ctx, path, max)
            ?: return ToolResult("读不到：$path（文件不存在或没有权限）", false, path)
        return ToolResult(truncate(text, prefs.toolOutputLimit), true, path)
    }

    private suspend fun writeFile(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val path = args.optString("path").trim()
        val content = args.optString("content")
        val append = args.optBoolean("append", false)
        if (path.isEmpty()) return ToolResult("path 不能为空", false, "write_file")

        val direct = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path)
                f.parentFile?.mkdirs()
                if (append) f.appendText(content) else f.writeText(content)
                f.length()
            }.getOrNull()
        }
        if (direct != null) {
            return ToolResult((if (append) "已追加 " else "已写入 ") + "$direct 字节：$path", true, path)
        }

        // 普通权限写不进去（系统目录 / 别的应用的数据）就走 root/Shizuku：base64 过管道，避免引号转义
        val b64 = Base64.encodeToString(content.toByteArray(), Base64.NO_WRAP)
        val parent = path.substringBeforeLast('/', "")
        val op = if (append) ">>" else ">"
        val cmd = buildString {
            if (parent.isNotEmpty()) append("mkdir -p '").append(parent).append("' && ")
            append("echo '").append(b64).append("' | base64 -d ").append(op).append(" '").append(path).append("'")
        }
        val out = AgentShell.run(ctx, cmd, prefs.shellTimeoutMs.toLong())
        return if (out.exitCode == 0) {
            ToolResult((if (append) "已通过 " else "已通过 ") + out.via + " 写入：$path", true, path)
        } else {
            ToolResult("写入失败：\n" + truncate(out.output, prefs.toolOutputLimit), false, path)
        }
    }

    private fun listApps(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val query = args.optString("query")
        val withSystem = args.optBoolean("include_system", false)
        val limit = args.optInt("limit", 40)
        val list = AgentApps.list(ctx, query, withSystem, limit)
        if (list.isEmpty()) return ToolResult("没找到匹配的应用", true, query.ifBlank { "全部" })
        val text = list.joinToString("\n") { a ->
            buildString {
                append(a.label).append(" — ").append(a.pkg)
                append(" (")
                if (a.system) append("系统, ")
                append("v").append(a.version ?: "?")
                append(")")
            }
        }
        return ToolResult(truncate(text, prefs.toolOutputLimit), true, query.ifBlank { "全部应用" })
    }

    private fun openApp(ctx: Context, args: JSONObject): ToolResult {
        val pkg = args.optString("package").trim()
        if (pkg.isEmpty()) return ToolResult("package 不能为空", false, "open_app")
        if (!AgentApps.exists(ctx, pkg)) return ToolResult("没有装这个包：$pkg", false, pkg)
        val err = AgentApps.launch(ctx, pkg)
        return if (err == null) ToolResult("已打开 $pkg", true, pkg) else ToolResult(err, false, pkg)
    }

    private suspend fun webSearch(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return ToolResult("query 不能为空", false, "web_search")
        val hits = AgentWeb.bing(query, args.optInt("count", 5))
        if (hits.isEmpty()) return ToolResult("没搜到结果（或者页面结构变了）", true, query)
        val text = hits.mapIndexed { i, h ->
            "${i + 1}. ${h.title}\n   ${h.url}\n   ${h.snippet}"
        }.joinToString("\n\n")
        return ToolResult(truncate(text, prefs.toolOutputLimit), true, query)
    }

    private suspend fun readImage(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val path = args.optString("path").trim()
        if (path.isEmpty()) return ToolResult("path 不能为空", false, "read_image")
        val f = File(path)
        if (!f.exists()) return ToolResult("文件不存在：$path", false, path)

        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        val head = buildString {
            appendLine("路径：$path")
            appendLine("大小：" + f.length() + " 字节")
            appendLine("尺寸：" + opts.outWidth + " × " + opts.outHeight)
            appendLine("格式：" + (opts.outMimeType ?: "未知"))
        }
        val inline = args.optBoolean("inline", false)
        if (!inline) return ToolResult(head + "（需要 base64 就带 inline=true，但只有小图才值得）", true, path)
        if (f.length() > 200 * 1024) return ToolResult(head + "图片太大（>200KB），不内联。", true, path)

        val b64 = withContext(Dispatchers.IO) {
            Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        }
        return ToolResult(head + "\nbase64（" + b64.length + " 字符）：\n" + truncate(b64, prefs.toolOutputLimit), true, path)
    }

    private suspend fun imageGen(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val prompt = args.optString("prompt").trim()
        if (prompt.isEmpty()) return ToolResult("prompt 不能为空", false, "image_gen")
        val r = AgentImage.generate(ctx, prefs, prompt, args.optString("size").takeIf { it.isNotBlank() })
        val text = buildString {
            append(r.note)
            if (r.remoteUrl != null) append("\n远端链接：").append(r.remoteUrl)
            if (r.file != null) append("\n图片已显示在对话里，不需要再让用户去找文件。")
        }
        return ToolResult(
            output = text,
            ok = r.ok,
            summary = prompt.take(120),
            imagePath = r.file?.absolutePath,
        )
    }

    private fun truncate(text: String, limit: Int): String =
        if (text.length <= limit) text else text.take(limit) + "\n[已截断，原文 ${text.length} 字符]"
}

/** 内置终端的 $PREFIX 占位，只在 [AgentTools.specs] 的文案里用 */
private const val PREFIX = "\$PREFIX"
