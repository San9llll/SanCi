package san.ci.agent

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Agent 的模型与行为设置。
 *
 * 存 `sanci_agent` 这个 SharedPreferences，跟主题那套（`nakour_theme`）分开：
 * 主题是外观，这里是"接哪个模型、能不能自己动手"，互不影响。
 *
 * 字段都用 Compose 的 mutableStateOf 包着 —— 设置页改完，聊天页立刻读到新值，
 * 不需要重建界面（ThemePrefs 也是同一个做法）。
 */
class AgentPrefs(context: Context) {

    private val sp = context.getSharedPreferences("sanci_agent", Context.MODE_PRIVATE)

    /* ---------------- 接入 ---------------- */

    /** OpenAI 兼容端点，末尾不要带 /chat/completions */
    var baseUrl: String by mutableStateOf(sp.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL)
        private set

    var model: String by mutableStateOf(sp.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL)
        private set

    var apiKey: String by mutableStateOf(sp.getString("api_key", "") ?: "")
        private set

    /** 0 表示不传 temperature，交给服务端默认值 */
    var temperature: Float by mutableStateOf(sp.getFloat("temperature", 0.7f))
        private set

    /* ---------------- 行为 ---------------- */

    /**
     * 工具是否免确认执行。
     *
     * 关掉的话，每一条 shell / 写文件都会先弹一张确认卡；
     * 打开就是"给了权限就自己跑"，适合自己用的机器。
     */
    var autoApprove: Boolean by mutableStateOf(sp.getBoolean("auto_approve", false))
        private set

    /** 一轮对话里最多跑几轮工具（防止模型自己套娃把自己绕死） */
    var maxRounds: Int by mutableStateOf(sp.getInt("max_rounds", 8))
        private set

    /** 单条 shell 的超时，毫秒 */
    var shellTimeoutMs: Int by mutableStateOf(sp.getInt("shell_timeout", 60_000))
        private set

    /** 喂给模型的工具输出最多保留多少字符（模型上下文有限，超了要截断） */
    var toolOutputLimit: Int by mutableStateOf(sp.getInt("tool_output_limit", 12_000))
        private set

    /* ---------------- 写入 ---------------- */

    fun updateBaseUrl(v: String) { baseUrl = v.trim(); sp.edit().putString("base_url", baseUrl).apply() }
    fun updateModel(v: String) { model = v.trim(); sp.edit().putString("model", model).apply() }
    fun updateApiKey(v: String) { apiKey = v.trim(); sp.edit().putString("api_key", apiKey).apply() }
    fun updateTemperature(v: Float) { temperature = v; sp.edit().putFloat("temperature", v).apply() }
    fun updateAutoApprove(v: Boolean) { autoApprove = v; sp.edit().putBoolean("auto_approve", v).apply() }
    fun updateMaxRounds(v: Int) {
        maxRounds = v.coerceIn(1, 24)
        sp.edit().putInt("max_rounds", maxRounds).apply()
    }
    fun updateShellTimeout(v: Int) {
        shellTimeoutMs = v.coerceIn(5_000, 600_000)
        sp.edit().putInt("shell_timeout", shellTimeoutMs).apply()
    }
    fun updateToolOutputLimit(v: Int) {
        toolOutputLimit = v.coerceIn(2_000, 60_000)
        sp.edit().putInt("tool_output_limit", toolOutputLimit).apply()
    }

    /** 能不能直接开跑：没配 key 的时候聊天页要顶一条提示 */
    val ready: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_MODEL = "deepseek-chat"
    }
}
