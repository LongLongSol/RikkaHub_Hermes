# Inline preview memory lab

The lab runs three attached WebViews in a hardware-accelerated window on a dedicated Android 12 or 12L emulator. It loads the repository's streaming SVG shell with 4,000 circles, HTML with an interactive canvas and 800 elements, and a 52-edge Mermaid graph. The final preview frames are 300 dp wide and 874, 940, and 874 dp tall. SVG grows before settling and HTML grows again during a separate streaming check.

The baseline uses the full WebView software layer. The current build uses the production `ViewportSoftwareLayer`. The lab fixes the final geometry and scroll positions across both versions to isolate the rendering change. It exercises native scrolling with a tall-preview workload. Compose placement, clipping, and chat effects need the app test below.

## Reproduce

Use a dedicated x86_64 API 31 or 32 emulator with a 1080 × 2400 display, 480 dpi, three-button navigation, and no other running WebViews. Put `adb` on PATH. Set `ANDROID_HOME` to an SDK with the API 32 platform and Build Tools 34.0.0. `LAB_ANDROID_JAR` and `LAB_BUILD_TOOLS` override these paths. The build uses a JDK and Python 3. The runner uses ripgrep.

```bash
work=$(mktemp -d)
tools/inline-preview-memory/build.sh 996c05c7 "$work/base"
tools/inline-preview-memory/build.sh working "$work/after"
diff -qr "$work/base/assets" "$work/after/assets"

tools/inline-preview-memory/run.sh emulator-5554 baseline "$work/base/preview-lab.apk" "$work/base-1"
tools/inline-preview-memory/run.sh emulator-5554 current "$work/after/preview-lab.apk" "$work/after-1"

python3 tools/inline-preview-memory/report.py --baseline "$work/base-1" --current "$work/after-1" --pixels
python3 tools/inline-preview-memory/model.py --resident
```

Use a fresh result directory for each run. Alternate build order across repeated runs and pass all directories of each version under its corresponding report option. The report compares the medians of the per-run peaks across six settled scroll positions. It shows owned bitmap allocations and the summed PSS of the lab and its WebView renderer in MiB. The 30% criterion uses peak summed PSS minus that run's empty-activity PSS. Peak sampling covers settled frames. Record a memory trace while scrolling to check transient allocations.

The runner checks SVG height reports, a click and canvas drag, JavaScript state after a scroll round-trip, and three streaming HTML updates. At each sample it checks that the same preview stays attached, with four bytes per visible pixel and zero owned bitmap bytes when fully offscreen. It checks release both when the child is removed from an attached host and when the whole host detaches. With Pillow installed, `--pixels` reports differing pixels in the scroll area, excluding system bars and lab chrome. Inspect the paired screenshots for blank regions, misalignment, or clipping at the viewport edges.

## Local model and verification limits

The offline model replays the six scroll positions with nominal window insets and transparent ARGB_8888 buffers. It assumes the baseline retains its full-size caches once drawn and the current version owns one bitmap per visible preview. On Linux, `--resident` allocates and touches the modeled peak buffers and reads their RSS from `/proc/self/smaps`. [Android 12 View drawing-cache implementation](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/view/View.java#L21782)

| Metric | Before | After | After / before |
| --- | ---: | ---: | ---: |
| Modeled bitmap capacity | 27.69 MiB | 6.76 MiB | 24.40% |
| Linux RSS of simulated bitmaps | 27.69 MiB | 6.76 MiB | 24.40% |
| Measured Android bitmap peak | Unverified | Unverified | — |
| Measured Android PSS above empty lab | Unverified | Unverified | — |

The Linux result covers backing bitmaps. Chromium, HWUI textures, and in-flight display lists contribute separately to PSS. The app intersects native View visibility with the clipped Compose bounds. The rectangle can enclose pixels outside a nonrectangular clip or hidden behind other content.

## PFGM00 app check and memory capture

Use the same Android 12 device, WebView provider version, orientation, and chat for the `996c05c7` and current APKs. Record the provider with `adb shell dumpsys webviewupdate`. Reproduce with the original chat. Exercise HTML during streaming and after completion with and without scripts, expanding and collapsing HTML content, SVG and Mermaid, fast scrolling across both edges, switching chats, and returning from the background. Check touch and JavaScript state across a scroll round-trip while the list item stays composed. Verify renderer exit during window or item teardown with a test build that can terminate its WebView renderer. Check `adb logcat -b crash -d` for the original `requireOwner` stack.

For a quick comparison, force-stop then open each build. Capture memory at the chat list, at a fixed position with the tall preview partially visible, after scrolling it fully offscreen, and back at the same visible position. Wait the same few seconds for each sample. Keep the device in the same orientation and repeat the sequence for each build.

```bash
pkg=me.rerere.rikkahub  # Use me.rerere.rikkahub.debug for the debug APK.
stage=visible          # Use a different label for each build and position.
pid=$(adb shell pidof -s "$pkg" | tr -d '\r')
adb shell dumpsys meminfo -s "$pid" > "$stage-app.meminfo"
```

Compare `TOTAL PSS` in KiB. To include Chromium, use `adb shell ps -A -o USER,PID,NAME` and the WebView provider's service bindings to identify this app's renderer PID at each stage. Capture it with `adb shell dumpsys meminfo -s "$renderer"`. Sum app and renderer PSS only when the renderer can be attributed to this app. Use the lab's owned-byte check to verify buffer release directly, since process PSS includes other allocations.
