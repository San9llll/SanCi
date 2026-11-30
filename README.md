# Nakour 复刻工程

旧项目 `nakour`（SanCi 1.11.0）搁置太久，这里按原工程重建了一份**界面完全一致**的工程：
UI 代码、主题、玻璃拟态组件、49 张背景资源、五套图标 PNG 全部原样保留，包名也保持一致。

## 身份信息

| 项 | 值 |
|---|---|
| namespace / applicationId | `san.ci` |
| versionName | `1.11.0` |
| versionCode | `111` |
| 启动图标 | `app/src/main/res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png`（48–192px 五档） |
| minSdk / targetSdk / compileSdk | 26 / 28 / 37 |

> 注意：debug 包的 applicationId 会自动加 `.debug` 后缀（`san.ci.debug`），和旧版不是同一个包名。
> 要覆盖安装旧版，**必须编 release**——release 用 Android 默认调试签名，不需要额外 keystore。

## 构建

编译全部在 GitHub Actions 上完成，本地不需要 JDK / Android SDK：

```bash
gradle clean assembleRelease --no-daemon
```

CI：`.github/workflows/build-apk.yml` → 产物 `app/build/outputs/apk/release/app-release.apk`。

## 界面结构（原样保留）

- `ui/shell/AppShell.kt`：外壳，导航栏 / 侧栏 / 页面切换动画
- `ui/home/HomeScene*.kt`：主场景、时钟、状态、背景涟漪
- `ui/theme/`：配色、壁纸取色、内置背景、主题偏好
- `ui/component/`：GlassCard 玻璃卡片、悬浮底栏、指示器开关、对话框
- `ui/settings/`：设置、主题、关于、侧栏设置
- `ui/terminal/`：终端页（依赖 `jniLibs/arm64-v8a/libnakourterm.so`）
- `ui/splash/`：启动 / 引导页

## Agent（1.12.0 重建）

入口：主页「快捷入口 → Agent」、设置页「Agent」。

- **配置即文件**：`filesDir/agent/` 下的 `main.txt`（底座提示词）、`A.txt`（环境）、
  `User.txt`（授权项）、`ag.txt`（人格）。改完存盘，下一句话就生效。
- **提示词装配**：底座 → 运行环境 → 用户授权 → 人格 → 工具纪律（写死）→ 当前时间，见 [docs/AGENT.md](docs/AGENT.md)。
- **模型**：OpenAI 兼容 `/chat/completions`，SSE 流式，`tool_calls` 增量累积；
  默认 DeepSeek，可在设置里换任意兼容端点（密钥只存本机）。
- **工具**：`shell`（root / Shizuku / 普通三层）、`list_dir`、`read_file`、`write_file`；
  默认逐条确认，可在设置里开「免确认执行」。
- **会话**：`filesDir/agent/session.json`，切页不丢；最多 8 轮工具循环。

## 说明

- `sys.FloatingBallService` 在清单里声明但原仓库就没有对应实现，属于历史遗留，不影响编译。
- `app_name` 由 `build.gradle.kts` 的 `resValue` 按构建类型生成（release = `SanCi`，debug = `SanCi·调试`）。
