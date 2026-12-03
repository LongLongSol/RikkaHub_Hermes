#!/usr/bin/env bash
# Measures inline-preview memory for one APK on an emulator.
#
#   tools/memlab/measure.sh <apk> <label> <runs> <out-dir> [scene] [positions]
#
# positions is a comma separated list of scroll fractions; every entry is one fresh process.
# For each run the script records the app PSS, every WebView renderer PSS owned by the app,
# a screenshot and the gfxinfo jank counters.
set -euo pipefail

apk=${1:?apk}
label=${2:?label}
runs=${3:-3}
out=${4:?out dir}
scene=${5:-mixed}
positions=${6:-0,0.5,1}
pkg=${PKG:-me.rerere.rikkahub.debug}
activity=$pkg/me.rerere.rikkahub.memlab.MemLabActivity
adb_bin=${ADB:-adb}
mkdir -p "$out"

sample_memory() {
    local stage=$1 app owner renderer pid
    app=$($adb_bin shell pidof "$pkg" | tr -d '\r')
    [[ -n "$app" ]] || { echo "no app pid for $stage" >&2; return 1; }
    owner=$($adb_bin shell ps -p "$app" -o USER | tail -1 | tr -d '\r')
    renderer=$($adb_bin shell ps -A -o USER,PID,NAME |
        awk -v owner="$owner" '$1 ~ ("^" owner "_i[0-9]+$") && /sandboxed_process/ { print $2 }')
    : > "$out/$stage.pss"
    for pid in $app $renderer; do
        $adb_bin shell dumpsys meminfo --local -s "$pid" > "$out/$stage-$pid.meminfo"
        local value
        value=$(grep -oE 'TOTAL PSS: *[0-9]+' "$out/$stage-$pid.meminfo" | grep -oE '[0-9]+' | head -1)
        echo "$pid $value" >> "$out/$stage.pss"
    done
    awk '{ sum += $2 } END { printf "%d\n", sum }' "$out/$stage.pss"
}

wait_for() {
    local pattern=$1 limit=${2:-120}
    for ((i = 0; i < limit; i++)); do
        if grep -qE "$pattern" "$out/lab.log" 2>/dev/null; then return 0; fi
        sleep 1
    done
    echo "timeout waiting for $pattern" >&2
    tail -30 "$out/lab.log" >&2 || true
    return 1
}

$adb_bin install --no-incremental -r "$apk" > /dev/null
echo "label=$label scene=$scene" > "$out/meta.txt"
$adb_bin shell dumpsys package "$pkg" | grep -m2 -E 'versionName|lastUpdateTime' >> "$out/meta.txt" || true
$adb_bin shell dumpsys webviewupdate | grep -m2 -E 'Current WebView package|versionName' >> "$out/meta.txt" || true

for run in $(seq 1 "$runs"); do
    for position in ${positions//,/ }; do
        stage="r$run-p$position"
        $adb_bin shell am force-stop "$pkg"
        sleep 1
        : > "$out/lab.log"
        $adb_bin logcat -c
        $adb_bin logcat -s MemLab:I '*:S' > "$out/lab.log" 2>&1 &
        log_pid=$!
        $adb_bin shell am start -W -n "$activity" \
            --es scene "$scene" --ef target "$position" --ez churn false > /dev/null
        wait_for 'SETTLED' 180
        sleep 4
        total=$(sample_memory "$stage")
        echo "$stage total_pss_kb=$total"
        echo "$stage $total" >> "$out/summary.txt"
        $adb_bin exec-out screencap -p > "$out/$stage.png"
        kill "$log_pid" 2>/dev/null || true
        cp "$out/lab.log" "$out/$stage.log"
    done
done

# Scroll churn: build all previews, scroll the whole message and come back, then sample.
$adb_bin shell am force-stop "$pkg"
sleep 1
: > "$out/lab.log"
$adb_bin logcat -c
$adb_bin logcat -s MemLab:I '*:S' > "$out/lab.log" 2>&1 &
log_pid=$!
$adb_bin shell am start -W -n "$activity" --es scene "$scene" --ef target 0 --ez churn true > /dev/null
wait_for 'SETTLED px=0 churn=true' 240
sleep 4
total=$(sample_memory "churn")
echo "churn total_pss_kb=$total"
echo "churn $total" >> "$out/summary.txt"
$adb_bin shell dumpsys gfxinfo "$pkg" > "$out/gfxinfo.txt" || true
$adb_bin exec-out screencap -p > "$out/churn.png"
kill "$log_pid" 2>/dev/null || true
cp "$out/lab.log" "$out/churn.log"