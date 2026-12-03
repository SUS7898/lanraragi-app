# -*- coding: utf-8 -*-
"""Small adb UI driver: dump the accessibility tree, tap nodes by text/desc, screenshots, crash checks."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk", "platform-tools", "adb.exe")
SERIAL = os.environ.get("EMU", "emulator-5560")
SP = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")  # screenshots, crash dumps
os.makedirs(SP, exist_ok=True)
os.environ["ANDROID_ADB_SERVER_PORT"] = "5099"
# Not 3000: Steam and dev servers like to sit on 127.0.0.1:3000, and that wins over the mock bound to 0.0.0.0.
MOCK_PORT = int(os.environ.get("LRR_MOCK_PORT", "39300"))


def adb(*a, check=False, timeout=60, binary=False):
    r = subprocess.run([ADB, "-s", SERIAL, *a], capture_output=True, timeout=timeout)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace") + r.stderr.decode("utf-8", "replace")


def shell(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def dump():
    out = shell("uiautomator dump --compressed /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml", timeout=40)
    i = out.find("<?xml")
    if i < 0:
        return []
    try:
        root = ET.fromstring(out[i:])
    except ET.ParseError:
        return []
    nodes = []
    for n in root.iter("node"):
        b = re.findall(r"\d+", n.get("bounds", "0,0,0,0"))
        nodes.append({"text": n.get("text", ""), "desc": n.get("content-desc", ""), "cls": n.get("class", "").split(".")[-1], "click": n.get("clickable") == "true", "x": (int(b[0]) + int(b[2])) // 2, "y": (int(b[1]) + int(b[3])) // 2, "b": tuple(map(int, b)), "pkg": n.get("package", "")})
    return nodes


def show(nodes=None):
    nodes = dump() if nodes is None else nodes
    for n in nodes:
        if n["text"] or n["desc"]:
            print(f'{n["cls"][:14]:14} ({n["x"]:4},{n["y"]:4}) {"C" if n["click"] else " "} {n["text"]!r} {n["desc"]!r}')
    print("package:", nodes[0]["pkg"] if nodes else "?")


def find(q, nodes=None, exact=False):
    nodes = dump() if nodes is None else nodes
    for n in nodes:
        t = n["text"] + "|" + n["desc"]
        if (exact and q in (n["text"], n["desc"])) or (not exact and q in t):
            return n
    return None


def tap(q, wait=1.0, exact=False):
    n = find(q, exact=exact)
    if not n:
        print("NOT FOUND:", q)
        return False
    shell(f"input tap {n['x']} {n['y']}")
    time.sleep(wait)
    return True


def shot(name):
    data = adb("exec-out", "screencap -p", binary=True, timeout=60)
    path = os.path.join(SP, name + ".png")
    with open(path, "wb") as f:
        f.write(data)
    return path


def top():
    out = shell("dumpsys activity activities | grep -E 'topResumedActivity|ResumedActivity' | head -2")
    return out.strip()


def crashes(since=None):
    cmd = "logcat -d -b crash"
    return shell(cmd, timeout=30)


def clear_logs():
    shell("logcat -b all -c")


def status():
    pid = shell("pidof com.sus7898.lrrviewer").strip()
    print("pid:", pid or "(not running)", "|", top().replace("\n", " ")[:160])
    c = crashes()
    if c.strip():
        print("=== CRASH BUFFER ===")
        print(c[-6000:])
    else:
        print("crash buffer empty")
    return pid


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "show":
        show()
    elif cmd == "tap":
        print(tap(sys.argv[2]))
    elif cmd == "shot":
        print(shot(sys.argv[2]))
    elif cmd == "status":
        status()
