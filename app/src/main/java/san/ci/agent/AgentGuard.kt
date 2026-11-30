package san.ci.agent

/**
 * 执行前的安全闸。
 *
 * 判断只看两样东西：**要跑的命令**、**要写的路径**。
 * 三档结论：
 *
 * ```
 * Allow    直接跑
 * Confirm  必须用户点一次「允许」（即使开了免确认也要问）
 * Deny     永远不跑，直接把理由回给模型
 * ```
 *
 * 为什么 Deny 里放了这些：它们都是**一次性把设备变砖 / 把数据抹掉**的操作，
 * 而且基本没有"手滑本该发生"的场景。宁可让 Agent 换个办法，也不给一次机会。
 *
 * 这里只做"明显危险"的拦截，不做沙箱 —— 真正的边界还是权限：
 * 普通用户模式下它连系统目录都碰不到。
 */
object AgentGuard {

    enum class Verdict { Allow, Confirm, Deny }

    data class Decision(val verdict: Verdict, val reason: String) {
        companion object {
            val ok = Decision(Verdict.Allow, "")
        }
    }

    /* ---------------- 命令 ---------------- */

    /** 命中即拒绝：会抹盘 / 刷机 / 写块设备 / 毁分区表 */
    private val DENY = listOf(
        Regex("""\bmkfs(\.[a-z0-9]+)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b[^\n]*\bof=/dev/(block|disk|sd|mmcblk|mapper)""", RegexOption.IGNORE_CASE),
        Regex(""">\s*/dev/(block|disk|sd|mmcblk)""", RegexOption.IGNORE_CASE),
        Regex("""\bfastboot\s+(flash|erase|format|oem)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bformat\s+(/dev/|/system|/data|/sdcard)""", RegexOption.IGNORE_CASE),
        Regex("""\bwipe\s+(/data|/system|userdata|/cache)""", RegexOption.IGNORE_CASE),
        Regex("""\brm\s+(-[a-zA-Z]+\s+)*-[a-zA-Z]*[rR][a-zA-Z]*\s+(-[a-zA-Z]+\s+)*/(\s|$)"""),
        Regex("""\brm\s+(-[a-zA-Z]+\s+)*-[a-zA-Z]*[rR][a-zA-Z]*\s+/(system|data|vendor|boot|sdcard)(\s|/|$)"""),
        Regex("""\bmount\s+-o\s+[^|;&]*remount[^|;&]*\s+/\s*$""", RegexOption.IGNORE_CASE),
        Regex("""\bpm\s+clear\s+(android|com\.android\.[\w.]+|com\.google\.android\.[\w.]+)"""),
        Regex("""\bsetprop\s+(ro\.|persist\.sys\.)"""),
    )

    /** 命中要确认：删除、卸载、改系统文件、重启这类"可能对但要想清楚"的 */
    private val CONFIRM = listOf(
        Regex("""\brm\s+"""),
        Regex("""\brmdir\s+"""),
        Regex("""\bpm\s+(uninstall|disable|suspend)\b"""),
        Regex("""\bcmd\s+package\s+(uninstall|disable)\b"""),
        Regex("""\b(chmod|chown)\s+-R\b"""),
        Regex("""\b(mv|cp)\b[^\n]*\s/(system|vendor|product|boot|data/system|oem|persist|efs)"""),
        Regex("""\b(reboot|shutdown)\b"""),
        Regex("""\bkill(all)?\s"""),
        Regex("""\bsettings\s+(put|delete)\b"""),
        Regex("""\bsu\s+-c\b"""),
        Regex("""\bam\s+(force-stop|startservice)\b"""),
    )

    /* ---------------- 路径 ---------------- */

    /** 写这些地方等于给自己找砖 */
    private val DENY_PATHS = listOf(
        "/system", "/vendor", "/product", "/boot", "/recovery", "/efs", "/persist",
        "/firmware", "/dev/block", "/dev/disk", "/proc", "/sys", "/data/system",
        "/data/adb", "/metadata",
    )

    /** 写这些地方要确认：系统数据区、别人的应用数据 */
    private val CONFIRM_PATHS = listOf(
        "/data/app", "/data/data", "/data/user", "/data/local", "/storage",
    )

    fun checkCommand(command: String): Decision {
        val cmd = command.trim()
        if (cmd.isEmpty()) return Decision(Verdict.Deny, "空命令")

        // 先看拒绝项：多行命令里任何一行命中都算
        DENY.firstOrNull { it.containsMatchIn(cmd) }?.let {
            return Decision(Verdict.Deny, "命中高危规则：" + it.pattern.take(60))
        }
        CONFIRM.firstOrNull { it.containsMatchIn(cmd) }?.let {
            return Decision(Verdict.Confirm, "可能改动数据或系统状态：" + it.pattern.take(60))
        }
        return Decision.ok
    }

    fun checkWrite(path: String): Decision {
        val p = path.trim()
        if (p.isEmpty()) return Decision(Verdict.Deny, "空路径")
        if (!p.startsWith("/")) return Decision(Verdict.Confirm, "相对路径，落点不确定")

        DENY_PATHS.firstOrNull { p == it || p.startsWith("$it/") }?.let {
            return Decision(Verdict.Deny, "不允许写入系统关键位置：$it")
        }
        CONFIRM_PATHS.firstOrNull { p == it || p.startsWith("$it/") }?.let {
            return Decision(Verdict.Confirm, "写入系统数据区：$it")
        }
        return Decision.ok
    }

    /** 按工具名统一判定；未知工具直接放行（没有副作用） */
    fun check(tool: String, argsJson: String): Decision {
        val args = runCatching { org.json.JSONObject(argsJson) }.getOrNull() ?: return Decision.ok
        return when (tool) {
            "shell" -> checkCommand(args.optString("command"))
            "write_file", "append_file" -> checkWrite(args.optString("path"))
            "open_app" -> Decision.ok
            else -> Decision.ok
        }
    }
}
