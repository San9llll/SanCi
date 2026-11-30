package san.ci.ui.agent

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import san.ci.agent.AgentDocs
import san.ci.agent.AgentPrefs
import san.ci.ui.common.PageHeader
import san.ci.ui.common.SectionTitle
import san.ci.ui.component.GlassCard
import san.ci.ui.component.IndicatorSwitchPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Agent 设置。
 *
 * 三块：接哪个模型、要不要免确认执行、以及那四份配置文件。
 * 文档直接在应用里改，改完存盘，Agent 下一句话就按新配置走。
 */
@Composable
fun AgentSettingsScreen(agent: AgentPrefs, onBack: () -> Unit = {}) {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<String?>(null) }

    val doc = editing
    if (doc != null) {
        AgentDocEditor(name = doc, onBack = { editing = null })
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp),
    ) {
        PageHeader(title = "Agent 设置", subtitle = "接入 · 执行 · 配置文档", onBack = onBack)

        SectionTitle("模型接入")
        SettingsCard {
            FieldRow(
                title = "端点",
                value = agent.baseUrl,
                hint = "OpenAI 兼容的 base url，末尾不用带 /chat/completions",
                onChange = { agent.updateBaseUrl(it) },
            )
            FieldRow(
                title = "模型",
                value = agent.model,
                hint = "例如 deepseek-chat / gpt-4o-mini / qwen-plus",
                onChange = { agent.updateModel(it) },
            )
            FieldRow(
                title = "API Key",
                value = agent.apiKey,
                hint = "只存在这台手机上，不会上传到别处",
                onChange = { agent.updateApiKey(it) },
            )
            FieldRow(
                title = "温度",
                value = agent.temperature.toString(),
                hint = "0 ~ 2，越大越发散；0 表示用服务端默认",
                onChange = { v -> v.toFloatOrNull()?.let { agent.updateTemperature(it.coerceIn(0f, 2f)) } },
            )
        }

        SectionTitle("生图")
        SettingsCard {
            FieldRow(
                title = "图像模型",
                value = agent.imageModel,
                hint = "例如 gpt-image-1 / dall-e-3 / flux.1-schnell；跟聊天模型分开配",
                onChange = { agent.updateImageModel(it) },
            )
            FieldRow(
                title = "图像端点",
                value = agent.imageBaseUrl,
                hint = "留空 = 跟聊天用同一个端点；填的时候只写到 /v1",
                onChange = { agent.updateImageBaseUrl(it) },
            )
            FieldRow(
                title = "出图尺寸",
                value = agent.imageSize,
                hint = "1024x1024 / 1024x1536 / 1536x1024，或 auto",
                onChange = { agent.updateImageSize(it) },
            )
            FieldRow(
                title = "图像 Key",
                value = agent.imageApiKey,
                hint = "留空 = 用上面聊天的 Key；换成别的网关时填这里",
                onChange = { agent.updateImageApiKey(it) },
            )
        }

        SectionTitle("执行")
        SettingsCard {
            IndicatorSwitchPreference(
                checked = agent.autoApprove,
                onCheckedChange = { agent.updateAutoApprove(it) },
                title = "免确认执行",
                summary = if (agent.autoApprove) "工具直接跑，不再逐条问你" else "每条 shell / 写文件都先弹确认",
            )
            FieldRow(
                title = "最多工具轮数",
                value = agent.maxRounds.toString(),
                hint = "一轮对话里允许连续调用几次工具（1 ~ 24）",
                onChange = { v -> v.toIntOrNull()?.let { agent.updateMaxRounds(it) } },
            )
            FieldRow(
                title = "命令超时（毫秒）",
                value = agent.shellTimeoutMs.toString(),
                hint = "单条 shell 最多跑多久，超时会被强制结束",
                onChange = { v -> v.toIntOrNull()?.let { agent.updateShellTimeout(it) } },
            )
        }

        // 配置文档不再在设置里露出：A.txt / User.txt / main.txt 是应用自己维护的底层配置，
        // 用户只改「人格」这一项（写进 ag.txt），其余一律走代码里的默认值。
        SectionTitle("人格")
        SettingsCard {
            val person = san.ci.agent.AgentPrompt.persona(AgentDocs.read(ctx, AgentDocs.AG))
            ArrowPreference(
                title = "人格设定",
                summary = if (person.isBlank()) {
                    "还没写 —— 点进去写它的语气、称呼、说话方式"
                } else {
                    person.lineSequence().firstOrNull().orEmpty().take(48)
                },
                onClick = { editing = AgentDocs.AG },
            )
        }

        SectionTitle("说明")
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    "· 这一页只能改人格；底座提示词、环境、授权项都由应用维护。\n" +
                        "· 人格会拼在系统提示词的末尾（紧挨着「现在」那一段），改完下一句话生效。\n" +
                        "· shell 按当前最高权限执行：root → su，Shizuku → adb，否则只能碰应用自己的沙箱。",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(text = "重置为默认", onClick = {
                        AgentDocs.ordered.forEach { AgentDocs.write(ctx, it, AgentDocs.default(ctx, it)) }
                    })
                }
            }
        }
    }
}

/* ---------------- 文档编辑 ---------------- */

@Composable
private fun AgentDocEditor(name: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember(name) { mutableStateOf(AgentDocs.read(ctx, name)) }
    var dirty by remember(name) { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 40.dp),
    ) {
        PageHeader(
            title = name,
            subtitle = if (dirty) "有未保存的修改" else "保存后 Agent 下一句话生效",
            action = "保存",
            onAction = {
                AgentDocs.write(ctx, name, text)
                dirty = false
            },
            onBack = onBack,
        )
        BasicTextField(
            value = text,
            onValueChange = {
                text = it
                dirty = true
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            textStyle = TextStyle(fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
        )
    }
}

/* ---------------- 小部件 ---------------- */

@Composable
private fun FieldRow(title: String, value: String, hint: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, fontSize = 14.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
            textStyle = TextStyle(fontSize = 14.sp, color = MiuixTheme.colorScheme.primary),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            singleLine = true,
        )
        Text(hint, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    GlassCard(
        backdrop = null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}
