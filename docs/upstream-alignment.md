# 与上游 3.3.4 的对齐结果

## 上游变更

共同基点为 `17739023`，`origin/master` 位于 `4a05c408`。上游在共同基点之后有六个提交。

- `6d2b2ba6` 新增 CheapAI、云彩 AI 赞助商并移除真测。
- `417545ca` 将 NaAPI 赞助商移至 MaruCode 之前。
- `3bb5cf8d` 将云彩 AI 赞助商置顶、CheapAI 排第二。
- `dfcf07dc` 将发送后滚动方式默认值改为 `FOLLOW_REPLY`，保留置顶消息选项。
- `7f0a0504` 在停止 OpenAI Realtime 听写时提交音频并等待最终转写。
- `4a05c408` 将版本升级到 3.3.4。

## 变基与去重

变基未遇到 Git 冲突。`Settings.kt` 保留了 `dfcf07dc` 的跟随回复默认值。`ChatScrollAnchorState` 继续负责发送后的滚动请求和消息置顶。

本分支的 `a3fbb8d7` 曾在界面偏好中添加快捷跳转按钮开关及其九份资源文案，`2cbcf334` 又移除了它们。变基后合并了这两个提交，消除历史中的重复开关及文案。原生 `showMessageJumper` 由 `1e3a7fd5` 引入，`4c3752fd` 将设置迁入通用偏好，`9c599ec6` 将它改为当前的分组开关。这是本次唯一去重的分支功能。

## 保留的分支功能

- SVG 和 HTML 行内预览保留无边框、无标题栏、悬浮工具按钮、透明背景、约 70% 窗口高度上限及 DOM 触摸协商。
- 保留流式 SVG 的 WebView 与 DOM 更新。HTML 通过 `ProgressiveHtml.kt` 单遍提取内容，使用持久预览壳，并按 `requestAnimationFrame` 节流上报高度。
- `WebView` 释放时延后 64 ms 调用 `destroy()`，并处理 `onRenderProcessGone`。
- 保留生成期间基于 `ChatScrollAnchorState` 的粘性跟随。`17739023` 的原生跟随依赖新布局的可见项判断底部，`dfcf07dc` 只改变默认模式。WebView 单帧增高可能将底部推出视口，粘性跟随会沿用增高前的跟随状态。
- 原分支由 `autoPreviewSvg` 同时控制 SVG 和 HTML。本次将 HTML 拆为独立的 `autoPreviewHtmlSvg` 开关，读取旧设置时沿用原有值。两个自动预览开关与 `enableCompactPreviewBorder` 一起放在 LaTeX 设置下方，覆盖现有九份语言资源。

## 验证

通过 `git diff --check`、上游范围的差异检查、源码检索及九份 `strings.xml` 的 XML 和键检查。Android 构建、单元测试和设备运行表现均未验证，未运行 Gradle。
