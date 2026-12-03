"""Model the three-preview lab geometry and optionally measure simulated bitmap RSS."""
from argparse import ArgumentParser
from contextlib import ExitStack
from dataclasses import dataclass
import mmap
import os
from pathlib import Path

# 1080x2400 at 3x density. The native app window excludes 24 dp status and
# 48 dp navigation bars. The lab adds 36 dp of chrome on either side.
screen_width, screen_height = 1080, 2400
window_height = screen_height - (24 + 48) * 3
viewport_height = window_height - 72 * 3
preview_width = 300 * 3
bytes_per_pixel = 4  # Transparent ARGB_8888, as in View.buildDrawingCacheImpl.


@dataclass(frozen=True)
class Preview:
    top: int
    height: int

    def visible_height(self, scroll: int) -> int:
        return max(0, min(self.top + self.height, scroll + viewport_height) - max(self.top, scroll))


previews = []
top = 0
for height in (874 * 3, 940 * 3, 874 * 3):
    assert preview_width * height <= screen_width * screen_height
    previews.append(Preview(top, height))
    top += height + 8 * 3

# Match the lab's six settled frames. The last child also has a bottom margin.
scroll_max = top - viewport_height
stages = (0, 690 * 3, previews[1].top - 70 * 3, previews[1].top + 690 * 3,
          previews[2].top + 130 * 3, 0)
resident = set()
baseline = []
viewport = []
for position in stages:
    scroll = min(position, scroll_max)
    visible = [preview.visible_height(scroll) for preview in previews]
    resident.update(i for i, height in enumerate(visible) if height)
    baseline.append([previews[i].height for i in resident])
    viewport.append([height for height in visible if height])

row_bytes = preview_width * bytes_per_pixel
baseline_peak = max(baseline, key=sum)
viewport_peak = max(viewport, key=sum)
before, after = sum(baseline_peak) * row_bytes, sum(viewport_peak) * row_bytes
print(f"Modeled baseline cache peak: {before:,} bytes ({before / 2**20:.2f} MiB)")
print(f"Modeled visible-only cache peak: {after:,} bytes ({after / 2**20:.2f} MiB)")
print(f"Visible-only / baseline: {after / before:.2%}")


def measure_resident(heights):
    """Allocate and fault in the bitmap pages for a simulated frame on Linux."""
    with ExitStack() as stack:
        for height in heights:
            length = height * row_bytes
            fd = os.memfd_create("preview-cache-model")
            stack.callback(os.close, fd)
            os.ftruncate(fd, length)
            buffer = stack.enter_context(mmap.mmap(fd, length))
            for offset in range(0, length, mmap.PAGESIZE):
                buffer[offset] = 1
        resident_kib = 0
        own_mapping = False
        for line in Path("/proc/self/smaps").read_text().splitlines():
            if "-" in line.split()[0]:
                own_mapping = "memfd:preview-cache-model" in line
            if own_mapping and line.startswith("Rss:"):
                resident_kib += int(line.split()[1])
        return resident_kib


parser = ArgumentParser(description=__doc__)
parser.add_argument("--resident", action="store_true", help="physically allocate the peak bitmap pages on Linux")
if parser.parse_args().resident:
    base_rss, current_rss = map(measure_resident, (baseline_peak, viewport_peak))
    print(f"Simulated bitmap RSS: {base_rss / 1024:.2f} → {current_rss / 1024:.2f} MiB "
          f"({current_rss / base_rss:.2%})")
