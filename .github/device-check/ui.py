#!/usr/bin/env python3
"""What's on the emulator's screen, from a uiautomator dump on stdin.

    ui.py texts             every text on screen, one a line
    ui.py has TEXT          exit 0 where some text on screen contains TEXT
    ui.py tap TEXT          "x y": the middle of the clickable thing whose text
                            is TEXT (or of the thing itself, where none is)
    ui.py tap-id ID         as tap, for a view's resource id (its name)
"""
import re
import sys
import xml.etree.ElementTree as ET


def nodes(root):
    for node in root.iter("node"):
        yield node


def middle(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    return f"{(x1 + x2) // 2} {(y1 + y2) // 2}"


def main():
    raw = sys.stdin.read()
    start = raw.find("<?xml")
    end = raw.rfind("</hierarchy>")
    if start < 0 or end < 0:
        sys.exit(2)
    root = ET.fromstring(raw[start : end + len("</hierarchy>")])
    what = sys.argv[1]
    if what == "texts":
        for node in nodes(root):
            text = node.get("text") or node.get("content-desc")
            if text:
                print(text)
        return
    arg = sys.argv[2]
    if what == "has":
        sys.exit(0 if any(arg in (n.get("text") or "") for n in nodes(root)) else 1)
    if what == "tap":
        found = [n for n in nodes(root) if (n.get("text") or "") == arg]
    elif what == "tap-id":
        found = [n for n in nodes(root) if (n.get("resource-id") or "").endswith(":id/" + arg)]
    else:
        sys.exit(2)
    clickable = [n for n in found if n.get("clickable") == "true"]
    pick = (clickable or found)
    if not pick:
        sys.exit(1)
    print(middle(pick[0]))


if __name__ == "__main__":
    main()
