package san.ci.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 会话落盘。
 *
 * 只存 OpenAI 格式的 `history`（user / assistant / tool 三类消息），
 * 界面上的气泡是**从 history 还原**出来的 —— 不单独存一份 UI 状态，
 * 省得两边对不上。
 *
 * 放 `filesDir/agent/session.json`，跟着应用走，卸载即清。
 */
object AgentStore {

    private fun file(ctx: Context): File = File(AgentDocs.dir(ctx), "session.json")

    fun save(ctx: Context, history: List<JSONObject>) {
        runCatching {
            val arr = JSONArray()
            history.forEach { arr.put(it) }
            file(ctx).writeText(arr.toString())
        }
    }

    fun load(ctx: Context): List<JSONObject> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }.getOrDefault(emptyList())
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }
}
