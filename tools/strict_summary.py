"""Groups StrictMode reports (from the emulator test's log, retraced) by kind and by the
first place in the app's own code, with how often and how long they took."""
import re, sys, collections

text = sys.stdin.read().splitlines()
groups = collections.defaultdict(lambda: [0, 0])
kind = dur = None
seen_frame = True
for line in text:
    m = re.search(r"StrictMode policy violation(?:; ~duration=(\d+) ms)?: [\w.]*\.(\w+Violation)", line)
    if m:
        if not seen_frame and kind: groups[(kind, "(framework only)")][0] += 1
        kind, dur, seen_frame = m.group(2), int(m.group(1) or 0), False
        continue
    m = re.search(r"at (tv\.plexflix\.app\.[\w.$]+\([^)]*\))", line)
    if m and kind and not seen_frame:
        g = groups[(kind, m.group(1))]
        g[0] += 1; g[1] = max(g[1], dur)
        seen_frame = True
print(f"{sum(v[0] for v in groups.values())} reports")
for (k, where), (n, d) in sorted(groups.items(), key=lambda kv: -kv[1][0])[:40]:
    print(f"{n:5d}x  {k:28s} max {d:4d} ms  {where}")
