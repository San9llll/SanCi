package san.ci.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import san.ci.agent.AgentEngine
import san.ci.agent.AgentPrefs
import san.ci.agent.AgentTools
import san.ci.ui.common.PageHeader
import san.ci.ui.component.GlassCard
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Agent 聊天页。
 *
 * 界面只做三件事：铺消息、显示"现在在干什么"、把输入送进 [AgentEngine]。
 * 所有状态都在引擎那个单例里 —— 切走再回来，对话和正在跑的任务都还在。
 */
@Composable
fun AgentScreen(
    agent: AgentPrefs,
    onBack: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { AgentEngine.attach(ctx) }

    // 设置页做成这一页内部的子页：它和聊天是同一件事的两面，
    // 没必要占外壳的一个 Sub 槽位（那样从设置返回还得自己记住来路）。
    if (showSettings) {
        AgentSettingsScreen(agent = agent, onBack = { showSettings = false })
        return
    }
    val onOpenSettings: () -> Unit = { showSettings = true }

    // 新消息 / 新的流式片段都往底部滚（只滚最后一条，不做平滑，长对话时更跟手）
    LaunchedEffect(AgentEngine.messages.size, AgentEngine.running) {
        val n = AgentEngine.messages.size
        if (n > 0) runCatching { listState.animateScrollToItem(n - 1) }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        PageHeader(
            title = "Agent",
            subtitle = when {
                AgentEngine.running -> AgentEngine.status.ifBlank { "运行中…" }
                !agent.ready -> "还没配置模型"
                else -> "SanCi Agent · " + agent.model
            },
            action = "设置",
            onAction = onOpenSettings,
            onBack = onBack,
        )

        if (!agent.ready) {
            NotReadyCard(onOpenSettings)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(AgentEngine.messages, key = { it.id }) { m -> MessageBubble(m) }
        }

        AgentEngine.pending?.let { p ->
            PendingBar(
                name = p.name,
                args = p.args,
                reason = p.reason,
                onAllow = { AgentEngine.answer(true) },
                onDeny = { AgentEngine.answer(false) },
            )
        }

        Composer(
            value = input,
            onChange = { input = it },
            running = AgentEngine.running,
            onSend = {
                val text = input
                input = ""
                AgentEngine.send(ctx, agent, text)
            },
            onStop = { AgentEngine.stop() },
        )
    }
}

/* ---------------- 消息气泡 ---------------- */

@Composable
private fun MessageBubble(m: AgentEngine.Message) {
    when (m.role) {
        "user" -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .fillMaxWidth(0.86f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .padding(12.dp),
            ) {
                Text(m.text, fontSize = 15.sp)
            }
        }

        "assistant" -> GlassCard(backdrop = null, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                if (m.text.isEmpty() && m.streaming) {
                    Text("…", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    Text(m.text, fontSize = 15.sp)
                }
            }
        }

        "tool" -> ToolCard(m)

        else -> GlassCard(backdrop = null, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text(m.text, fontSize = 14.sp, color = MiuixTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ToolCard(m: AgentEngine.Message) {
    var open by remember(m.id) { mutableStateOf(false) }
    val long = m.text.length > 320
    GlassCard(backdrop = null, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "⚙ " + (m.toolName ?: "tool"),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (m.toolOk == false) "失败" else "完成",
                    fontSize = 12.sp,
                    color = if (m.toolOk == false) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                )
            }
            if (!m.toolArgs.isNullOrBlank() && m.toolName != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    AgentTools.summary(m.toolName, m.toolArgs),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            // 生图工具产出的图片：直接画在对话里，不用用户去找文件
            m.imagePath?.let { path ->
                val bmp = remember(path) {
                    runCatching {
                        android.graphics.BitmapFactory.decodeFile(path)?.asImageBitmap()
                    }.getOrNull()
                }
                if (bmp != null) {
                    Spacer(Modifier.height(8.dp))
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(if (open || !long) m.text else m.text.take(320) + "…", fontSize = 12.sp)
            if (long) {
                Spacer(Modifier.height(4.dp))
                Text(
                    if (open) "收起" else "展开全部",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .padding(vertical = 2.dp)
                        .then(Modifier),
                )
            }
        }
    }
}

/* ---------------- 待确认 ---------------- */

@Composable
private fun PendingBar(name: String, args: String, reason: String, onAllow: () -> Unit, onDeny: () -> Unit) {
    GlassCard(backdrop = null, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("要执行：$name", fontSize = 13.sp)
            if (reason.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(reason, fontSize = 11.sp, color = MiuixTheme.colorScheme.error)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                AgentTools.summary(name, args),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = "拒绝", onClick = onDeny)
                TextButton(text = "允许", onClick = onAllow)
            }
        }
    }
}

/* ---------------- 输入框 ---------------- */

@Composable
private fun Composer(
    value: String,
    onChange: (String) -> Unit,
    running: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.10f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) {
                Text("说点什么，或者让我去动手机…", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                maxLines = 5,
            )
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = { if (running) onStop() else onSend() },
            enabled = running || value.isNotBlank(),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(if (running) "停止" else "发送")
        }
    }
}

/* ---------------- 没配置模型时的提示 ---------------- */

@Composable
private fun NotReadyCard(onOpenSettings: () -> Unit) {
    GlassCard(backdrop = null, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text("先把模型接上", fontSize = 15.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "填一个 OpenAI 兼容的端点和密钥（默认指向 DeepSeek），或者换成本地网关。",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            TextButton(text = "去设置", onClick = onOpenSettings)
        }
    }
}
