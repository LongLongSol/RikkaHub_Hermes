#!/usr/bin/env python3
"""Compare two memlab screenshots.

    tools/memlab/pixdiff.py before.png after.png [--crop top,bottom]

Prints the mean absolute per-channel difference and how many pixels differ by more than 8/255.
Needs Pillow. Status bar and navigation bar are excluded by default because their clocks move.
"""
from __future__ import annotations

import argparse
import sys

from PIL import Image, ImageChops


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("before")
    parser.add_argument("after")
    parser.add_argument("--crop", default="0.02,0.97", help="vertical crop as fractions, default 0.02,0.97")
    args = parser.parse_args()

    top, bottom = (float(v) for v in args.crop.split(","))
    a = Image.open(args.before).convert("RGB")
    b = Image.open(args.after).convert("RGB")
    if a.size != b.size:
        print(f"size mismatch: {a.size} vs {b.size}", file=sys.stderr)
        return 2
    box = (0, int(a.height * top), a.width, int(a.height * bottom))
    a = a.crop(box)
    b = b.crop(box)

    diff = ImageChops.difference(a, b)
    histogram = diff.convert("L").histogram()
    total = sum(histogram)
    differing = sum(histogram[9:])
    mean = sum(i * count for i, count in enumerate(histogram)) / total
    print(f"mean_abs_diff={mean:.3f}/255 differing_pixels={100 * differing / total:.3f}%")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())