# -*- coding: utf-8 -*-
"""Server scan (docs/design/2026-12-bundle-a.md A4) against a freshly started mock_lrr.py: "새 파일 찾기" from the library chip
(+2 archives, banner, "보기" = NEW only), a refused request (success 0), the full rescan on the scan screen (+3), then tag the
5 untagged archives with the mock plugin (one in three fails).
The mock has no password by default, so no API key is needed; with LRR_MOCK_PASSWORD=1 `scan` types one when asked for it."""
import time
import urllib.request

from smoke import find, healthy, key, nodes, ok, shell, size, tap, tap_xy, to_library
from ui import MOCK_PORT, clear_logs, shot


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
    return ok("scan screen", find("전체 재스캔", exact=True) is not None)


def confirm(button):
    if not tap(button, wait=1.2, exact=True):
        return False
    return tap("실행", wait=1.5, exact=True)


def wait_for(*texts, tries=40):
    """The first node containing one of [texts]. A scan ends 30 s after its last new archive, so this can take a minute."""
    for _ in range(tries):
        ns = nodes()
        for t in texts:
            n = find(t, ns)
            if n:
                return n
        time.sleep(2)
    return None


def mock_mode(query):
    urllib.request.urlopen(f"http://127.0.0.1:{MOCK_PORT}/__mode?{query}", timeout=10).read()


def find_chip(text):
    """The scan chip is the last one of the filter row: scroll the row to its end first."""
    for _ in range(6):
        n = find(text, exact=True)
        if n:
            return n
        row = find("완독 숨김", exact=True) or find("평점") or find("전체 카테고리")
        if not row:
            return None
        w, _h = size()
        shell(f"input swipe {int(w * 0.85)} {row['y']} {int(w * 0.15)} {row['y']} 300")
        time.sleep(0.8)
    return None


def library_scan():
    """Library chip -> confirmation -> banner -> "보기"."""
    to_library()
    chip = find_chip("새 파일 찾기")
    if not ok("library chip", chip is not None):
        return
    tap_xy(chip["x"], chip["y"], 2.0)
    ok("chip asks first", find("아직 등록되지 않은 파일만") is not None)
    ok("chip confirmed", tap("실행", wait=1.5, exact=True))
    ok("banner while running", wait_for("새 파일 확인 중", tries=5) is not None)
    done = wait_for("새 작품 +", "아직 새 작품이 없습니다", "스캔 요청 실패")
    ok("banner done with +2", done is not None and "+2권" in done["text"], done["text"] if done else "")
    shot("scan_banner_done")
    time.sleep(5)  # the snackbar covers nothing, but let it go before reading the list
    ok("banner opens NEW only", tap("보기", wait=3.0, exact=True))
    texts = [n["text"] for n in nodes() if n["text"]]
    ok("NEW list shows the found archives", any("found" in t for t in texts), texts[:12])
    ok("banner closed", find("새 작품 +") is None)
    key("BACK", 1.5)


def scan():
    clear_logs()
    if not open_scan():
        return
    if find("API 키가 필요합니다"):
        key("BACK", 1.0)
        ensure_api_key()
    library_scan()

    if not open_scan():
        return
    mock_mode("scan_fail=1")
    ok("refused scan confirmed", confirm("새 파일 찾기"))
    ok("success 0 shown as a failure", wait_for("스캔 요청 실패", tries=5) is not None)
    mock_mode("scan_fail=0")
    ok("full rescan confirmed", confirm("전체 재스캔"))
    done = wait_for("지금까지 +", "아직 새 작품이 없습니다", "스캔 요청 실패")
    ok("full rescan done with +3", done is not None and "+3권" in done["text"], done["text"] if done else "")
    ok("watcher status shown", scroll_to("실행 중 (PID 4242)") is not None)
    shot("scan_rescan_done")
    key("BACK", 1.0)

    if not open_scan():
        return
    n = scroll_to("미태그 5권")
    ok("5 untagged after both scans", n is not None)
    # exact: "실행" alone (the hint and watcher lines contain it as a substring, e.g. "실행 중 (PID …)").
    run = scroll_to("실행", exact=True)
    ok("tagging run button", run is not None)
    if run:
        tap_xy(run["x"], run["y"], 1.2)
        ok("tagging confirmed", tap("실행", wait=1.5, exact=True))  # dialog button
    fin = None
    for _ in range(30):
        fin = find("5 / 5 완료")
        if fin:
            break
        time.sleep(2)
    # Mock job ids 5001..5005: 5001 and 5004 are the "every third" failures.
    ok("tagging finished 5/5 with failures counted", fin is not None and "실패 2" in fin["text"], fin["text"] if fin else "")
    shot("scan_tagging_done")

    for name in ("없는 것만", "비우기"):
        n = scroll_to(name, exact=True)
        if n:
            tap_xy(n["x"], n["y"], 1.2)
            tap("실행", wait=3.0, exact=True)
    ok("thumbnails done", scroll_to("완료. 표지가") is not None)
    healthy("scan")
