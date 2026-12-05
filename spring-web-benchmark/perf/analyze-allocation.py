#!/usr/bin/env python3
"""Aggregate JFR ObjectAllocationSample events by the first framework frame in the stack.

Usage:
  jfr print --events jdk.ObjectAllocationSample --stack-depth 16 app.jfr > samples.txt
  python3 analyze-allocation.py samples.txt [--thread sub[,sub...]] [--top N] [--match method[,method...]]

Thread names differ by Netty transport (epoll vs nio) and by load driver; pass a
comma-separated list to cover all request threads, e.g. --thread epoll,nio.

The weight of ObjectAllocationSample is the sampled-allocation estimate in bytes
(JFR prints human units: B/kB/MB). Aggregating it by the topmost io.springperf
frame gives an allocation hotspot ranking that is attributable to framework code,
instead of to JDK internals (String.substring, JsonFactory, etc.).
"""

import argparse
import collections
import re
import sys

LINE_CLASS = re.compile(r"^\s*objectClass = (\S+)")
LINE_WEIGHT = re.compile(r"^\s*weight = ([0-9.]+)\s*(B|kB|MB|GB)?")
LINE_THREAD = re.compile(r'^\s*eventThread = "([^"]+)"')
LINE_FRAME = re.compile(r"^\s{4}(\S+)\.(<init>|\w+)\(")

UNIT = {"B": 1, "kB": 1024, "MB": 1024 * 1024, "GB": 1024 * 1024 * 1024,
        None: 1}


def parse(path):
    events = []
    cur = None
    in_stack = False
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        for line in f:
            if line.startswith("jdk.ObjectAllocationSample {"):
                cur = {"class": None, "weight": 0, "thread": None, "frames": []}
                in_stack = False
                continue
            if cur is None:
                continue
            m = LINE_CLASS.match(line)
            if m:
                cur["class"] = m.group(1)
                continue
            m = LINE_WEIGHT.match(line)
            if m:
                cur["weight"] = float(m.group(1)) * UNIT.get(m.group(2), 1)
                continue
            m = LINE_THREAD.match(line)
            if m:
                cur["thread"] = m.group(1)
                continue
            if "stackTrace = [" in line:
                in_stack = True
                continue
            if in_stack:
                if line.strip() == "]":
                    in_stack = False
                    events.append(cur)
                    cur = None
                    continue
                m = LINE_FRAME.match(line)
                if m:
                    cur["frames"].append(m.group(1) + "." + m.group(2))
    return events


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("--thread", default="epollEventLoopGroup,nioEventLoopGroup",
                    help="comma-separated substrings; count threads matching any (empty = all)")
    ap.add_argument("--top", type=int, default=30)
    ap.add_argument("--class-top", type=int, default=15)
    ap.add_argument("--match", default="",
                    help="comma-separated method fragments to report separately")
    args = ap.parse_args()

    events = parse(args.input)
    threads = [t for t in args.thread.split(",") if t]
    if threads:
        events = [e for e in events if any(t in (e["thread"] or "") for t in threads)]

    total = sum(e["weight"] for e in events)
    print(f"events={len(events)}  sampled_bytes={total / (1024 * 1024):.1f} MB"
          f"  thread_filter={threads!r}")
    if not events:
        print("no events matched the filter; try --thread '' for all threads")
        return

    by_frame = collections.Counter()
    frame_count = collections.Counter()
    by_class = collections.Counter()
    for e in events:
        by_class[e["class"]] += e["weight"]
        fw = [fr for fr in e["frames"] if fr.startswith("io.springperf.")]
        key = fw[0] if fw else "<non-framework>"
        by_frame[key] += e["weight"]
        frame_count[key] += 1

    print(f"\n{'=' * 78}")
    print(f"TOP {args.top} ALLOCATION SITES (first io.springperf frame in stack)")
    print("=" * 78)
    for key, w in by_frame.most_common(args.top):
        print(f"  {w / (1024 * 1024):8.1f} MB  {w * 100 / total:5.1f}%  "
              f"{frame_count[key]:6d} samples  {key}")

    print(f"\n{'=' * 78}")
    print(f"TOP {args.class_top} ALLOCATED CLASSES")
    print("=" * 78)
    for key, w in by_class.most_common(args.class_top):
        print(f"  {w / (1024 * 1024):8.1f} MB  {w * 100 / total:5.1f}%  {key}")

    if args.match:
        candidates = [m for m in args.match.split(",") if m]
        print(f"\n{'=' * 78}")
        print("MATCHED METHODS (fragment match anywhere in stack)")
        print("=" * 78)
        for cand in candidates:
            w = sum(e["weight"] for e in events if any(cand in fr for fr in e["frames"]))
            n = sum(1 for e in events if any(cand in fr for fr in e["frames"]))
            print(f"  {w / (1024 * 1024):8.1f} MB  {w * 100 / total:5.1f}%  {n:6d} samples  {cand}")


if __name__ == "__main__":
    sys.exit(main())
