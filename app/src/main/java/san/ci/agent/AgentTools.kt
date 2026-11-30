package san.ci.agent

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import san.ci.sys.Privilege
import java.io.File

/**
 * Agent 能动的四样东西：跑命令、读文件、写文件、列目录。
 *
 * 刻意保持很小 —— 工具每多一个，模型就越容易在无关的地方绕圈，
 * 而手机上的活（看设备、翻日志、改配置、装包）用这四个基本都能表达。
 *
 * 每个工具都做了两件事：
 *  1. 参数用 JSON Schema 描述清楚，模型才知道该填什么
 *  2. 输出统一截断，避免一次 `dmesg` 把上下文撑爆
 */
object AgentTools {

    data class ToolResult(val output: String, val ok: Boolean, val summary: String)

    fun specs(): JSONArray {
        val arr = JSONArray()
        arr.put(
            fn(
                name = "shell",
                description = "在手机上执行一条 shell 命令，返回标准输出（错误输出也合并进来）。按当前最高权限执行：root 走 su，Shizuku 走 adb，否则只能是应用沙箱内的普通用户。",
                props = JSONObject()
                    .put("command", JSONObject().put("type", "string").put("description", "要执行的整条命令，不要带 su -c 前缀")),
                required = listOf("command"),
            ),
        )
        arr.put(
            fn(
                name = "list_dir",
                description = "列出一个目录下的文件和子目录，返回「类型 大小 名字」。",
                props = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径，例如 /sdcard/Download")),
                required = listOf("path"),
            ),
        )
        arr.put(
            fn(
                name = "read_file",
                description = "读取一个文本文件的内容（超过上限会截断）。二进制文件不要用它。",
                props = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径"))
                    .put("max_bytes", JSONObject().put("type", "integer").put("description", "最多读多少字节，默认 32768")),
                required = listOf("path"),
            ),
        )
        arr.put(
            fn(
                name = "write_file",
                description = "把内容写入文件，父目录不存在会自动创建。会覆盖原文件，改系统文件前先确认。",
                props = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "绝对路径"))
                    .put("content", JSONObject().put("type", "string").put("description", "完整的新内容")),
                required = listOf("path", "content"),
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

    /** 给人看的一行摘要，界面上工具卡片的标题用它 */
    fun summary(name: String, argsJson: String): String {
        val a = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "shell" -> a.optString("command").lineSequence().firstOrNull().orEmpty().take(120)
            "read_file", "list_dir", "write_file" -> a.optString("path").take(120)
            else -> name
        }
    }

    suspend fun run(ctx: Context, prefs: AgentPrefs, name: String, argsJson: String): ToolResult {
        val args = runCatching { JSONObject(argsJson) }.getOrElse {
            return ToolResult("参数不是合法 JSON：${it.message}", false, name)
        }
        return when (name) {
            "shell" -> shell(ctx, prefs, args)
            "list_dir" -> listDir(ctx, prefs, args)
            "read_file" -> readFile(ctx, prefs, args)
            "write_file" -> writeFile(ctx, prefs, args)
            else -> ToolResult("没有这个工具：$name", false, name)
        }
    }

    private suspend fun shell(ctx: Context, prefs: AgentPrefs, args: JSONObject): ToolResult {
        val cmd = args.optString("command").trim()
        if (cmd.isEmpty()) return ToolResult("command 不能为空", false, "shell")
        val out = AgentShell.run(ctx, cmd, prefs.shellTimeoutMs.toLong())
        val body = truncate(out.output, prefs.toolOutputLimit)
        val head = "[权限 ${out.level}" + (out.exitCode?.let { " · 退出码 $it" } ?: "") + "]"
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
        if (path.isEmpty()) return ToolResult("path 不能为空", false, "write_file")

        val direct = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path)
                f.parentFile?.mkdirs()
                f.writeText(content)
                f.length()
            }.getOrNull()
        }
        if (direct != null) return ToolResult("已写入 $direct 字节：$path", true, path)

        // 普通权限写不进去（比如系统目录）就走 root/Shizuku：base64 过管道，避免引号转义地狱
        val b64 = Base64.encodeToString(content.toByteArray(), Base64.NO_WRAP)
        val parent = path.substringBeforeLast('/', "")
        val cmd = buildString {
            if (parent.isNotEmpty()) append("mkdir -p '").append(parent).append("' && ")
            append("echo '").append(b64).append("' | base64 -d > '").append(path).append("'")
        }
        val out = AgentShell.run(ctx, cmd, prefs.shellTimeoutMs.toLong())
        if (out.exitCode == 0) {
            return ToolResult("已通过 ${out.level} 写入：$path", true, path)
        }
        return ToolResult("写入失败：\n" + truncate(out.output, prefs.toolOutputLimit), false, path)
    }

    private fun truncate(text: String, limit: Int): String =
        if (text.length <= limit) text else text.take(limit) + "\n[已截断，原文 ${text.length} 字符]"
}
