"""Prints the middle ("x y") of the first thing on the screen with exactly this text.

usage: find-text.py <text> < the file `uiautomator dump` wrote

Compose reports the label of a tab with an empty box (0,0 to 0,0); then the box of
the nearest thing around it is taken, which is the tab itself.
"""
import re
import sys
import xml.etree.ElementTree as ET


def find(node, boxes):
    box = list(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))
    if len(box) == 4 and box[2] > box[0] and box[3] > box[1]:
        boxes = boxes + [box]
    if node.get("text") == sys.argv[1] and boxes:
        return boxes[-1]
    for child in node:
        found = find(child, boxes)
        if found:
            return found
    return None


try:
    at = find(ET.fromstring(sys.stdin.buffer.read()), [])
except ET.ParseError:
    at = None
if at:
    print((at[0] + at[2]) // 2, (at[1] + at[3]) // 2)
