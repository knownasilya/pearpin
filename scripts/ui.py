#!/usr/bin/env python3
# Tiny UI driver over adb + uiautomator, for the CI screenshot run.
#   ui.py tap TEXT [timeout]        tap the node whose text or description is TEXT
#   ui.py wait TEXT [timeout]       wait until TEXT is on screen
#   ui.py tap-class CLASS [timeout] tap the first node of that class
# TEXT matches exactly, or as a substring when it starts with "~".
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def dump():
    r = subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], capture_output=True, text=True)
    if "ERROR" in r.stdout + r.stderr:
        print("ui.py:", (r.stdout + r.stderr).strip(), file=sys.stderr)
    out = subprocess.run(["adb", "exec-out", "cat", "/sdcard/ui.xml"], capture_output=True).stdout
    try:
        return ET.fromstring(out)
    except ET.ParseError:
        return None


def matches(node, want, by_class):
    if by_class:
        return node.get("class") == want
    for attr in ("text", "content-desc"):
        v = node.get(attr) or ""
        if want.startswith("~") and want[1:] in v:
            return True
        if v == want:
            return True
    return False


def find(want, by_class, timeout):
    end = time.time() + timeout
    while time.time() < end:
        root = dump()
        if root is not None:
            # A slow emulator shows "X isn't responding" dialogs over the app.
            nodes = list(root.iter("node"))
            if any("isn't responding" in (n.get("text") or "") for n in nodes):
                for n in nodes:
                    if n.get("text") == "Wait":
                        tap(n)
                time.sleep(1)
                continue
            for node in nodes:
                if matches(node, want, by_class):
                    return node
        time.sleep(1)
    sys.exit(f"ui.py: '{want}' not found in {timeout}s")


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    subprocess.run(["adb", "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)], check=True)


cmd, want = sys.argv[1], sys.argv[2]
timeout = float(sys.argv[3]) if len(sys.argv) > 3 else 30
node = find(want, cmd == "tap-class", timeout)
if cmd in ("tap", "tap-class"):
    tap(node)
