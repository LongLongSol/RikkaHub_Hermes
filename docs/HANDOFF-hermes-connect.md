# RikkaHub × Hermes 交接文档

> 面向接手这条线的另一个 AI。更新于 2026-12-10，代码基线见 `git log`（`feat/hermes-connect`，已出 0.13.4 包、未真机验收；分支已推到 fork `LongLongSol/RikkaHub_Hermes`）。
> 本文是这条线唯一的交接说明。读到与代码不一致的地方，以代码为准，并把本文改对。

> **边界**：本文只覆盖 RikkaHub 客户端这条线。反代池 / magpie / Hermes 主模选型属于另一条线（见 `~/longstation/docs/research/k54|k55`），**不要在这个仓库或这条线里动它们**；这边需要模型时，只关心「RikkaHub 调 Hermes 网关」这一层。

---

## 0. 一页速览

- **在做的事**：把 RikkaHub（Kotlin + Compose 的 Android 聊天客户端）改造成 LongStation / Hermes 的**内核实客户端**，用原生 JSON-RPC over WebSocket 对接 Hermes 网关，而不是走 OpenAI 兼容的 chat completions。
- **当前阶段**：登录链路已通（应用内 WebView + 回环回调 + PKCE），引导页动效与设置结构定稿；**抽屉底部的助手切换托盘已在 0.13.1–0.13.4 收敛**（形态见 §9.1），模型选择改为按会话。0.13.4 已出包，等真机验收。
- **仓库**：`/home/ants/longstation/F/rikkahub`，分支 `feat/hermes-connect`，**未 push**（上游只接受 collaborator 提 PR，贡献走 issue；第二阶段定制不再提 PR）。
- **出不了包的地方别试**：编译只能在 `cn-0`；`cn-1` 有物理反编译守护（见 §6）。

---

## 1. 产品与技术定位

| 项 | 值 |
|---|---|
| 应用 | RikkaHub fork，`me.rerere.rikkahub`，debug 变体加后缀 `.debug.hx`（可与上游包并存） |
| 版本 | 0.12.9 / versionCode 1209（`app/build.gradle.kts`） |
| 目标网关 | `https://hermes.ants.ink`（Hermes dashboard + JSON-RPC） |
| 身份 | Keycloak（自有 realm），客户端用 OAuth2 授权码 + PKCE |
| 传输 | WebSocket 原生 JSON-RPC（Bot Chat）；凭据握手走 dashboard 的 `/auth/native/*` |
| 服务端 | Hermes Agent 本体，只读参考，不在这条线里改（除非明确要求） |

**为什么不用更省事的 chat completions**：Hermes 的能力面（会话、任务、MCP、记忆、账户）只暴露在原生 RPC 上；走兼容层只能拿到纯对话。

---

## 2. 协作约定（硬规则，别自己放宽）

- **一 agent 一 worktree 一分支**。并行时文件不重叠；同一 worktree 绝不允许两个写 agent。
- **提交可以随手做，push / 建 PR / 合并 main 一律先问用户。** 全部工作留在 `feat/hermes-connect`。
- **提交信息**：简短中文，不带英文 `type/scope` 前缀；作者 `git管理 <ants@LongHome>`（本会话里也有用 `珑` 的，保持一致即可）。
- **不动 `master`**，不主动 rebase 主线。
- **构建、打包、跑 Gradle 只在 `cn-0`**；`jp-1` 只做编排，`cn-1` 已被物理封禁（§6）。
- **交付物只有一个权威版本**：版本号递增、旧包不删但不再改动；README 与 APK 同目录、同哈希。
- 子 agent（agy / codex）的调用方式见 `~/longstation/AGENTS.md` §8.1–8.2，**照抄，不要凭记忆改参数**。

---

## 3. 代码地图

### 3.1 登录 / 凭据

| 文件 | 职责 |
|---|---|
| `app/src/main/java/me/rerere/rikkahub/data/hermes/auth/HermesPkceAuth.kt` | PKCE 生成、换码 `POST /auth/native/token`、刷新 `POST /auth/native/refresh`。**两者都是 JSON body**（服务端是 FastAPI Pydantic，发 FormBody 必 422） |
| `.../auth/HermesLoopbackListener.kt` | RFC 8252 回环监听：独立 accept 线程 + 固定小线程池，空闲 300ms 回 204，backlog 16，`CompletableDeferred` 保证单连接拿下回调 |
| `.../auth/HermesWebViewAuthPolicy.kt` | 判定哪些 URL 留在 WebView、哪些甩系统浏览器 |
| `.../auth/HermesPkceTokenStore.kt` | 登录态的**单一真相源**：Keystore AES-256-GCM 加密 + SharedPreferences（`hermes_pkce_tokens_v1`），按网关 ID 分槽，启动即从磁盘 hydrate，写/刷/登出都同步 `sessionState` 与 `version` |
| `.../auth/HermesPkceModels.kt` | `HermesPkceToken` / `HermesAuthSessionSnapshot` / `HermesResolvedAuthStatus` 三个数据模型 |
| `ui/pages/onboarding/v3/HermesWebViewAuthOverlay.kt` | 应用内登录 WebView（`shouldOverrideUrlLoading` + `onPageStarted` 双钩截 `127.0.0.1/callback`） |

### 3.2 引导页 v3

目录 `ui/pages/onboarding/v3/`，共约 4200 行：

| 文件 | 职责 |
|---|---|
| `OnboardingScreen.kt` | 页面骨架、步骤（01 网关定位 / 02 身份核验） |
| `OnboardingComponents.kt` | 表单字段、凭据行、握手状态卡片（`HandshakeStatusPanel`）、错误面板 |
| `StructuralGrowthCanvas.kt`（1129 行） | 结构生长/脉冲条动画；`StructuralTelemetryBar` 是 v3 初版原样搬来的 16 段脉冲条 |
| `OnboardingMotionStateMachine.kt` | 波次节拍状态机：至少三波、波未结束不进主屏 |
| `OnboardingTransitionHost.kt` | 进主屏的衔接动画（整屏右移，主屏在下层露出） |
| `OnboardingStrings.kt` | 全部文案常量，中文集中在这里 |
| `OnboardingValidator.kt` | 网关 URL / 用户名 / 密码校验 |

### 3.3 抽屉与设置

| 文件 | 职责 |
|---|---|
| `ui/pages/chat/ChatDrawer.kt`（约 2760 行） | 左屏抽屉：会话列表、底部助手胶囊、展开候选块、Bot Chat 入口 |
| `ui/pages/chat/ChatDrawerVM.kt` | 抽屉状态、助手解析与持久化、下拉刷新入口 |
| `data/hermes/HermesProfileDirectory.kt` | Hermes profile 目录与当前 profile |
| `ui/pages/setting/SettingPage.kt` | 设置首页：账号、`管理你的Hermes档案`、`新建你的助手和档案` |
| `ui/pages/assistant/AssistantFlattenedDetailPage.kt` + `detail/AssistantGeneralPage.kt` + `detail/AssistantCreatePage.kt` | 助手七分段全部摊平成独立页面（旧的 `AssistantSheet.kt` 已删） |

---

## 4. 已经跑通的关键链路

### 4.1 登录

1. 用户在引导页填网关地址 → 点「登录」；
2. 起 `HermesLoopbackListener` 绑 `127.0.0.1:<随机端口>`；
3. 打开应用内 WebView 加载 dashboard 的 OAuth 授权页；
4. 授权后 dashboard 302 到 `127.0.0.1:<port>/callback?code=…`；
5. `shouldOverrideUrlLoading` / `onPageStarted` 任一钩到即中止导航、取 code；
6. `POST /auth/native/token`（**JSON**：`{code, code_verifier}`）换 access + refresh；
7. 失败重试用 `/auth/native/refresh`（**JSON**：`{refresh_token, provider}`）——曾经打错端点到 `/auth/native/token`，已修。

### 4.2 Bot Chat（原生 RPC 会话）

- `find` 用 `include_hidden=true`；`create` 用 `source="gui"` + `hidden=true` + `follow_profile_config=true`。
  - `source="bot-chat"` 会被服务端拒绝（允许集合是 `cli|tui|gui|acp|tool|oneshot`，回 4001）；
  - 兜底的 `POST /api/sessions` 在 dashboard 上不存在（405）。
- 抽屉找助手不写死名字，按「珑 → 当前已绑 → default profile → 任意」回退。

### 4.3 助手去重

- **一个 Hermes profile 只对应一个助手实体**，以 profile 为唯一键同步（就地更新，不再按 id 新建）。
- 历史遗留的重复项一次性收敛：保留有会话绑定的那条。
- 显示名优先取 profile 的 bot 标题，其次助手自定义名。

---

## 5. 设计不变量（用户明确要求过，改动前先确认）

1. **加载必须一波一波，至少三波**；即使连接在第三波中途完成，也要等这一波走完才进主屏。
2. **脉冲条用 v3 初版那套**（16 段、波头自左向右、波峰抬高变亮），不要自创滚动条/进度条。条内**不写字**。
3. 握手期**整块替换凭据行**（卡片形态：左阶段词、右「握手中」、下脉冲条），不弹窗、不额外占位；上面那行标签保持静态。
4. **输入框固定不跳**；校验提示以浮窗形式出现在输入框上方，解释性文字尽量少。
5. 抽屉：只有右侧小箭头能展开；其余位置点了进 Bot Chat；候选行**不要勾**、行高与普通行一致、行尾「…」菜单；候选块**只占内容列宽度**，右侧不绘制。
6. 设置：区块标题 `管理你的Hermes档案`，末尾一栏 `新建你的助手和档案`。
7. 平板端搜索栏已经对了，**不要动**；`提供商` 页是空的但**保留**。
8. **助手只能有一个「珑」**（码点 U+73D1）。

---

## 6. 构建与交付流水线

### 6.1 机器角色

| 机器 | 角色 |
|---|---|
| `jp-1`（本机） | 编排、脚本、放包、上传网盘。**不要在这里跑 Gradle/NDK** |
| `cn-0`（Windows + WSL） | **唯一构建机**，槽位目录 `/home/antssos/rikkahub-slot2`，sshd 2220 经 cn-1 |
| `cn-1` | relay / SecretBroker / Keycloak。**物理禁编译**：`longstation-no-build-guard.service` 每 5 秒扫 `/proc`，命中 `gradlew|GradleDaemon|kotlinc|aapt2|sdkmanager|emulator` 即 SIGKILL；`user.slice` 上限 1000M |

### 6.2 一条命令构建

```bash
cd /home/ants/longstation/F/rikkahub && bash /home/ants/.hermes/scripts/rk-loop.sh --slot 2
```

- **必须带 `--slot 2`**（命令行参数，不认环境变量）。
- 脚本把工作树打包传到 cn-0 再编；日志落在 `/home/antssos/.local/state/rk-loop-slot2/build.log`（cn-0 侧）。
- **判定成败不要接 `| tail`**：管道会吞掉 Gradle 退出码。重定向到文件、另取 `$?`。
- 取编译错误：`grep -E '^e: ' <build.log>`（cn-0 侧，经 `ssh cn-0 'wsl -e bash -lc "…"'`）。
- **正在编译时不要 `git merge`**：脚本先把工作树打成 tar，这期间合分支会让构建机拿到半新半旧的源码。

### 6.3 单测

```bash
:app:testGithubDebugUnitTest :ai:testDebugUnitTest
```

统计解析 `app/build/test-results/testGithubDebugUnitTest/*.xml` 与 `ai/build/test-results/testDebugUnitTest/*.xml` 的 `tests/failures/errors/skipped`。**基线 1053（app 655 + ai 398，1 skip）**，低于这个数就是测试没编进去。

### 6.4 出包与交付

1. cn-0 侧把 `app-github-universal-debug.apk` 拷到 `C:/Users/ants/rk-vXXXX.apk`（WSL 里就是 `cp` 到 `/mnt/c/Users/ants/`）；
2. **直接从 cn-0 写云盘，不要 scp 回 jp-1**：cn-0 的 Windows 侧挂着 Google Drive（`G:\我的云端硬盘`），用 PowerShell `Copy-Item 'C:\Users\ants\rk-vXXXX.apk' 'G:\我的云端硬盘\A_LongHome\disk\apk\rk-vXXXX.apk'` 落盘即可。WSL 里看不到 G:（只挂了 C:），`\\wsl.localhost\...` 这条路也不通，所以走「WSL → C: → G:」两跳本地拷贝。67 MB 走 mesh 要十几分钟，绕 jp-1 纯属浪费；
3. 同目录写 `README-vX.Y.Z.md`：是什么、怎么装、**md5 + sha256**；
4. jp-1 侧复核：`rclone md5sum gdrive:A_LongHome/disk/apk/rk-vXXXX.apk` 与本地/Windows 侧哈希一致，`rclone lsjson --hash` 确认对象已在远端；
5. 取链接：`rclone link gdrive:A_LongHome/disk/apk/<file>`（或 `lsjson` 里的 `ID` 拼 `https://drive.google.com/file/d/<ID>`）；
6. **>10 MB 一律走网盘**，只有小文件（README、截图小图）才 scp。

---

## 7. 版本台账

| 版本 | 内容摘要 | 字节 | md5 |
|---|---|---|---|
| 0.12.1 | 换码/刷新改 JSON | 67,617,020 | `9205bf314d988c121ae037cc9c9c2adc` |
| 0.12.2 | 回环监听器重做（并发与超时） | 67,624,920 | — |
| 0.12.3 | 应用内 WebView 登录 | 67,679,624 | `138b2273671229ff90aba595336fe431` |
| 0.12.4 | 设置摊平、Bot Chat 修复 | 67,732,760 | `e032bf0280901b2402a00542679fcdd7` |
| 0.12.5 | 助手按 profile 去重 | 67,757,292 | `9995e8333f51fb95d1ef02a5b6c37e6f` |
| 0.12.6 | 抽屉底部合并、设置新建入口 | （未单独出包） | — |
| 0.12.7 | 握手搬进凭据行、搜索栏合拢 | 67,779,784 | `8d1ea47e75bf52984af482cdcd30f0d5` |
| 0.12.8 | 脉冲条回到 v3 原版、抽屉候选收紧 | 67,782,260 | `a1c807d2ab735039877af3d3fe0a27e0` |
| 0.12.9 | 握手卡片整块替换凭据行、候选块宽度收到内容列、左栏下拉刷新 | 67,795,704 | `1650f5b0a5f4df3c3bccb5013c6cd74b` |
| 0.13.0 | 抽屉底部合成助手切换托盘（候选与当前助手行同容器同色同宽）、引导页删掉「凭据已验证」停留 | 67,793,072 | `728bb2df48ec0a67405a13e113e3abcd` |
| 0.13.1 | 托盘固定三栏 + 深色 `#302921` 容器色 + 下拉刷新带 profile；模型选择改为按会话（`config.set` 会话级覆盖、草稿建会话后补发） | 67,815,376 | `4f3413e0688816018e07719dd5c16073` |
| 0.13.2 | 托盘改左下浮层（只占内容列）+ 胶囊圆角 + 列表底部留白 | 67,816,244 | `79afba54ceca7872f4eecb6c2293a8e5` |
| 0.13.4 | 托盘只认服务端真实 profile（清理幽灵档案 + `hermesValidProfileKeys` 持久化）、候选栏含自己、三点直达设置页 | 67,816,996 | `e36561d7d9e6f6a05061832697f226d1` |

> 0.13.3 未交付（单测抓到新 settings 字段漏注册持久化层，直接跳 0.13.4；网盘上那份已删）。

0.12.9 的 APK：`https://drive.google.com/file/d/1EkNMyYXM61CqN4-QhZbM0gIpCfkCCUj-`
0.12.9 的 README：`https://drive.google.com/file/d/1Ps0SE2aVU1zblZLWGwVIXDYppmCFjauh`

0.13.0 的 APK：`https://drive.google.com/file/d/1so9pURhVpUwaz8_kHBdOggiAQjC8YMjr`
0.13.0 的 README：`https://drive.google.com/file/d/1nUy5hHBBCPZWD5mstk0Xwb55KzjkuI-9`

0.13.4 的 APK：`https://drive.google.com/open?id=1fbACup45xw2lkAIYrlBTqHBg1hcosY1c`
0.13.4 的 README：`https://drive.google.com/open?id=1MyHbwfZrAhlYQ1hUw2JBCxmExCK3YkFq`

---

## 8. 已知坑（踩过，别再踩）

### 8.1 登录链路

- **HTTP 422「未能收到回传凭据」**：客户端发 FormBody，服务端要 JSON。换码和刷新两个端点都是 JSON，且刷新在 `/auth/native/refresh` 不在 `/auth/native/token`。
- **`ERR_CONNECTION_TIMED_OUT`（不是 refused）**：Chrome 会预连接，`readLine()` 等 3 秒抛 `SocketTimeoutException` 没被捕获 → 整个等待中止、端口关闭 → backlog（当时 4）被预连接塞满 → 真回调的 SYN 被内核静默丢弃 → 浏览器 30 秒后报 timed out。现版本：独立 accept 线程 + 线程池 + 空闲 300ms 回 204 + backlog 16。
- WebView 不共享系统 Cookie / 密码填充，每次要手输；自签证书会白屏（我们的网关是真证书）。

### 8.2 编译期

- **`AnimatedVisibility` 作用域**：在同时存在 `ColumnScope` 与 `BoxScope` 的嵌套里直接调用会报「不能带隐式接收者调用」。用全限定名 `androidx.compose.animation.AnimatedVisibility(...)` 消歧。
- 搬老代码只搬函数体容易漏 import（`Canvas`、`fillMaxWidth`、`CornerRadius` 之类），搬完先对一遍 import。

### 8.3 抽屉底部托盘（改过五个版本才收敛）

- **症状看起来像绘制问题，根因永远先查布局占位**：底色看不出边界、看起来「压着对话」「越界」「右侧选项被挡住」，这几轮全是同一类错误——托盘被放进底部某个 `Row`/`Column` 里当子元素，展开时长高就把整行/整列的布局高度吃掉，右侧或身后内容跟着被挤没。判据：把它画在哪，跟它占了多大地方，是两件事。
- 收敛后的形态：底部只有恒定 60dp 的胶囊 + 右下角设置按钮；展开的候选是 `BoxWithConstraints` 里 `align(BottomStart)` 的浮层，宽度按内容列算（`maxWidth - 左右内边距 - 设置列 - 间距`），浮层之外不绘制、不占位、不拦点击；列表靠 footer 里的 60dp `Spacer` 留白，最后一条能滚出来。
- 形状与配色：`RoundedCornerShape(DRAWER_ASSISTANT_ROW_HEIGHT / 2)`（收起正胶囊、展开同半径），深色 `#302921`、浅色 `surfaceContainerHigh`。
- 别再回到「整行一起长高」的写法，哪怕它在截图里看着没问题。

### 8.4 子 agent（agy / codex）

- 命令形态见 `~/longstation/AGENTS.md` §8.2。要点：
  - `agyt -s <slot> -m <gear>`，**不能加 `HOME=` 前缀**（否则「未知账号」、任务不启动）；
  - 续接直接调二进制：`env HOME=<槽位home> agy --model gemini-4-neon-high --dangerously-skip-permissions --continue -p …`；
  - 带档位的 slug 不能再传 `--effort`（参数冲突，任务不启动）；
  - `--continue` 秒退 `error: interrupted`（EXIT=1、输出 0 字节、工作树干净）= 会话坏了，去掉 `--continue` 新开；
  - 判活 `pgrep -f '/agy --model'`（`pgrep -f 'agyt -s'` 恒为 0），杀人按 PID，别 `pkill -f`（会杀掉命令行里带该串的自己）。
- 任务书正文第一行写编号（`# k50：…`），它就是 `/proc/<PID>/cmdline` 里的进程指纹。
- 任务书必须写：**允许改的文件范围 / 禁止清单 / 不编译不跑 Gradle 不 push / 逐条 PASS-FAIL-UNVERIFIED 带 file:line**。

---

## 9. 未完成 / 未验证

### 9.1 助手切换托盘（已收敛，0.13.4）

0.13.0 真机反馈的四个观感问题（无容器感、两行平级、收起时列表位移、箭头不像托盘的一部分）加上后续三轮真机反馈，在 0.13.1–0.13.4 里全部改完，形态定稿：

- 左下浮层：底部栏恒定 60dp 胶囊 + 右下角设置按钮；展开的候选是 `BoxWithConstraints` 里 `align(BottomStart)` 的浮层，宽度只占内容列，右侧「…」和设置列不绘制、不占位、不拦点击。
- 固定三栏：候选区 2 栏（超出内部滚动）+ 当前选中行 1 栏钉底。
- 候选栏 = 服务端真实 profile 全量，**包含当前这个**；底部那一行是「当前选中」的展示位，不是列表项。
- 形状：`RoundedCornerShape(行高/2)`，收起是正胶囊、展开同半径；深色 `#302921`、浅色 `surfaceContainerHigh`。
- 候选行的三个点 = 直达该助手设置页（原来的「编辑 / 切换助手」下拉菜单已删）。

排查顺序的教训写在 §8.3：先查布局占位，再怀疑绘制。

### 9.2 其它未完成

- **0.13.4 尚未真机验收**：真机验收由用户本人做（装包、复现、反馈）。不要自行跑设备测试。
- **真机待验的三处**：`my` 幽灵档案是否消失、候选栏是否只剩真实 profile、三点是否直达设置页；另外「有效 profile 键集合」的写盘→重启读回→过滤生效这条链只做过静态核对，重启一次才能确认。
- **按会话换模型**（0.13.1 引入）仍未连真网关实测。
- **worktree 已收束**：只剩主树 `/home/ants/longstation/F/rikkahub`（`feat/hermes-connect`）和 `wt-cron`（`ui/hermes-cron`，最新 `10ab477e`，**未合入**，动手前先确认归属）。已删的 worktree：`wt-k30v1`、`wt-k30v2`、`wt-k37`、`wt-k38`、`wt-k41`、`wt-models`（后者内容已合入）。
- 本地仍留有未合入分支：`exp/height-only`、`feat/k30v1-onboarding`、`feat/k30v2-onboarding`、`ui/hermes-cron`、`wip/codex-m3-partial`、`pr/inline-preview`。
- 桌面端的搜索栏合拢动画在平板上是否与手机完全一致，只有手机侧确认过。

---

## 10. 接手时先做这四件事

1. `cd /home/ants/longstation/F/rikkahub && git log --oneline -15` —— 看清最近改了什么；
2. 读 §5 的设计不变量，再读 `ui/pages/onboarding/v3/OnboardingComponents.kt` 与 `ui/pages/chat/ChatDrawer.kt` 里对应函数；
3. `git worktree list` 对一眼，确认没有第二个写 agent 在同一棵树；
4. 任何改动走 §6 的构建流水线，出包前核 md5，交付时给 APK 与 README 两条链接。