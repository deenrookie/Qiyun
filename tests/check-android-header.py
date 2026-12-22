"""Check a scrolled-to-top Android home screen from adb UIAutomator XML."""
import re
import sys
from xml.etree import ElementTree

mode, path = sys.argv[1:]
pages = {
    "cloud": ("云端相册", "本地相册", "筛选与刷新", 0),
    "local": ("云端相册", "本地相册", "筛选与刷新", 1),
    "memories": ("回忆", "足迹", "刷新", 0),
    "places": ("回忆", "足迹", "刷新", 1),
    "vault": (None, None, "账号设置", None),
}
left, right, action, selected = pages[mode]
root = ElementTree.parse(path).find("node")
nodes = list(root.iter("node"))


def bounds(node):
    return tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))


def control(label):
    found = [n for n in nodes if n.get("content-desc", "").startswith(label)
             and n.get("clickable") == "true"]
    assert len(found) == 1, (label, len(found))
    return found[0]


x, _, end, _ = bounds(root)
brand, tool = control("栖云，"), control(action)
a, y, b, bottom = bounds(brand)
c, top, d, low = bounds(tool)
assert (a - x, b - a, y, bottom) == (end - d, d - c, top, low)
assert not any(n.get("text") in ("时光", "探索", "保险库") and bounds(n)[1] < bottom for n in nodes)
if selected is not None:
    tabs = [control(left), control(right)]
    p, q, r, s = bounds(tabs[0])
    u, v, w, z = bounds(tabs[1])
    assert b <= p < r == u < w <= c
    assert abs(2 * r - x - end) <= 1 and abs((r - p) - (w - u)) <= 1
    assert (q, s) == (v, z) == (y, bottom)
    assert not any(n.get("text") for tab in tabs for n in tab.iter("node"))
    assert min(r - p, w - u) >= bottom - y, "Tap targets must be at least as wide as they are tall"
    assert [i for i, tab in enumerate(tabs) if tab.get("selected") == "true"] == [selected]
else:
    status = brand.get("content-desc").split("，")[1]
    label, = [n for n in nodes if n.get("text") == status and bounds(n)[1] < bottom]
    assert b < bounds(label)[0] < bounds(label)[2] < c
print(f"{mode} at {end - x}px passed")
