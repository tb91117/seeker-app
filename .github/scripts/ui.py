"""Finds on-screen nodes in a uiautomator dump (used by release-check.sh).

Usage: python3 ui.py <dump.xml> [pattern [--text]]
Without a pattern, lists every node that has text, a content-desc or is clickable.
With a pattern (case-insensitive regex), prints "x y" (the centre) of the first matching node
(matched against text, content-desc and resource-id), or its text with --text, and exits 1 if nothing matches.
"""
import re
import sys
import xml.etree.ElementTree as ET


def nodes(path):
    root = ET.parse(path).getroot()
    for n in root.iter('node'):
        m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds', ''))
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        yield n, ((x1 + x2) // 2, (y1 + y2) // 2)


def main():
    path = sys.argv[1]
    try:
        found = list(nodes(path))
    except ET.ParseError:
        sys.exit(2)
    if len(sys.argv) < 3:
        for n, c in found:
            t, d, r = n.get('text', ''), n.get('content-desc', ''), n.get('resource-id', '')
            if t or d or n.get('clickable') == 'true':
                print(f"{c[0]:4d} {c[1]:4d}  text={t!r} desc={d!r} id={r} pkg={n.get('package')}")
        return
    pat = re.compile(sys.argv[2], re.I)
    want_text = '--text' in sys.argv[3:]
    for n, c in found:
        if any(pat.search(n.get(k, '') or '') for k in ('text', 'content-desc', 'resource-id')):
            print((n.get('text') or n.get('content-desc') or '') if want_text else f"{c[0]} {c[1]}")
            return
    sys.exit(1)


if __name__ == '__main__':
    main()
