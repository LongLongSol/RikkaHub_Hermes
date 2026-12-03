"""Compare baseline and current runs from the emulator."""
import argparse
from pathlib import Path
import re
from statistics import median

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--baseline", nargs="+", type=Path, required=True)
parser.add_argument("--current", nargs="+", type=Path, required=True)
parser.add_argument("--pixels", action="store_true", help="compare the first runs using Pillow")
args = parser.parse_args()
stages = ("top", "svg-bottom", "html-top", "html-bottom", "mermaid", "top-warm")


def pss(stage, path):
    files = list(path.glob(f"{stage}-[0-9]*.meminfo"))
    if (stage == "empty" and len(files) != 1) or (stage != "empty" and len(files) < 2):
        raise ValueError(f"{path}: incomplete PSS files for {stage}")
    return sum(int(re.search(r"TOTAL PSS:\s*(\d+)", f.read_text())[1]) for f in files) / 1024


def metrics(path):
    log = (path / "preview.log").read_text()
    cache = [int(x) for x in re.findall(r"SAMPLE .* total=(\d+)", log)]
    if len(cache) != len(stages):
        raise ValueError(f"{path}: expected {len(stages)} cache samples")
    peak_pss = max(pss(stage, path) for stage in stages)
    return max(cache) / 2**20, peak_pss, peak_pss - pss("empty", path)


def html_viewport(path):
    log = (path / "preview.log").read_text()
    return int(re.search(r"HTML \[\d+,\d+,(\d+),940\]", log)[1])


labels = ("Software bitmap peak", "Lab + renderer PSS peak", "PSS peak above empty lab")
before = list(zip(*(metrics(path) for path in args.baseline)))
after = list(zip(*(metrics(path) for path in args.current)))
for label, base, current in zip(labels, before, after):
    ratio = 100 * median(current) / median(base)
    print(f"{label}: {median(base):.2f} → {median(current):.2f} MiB ({ratio:.2f}%)")
    print(f"  baseline samples {[round(value, 2) for value in base]}")
    print(f"  current samples  {[round(value, 2) for value in current]}")

viewports = {html_viewport(path) for path in args.baseline + args.current}
if len(viewports) != 1:
    raise ValueError(f"The HTML viewport height changed across runs: {sorted(viewports)}")
print(f"HTML viewport height after a click, drag and scroll round-trip: {viewports.pop()} CSS px")

if args.pixels:
    from PIL import Image, ImageChops

    bounds = set()
    for path in (args.baseline[0], args.current[0]):
        window = (path / "preview.log").read_text()
        height, top = map(int, re.search(r"WINDOW .* viewport=(\d+) top=(\d+)", window).groups())
        bounds.add((top, top + height))
    if len(bounds) != 1:
        raise ValueError("The visible preview area changed between runs")
    top, bottom = bounds.pop()
    for stage in stages:
        image_base = Image.open(args.baseline[0] / f"{stage}.png").convert("RGB")
        image_after = Image.open(args.current[0] / f"{stage}.png").convert("RGB")
        if image_base.size != image_after.size:
            raise ValueError("The emulator display size changed between runs")
        # Exclude the system bars and lab chrome.
        region = (0, top, image_base.width, bottom)
        diff = ImageChops.difference(image_base.crop(region), image_after.crop(region))
        pixels = sum(pixel != (0, 0, 0) for pixel in diff.getdata())
        print(f"{stage}: {pixels:,} changed pixels out of {diff.width * diff.height:,}")
