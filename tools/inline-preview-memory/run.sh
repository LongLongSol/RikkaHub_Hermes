#!/usr/bin/env bash
set -euo pipefail

serial=${1:?provide emulator serial}
mode=${2:?provide baseline or current}
apk=${3:?provide APK}
out=${4:?provide results directory}
[[ "$serial" =~ ^emulator-[0-9]+$ && ( "$mode" == baseline || "$mode" == current ) ]]
adb=(adb -s "$serial")
if [[ -n "${LAB_ADB_PORT:-}" ]]; then adb=(adb -P "$LAB_ADB_PORT" -s "$serial"); fi
[[ "$("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
api=$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
[[ "$api" == 31 || "$api" == 32 ]]
mkdir -p "$out"
if [[ -n "$(ls -A "$out")" ]]; then
    echo "Use an empty result directory: $out" >&2
    exit 1
fi
"${adb[@]}" install --no-incremental -r "$apk" >/dev/null
pkg=preview.lab
activity=$pkg/.LabActivity
current=false
if [[ "$mode" == current ]]; then current=true; fi

log_pid=
log_file=
capture_logs() {
    local pid
    pid=$("${adb[@]}" shell pidof "$pkg" | tr -d '\r')
    log_file=$1
    "${adb[@]}" logcat --pid="$pid" -s PreviewLab:I '*:S' -v brief > "$log_file" &
    log_pid=$!
}

stop_capture() {
    if [[ -n "$log_pid" ]]; then
        kill "$log_pid" 2>/dev/null || true
        wait "$log_pid" 2>/dev/null || true
        log_pid=
    fi
}
trap stop_capture EXIT

wait_for_log() {
    local pattern=$1
    for ((attempt=0; attempt<180; attempt++)); do
        if rg "$pattern" "$log_file" >/dev/null; then return; fi
        sleep 1
    done
    cat "$log_file" >&2
    return 1
}

memory() {
    local stage=$1 app renderer
    app=$("${adb[@]}" shell pidof "$pkg" | tr -d '\r')
    # Run on a dedicated emulator. Filter the isolated renderer by the app ID encoded in its UID.
    local owner
    owner=$("${adb[@]}" shell ps -p "$app" -o USER | tail -1 | tr -d '\r')
    renderer=$("${adb[@]}" shell ps -A -o USER,PID,NAME |
        awk -v owner="$owner" '$1 ~ ("^" owner "_i[0-9]+$") && /sandboxed_process/ { print $2 }')
    # Android 12 AOSP can use the generic isolated UID namespace. The lab must
    # then be the only application running WebViews on this emulator.
    if [[ -z "$renderer" ]]; then
        renderer=$("${adb[@]}" shell ps -A -o PID,NAME | awk '/webview.*sandboxed_process/ {print $1}')
    fi
    if [[ "$stage" == empty && -n "$renderer" ||
          "$stage" != empty && ! "$renderer" =~ ^[0-9]+$ ]]; then
        echo "Cannot attribute renderer PSS for $stage. Use a dedicated emulator with one lab renderer." >&2
        return 1
    fi
    for pid in "$app" $renderer; do
        local file="$out/$stage-$pid.meminfo"
        "${adb[@]}" shell dumpsys -t 60 meminfo --local -s "$pid" > "$file"
        rg 'TOTAL PSS:\s*[0-9]+' "$file" >/dev/null
    done
}

"${adb[@]}" shell am force-stop "$pkg"
"${adb[@]}" shell am start -W -n "$activity" --ez empty true >/dev/null
capture_logs "$out/empty.log"
wait_for_log 'WINDOW'
sleep 1
memory empty
stop_capture
"${adb[@]}" shell am force-stop "$pkg"
"${adb[@]}" shell am start -W -n "$activity" --ez current "$current" >/dev/null
capture_logs "$out/preview.log"
wait_for_log 'HEIGHT index=0 css=180 '
wait_for_log 'HEIGHT index=0 css=960 '
wait_for_log 'HEIGHT index=0 css=3000 '
wait_for_log 'HEIGHT index=1 css=940 '
wait_for_log 'HEIGHT index=2'
for stage in top svg-bottom html-top html-bottom mermaid top-warm; do
    "${adb[@]}" shell am start -W -n "$activity" --es stage "$stage" >/dev/null
    wait_for_log "SAMPLE $stage "
    "${adb[@]}" exec-out screencap -p > "$out/$stage.png"
    memory "$stage"
done
"${adb[@]}" shell am start -W -n "$activity" --es stage interaction >/dev/null
wait_for_log 'HTML \[1,[1-9][0-9]*,[0-9]+,940\]'
"${adb[@]}" shell am start -W -n "$activity" --es stage html-stream >/dev/null
for step in 1 2 3; do wait_for_log "HTML_STREAM $step true"; done
"${adb[@]}" shell am start -W -n "$activity" --es stage release >/dev/null
wait_for_log 'RELEASED'
