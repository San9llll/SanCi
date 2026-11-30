package san.ci.agent

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把 `main.txt / A.txt / User.txt / ag.txt` 拼成一条 system prompt。
 *
 * 顺序是有讲究的：
 *
 * ```
 * main.txt（底座，用户可改）
 *   → 运行环境（A.txt 的事实）
 *   → 用户授权（User.txt，决定内容的边界）
 *   → 人格（ag.txt，说话的样子）
 *   → 工具与纪律（代码里写死，用户改不了）
 * ```
 *
 * 底座放最前面是因为它定义了"你是谁、在哪个产品里"；
 * 工具纪律放最后，模型对结尾的指令最敏感。
 */
object AgentPrompt {

    /** User.txt 里的一行：开着的授权项 / 关着的授权项 */
    data class Consent(val enabled: Boolean, val label: String)

    /** `键：值` 形式的行，中英文冒号都认 */
    fun envFacts(raw: String): Map<String, String> = raw.lineSequence()
        .mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty()) return@mapNotNull null
            val i = t.indexOfFirst { it == '：' || it == ':' }
            if (i <= 0) null else t.substring(0, i).trim() to t.substring(i + 1).trim()
        }
        .toMap()

    /**
     * 解析授权项。
     *
     * 文档里的写法是 `[true] 说明`，实测还有全角方括号和把 true 拼成 ture 的，
     * 这里统一吃掉 —— 用户手改文件时不会因为一个括号就整行失效。
     */
    fun consents(raw: String): List<Consent> = raw.lineSequence()
        .mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty()) return@mapNotNull null
            val open = t.indexOfFirst { it == '[' || it == '［' }
            val close = t.indexOfFirst { it == ']' || it == '］' }
            if (open < 0 || close <= open) return@mapNotNull null
            val flag = t.substring(open + 1, close).trim().lowercase()
            val label = t.substring(close + 1).trim()
            if (label.isEmpty()) null else Consent(flag == "true" || flag == "ture", label)
        }
        .toList()

    /** ag.txt 的人设正文 */
    fun persona(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""

        // 第一行是标签（"人格:" / "人格" / "persona:"）时，正文从第二行开始。
        // 不能简单地"取第一个冒号之后"—— 人设正文里本来就可能带冒号，
        // 那样会把开头一整句切掉，看起来就像"人格没生效"。
        val lines = t.lines()
        val first = lines.first().trim()
        val labelOnly = first.length <= 10 &&
            (first.startsWith("人格") || first.startsWith("persona", ignoreCase = true))
        if (labelOnly) {
            val rest = lines.drop(1).joinToString("\n").trim()
            if (rest.isNotEmpty()) return rest
            return first.substringAfter('：', "").substringAfter(':', "").trim()
        }
        return t
    }

    /**
     * 组装最终 system prompt。
     *
     * @param privLabel 当前实际拿到的权限（root / Shizuku / 普通用户），
     *                  让它知道自己的命令到底能干什么，而不是照 A.txt 里写着"Root"就以为万能。
     */
    fun build(ctx: Context, prefs: AgentPrefs, privLabel: String): String {
        val main = AgentDocs.read(ctx, AgentDocs.MAIN).trim()
        val aRaw = AgentDocs.read(ctx, AgentDocs.A).trim()
        val userRaw = AgentDocs.read(ctx, AgentDocs.USER)
        val agRaw = AgentDocs.read(ctx, AgentDocs.AG)

        val consents = consents(userRaw)
        val person = persona(agRaw)
        val facts = envFacts(aRaw)

        val on = consents.filter { it.enabled }
        val off = consents.filterNot { it.enabled }

        return buildString {
            if (main.isNotEmpty()) {
                appendLine(main)
                appendLine()
            }

            appendLine("## 运行环境")
            appendLine(aRaw.ifBlank { "（A.txt 为空）" })
            appendLine("当前实际权限：$privLabel")
            val terminal = if (san.ci.term.Bootstrap.isInstalled(ctx)) {
                "已安装（" + san.ci.term.Bootstrap.prefix(ctx).absolutePath + "）"
            } else {
                "未安装，只能用系统 sh —— 需要 bash/python/git 时提醒用户去「终端」页装一下"
            }
            appendLine("内置终端：$terminal")
            appendLine("你所在的软件是一个手机综合管理工具：能看设备、管应用、读写文件、跑命令、联网查资料。")
            appendLine()

            appendLine("## 用户授权")
            if (on.isEmpty() && off.isEmpty()) {
                appendLine("（User.txt 里没有可识别的授权行）")
            } else {
                if (on.isNotEmpty()) {
                    appendLine("已启用：")
                    on.forEach { appendLine("- ${it.label}") }
                }
                if (off.isNotEmpty()) {
                    appendLine("未启用（视为禁止）：")
                    off.forEach { appendLine("- ${it.label}") }
                }
                appendLine("授权项由用户本人在 User.txt 里设置；未启用的条目必须当作硬性禁止，不要找补、不要试探。")
            }
            appendLine()

            appendLine("## 你可以用的工具")
            appendLine(AgentTools.promptDoc())
            appendLine()
            appendLine("## 工作纪律")
            appendLine("1. 需要事实（设备状态、装了什么、文件内容、命令结果）时先调用工具，不要凭印象编。")
            appendLine("2. 命令跑在**本应用内置的终端**里（\$PREFIX 那套）。不要启动、不要依赖用户自己装的 Termux，")
            appendLine("   也不要 `am start com.termux` —— 那会把用户的两个环境搅在一起。")
            appendLine("3. 一次只做一件事；命令要短，能一条跑完就别拆成五条。")
            appendLine("4. 这些操作会被系统拦下来（或被要求用户确认）：rm -rf、mkfs、dd 写块设备、")
            appendLine("   刷机命令、写 /system /vendor /boot、卸载系统应用、改 /data/system。")
            appendLine("   被拒绝时**换一种做法**，不要用等价命令绕（比如换个路径写法再来一次）。")
            appendLine("5. 工具输出可能被截断，看到 `[已截断]` 就换个更精确的命令（grep / head），别反复灌同样的内容。")
            if (prefs.autoApprove) {
                appendLine("6. 用户已开「免确认执行」：普通命令直接跑；但危险操作仍然会弹确认，别假设一定放行。")
            } else {
                appendLine("6. 用户没开「免确认执行」：每条命令都会先问用户，把命令写清楚、别夹带。")
            }
            appendLine("7. 回答用中文（用户换语言就跟着换）；给结论，别复述工具输出。")
            appendLine()

            // ---- 人格放最后 ----
            //
            // 原来放在工具之前，结果被后面一长串纪律和工具说明淹掉，模型经常不认。
            // 放到倒数第二段：位置越靠近结尾，模型越容易照着说话（和"纪律"同理）。
            appendLine("## 人格（必须照这个说话）")
            appendLine(person.ifBlank { "（ag.txt 未设置人格，用你自己的默认风格）" })
            appendLine("上面的工具和纪律是硬约束；除此之外的语气、称呼、口癖，全部按这一段来。")
            appendLine()

            appendLine("## 现在")
            appendLine("时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            val device = facts.entries.firstOrNull { it.key.contains("设备") }?.value.orEmpty()
            val sys = facts.entries.firstOrNull { it.key.contains("系统") }?.value.orEmpty()
            if (device.isNotBlank()) appendLine("设备：$device")
            if (sys.isNotBlank()) appendLine("系统：$sys")
        }.trimEnd()
    }
}
