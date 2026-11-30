package san.ci.agent

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo

/**
 * 设备上的应用清单。
 *
 * Agent 要"管手机"，第一步得知道装了什么。这里只读 PackageManager，
 * 不碰任何需要特殊权限的东西 —— 普通应用就能列出来。
 */
object AgentApps {

    data class Entry(
        val label: String,
        val pkg: String,
        val system: Boolean,
        val version: String?,
    )

    /**
     * 列应用。
     *
     * @param query         按名称或包名模糊匹配，空 = 全列
     * @param includeSystem 要不要系统应用（默认不要 —— 一次几百条，模型看不过来）
     * @param limit         最多返回多少条
     */
    fun list(ctx: Context, query: String, includeSystem: Boolean, limit: Int): List<Entry> {
        val pm = ctx.packageManager
        val installed = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
        val q = query.trim().lowercase()

        return installed.asSequence().mapNotNull { pi ->
            val ai = pi.applicationInfo ?: return@mapNotNull null
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!includeSystem && system) return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pi.packageName)
            if (q.isNotEmpty() &&
                !label.lowercase().contains(q) &&
                !pi.packageName.lowercase().contains(q)
            ) {
                return@mapNotNull null
            }
            Entry(label, pi.packageName, system, pi.versionName)
        }
            .sortedBy { it.label.lowercase() }
            .take(limit.coerceIn(1, 200))
            .toList()
    }

    /**
     * 打开一个应用。
     *
     * @return null 表示成功；否则是错误说明
     */
    fun launch(ctx: Context, pkg: String): String? {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "打不开：$pkg 没有可启动的界面（可能是系统组件或被禁用）"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            ctx.startActivity(intent)
            null
        }.getOrElse { "启动失败：" + (it.message ?: it.javaClass.simpleName) }
    }

    /** 这个包名到底存不存在 */
    fun exists(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getApplicationInfo(pkg, 0)
        true
    }.getOrDefault(false)
}
