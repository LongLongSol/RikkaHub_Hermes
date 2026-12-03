# 内嵌预览的内存账（Android 12）

一条消息里塞几个重预览（长 SVG、交互 HTML、Mermaid）时，RikkaHub 的聊天页会明显吃内存。
本文记录实测方法、基线数字、改了什么、以及改完之后还剩多少，结论在最后。

复现实验的脚手架在 `tools/memlab/`（debug-only 场景 + 测量脚本），原文见该目录的 README。

## 实测环境

* Android 12（API 31）x86_64 模拟器，1080×2400 @ 480dpi，3 GB RAM，SwiftShader 软件 GPU。
* 场景：一条消息里三个预览 —— 900×2600 的 SVG（4,020 个图元）、带 canvas 动画和 800 个 DOM
  节点的交互 HTML、52 条边的 Mermaid 图。
* 场景直接组合生产代码的 `HighlightCodeBlock` / `InlinePreview` / `WebView`，
  放在聊天列表同形状的 `LazyColumn` 里；只缺聊天气泡和输入框，两边都一样，比较时抵消。
* 指标：`dumpsys meminfo` 里应用进程 + 它名下所有 Chromium renderer 进程的 PSS 之和。
  每个采样都是新进程（force-stop 后重开），每个点取多次的中位数。
* `--scene empty` 测同一套壳子但不放预览，得到"地板"（WebView 代码页、Compose、应用本身）。

## 基线（95a5ee08）

| 场景 | 应用 | renderer | 合计 |
|---|---|---|---|
| empty（地板） | 190 MB | – | 190 MB |
| 三预览 mixed | 240 MB | 184 MB | **424 MB**（12 次采样，420–430） |
| 只有 SVG | 241 MB | 177 MB | 418 MB |
| 只有 Mermaid | 257 MB | 44 MB | 302 MB |
| 三个"短"预览（低于缓存上限） | 273 MB | 123 MB | 401 MB |

预览本身带来的内存 = 424 − 190 = **234 MB**，其中 renderer 占 184 MB。

同时，Android 12 上这三块高预览**根本没画出来**：

```
W View: ComposeWebView not displayed because it is too large to fit into a
        software layer (or drawing cache), needs 12309696 bytes, only 10368000 available
```

`configureInlinePreviewRendering()` 在 S/S_V2 上给每个预览 WebView 设
`LAYER_TYPE_SOFTWARE`，软件层位图按整个 view 分配；预览自然高度约 3000 px 时正好超过平台
约 10.37 MB 的上限，分配失败，Android 直接跳过这块 view —— 预览空白，但 renderer 里的文档
照样加载、照样栅格化。

## 改动

`ui/.../webview/ViewportSoftwareLayer.kt` + `WebView(softwareViewportLayer = …)`：
Android 12 上把 WebView 放进一个自绘容器，容器只把**屏幕内那一条**画进自己的 bitmap
（`getLocalVisibleRect`），WebView 本身仍按原尺寸布局（滚动、触摸、命中都不变），
`dispatchDraw` 不再让平台走 draw functor。离开屏幕时整块 bitmap 释放。

只影响 `Build.VERSION.SDK_INT in S..S_V2`，其它版本走原路径。

## 改完（同一模拟器、同一场景）

| 场景 | 应用 | renderer | 合计 |
|---|---|---|---|
| 三预览 mixed | 263 MB | 137 MB | **402 MB**（8 次采样，398–411） |
| churn（来回滚动后） | 263 MB | 139 MB | 406 MB（无增长，无泄漏） |

* 预览内存 402 − 190 = 212 MB，是基线的 **90.6%**。
* renderer 从 184 → 137 MB（**−25%**）：只画可见条之后，Chromium 不再为整块 3000 px 视口栅格化。
* 应用侧 +23 MB：基线那 23 MB 是"预览是空白"，现在位图真的存在了。
* 画面：`short` 场景（两边都能画出来）逐像素对比，平均差 1.5/255、差异像素 1.7%，
  放大 6 倍的差分图全黑 —— **渲染结果一致**，长预览从空白变成正常显示（这是修 bug，不是降质）。

## 结论：不达标，但该留

`< 30%` 做不到。原因是上限不在应用侧：**单个高 SVG 在 renderer 里就要 177 MB**，
而基线整体预览开销才 234 MB —— 一个文档就吃掉 76%。应用侧的软件层位图满打满算只有
每预览 3–12 MB，砍掉全部也到不了 30%。要做到 30% 只能改渲染模型（预览改成固定高度、
内部滚动 / 只保留一个活动 WebView 并用快照占位），那会改变预览的交互与观感，超出"不降质"的边界，
本次没有做。

该留：它把"Android 12 上高预览完全不显示"这个 bug 修掉，同时把 renderer 栅格化内存砍了 25%、
把每个预览的软件层位图从整块文档缩到可见条，渲染结果逐像素一致，单元测试与 spotless 均通过。

astra 那次 WIP（`wip/mem-astra-20261203`）方向对，但它的"27.68 MiB → 6.76 MiB（24.4%）"
只是在离线模型里算位图，且假设 27.68 MiB 的位图真的分配成功了 —— 实测平台在这三块预览上
拒绝分配，那 27.68 MiB 从未存在过，24.4% 不可复现。它的 `ClipLayer` 也依赖
`getLocalVisibleRect` 在 Compose 里的行为，没有实测支撑。

## 复现

```bash
python3 tools/memlab/measure.py --apk base.apk  --label baseline --out out/base  --scene mixed --positions 0,0.5,1 --runs 3
python3 tools/memlab/measure.py --apk after.apk --label after    --out out/after --scene mixed --positions 0,0.5,1 --runs 3
python3 tools/memlab/measure.py --apk after.apk --label floor    --out out/floor --scene empty --positions 0 --runs 2 --no-churn
python3 tools/memlab/report.py --base out/base --after out/after --floor out/floor
```

模拟器参数、场景说明、为什么用 `short` 场景做像素对比，见 `tools/memlab/README.md`。