# SanCi Agent 设计（1.12.0 重建）

这份文档记录 Agent 部分的**结构、数据流和边界**。代码在 `app/src/main/java/san/ci/agent/` 与
`app/src/main/java/san/ci/ui/agent/`。

---

## 1. 四份配置文件

Agent 的行为不是写在代码里的，而是**写在文件里**，用户随时能改。
全部落在 `filesDir/agent/`，文件名与早期文档一致：

| 文件 | 作用 | 谁改 |
|---|---|---|
| `main.txt` | 底座提示词：它是什么、在哪个产品里 | 用户 |
| `A.txt` | 环境事实：权限模式、系统版本、设备、内存、储存 | 用户（首次按真机生成） |
| `User.txt` | 授权项：成年 / R-18 / R-18G / 政治敏感 / 免责承诺 | 用户 |
| `ag.txt` | 人格：说话的样子 | 用户 |

**文件就是唯一事实来源。** 每次开口前重新读一遍，改完下一句话生效，不需要重启。

`A.txt` 首次生成时现读当前设备（`Build.*` + `ActivityManager` + `StatFs`），
不会把文档里那台 OnePlus13 硬编码进去 —— 换机之后配置自己跟上。

## 2. 提示词装配

`AgentPrompt.build()` 的拼接顺序：

```
main.txt（底座）
  → ## 运行环境      （A.txt 原文 + 当前实际权限）
  → ## 用户授权      （User.txt 解析成「已启用 / 未启用」两段）
  → ## 人格          （ag.txt 里"人格："之后的内容）
  → ## 你可以用的工具
  → ## 工作纪律      （代码写死，用户改不了）
  → ## 现在          （时间 / 设备 / 系统）
```

两个刻意的选择：

- **工具纪律放最后**。模型对结尾的指令最敏感，"不许骗、破坏性操作先问"这类硬约束不能放中间。
- **实际权限单独写一行**。`A.txt` 里可能写着 `Root/ADB/Null`（三种模式的枚举），
  但当前真实拿到的是 `Privilege.level()` 的结果 —— 不告诉它真话，它就会以为自己是 root 从而瞎试。

授权项解析容错：全角方括号 `［true］` 和把 `true` 拼成 `ture` 的写法都认，
用户手改文件不会因为一个括号让整行失效。

## 3. 模型接入

`LlmClient` 走 OpenAI 兼容的 `/chat/completions`：

- `stream: true`，按 SSE 逐块读，正文边读边回显（`onDelta`）
- `tool_calls` 按 `index` 累积 —— 流式返回会把 arguments 切成很多碎片
- 默认端点 `https://api.deepseek.com/v1`，默认模型 `deepseek-chat`，可在设置里换任意兼容网关
- 没用 okhttp：工程原本没引它，`HttpURLConnection` 够用，少一个 CI 上可能出问题的依赖

## 4. 工具

八个，参数和说明见 `AgentTools.promptDoc()`（会原样拼进 system prompt）。

| 工具 | 参数 | 说明 |
|---|---|---|
| `shell` | command | 在**内置终端**里执行；需要时自动升 root/Shizuku |
| `list_dir` | path | 目录列表 |
| `read_file` | path, max_bytes? | 读文本 |
| `write_file` | path, content, append? | 写/追加文件 |
| `list_apps` | query?, include_system?, limit? | 列应用、按名称或包名搜 |
| `open_app` | package | 打开应用 |
| `web_search` | query, count? | Bing 搜索（标题/链接/摘要） |
| `read_image` | path, inline? | 图片元数据，可选 base64 |
| `image_gen` | prompt, size? | 调生图接口，结果**直接画在对话里** |

### 4.1 生图 API 契约

`image_gen` 只依赖一个 OpenAI 兼容端点，默认跟聊天共用 `baseUrl`/`key`，也可以在设置里单独配。

```
POST {imageBaseUrl or baseUrl}/images/generations
Authorization: Bearer {imageApiKey or apiKey}
Content-Type: application/json

{
  "model": "gpt-image-1",
  "prompt": "雨夜的霓虹街道，赛博朋克，广角",
  "n": 1,
  "size": "1024x1024"
}
```

响应两种都认：

```jsonc
// 1) 直接给 base64（gpt-image-1 / 多数兼容网关）
{"data":[{"b64_json":"iVBORw0KGgo..."}]}

// 2) 给链接（dall-e-3 / 部分网关）—— 会先下载到本地再显示
{"data":[{"url":"https://.../img.png"}]}
```

落盘位置：`filesDir/agent/images/gen_<时间戳>.png`。
界面拿到路径直接 `BitmapFactory.decodeFile` 画出来；同时引擎会先插一条「正在生成图片…」的占位气泡，
回来原地替换成图片 —— 看起来就是实时的，不是等完才出现。


**执行通道**（`AgentShell`）：命令先写成脚本文件再执行，避免 `su -c "..."` 的转义地狱。
内置环境存在时脚本头部导出 `PREFIX/HOME/PATH/LD_LIBRARY_PATH`，所以哪怕走 root（干净的 sh），
`python`/`git`/`pkg` 也照样能用。**不会启动用户的 Termux**。

## 4.5 安全闸（`AgentGuard`）

三档，在引擎里、工具执行**之前**判定：

| 档 | 例子 | 行为 |
|---|---|---|
| Deny | `mkfs`、`dd of=/dev/block`、`fastboot flash`、`rm -rf /`、写 `/system` `/vendor` `/boot` `/data/system` | 永远不执行，把理由回给模型 |
| Confirm | `rm`、`pm uninstall`、`chmod -R`、`reboot`、`settings put`、写 `/data/data` | 即使开了免确认也要问用户 |
| Allow | 其他 | 按「免确认」设置走 |

提示词里另有一条：**被拒绝时换做法，不许用等价命令绕过**。


超时与截断：

- shell 单条默认 60s（`AgentPrefs.shellTimeoutMs`），超时强制结束并告知模型
- 单次输出默认截断到 12k 字符，超了回 `[已截断]`，避免一次 `dmesg` 把上下文撑爆

## 5. 多轮循环

```
user 一句话
  → 请求模型（带 tools）
  → 模型直接回答 → 结束
  → 模型要调工具 → 逐条执行 → 结果写回 history → 再请求
  → 最多 maxRounds 轮（默认 8），到顶就停并提示用户拆小目标
```

工具执行有两种模式（设置里切）：

- **免确认**：直接跑。适合自己一个人的机器。
- **逐条确认**（默认）：每次调用先弹「允许 / 拒绝」，拒绝会把原因写回 history，
  模型能据此换方案而不是卡死。

## 6. 状态与会话

- `AgentEngine` 是单例，持有消息列表、运行状态、待确认任务 —— 跟 `SanCiBuildStore` 同一个思路：
  任务可能跑几十秒，切页不丢。
- 会话落盘在 `filesDir/agent/session.json`，存 OpenAI 格式的 history；
  界面气泡是从 history 还原的，不单独存 UI 状态，避免两边对不上。

## 7. 界面

- 入口：主页「快捷入口 → Agent」、设置页「Agent」
- 聊天页：消息列表（用户右侧 / 助手卡片 / 工具卡片可展开 / 错误红字）、
  输入框（多行、`imePadding` 跟随键盘）、运行中变「停止」
- 设置页在同一页内部切换：模型接入、执行策略、四个配置文件、重置默认

## 8. 还没做的

- 前台服务常驻（切后台后模型请求会被系统暂停）
- 会话多开与历史列表
- 工具结果的结构化展示（图片、diff）
- SanCi 自身能力的工具化（触发编译、查 CI 状态）
