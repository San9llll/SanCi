package san.ci.agent

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import san.ci.sys.PrivLevel
import san.ci.sys.Privilege
import java.util.concurrent.TimeUnit

/**
 * Agent 用的 shell。
 *
 * 为什么不直接用 `Privilege.exec`：那个是给界面读一两个指标用的，**4 秒**就掐，
 * 而 Agent 要跑的可能是 `gradle`、`pkg install`、`tar` 这种几十秒的活。
 * 所以这里单独一份，超时由 `AgentPrefs.shellTimeoutMs` 决定。
 *
 * 权限分层跟工程里原有的一致：
 * ```
 * root    → su -c
 * Shizuku → rikka.shizuku.Shell.newProcess（反射，13.1.5 里它是 private）
 * 普通    → sh -c（只能碰自己的沙箱）
 * ```
 */
object AgentShell {

    /** 单次返回给模型的输出上限，再长就截断（模型上下文经不起几兆日志） */
    private const val HARD_CAP = 60_000

    data class Outcome(val output: String, val level: String, val exitCode: Int?)

    suspend fun run(ctx: Context, command: String, timeoutMs: Long): Outcome = withContext(Dispatchers.IO) {
        val level = Privilege.level(ctx)
        val label = when (level) {
            PrivLevel.Root -> "root"
            PrivLevel.Shizuku -> "Shizuku"
            PrivLevel.Normal -> "普通用户"
        }

        val process = when (level) {
            PrivLevel.Root -> start(listOf("su", "-c", command))
            PrivLevel.Shizuku -> startShizuku(command)
            PrivLevel.Normal -> start(listOf("sh", "-c", command))
        } ?: return@withContext Outcome(
            output = "[无法执行] 当前权限（$label）起不了 shell",
            level = label,
            exitCode = null,
        )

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
            level = label,
            exitCode = code,
        )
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
