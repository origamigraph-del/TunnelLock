"""Prints the middle ("x y") of the first thing on the screen with exactly this text.

usage: find-text.py <text> < the file `uiautomator dump` wrote
"""
import html
import re
import sys

for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    text = re.search(r'\btext="([^"]*)"', node)
    if text and html.unescape(text.group(1)) == sys.argv[1]:
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
