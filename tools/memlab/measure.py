#!/usr/bin/env python3
"""Measure inline-preview memory for one APK on an Android emulator.

Every sample is a fresh app process: force-stop, start the debug lab activity with a scroll
position, wait for the scene to settle, then read `dumpsys meminfo` and sum the PSS of the app
process and of every WebView renderer owned by it.

    tools/memlab/measure.py --apk app.apk --label baseline --out results/baseline \
        --positions 0,0.5,1 --runs 3

The JSON it writes feeds tools/memlab/report.py.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time

PKG = "me.rerere.rikkahub.debug"
ACTIVITY = PKG + "/me.rerere.rikkahub.memlab.MemLabActivity"
TAG = "MemLab"

PSS_TOTAL = re.compile(r"^Total PSS by process:", re.M)
PROC_LINE = re.compile(r"^\s*([\d,]+)K:\s+(\S+) \(pid (\d+)", re.M)


def adb(*args, timeout=180) -> str:
    out = subprocess.run(
        ["adb", *args], capture_output=True, text=True, timeout=timeout
    )
    if out.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {out.stderr.strip()}")
    return out.stdout


def wait_for(pattern: str, timeout: float) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        log = adb("logcat", "-d", "-s", f"{TAG}:I", "*:S", timeout=60)
        if re.search(pattern, log):
            return True
        time.sleep(2)
    return False


def sample_memory() -> dict:
    dump = adb("shell", "dumpsys", "meminfo", timeout=300)
    start = None
    for match in PSS_TOTAL.finditer(dump):
        start = match.end()
    if start is None:
        raise RuntimeError("no Total PSS by process section")
    block = dump[start:]
    stop = re.search(r"^\S", block, re.M)
    if stop:
        block = block[: stop.start()]
    app = None
    renderers = []
    for match in PROC_LINE.finditer(block):
        kb = int(match.group(1).replace(",", ""))
        name = match.group(2)
        pid = int(match.group(3))
        if name == PKG:
            app = {"pid": pid, "pss_kb": kb}
        elif "sandboxed_process" in name:
            renderers.append({"pid": pid, "pss_kb": kb, "name": name})
    if app is None:
        raise RuntimeError("app process missing from meminfo")
    return {
        "app": app,
        "renderers": renderers,
        "total_kb": app["pss_kb"] + sum(r["pss_kb"] for r in renderers),
    }


def run_one(scene: str, position: float, churn: bool, settle: float) -> dict:
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    adb("logcat", "-c")
    adb(
        "shell",
        "am",
        "start",
        "-W",
        "-n",
        ACTIVITY,
        "--es",
        "scene",
        scene,
        "--ef",
        "target",
        str(position),
        "--ez",
        "churn",
        "true" if churn else "false",
        timeout=240,
    )
    pattern = r"SETTLED px=0 churn=true" if churn else r"SETTLED px=\d+"
    if not wait_for(pattern, timeout=180):
        raise RuntimeError(f"scene {scene} at {position} never settled")
    time.sleep(settle)
    result = sample_memory()
    result.update({"scene": scene, "position": position, "churn": churn})
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True)
    parser.add_argument("--label", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--scene", default="mixed")
    parser.add_argument("--positions", default="0,0.5,1")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--settle", type=float, default=6.0)
    parser.add_argument("--skip-install", action="store_true")
    parser.add_argument("--no-churn", action="store_true")
    args = parser.parse_args()

    os.makedirs(args.out, exist_ok=True)
    if not args.skip_install:
        adb("install", "--no-incremental", "-r", args.apk, timeout=600)

    meta = {
        "label": args.label,
        "apk": os.path.abspath(args.apk),
        "scene": args.scene,
        "positions": args.positions,
        "runs": args.runs,
        "sdk": adb("shell", "getprop", "ro.build.version.sdk").strip(),
        "webview": adb("shell", "dumpsys", "webviewupdate", timeout=120),
    }
    with open(os.path.join(args.out, "meta.json"), "w") as handle:
        json.dump(meta, handle, indent=2)

    samples = []
    positions = [float(p) for p in args.positions.split(",")]
    for run in range(args.runs):
        for position in positions:
            result = run_one(args.scene, position, False, args.settle)
            result["run"] = run
            samples.append(result)
            print(
                f"{args.label} run={run} pos={position} "
                f"app={result['app']['pss_kb']}K "
                f"renderers={[r['pss_kb'] for r in result['renderers']]} "
                f"total={result['total_kb']}K",
                flush=True,
            )
            png = os.path.join(args.out, f"r{run}-p{position}.png")
            with open(png, "wb") as handle:
                handle.write(
                    subprocess.run(
                        ["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=120
                    ).stdout
                )
        if args.no_churn:
            continue
        churn = run_one(args.scene, 0.0, True, args.settle)
        churn["run"] = run
        samples.append(churn)
        print(
            f"{args.label} run={run} churn total={churn['total_kb']}K "
            f"renderers={[r['pss_kb'] for r in churn['renderers']]}",
            flush=True,
        )
        with open(os.path.join(args.out, f"gfxinfo-r{run}.txt"), "w") as handle:
            handle.write(adb("shell", "dumpsys", "gfxinfo", PKG, timeout=240))

    with open(os.path.join(args.out, "samples.json"), "w") as handle:
        json.dump(samples, handle, indent=2)
    print(f"wrote {len(samples)} samples to {args.out}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())