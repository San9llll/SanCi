package san.ci.agent

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import san.ci.sys.PrivLevel
import san.ci.sys.Privilege
import san.ci.term.Bootstrap
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Agent 的执行通道。
 *
 * ## 只用内置终端，不碰用户的 Termux
 *
 * 应用自己装了一份 termux bootstrap（`filesDir/usr`），所以命令**默认就在这份环境里跑**：
 * `$PREFIX/bin/bash`、`$HOME`、`LD_LIBRARY_PATH` 都是内置的那套。
 * 不会去 `am start com.termux`，也不依赖用户手机上装没装 Termux。
 *
 * ## 三种执行身份
 *
 * ```
 * 内置终端   bash <script>            普通权限，能跑 bash/pkg/apt/python 等
 * root      su -c "sh <script>"      写系统目录、看别人的数据
 * Shizuku   Shell.newProcess(...)    同上，免 root 的 adb 通道
 * ```
 *
 * 为什么把命令写成脚本文件再执行，而不是 `su -c "命令"`：
 * 命令里带引号、`$`、换行时，拼字符串必然出事（少一个转义就变成另一条命令）。
 * 写成文件之后，三种身份都只是"跑这个文件"，不存在转义问题。
 */
object AgentShell {

    /** 单次返回上限，再长截断（模型上下文经不起几兆日志） */
    private const val HARD_CAP = 60_000

    data class Outcome(
        val output: String,
        /** 实际在哪儿跑的：内置终端 / root / Shizuku / 系统 sh */
        val via: String,
        val exitCode: Int?,
    )

    suspend fun run(ctx: Context, command: String, timeoutMs: Long): Outcome = withContext(Dispatchers.IO) {
        val builtin = Bootstrap.isInstalled(ctx)
        val level = Privilege.level(ctx)
        val script = writeScript(ctx, command, builtin)

        try {
            val process = when {
                level == PrivLevel.Root -> start(listOf("su", "-c", "sh " + script.absolutePath))
                level == PrivLevel.Shizuku -> startShizuku("sh " + script.absolutePath)
                builtin -> start(listOf(Bootstrap.shellPath(ctx), script.absolutePath))
                else -> start(listOf("/system/bin/sh", script.absolutePath))
            } ?: return@withContext Outcome("[无法执行] 起不了 shell", "无", null)

            val via = when {
                level == PrivLevel.Root -> "root"
                level == PrivLevel.Shizuku -> "Shizuku"
                builtin -> "内置终端"
                else -> "系统 sh"
            }

            val sb = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        if (sb.length < HARD_CAP) sb.appendLine(line)
                    }
                }
            }.apply { isDaemon = true; start() }

            val done = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val code: Int?
            if (!done) {
                sb.appendLine("[超时 ${timeoutMs}ms，进程已结束]")
                runCatching { process.destroyForcibly() }
                code = null
            } else {
                code = runCatching { process.exitValue() }.getOrNull()
            }
            runCatching { reader.join(1500) }

            val out = sb.toString()
            Outcome(
                output = if (out.isBlank()) "(无输出)" else if (out.length > HARD_CAP) out.take(HARD_CAP) + "\n[已截断]" else out,
                via = via,
                exitCode = code,
            )
        } finally {
            runCatching { script.delete() }
        }
    }

    /**
     * 把命令包成脚本。
     *
     * 内置环境存在时先把 `PREFIX/HOME/PATH/LD_LIBRARY_PATH` 导出去 ——
     * 这样即使走 root（它是个干净的 sh），`python`、`git`、`pkg` 这些内置命令也照样能用。
     */
    private fun writeScript(ctx: Context, command: String, builtin: Boolean): File {
        val script = File(ctx.cacheDir, "agent_cmd_" + System.nanoTime() + ".sh")
        val body = buildString {
            if (builtin) {
                val prefix = Bootstrap.prefix(ctx).absolutePath
                val home = Bootstrap.home(ctx).absolutePath
                appendLine("export PREFIX=\"$prefix\"")
                appendLine("export HOME=\"$home\"")
                appendLine("export TMPDIR=\"$prefix/tmp\"")
                appendLine("export PATH=\"$prefix/bin:/system/bin:/system/xbin\"")
                appendLine("export LD_LIBRARY_PATH=\"$prefix/lib\"")
                appendLine("export LANG=C.UTF-8")
                appendLine("cd \"\$HOME\" 2>/dev/null || cd /")
            } else {
                appendLine("export PATH=\"/system/bin:/system/xbin\"")
            }
            appendLine(command)
        }
        script.writeText(body)
        return script
    }

    private fun start(cmd: List<String>): Process? = runCatching {
        ProcessBuilder(cmd).redirectErrorStream(true).start()
    }.getOrNull()

    /** Shizuku 的 Shell.newProcess 是 private，只能反射 */
    private fun startShizuku(command: String): Process? = runCatching {
        val shell = Class.forName("rikka.shizuku.Shell")
        val method = shell.getMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.invoke(null, arrayOf("sh", "-c", command), null, null) as? Process
    }.getOrNull()
}
