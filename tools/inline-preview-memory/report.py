"""Compare measured baseline and current runs from a dedicated Android emulator."""
import argparse
from pathlib import Path
import re
from statistics import median

STAGES = ("top", "svg-bottom", "html-top", "html-bottom", "mermaid", "top-warm")
WINDOW = re.compile(
    r"WINDOW width=(\d+) height=(\d+) viewport=(\d+) top=(\d+) "
    r"density=(\d+) api=(\d+) current=(true|false) provider=(\S+)"
)
SAMPLE = re.compile(r"SAMPLE (\S+) y=(\d+) total=(\d+) layers=((?: \d+){3}) heights=((?: \d+){3})")


def pss(stage, path):
    files = list(path.glob(f"{stage}-[0-9]*.meminfo"))
    if len(files) != (1 if stage == "empty" else 2):
        raise ValueError(f"{path}: expected app PSS and, for a loaded stage, one renderer PSS")
    return sum(int(re.search(r"TOTAL PSS:\s*(\d+)", f.read_text())[1]) for f in files) / 1024


def run(path, current):
    log = (path / "preview.log").read_text()
    window = WINDOW.search(log)
    empty = WINDOW.search((path / "empty.log").read_text())
    if not window or not empty:
        raise ValueError(f"{path}: missing window or provider metadata")
    config = window.groups()[:6] + (window[8],)
    if config != empty.groups()[:6] + (empty[8],) or window[7] != str(current).lower():
        raise ValueError(f"{path}: mismatched empty control or build mode")
    samples = SAMPLE.findall(log)
    if tuple(sample[0] for sample in samples) != STAGES:
        raise ValueError(f"{path}: missing or out-of-order cache samples")
    for stage, _, total, layers, _ in samples:
        if int(total) != sum(map(int, layers.split())) or int(total) == 0:
            raise ValueError(f"{path}: invalid or empty cache sample for {stage}")
    interaction = re.search(r"HTML \[1,[1-9]\d*,([1-9]\d*),940\]", log)
    if (not interaction or "RELEASED" not in log or "WEB_ERROR" in log
            or any(f"HTML_STREAM {step} true" not in log for step in (1, 2, 3))):
        raise ValueError(f"{path}: preview content, interaction, streaming or teardown check failed")
    heights = tuple(tuple(map(int, sample[4].split())) for sample in samples)
    density = int(window[5]) / 160
    expected = tuple(int(dp * density + 0.5) for dp in (874, 940, 874))
    if any(height != expected for height in heights):
        raise ValueError(f"{path}: preview layout did not reach the expected workload of {expected} px")
    positions = tuple(int(sample[1]) for sample in samples)
    if current:
        margin = int(8 * density + 0.5)
        row_bytes = int(300 * density + 0.5) * 4
        for sample, y in zip(samples, positions):
            top = 0
            for height, allocated in zip(expected, map(int, sample[3].split())):
                visible = max(0, min(top + height, y + int(window[3])) - max(top, y))
                if allocated != visible * row_bytes:
                    raise ValueError(f"{path}: unexpected bitmap size for {sample[0]} at preview top {top}")
                top += height + margin
    peak_pss = max(pss(stage, path) for stage in STAGES)
    extra_pss = peak_pss - pss("empty", path)
    if extra_pss <= 0:
        raise ValueError(f"{path}: loaded PSS must exceed the empty control")
    peak_cache = max(int(sample[2]) for sample in samples) / 2**20
    return (config, positions, heights, int(interaction[1])), (peak_cache, peak_pss, extra_pss)


def compare_pixels(baseline, current, top, height):
    from PIL import Image, ImageChops

    for stage in STAGES:
        with Image.open(baseline / f"{stage}.png") as first, Image.open(current / f"{stage}.png") as second:
            if first.size != second.size:
                raise ValueError("The emulator display size changed between runs")
            region = (0, top, first.width, top + height)
            diff = ImageChops.difference(first.crop(region).convert("RGB"), second.crop(region).convert("RGB"))
            pixels = sum(pixel != (0, 0, 0) for pixel in diff.getdata())
            print(f"{stage}: {pixels:,} changed pixels out of {diff.width * diff.height:,}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", nargs="+", type=Path, required=True)
    parser.add_argument("--current", nargs="+", type=Path, required=True)
    parser.add_argument("--pixels", action="store_true", help="compare the first runs using Pillow")
    args = parser.parse_args()
    baseline = [run(path, current=False) for path in args.baseline]
    current = [run(path, current=True) for path in args.current]
    if len({workload for workload, _ in baseline + current}) != 1:
        raise ValueError("Runs used different windows, providers, scroll positions or preview dimensions")

    labels = ("Software bitmap peak", "Lab + renderer PSS peak", "PSS peak above empty lab")
    before = zip(*(metrics for _, metrics in baseline))
    after = zip(*(metrics for _, metrics in current))
    for label, base, new in zip(labels, before, after):
        ratio = median(new) / median(base)
        print(f"{label}: {median(base):.2f} → {median(new):.2f} MiB ({ratio:.2%})")
        print(f"  baseline samples {[round(value, 2) for value in base]}")
        print(f"  current samples  {[round(value, 2) for value in new]}")
    print(f"30% target (PSS above empty lab): {'PASS' if ratio < 0.30 else 'FAIL'}")
    config, _, _, html_height = current[0][0]
    print(f"HTML viewport after click, drag and scroll round-trip: {html_height} CSS px")
    if args.pixels:
        compare_pixels(args.baseline[0], args.current[0], top=int(config[3]), height=int(config[2]))


if __name__ == "__main__":
    main()
