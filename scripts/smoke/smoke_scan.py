# -*- coding: utf-8 -*-
"""Server scan screen (docs/design/2026-12-server-scan.md) against mock_lrr.py: open from Settings, rescan (+3 archives),
"신규 보기" opens the library on NEW only, tag the untagged archives with the mock plugin (one in three fails).
Needs an API key in the app (any value: the mock server does not check it); `scan` types one when the screen asks for it."""
import time

from smoke import find, healthy, key, nodes, ok, shell, size, tap, tap_xy, to_library
from ui import clear_logs, shot


def scroll_to(text, tries=8, exact=False):
    w, h = size()
    for _ in range(tries):
        n = find(text, exact=exact)
        if n:
            return n
        shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.35)} 300")
        time.sleep(0.8)
    return None


def to_settings():
    to_library()
    ok("settings tab", tap("설정", wait=1.5, exact=True))


def ensure_api_key():
    to_settings()
    n = scroll_to("API 키 (선택)")
    if not ok("api key field", n is not None):
        return
    tap_xy(n["x"], n["y"], 1.0)
    shell("input text smoke-key")
    key("BACK", 0.8)
    s = scroll_to("저장")
    if s:
        tap_xy(s["x"], s["y"], 2.0)


def open_scan():
    to_settings()
    n = scroll_to("서버 스캔·정리")
    if not ok("scan entry in settings", n is not None):
        return False
    tap_xy(n["x"], n["y"], 2.5)
    return ok("scan screen", find("콘텐츠 폴더 재스캔") is not None)


def confirm(button):
    if not tap(button, wait=1.2, exact=True):
        return False
    return tap("실행", wait=1.5, exact=True)


def scan():
    clear_logs()
    if not open_scan():
        return
    if find("API 키가 필요합니다"):
        key("BACK", 1.0)
        ensure_api_key()
        if not open_scan():
            return
    ok("watcher status shown", find("실행 중 (PID 4242)") is not None)
    ok("untagged counted", find("미태그 0권") is not None or find("미태그") is not None)

    ok("rescan confirmed", confirm("재스캔"))
    done = None
    for _ in range(30):
        done = find("완료 ·")
        if done:
            break
        time.sleep(2)
    ok("rescan done with +3", done is not None and "(+3)" in done["text"], done["text"] if done else "")
    shot("scan_rescan_done")

    tap("신규 보기", wait=3.0, exact=True)
    texts = [n["text"] for n in nodes() if n["text"]]
    ok("new-only library shows the rescanned archives", any("rescanned" in t for t in texts), texts[:12])
    key("BACK", 1.5)  # view stack: back to the library before "신규 보기"

    if not open_scan():
        return
    n = scroll_to("미태그 3권")
    ok("3 untagged after rescan", n is not None)
    # exact: "실행" alone (the hint and watcher lines contain it as a substring, e.g. "실행 중 (PID …)").
    run = scroll_to("실행", exact=True)
    ok("tagging run button", run is not None)
    if run:
        tap_xy(run["x"], run["y"], 1.2)
        ok("tagging confirmed", tap("실행", wait=1.5, exact=True))  # dialog button
    fin = None
    for _ in range(30):
        fin = find("3 / 3 완료")
        if fin:
            break
        time.sleep(2)
    ok("tagging finished 3/3 with failures counted", fin is not None and "실패 1" in fin["text"], fin["text"] if fin else "")
    shot("scan_tagging_done")

    for name in ("없는 것만", "비우기"):
        n = scroll_to(name, exact=True)
        if n:
            tap_xy(n["x"], n["y"], 1.2)
            tap("실행", wait=3.0, exact=True)
    ok("thumbnails done", scroll_to("완료. 표지가") is not None)
    healthy("scan")
