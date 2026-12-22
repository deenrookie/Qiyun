"""Check a single-day three-column timeline from an adb UIAutomator XML dump."""
import re
import sys
from xml.etree import ElementTree

tree = ElementTree.parse(sys.argv[1])
count = int(sys.argv[2])
nodes = list(tree.iter("node"))
assert any(n.get("text", "").endswith(f" {count} 项") for n in nodes), "Unexpected header"
tiles = [n for n in nodes if n.get("long-clickable") == "true" and n.get("content-desc")]
assert len(tiles) == count, [n.get("content-desc") for n in tiles]
bounds = [tuple(map(int, re.findall(r"[0-9]+", n.get("bounds")))) for n in tiles]
edge = bounds[0][2] - bounds[0][0]
for i, (x, y, right, bottom) in enumerate(bounds):
    assert right - x == bottom - y == edge > 0
    assert x == bounds[i % 3][0] and y == bounds[i // 3 * 3][1]
    if i % 3:
        assert x >= bounds[i - 1][2]
    if i >= 3:
        assert y >= bounds[i - 3][3]
print(f"Header and {len(tiles)} cells match, {edge} px squares, 3 columns, no overlaps")
