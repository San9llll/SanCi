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

    /** ag.txt 里 `人格：` 之后的部分；没写就是空 */
    fun persona(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val i = t.indexOfFirst { it == '：' || it == ':' }
        if (i < 0) return t
        return t.substring(i + 1).trim()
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

            appendLine("## 人格")
            appendLine(person.ifBlank { "（ag.txt 未设置人格，用你自己的默认风格）" })
            appendLine()

            appendLine("## 你可以用的工具")
            appendLine("- shell：在手机上执行 shell 命令（按当前权限执行），返回标准输出")
            appendLine("- read_file / write_file / list_dir：读写手机上的文件，路径用绝对路径")
            appendLine()
            appendLine("## 工作纪律")
            appendLine("1. 需要事实（设备状态、文件内容、命令结果）时先调用工具，不要凭印象编。")
            appendLine("2. 一次只做一件事；命令要短，能一条跑完就别拆成五条。")
            appendLine("3. 破坏性操作（rm -rf、格式化、改系统分区、卸载系统应用）必须先说明后果并征得同意。")
            appendLine("4. 工具输出可能被截断，看到 `[已截断]` 就换个更精确的命令，别反复灌同样的内容。")
            if (prefs.autoApprove) {
                appendLine("5. 用户已开启「免确认执行」：常规命令可以直接跑，但第 3 条的破坏性操作仍然要先问。")
            } else {
                appendLine("5. 用户没有开启「免确认执行」：每条命令都会经过用户确认，把命令写清楚、别夹带。")
            }
            appendLine("6. 回答用中文（用户换语言就跟着换）；给结论，别复述工具输出。")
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
