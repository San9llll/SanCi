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
 * Agent 鐠佸墽鐤嗛妴? *
 * 娑撳娼￠敍姘复閸濐亙閲滃Ο鈥崇€烽妴浣筋洣娑撳秷顩﹂崗宥団€樼拋銈嗗⒔鐞涘被鈧椒浜掗崣濠囧亝閸ユ稐鍞ら柊宥囩枂閺傚洣娆㈤妴? * 閺傚洦銆傞惄瀛樺复閸︺劌绨查悽銊╁櫡閺€鐧哥礉閺€鐟扮暚鐎涙娲忛敍瀛塯ent 娑撳绔撮崣銉ㄧ樈鐏忚鲸瀵滈弬浼村帳缂冾喛铔嬮妴? */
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
        PageHeader(title = "Agent 鐠佸墽鐤?, subtitle = "閹恒儱鍙?璺?閹笛嗩攽 璺?闁板秶鐤嗛弬鍥ㄣ€?, onBack = onBack)

        SectionTitle("濡€崇€烽幒銉ュ弳")
        SettingsCard {
            FieldRow(
                title = "缁旑垳鍋?,
                value = agent.baseUrl,
                hint = "OpenAI 閸忕厧顔愰惃?base url閿涘本婀亸鍙ョ瑝閻劌鐢?/chat/completions",
                onChange = { agent.updateBaseUrl(it) },
            )
            FieldRow(
                title = "濡€崇€?,
                value = agent.model,
                hint = "娓氬顩?deepseek-chat / gpt-4o-mini / qwen-plus",
                onChange = { agent.updateModel(it) },
            )
            FieldRow(
                title = "API Key",
                value = agent.apiKey,
                hint = "閸欘亜鐡ㄩ崷銊ㄧ箹閸欑増澧滈張杞扮瑐閿涘奔绗夋导姘瑐娴肩姴鍩岄崚顐㈩槱",
                onChange = { agent.updateApiKey(it) },
            )
            FieldRow(
                title = "濞撯晛瀹?,
                value = agent.temperature.toString(),
                hint = "0 ~ 2閿涘矁绉烘径褑绉洪崣鎴炴殠閿? 鐞涖劎銇氶悽銊︽箛閸旓紕顏妯款吇",
                onChange = { v -> v.toFloatOrNull()?.let { agent.updateTemperature(it.coerceIn(0f, 2f)) } },
            )
        }

        SectionTitle("閻㈢喎娴?)
        SettingsCard {
            FieldRow(
                title = "閸ユ儳鍎氬Ο鈥崇€?,
                value = agent.imageModel,
                hint = "娓氬顩?gpt-image-1 / dall-e-3 / flux.1-schnell閿涙稖绐￠懕濠傘亯濡€崇€烽崚鍡楃磻闁?,
                onChange = { agent.updateImageModel(it) },
            )
            FieldRow(
                title = "閸ユ儳鍎氱粩顖滃仯",
                value = agent.imageBaseUrl,
                hint = "閻ｆ瑧鈹?= 鐠虹喕浜版径鈺冩暏閸氬奔绔存稉顏嗩伂閻愮櫢绱辨繅顐ゆ畱閺冭泛鈧瑥褰ч崘娆忓煂 /v1",
                onChange = { agent.updateImageBaseUrl(it) },
            )
            FieldRow(
                title = "閸戝搫娴樼亸鍝勵嚟",
                value = agent.imageSize,
                hint = "1024x1024 / 1024x1536 / 1536x1024閿涘本鍨?auto",
                onChange = { agent.updateImageSize(it) },
            )
            FieldRow(
                title = "閸ユ儳鍎?Key",
                value = agent.imageApiKey,
                hint = "閻ｆ瑧鈹?= 閻劋绗傞棃銏ｄ喊婢垛晝娈?Key閿涙稒宕查幋鎰焼閻ㄥ嫮缍夐崗铏婵夘偉绻栭柌?,
                onChange = { agent.updateImageApiKey(it) },
            )
        }

        SectionTitle("閹笛嗩攽")
        SettingsCard {
            IndicatorSwitchPreference(
                checked = agent.autoApprove,
                onCheckedChange = { agent.updateAutoApprove(it) },
                title = "閸忓秶鈥樼拋銈嗗⒔鐞?,
                summary = if (agent.autoApprove) "瀹搞儱鍙块惄瀛樺复鐠烘埊绱濇稉宥呭晙闁劖娼梻顔荤稑" else "濮ｅ繑娼?shell / 閸愭瑦鏋冩禒鍫曞厴閸忓牆鑴婄涵顔款吇",
            )
            FieldRow(
                title = "閺堚偓婢舵艾浼愰崗鐤枂閺?,
                value = agent.maxRounds.toString(),
                hint = "娑撯偓鏉烆喖顕拠婵嬪櫡閸忎浇顔忔潻鐐电敾鐠嬪啰鏁ら崙鐘愁偧瀹搞儱鍙块敍? ~ 24閿?,
                onChange = { v -> v.toIntOrNull()?.let { agent.updateMaxRounds(it) } },
            )
            FieldRow(
                title = "閸涙垝鎶ょ搾鍛閿涘牊顕犵粔鎺炵礆",
                value = agent.shellTimeoutMs.toString(),
                hint = "閸楁洘娼?shell 閺堚偓婢舵俺绐囨径姘畽閿涘矁绉撮弮鏈电窗鐞氼偄宸遍崚鍓佺波閺?,
                onChange = { v -> v.toIntOrNull()?.let { agent.updateShellTimeout(it) } },
            )
        }

        // 闁板秶鐤嗛弬鍥ㄣ€傛稉宥呭晙閸︺劏顔曠純顕€鍣烽棁鎻掑毉閿涙.txt / User.txt / main.txt 閺勵垰绨查悽銊ㄥ殰瀹歌京娣幎銈囨畱鎼存洖鐪伴柊宥囩枂閿?        // 閻劍鍩涢崣顏呮暭"娴滅儤鐗?鏉╂瑤绔存い鐧哥礄閸愭瑨绻?ag.txt閿涘绱濋崗鏈电稇娑撯偓瀵板铔嬫禒锝囩垳闁插瞼娈戞妯款吇閸婄鈧?        SectionTitle("娴滅儤鐗?)
        SettingsCard {
            val person = san.ci.agent.AgentPrompt.persona(AgentDocs.read(ctx, AgentDocs.AG))
            ArrowPreference(
                title = "娴滅儤鐗哥拋鎯х暰",
                summary = if (person.isBlank()) {
                    "鏉╂ɑ鐥呴崘?閳ユ柡鈧?閻愮绻橀崢璇插晸鐎瑰啰娈戠拠顓熺毜閵嗕胶袨閸涚鈧浇顕╃拠婵囨煙瀵?
                } else {
                    person.lineSequence().firstOrNull().orEmpty().take(48)
                },
                onClick = { editing = AgentDocs.AG },
            )
        }

        SectionTitle("鐠囧瓨妲?)
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    "璺?鏉╂瑤绔存い闈涘涧閼宠姤鏁兼禍鐑樼壐閿涙稑绨虫惔褎褰佺粈楦跨槤閵嗕胶骞嗘晶鍐︹偓浣瑰房閺夊啴銆嶉柈鐣屾暠鎼存梻鏁ょ紒瀛樺Б閵嗕繐n" +
                        "璺?娴滅儤鐗告导姘閸︺劎閮寸紒鐔稿絹缁€楦跨槤閻ㄥ嫭婀亸鎾呯礄缁毖勫皭閻偓閵嗗瞼骞囬崷銊ｂ偓宥夊亝娑撯偓濞堢绱氶敍灞炬暭鐎瑰奔绗呮稉鈧崣銉ㄧ樈閻㈢喐鏅ラ妴淇搉" +
                        "璺?shell 閹稿缍嬮崜宥嗘付妤傛ɑ娼堥梽鎰⒔鐞涘矉绱皉oot 閳?su閿涘hizuku 閳?adb閿涘苯鎯侀崚娆忓涧閼崇晫顫惔鏃傛暏閼奉亜绻侀惃鍕煓缁犱究鈧?,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(text = "闁插秶鐤嗘稉娲帛鐠?, onClick = {
                        AgentDocs.ordered.forEach { AgentDocs.write(ctx, it, AgentDocs.default(ctx, it)) }
                    })
                }
            }
        }
    }
}

/* ---------------- 閺傚洦銆傜紓鏍帆 ---------------- */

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
            subtitle = if (dirty) "閺堝婀穱婵嗙摠閻ㄥ嫪鎱ㄩ弨? else "娣囨繂鐡ㄩ崥?Agent 娑撳绔撮崣銉ㄧ樈閻㈢喐鏅?,
            action = "娣囨繂鐡?,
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

/* ---------------- 鐏忓繘鍎存禒?---------------- */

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
