"""Prints the bounds of the focused element if it (or anything inside it) shows the given
text; exits 1 otherwise. With --find, prints the bounds of any element with that text.
Used by guide_shots.sh with `uiautomator dump` output."""
import re
import sys
import xml.etree.ElementTree as ET

args = [a for a in sys.argv[1:] if not a.startswith("--")]
want, path = args[0].lower(), args[1]
root = ET.parse(path).getroot()


def texts(node):
    for n in node.iter("node"):
        yield (n.get("text") or "") + " " + (n.get("content-desc") or "")


def bounds(node):
    return ",".join(re.findall(r"\d+", node.get("bounds", "")))


if "--find" in sys.argv:
    for n in root.iter("node"):
        if want in (n.get("text") or "").lower():
            print(bounds(n))
            sys.exit(0)
    sys.exit(1)

for n in root.iter("node"):
    if n.get("focused") == "true" and any(want in t.lower() for t in texts(n)):
        print(bounds(n))
        sys.exit(0)
sys.exit(1)
