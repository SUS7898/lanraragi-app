# -*- coding: utf-8 -*-
"""Tries to hit the disk cache race: a late duplicate response re-opens a finished cache entry right when telephoto
re-opens its snapshot. Every round starts cold (no image cache, no page sizes), like reading a book for the first time."""
import json
import sys
import time
import urllib.request

from smoke import *

DB = f"/data/data/{PKG}/databases"


def mode(**kw):
    q = "&".join(f"{k}={v}" for k, v in kw.items())
    with urllib.request.urlopen(f"http://127.0.0.1:{MOCK_PORT}/__mode?{q}", timeout=10) as r:
        return json.load(r)


def cold():
    shell(f"am force-stop {PKG}")
    shell(f"rm -rf /data/data/{PKG}/cache/image_cache")
    db = shell(f"ls {DB} | grep -v -E 'shm|wal|journal' | head -1").strip()
    print("  ", shell(f"sqlite3 {DB}/{db} 'delete from page_info; delete from reading_progress; select count(*) from page_info;'").strip()[:60], end=" ")
    start_app()
    time.sleep(1.5)


def round_(n, title, keys=20, gap=0.35):
    clear_logs()
    cold()
    if not open_detail(title):
        return "no-open"
    ns = nodes()
    r = find("다시 읽기", ns) or find("이어 읽기", ns) or find("읽기", ns, exact=True)
    if r:
        shell(f"input tap {r['x']} {r['y']}")
    for i in range(keys):
        time.sleep(gap)
        shell("input keyevent KEYCODE_DPAD_RIGHT")
        if i % 4 == 3 and not alive():
            break
    time.sleep(3.0)
    c = crashes()
    st = mode()
    print(f"round {n}: alive={alive()} crash={'YES' if c.strip() else 'no'} requests={st['requests']} duplicates={st['duplicates']} urls={st['urls']}", flush=True)
    if c.strip():
        path = os.path.join(SP, f"race_crash_{n}.txt")
        with open(path, "w", encoding="utf-8") as f:
            f.write(c)
        print("  saved", path)
        for line in c.splitlines():
            if "FATAL" in line or "Exception" in line or "Error:" in line:
                print("  ", line[-160:])
                break
        return "crash"
    return "ok"


def race(rounds=10, late_max=500, stop_on_crash=False, phone=False):
    """Cold reading rounds with late duplicate responses. phone=True measures the same at phone size in portrait."""
    if phone:
        shell("wm size 1080x2340")
        shell("wm density 420")
        shell("settings put system accelerometer_rotation 0")
        shell("settings put system user_rotation 0")
        time.sleep(4)
    print(mode(race=1, nonce=1, late_max=late_max, slow=2500, reset=1))
    crashed = 0
    n = 0
    try:
        for n in range(rounds):
            if round_(n, "01 portrait") == "crash":
                crashed += 1
                if stop_on_crash:
                    break
    finally:
        if phone:
            shell("wm size reset")
            shell("wm density reset")
            time.sleep(3)
    ok(f"race: no crash ({'phone portrait' if phone else 'tablet landscape'})", crashed == 0, f"{crashed}/{n + 1} rounds")
    final = mode(race=0, nonce=0)
    ok("race: no duplicate downloads", final["duplicates"] == 0, f"{final['duplicates']} of {final['requests']} requests")
