# Inline preview memory lab

Reproducible measurement of what several heavy inline previews cost on Android 12, plus the
before/after comparison for the viewport software layer.

## What is measured

One chat message holding three heavy previews:

* a 900 × 2600 SVG with 4,020 shapes,
* an interactive HTML page with a canvas animation and 800 DOM nodes,
* a 52-edge Mermaid graph.

The scene renders the production `HighlightCodeBlock` (and therefore the production `InlinePreview`,
`WebView` host and Android 12 software-layer path) inside a `LazyColumn`, which is the shape the chat
list uses. Only the surrounding chat chrome (avatar, bubbles, input) is missing; it is identical in
the baseline and after builds, so it cancels out in the comparison.

`MemLabActivity` lives in `app/src/debug`, so it is only compiled into debug builds.

## Metric

For every sample the lab force-stops the app, starts the scene at a fixed scroll position, waits for
the scene to settle and then sums the PSS of the app process and of every WebView renderer owned by
it (`dumpsys meminfo` → `Total PSS by process`). `--scene empty` renders the same shell without
previews and provides the floor: the WebView code pages, the Compose runtime and the app itself.
Memory the previews add is `total(scene) - total(empty)`; that is the part a preview change can move.

## Running it

On a host with `adb`, an Android 12 (API 31) x86_64 emulator and Python 3:

```bash
python3 tools/memlab/measure.py --apk app-debug.apk --label baseline \
    --out results/baseline --scene mixed --positions 0,0.5,1 --runs 3
python3 tools/memlab/measure.py --apk app-after.apk --label after \
    --out results/after --scene mixed --positions 0,0.5,1 --runs 3
python3 tools/memlab/measure.py --apk app-after.apk --label floor \
    --out results/floor --scene empty --positions 0 --runs 2 --no-churn
python3 tools/memlab/report.py --base results/baseline --after results/after --floor results/floor
python3 tools/memlab/pixdiff.py results/baseline/r0-p0.0.png results/after/r0-p0.0.png
```

`measure.py` also runs a scroll-churn pass (scroll through the whole message and back) that is
reported separately, so a leak shows up as a growing churn number instead of a stable steady state.

Scenes: `mixed` (default), `empty`, `short` (three previews that stay under the platform cache
limit), `svg`, `svg-light`, `svg-short`, `html`, `mermaid`.

## Emulator

```bash
sdkmanager --install "emulator" "system-images;android-31;google_apis;x86_64"
echo no | avdmanager create avd -n memlab31 -k "system-images;android-31;google_apis;x86_64" -d pixel_5
# 1080x2400 @ 480dpi, 3 GB RAM, hw.gpu.mode=swiftshader_indirect in ~/.android/avd/memlab31.avd/config.ini
emulator -avd memlab31 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
```

The emulator renders with SwiftShader, so absolute GPU-side numbers differ from a phone; the
comparison holds because both builds run on the same image, and the app-side bitmaps (the thing
under test on Android 12) are allocated by the framework identically on a real device.

## Notes

* `ViewportSoftwareLayer` logs each allocation as `PreviewLayer: layer <KiB> <w>x<h>` when the tag is
  loggable: `adb shell setprop log.tag.PreviewLayer DEBUG`.
* The baseline build renders tall previews blank on Android 12 (`View: ... not displayed because it
  is too large to fit into a software layer`), which is why `scene short` exists: it keeps the
  previews under the platform limit so the old and new builds both draw them and can be compared
  pixel for pixel.