package san.ci.agent

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import san.ci.sys.PrivLevel
import san.ci.sys.Privilege

/**
 * Agent 的主循环。
 *
 * ## 一轮对话长什么样
 *
 * ```
 * user 说一句话
 *   → 拼 system（main.txt + A/User/ag + 工具纪律）
 *   → 请求模型（带 tools）
 *   → 模型要么直接回答，要么要求调用工具
 *       → 每次调用：等确认（可选）→ 执行 → 结果写回 history
 *       → 带着结果再请求一次（最多 maxRounds 轮）
 * ```
 *
 * ## 状态为什么放在单例里
 *
 * 跟 `SanCiBuildStore` 一个道理：模型请求 + 命令执行可能跑几十秒，
 * 用户切到别的页面再切回来，对话不能丢。界面只是"看"这份状态。
 */
object AgentEngine {

    /** 一条消息。`role` 用 user / assistant / tool / error 四种。 */
    data class Message(
        val id: Long,
        val role: String,
        val text: String,
        val streaming: Boolean = false,
        /** tool 消息才有 */
        val toolName: String? = null,
        val toolArgs: String? = null,
        val toolOk: Boolean? = null,
        /** 工具产出的图片（本地路径）；界面直接画出来 */
        val imagePath: String? = null,
    )

    /** 一条等用户点「允许 / 拒绝」的工具调用 */
    class Pending(val name: String, val args: String, val reason: String = "") {
        internal val answer = CompletableDeferred<Boolean>()
    }

    var running by mutableStateOf(false)
        private set

    /** 最近一次错误（HTTP / 网络 / 解析），成功发一轮就清掉 */
    var error by mutableStateOf<String?>(null)
        private set

    /** 非空时界面要弹确认条 */
    var pending by mutableStateOf<Pending?>(null)
        private set

    /** 给界面显示的一句话状态："思考中…" / "执行 shell…" */
    var status by mutableStateOf("")
        private set

    val messages = mutableStateListOf<Message>()

    private val history = mutableListOf<JSONObject>()
    private var ctxRef: Context? = null
    private var prefsRef: AgentPrefs? = null
    private var job: Job? = null
    private var seq = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Activity 起来时调一次，顺便把上次的会话还原出来 */
    fun attach(ctx: Context) {
        ctxRef = ctx.applicationContext
        if (messages.isEmpty() && history.isEmpty()) restore(ctx)
    }

    fun restore(ctx: Context) {
        history.clear()
        history.addAll(AgentStore.load(ctx))
        messages.clear()
        seq = 0
        history.forEach { obj ->
            when (val role = obj.optString("role")) {
                "user" -> {
                    val t = obj.optString("content")
                    if (t.isNotBlank()) messages.add(Message(++seq, "user", t))
                }
                "assistant" -> {
                    val t = obj.optString("content")
                    if (t.isNotBlank()) messages.add(Message(++seq, "assistant", t))
                }
                else -> Unit // tool 结果不重新铺一遍气泡，太吵
            }
        }
    }

    fun newSession(ctx: Context) {
        if (running) return
        history.clear()
        messages.clear()
        error = null
        seq = 0
        AgentStore.clear(ctx)
    }

    /** 发一条用户消息，开始跑 */
    fun send(ctx: Context, prefs: AgentPrefs, input: String) {
        if (running) return
        val text = input.trim()
        if (text.isEmpty()) return

        ctxRef = ctx.applicationContext
        prefsRef = prefs
        error = null
        messages.add(Message(++seq, "user", text))
        history.add(JSONObject().put("role", "user").put("content", text))
        running = true
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) { loop() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                messages.add(Message(++seq, "error", "出错了：" + (e.message ?: e.javaClass.simpleName)))
            } finally {
                running = false
                status = ""
                pending = null
                ctxRef?.let { AgentStore.save(it, history) }
            }
        }
    }

    /** 界面上的「允许 / 拒绝」 */
    fun answer(allow: Boolean) {
        val p = pending ?: return
        pending = null
        p.answer.complete(allow)
    }

    /** 用户点停止：连待确认的一起收掉 */
    fun stop() {
        pending?.let { p ->
            pending = null
            p.answer.complete(false)
        }
        job?.cancel()
        job = null
        running = false
        status = ""
        messages.replaceAll { if (it.streaming) it.copy(streaming = false) else it }
    }

    /* ---------------- 循环本体 ---------------- */

    private suspend fun loop() {
        val ctx = ctxRef ?: return
        val prefs = prefsRef ?: return
        val client = LlmClient(prefs)
        val system = AgentPrompt.build(ctx, prefs, privilegeLabel(ctx))
        val tools = AgentTools.specs()

        var rounds = 0
        while (rounds < prefs.maxRounds) {
            rounds += 1
            status = if (rounds == 1) "思考中…" else "第 $rounds 轮 · 思考中…"

            val idx = messages.size
            messages.add(Message(++seq, "assistant", "", streaming = true))

            val req = JSONArray()
            req.put(JSONObject().put("role", "system").put("content", system))
            history.forEach { req.put(it) }

            val result = client.stream(req, tools) { piece ->
                val cur = messages.getOrNull(idx)
                if (cur != null) messages[idx] = cur.copy(text = cur.text + piece)
            }
            messages[idx] = messages[idx].copy(streaming = false)

            if (result.toolCalls.isEmpty()) {
                history.add(JSONObject().put("role", "assistant").put("content", result.text))
                AgentStore.save(ctx, history)
                return
            }

            // 把「模型要求调工具」这半轮写进 history
            val calls = JSONArray()
            result.toolCalls.forEach { c ->
                calls.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject().put("name", c.name).put("arguments", c.args),
                        ),
                )
            }
            history.add(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", if (result.text.isBlank()) JSONObject.NULL else result.text)
                    .put("tool_calls", calls),
            )

            for (c in result.toolCalls) {
                // 安全闸先过一遍：Deny 直接拒，Confirm 必须问，Allow 才看免确认设置
                val decision = AgentGuard.check(c.name, c.args)

                if (decision.verdict == AgentGuard.Verdict.Deny) {
                    val deny = "被安全策略拒绝：" + decision.reason +
                        "。换一种不碰系统关键部位的做法，不要用等价命令绕过。"
                    history.add(
                        JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", deny),
                    )
                    messages.add(
                        Message(++seq, "tool", deny, toolName = c.name, toolArgs = c.args, toolOk = false),
                    )
                    continue
                }

                val needAsk = decision.verdict == AgentGuard.Verdict.Confirm || !prefs.autoApprove
                if (needAsk) {
                    status = "等待确认：" + c.name
                    val p = Pending(c.name, c.args, decision.reason)
                    pending = p
                    val allowed = p.answer.await()
                    pending = null
                    if (!allowed) {
                        val deny = "用户拒绝了这次执行，请换一种方式或者先问清楚。"
                        history.add(
                            JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", deny),
                        )
                        messages.add(
                            Message(++seq, "tool", "已拒绝", toolName = c.name, toolArgs = c.args, toolOk = false),
                        )
                        continue
                    }
                }

                status = "执行 " + c.name + "…"

                // 生图要几十秒：先占一个「生成中」气泡，回来再原地替换 ——
                // 这样用户看到的是"正在画"然后"画好了"，而不是干等。
                val placeholder = if (c.name == "image_gen") {
                    messages.add(
                        Message(++seq, "tool", "正在生成图片…", toolName = c.name, toolArgs = c.args, streaming = true),
                    )
                    messages.lastIndex
                } else {
                    -1
                }

                val r = AgentTools.run(ctx, prefs, c.name, c.args)

                if (placeholder >= 0 && placeholder < messages.size) {
                    val id = messages[placeholder].id
                    messages[placeholder] = Message(
                        id = id,
                        role = "tool",
                        text = r.output,
                        toolName = c.name,
                        toolArgs = c.args,
                        toolOk = r.ok,
                        imagePath = r.imagePath,
                    )
                } else {
                    messages.add(
                        Message(
                            ++seq, "tool", r.output,
                            toolName = c.name, toolArgs = c.args, toolOk = r.ok, imagePath = r.imagePath,
                        ),
                    )
                }
                history.add(
                    JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", r.output),
                )
                AgentStore.save(ctx, history)
            }
        }

        messages.add(
            Message(++seq, "error", "已经连着跑了 ${prefs.maxRounds} 轮工具，先停在这里 —— 目标拆小一点，或者直接告诉我下一步做什么。"),
        )
    }

    private suspend fun privilegeLabel(ctx: Context): String = when (Privilege.level(ctx)) {
        PrivLevel.Root -> "root"
        PrivLevel.Shizuku -> "Shizuku（adb）"
        PrivLevel.Normal -> "普通用户（只能在应用沙箱内读写）"
    }
}
