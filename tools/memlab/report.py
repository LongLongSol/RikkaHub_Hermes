#!/usr/bin/env python3
"""Aggregate memlab results into the report table.

    tools/memlab/report.py --base results/baseline --after results/v1 [--floor results/base-empty]

Baseline and after directories are the `--out` directories from measure.py. Numbers are medians
over the per-run maxima of `app + renderers` PSS. `--floor` is a run of the same APK with
`--scene empty`; it is subtracted to get the memory the previews themselves add, which is the only
part this change can move (the WebView code pages and the Compose shell are identical in both).
"""
from __future__ import annotations

import argparse
import json
import os
import statistics


def load(path: str) -> list[dict]:
    with open(os.path.join(path, "samples.json")) as handle:
        return json.load(handle)


def totals(samples: list[dict], churn: bool | None = None) -> list[int]:
    picked = [s["total_kb"] for s in samples if churn is None or s["churn"] == churn]
    return picked


def summarise(name: str, samples: list[dict]) -> dict:
    steady = totals(samples, churn=False)
    churned = totals(samples, churn=True)
    summary = {
        "name": name,
        "samples": len(steady),
        "median_kb": int(statistics.median(steady)) if steady else None,
        "max_kb": max(steady) if steady else None,
        "min_kb": min(steady) if steady else None,
    }
    if churned:
        summary["churn_median_kb"] = int(statistics.median(churned))
    return summary


def mib(kb: int | None) -> str:
    return "-" if kb is None else f"{kb / 1024:.0f}"


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", required=True)
    parser.add_argument("--after", required=True)
    parser.add_argument("--floor")
    args = parser.parse_args()

    base = summarise("baseline", load(args.base))
    after = summarise("after", load(args.after))
    floor = summarise("floor", load(args.floor)) if args.floor else None

    print(f"{'':10s} {'samples':>8s} {'median MiB':>11s} {'min':>6s} {'max':>6s} {'churn':>7s}")
    for row in [base, after] + ([floor] if floor else []):
        print(
            f"{row['name']:10s} {row['samples']:8d} {mib(row['median_kb']):>11s} "
            f"{mib(row['min_kb']):>6s} {mib(row['max_kb']):>6s} {mib(row.get('churn_median_kb')):>7s}"
        )

    if base["median_kb"] and after["median_kb"]:
        pct = 100 * after["median_kb"] / base["median_kb"]
        print(f"\ntotal PSS after/baseline: {pct:.1f}%")
        if floor and floor["median_kb"]:
            base_cost = base["median_kb"] - floor["median_kb"]
            after_cost = after["median_kb"] - floor["median_kb"]
            print(f"preview-attributable baseline: {base_cost / 1024:.0f} MiB")
            print(f"preview-attributable after:    {after_cost / 1024:.0f} MiB")
            if base_cost:
                print(f"preview-attributable after/baseline: {100 * after_cost / base_cost:.1f}%")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())