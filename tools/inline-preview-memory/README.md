# Inline preview memory lab

The lab loads one message's worth of previews into three hardware-window WebViews on an Android 12 emulator. It uses the repository's SVG streaming shell, HTML scripts and bundled Mermaid distribution. The sequence contains a long SVG with 4,000 shapes, interactive HTML with a canvas and 800 elements, and a 52-edge Mermaid graph. All three views stay mounted as the script scrolls through the message and back, matching the branch's three-preview threshold.

The baseline models commit `95a5ee08` with a software layer on each full-size WebView. The working build uses the production `ViewportSoftwareLayer` class. Both use the same width, height policy, preview documents and scroll positions. The lab uses a native scroll container instead of the full Compose chat. It isolates the software WebView rendering path and omits the rest of the chat UI, Haze, and the surrounding chat animations.

## Reproduce

Create a dedicated Android 12 x86_64 emulator with a hardware-accelerated window, a 1080 × 2400 display, 480 dpi, and three-button navigation. Put `adb` on PATH and point `ANDROID_HOME` to an SDK that has a platform JAR and Build Tools. `LAB_ANDROID_JAR` and `LAB_BUILD_TOOLS` can override the default SDK paths. A JDK, Python 3, and ripgrep are also required.

```bash
work=$(mktemp -d)
tools/inline-preview-memory/build.sh 95a5ee08 "$work/base"
tools/inline-preview-memory/build.sh working "$work/after"

tools/inline-preview-memory/run.sh emulator-5554 baseline "$work/base/preview-lab.apk" "$work/base-1"
tools/inline-preview-memory/run.sh emulator-5554 current "$work/after/preview-lab.apk" "$work/after-1"

python3 tools/inline-preview-memory/report.py --baseline "$work/base-1" --current "$work/after-1"
python3 tools/inline-preview-memory/model.py --resident
```

Each run installs the lab APK, starts a fresh empty activity for the PSS control, then starts a fresh process for the mixed scene. It records six settled frames and samples the already allocated ARGB bitmap(s) via Android's drawing-cache API. It also captures app and WebView renderer PSS via `dumpsys meminfo`. The report uses per-run maxima and the median of those maxima when given several result directories per build. PSS includes the process working sets and is measured independently of the bitmap allocations.

Add `--pixels` to compare the preview area in the six screenshots with Pillow, excluding system bars and lab chrome. The runner also checks click and drag in the HTML preview, HTML state after scrolling out and back, and three updates to the streaming HTML shell. SVG feeds three progressively taller documents to the real SVG shell. Height reports are written to `preview.log`.

The offline model replays the same nominal geometry with Android 12's full-view ARGB_8888 allocation rule and the new viewport bounds. On Linux, `--resident` also allocates the buffers, touches every page, and reads the mappings' RSS from `/proc/self/smaps`. The simulated bitmap RSS is 27.68 MiB at baseline and 6.76 MiB with the clipped layers, or 24.41% of baseline. This covers bitmap allocations alone. [AOSP Android 12 View source](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/view/View.java#L21786)
