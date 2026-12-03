# -*- coding: utf-8 -*-
"""More runtime scenarios on top of smoke.py.  python smoke2.py <scenario> [...]"""
import json
import sys
import urllib.request

import smoke
from smoke import *


def mode(**kw):
    q = "&".join(f"{k}={v}" for k, v in kw.items())
    with urllib.request.urlopen(f"http://127.0.0.1:{MOCK_PORT}/__mode?{q}", timeout=10) as r:
        return json.load(r)


def double_esc():
    """Esc twice during the transition must leave only the reader, not the screen below too."""
    clear_logs()
    if not open_reader("08 small"):
        return
    time.sleep(1.5)
    shell("input keyevent KEYCODE_ESCAPE; input keyevent KEYCODE_ESCAPE")
    time.sleep(2.5)
    ns = nodes()
    print("  ", shot("double_esc_detail"))
    on_detail = find("읽기", ns) is not None and find("보기 방식 전환", ns) is None
    ok("Esc twice from [Home, Detail, Reader] stops on the detail screen", on_detail, [n["text"] or n["desc"] for n in ns if n["text"] or n["desc"]][:5])
    healthy("double esc detail")
    to_library()
    # From the "이어 읽기" row the reader sits directly above Home: the second pop would remove Home itself.
    ns = nodes()
    row = None
    heading = find("이어 읽기", ns)
    if heading:
        below = [n for n in ns if n["y"] > heading["y"] + 40 and "08 small" in (n["text"] + n["desc"])]
        row = below[0] if below else None
    print("   continue row item:", bool(row))
    if row:
        tap_xy(row["x"], row["y"], 1.0)
        reader = wait_reader()
        print("   opened from the row, label:", label(reader) if reader else None)
        time.sleep(1.5)
        shell("input keyevent KEYCODE_ESCAPE; input keyevent KEYCODE_ESCAPE")
        time.sleep(2.5)
        ns = nodes()
        print("  ", shot("double_esc_home"))
        ok("Esc twice from [Home, Reader] does not leave a blank screen", find("보기 방식 전환", ns) is not None, len(ns))
        healthy("double esc home")
    start_app()
    to_library()
    # Back arrow double tap
    if open_reader("08 small"):
        ensure_chrome(True)
        n = find("뒤로")
        time.sleep(1.5)
        dtap(n['x'], n['y'])
        time.sleep(2.5)
        ns = nodes()
        ok("back arrow double tap stops on the detail screen", find("읽기", ns) is not None and find("보기 방식 전환", ns) is None)
        healthy("double tap arrow")
    to_library()


def mouse_back():
    """One UI's right button = BACK arrives as KEYCODE_BACK from the mouse: it must not close the book."""
    clear_logs()
    if not open_reader("08 small"):
        return
    ensure_chrome(False)
    time.sleep(0.8)
    before = chrome()
    shell("input mouse keyevent KEYCODE_BACK")
    time.sleep(2.0)
    ns = nodes()
    ok("mouse BACK stays in the reader", label(ns) is not None, label(ns))
    ok("mouse BACK toggles the menus", chrome(ns) != before, f"{before}→{chrome(ns)}")
    healthy("mouse back")
    if label(ns) is not None:
        shell("input mouse keyevent KEYCODE_BACK")
        time.sleep(1.5)
        shell("input keyevent KEYCODE_BACK")
        time.sleep(2.5)
        ns = nodes()
        ok("a real BACK still closes the book", label(ns) is None or find("새로고침", ns) is None)
    healthy("real back")
    to_library()


def corrupt():
    """Damaged pages must show the retry UI, never end the process; a retry after the server recovered must work."""
    clear_logs()
    mode(corrupt_ok=0, reset=1, nonce=1)  # new URLs, so nothing comes from the app's disk cache
    if not open_reader("13 corrupt"):
        return
    key("MOVE_HOME", 2.5)
    ensure_chrome(False)
    time.sleep(0.5)
    print("  ", shot("corrupt_p1"))
    w, h = size()
    # Spreads with 8 pages: [1] [2,3] [4,5] [6,7] [8]. Zoom on what could be displayed, so telephoto decodes tiles from damaged files.
    for i in range(3):
        key("DPAD_RIGHT", 3.0)
        print("   label", label(), "| retry buttons:", sum(1 for n in nodes() if n["text"] == "다시 시도"), "|", shot(f"corrupt_{i}"))
        for x in (w * 3 // 10, w * 7 // 10):
            dtap(x, h // 2)
            time.sleep(2.5)
            if not healthy(f"corrupt zoom {i} x={x}"):
                return
            dtap(x, h // 2)
            time.sleep(1.0)
        ok(f"corrupt step {i} stays in the book", label() is not None and label()[1] == 8, label())
    # Server recovers: page 7 (cut until now) comes back whole, and the retry button must fetch it again. We are on [6,7].
    time.sleep(1.0)
    ns = nodes()
    buttons = [n for n in ns if n["text"] == "다시 시도"]
    print("   at", label(ns), "retry buttons:", len(buttons), shot("corrupt_before_retry"))
    mode(corrupt_ok=1)
    if ok("page 6 (empty) and 7 (error page) show retry buttons", len(buttons) == 2, len(buttons)):
        for b in buttons:
            shell(f"input tap {b['x']} {b['y']}")
        time.sleep(4.0)
        ns = nodes()
        left = sum(1 for n in ns if n["text"] == "다시 시도")
        print("   after retry: retry buttons", left, shot("corrupt_after_retry"))
        ok("retry downloads again and the page appears", left < len(buttons), f"{len(buttons)}→{left}")
    healthy("corrupt retry")
    key("ESCAPE", 2.0)
    mode(corrupt_ok=0, nonce=0)
    to_library()


def extremes():
    """Thin strips, panoramas, 16-bit PNG, progressive JPEG and GIF, in every layout that treats them differently."""
    clear_logs()
    for title in ("14 progressive", "15 thin", "16 panorama", "17 png16", "18 animated"):
        if not open_reader(title):
            healthy(title)
            continue
        time.sleep(4)
        print("  ", shot("ext_" + title[:2] + "_paged"))
        healthy(title + " open")
        w, h = size()
        ensure_chrome(False)
        dtap(w // 3, h // 2)
        time.sleep(3)
        healthy(title + " double tap")
        dtap(w // 3, h // 2)
        time.sleep(1.5)
        for _ in range(3):
            key("DPAD_RIGHT", 2.5)
        healthy(title + " turns")
        print("   memory:", shell(f"dumpsys meminfo {PKG} | grep -E 'TOTAL PSS|Native Heap:|Graphics:' | head -3").strip().replace("\n", " | ")[:200])
        key("W", 3.5)  # webtoon
        print("  ", shot("ext_" + title[:2] + "_webtoon"))
        healthy(title + " webtoon")
        ensure_chrome(False)
        dtap(w // 2, h // 2)  # 2x layout zoom
        time.sleep(3)
        shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.2)} 300")
        time.sleep(2)
        print("  ", shot("ext_" + title[:2] + "_webtoon_zoom"))
        healthy(title + " webtoon zoom")
        dtap(w // 2, h // 2)
        time.sleep(2)
        key("W", 2.5)
        ensure_chrome(True)
        for _ in range(5):  # to the horizontal strip
            n = find("이 작품의 읽기 방향 전환")
            if not n or "가로 연속" in n["desc"]:
                break
            tap_xy(n["x"], n["y"], 2.0)
        print("   mode:", n["desc"] if n else None)
        time.sleep(2)
        print("  ", shot("ext_" + title[:2] + "_strip"))
        key("DPAD_RIGHT", 2.0)
        healthy(title + " strip")
        ensure_chrome(True)
        for _ in range(6):  # back to the default for this archive
            n = find("이 작품의 읽기 방향 전환")
            if not n or "우→좌 넘김" in n["desc"]:
                break
            tap_xy(n["x"], n["y"], 1.5)
        key("ESCAPE", 2.0)
        healthy(title + " exit")


def native_exit():
    """A native crash must show up in Settings → 최근 크래시 로그 after the restart."""
    clear_logs()
    start_app()
    pid = shell(f"pidof {PKG}").strip()
    print("   pid", pid)
    shell(f"kill -11 {pid}")
    time.sleep(4)
    print("   exit-info:", shell(f"dumpsys activity exit-info {PKG} | grep -m3 -E 'reason=|ApplicationExitInfo'").strip()[:200])
    clear_logs()
    start_app()
    time.sleep(3)
    to_library()
    n = find("설정", exact=True)
    tap_xy(n["x"], n["y"], 2.0)
    w, h = size()
    item = None
    for _ in range(14):
        ns = nodes()
        item = find("최근 크래시 로그", ns)
        if item:
            break
        shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.25)} 300")
        time.sleep(0.8)
    if ok("the crash log item appears", item is not None):
        tap_xy(item["x"], item["y"], 1.5)
        ns = nodes()
        text = next((n["text"] for n in ns if "비정상 종료" in n["text"]), "")
        print("  ", shot("native_exit_log"))
        print("   log:", text[:300].replace("\n", " | "))
        ok("the log names the native crash", "네이티브 크래시" in text)
        key("BACK", 1.0)
    healthy("native exit")
    to_library()


def closing_wheel():
    """A wheel notch or key right after closing a book must not reach the reader that is fading out."""
    from rii import Rii
    clear_logs()
    if not open_reader("09 odd"):
        return
    set_mode("우→좌 넘김")
    ensure_chrome(False)
    key("MOVE_END", 2.5)
    ok("at the last page", cur() == 7, cur())
    r = Rii()
    r.plug()
    time.sleep(1.5)
    r.corner()
    for _ in range(10):
        r.move(60, 40, pause=0.03)
    time.sleep(0.5)
    shell("input keyevent KEYCODE_ESCAPE")
    r.wheel(-2, 0.1)   # within the 0.7 s fade-out
    time.sleep(3.0)
    ns = nodes()
    print("   after Esc + wheel:", label(ns), [n["text"] or n["desc"] for n in ns if n["text"] or n["desc"]][:4])
    ok("no other book opened by itself", label(ns) is None and find("09 odd", ns) is not None)
    healthy("closing wheel")
    r.unplug()
    # and a mid-book close keeps its page
    to_library()
    if open_reader("08 small"):
        key("MOVE_HOME", 1.5)
        for _ in range(4):
            key("DPAD_RIGHT", 1.0)
        before = cur()
        shell("input keyevent KEYCODE_ESCAPE; input keyevent KEYCODE_DPAD_RIGHT")
        time.sleep(3.0)
        ns = nodes()
        progress = next((n["text"] for n in ns if LABEL.match(n["text"])), "")
        print("   closed at", before, "| detail progress:", progress)
        ok("a key during the fade-out does not move the saved page", progress.startswith(f"{before} /"), progress)
        healthy("closing key")
    to_library()


def webtoon_retry():
    """Webtoon rows wait for the page size: a broken page must offer a retry instead of an endless spinner."""
    clear_logs()
    mode(corrupt_ok=0, reset=1, nonce=1)
    shell(f"sqlite3 /data/data/{PKG}/databases/lrrviewer.db 'delete from page_info;'")
    if not open_reader("13 corrupt"):
        return
    ok("webtoon mode", set_mode("웹툰"))
    ensure_chrome(False)
    key("MOVE_HOME", 3.0)
    # A row of unknown size is 0.7 wide with its button in the middle, about one screen below the row's top.
    # Flings moved almost exactly one row each and never showed it: step by keys (0.9 of the screen) instead.
    seen = set()
    for _ in range(22):
        ns = nodes()
        cur = label(ns)
        if cur and find("다시 시도", ns):
            seen.add(cur[0])
        key("DPAD_DOWN", 1.2)
    print("   pages showing a retry:", sorted(seen), shot("webtoon_retry_before").split(chr(92))[-1])
    # Pages 5-7 are an HTML error, an empty body and an HTML error: no size, so the row must not spin forever.
    ok("broken pages offer a retry in webtoon mode", {5, 6, 7} <= seen, sorted(seen))
    healthy("webtoon broken")
    mode(corrupt_ok=1)  # page 7 is served properly from now on
    fixed = None
    for _ in range(14):
        ns = nodes()
        cur = label(ns)
        button = find("다시 시도", ns)
        if cur and cur[0] == 7 and button:
            shell(f"input tap {button['x']} {button['y']}")
            time.sleep(3.0)
            ns = nodes()
            fixed = label(ns) == cur and not find("다시 시도", ns)
            break
        key("DPAD_UP", 1.2)
    print("  ", shot("webtoon_retry_after").split(chr(92))[-1])
    ok("retry reads the page again and shows it", fixed, fixed)
    healthy("webtoon retry")
    ok("back to RTL", set_mode("우→좌 넘김"))
    key("ESCAPE", 2.0)
    mode(corrupt_ok=0, nonce=0)
    to_library()


SCENARIOS = dict(smoke.SCENARIOS)
SCENARIOS.update({f.__name__: f for f in (double_esc, mouse_back, corrupt, extremes, native_exit, closing_wheel, webtoon_retry)})

if __name__ == "__main__":
    for name in sys.argv[1:]:
        print(f"===== {name} =====", flush=True)
        SCENARIOS[name]()
    passed = sum(1 for _, c, _ in RESULTS if c)
    print(f"\n{passed}/{len(RESULTS)} passed")
    for n, c, d in RESULTS:
        if not c:
            print("  FAILED:", n, d)
