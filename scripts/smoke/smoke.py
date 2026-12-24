# -*- coding: utf-8 -*-
"""Runtime smoke matrix of the reader, driven over adb.  python smoke.py <scenario> [<scenario> ...]"""
import json
import os
import re
import subprocess
import sys
import time

from ui import *

PKG = "com.sus7898.lrrviewer"
RESULTS = []
ARCHIVES = [
    ("01 portrait", 40), ("02 large", 24), ("03 mixed", 18), ("04 webtoon", 6), ("05 webp", 20), ("06 png", 16),
    ("07 huge", 8), ("08 small", 30), ("09 odd", 7), ("10 two", 2), ("11 one", 1), ("12 wide", 11),
]
LABEL = re.compile(r"^(\d+) / (\d+)")


def ok(name, cond, detail=""):
    RESULTS.append((name, bool(cond), str(detail)))
    print(("  ok   " if cond else " FAIL  ") + name + (f"  [{detail}]" if detail != "" else ""), flush=True)
    return bool(cond)


def alive():
    return bool(shell(f"pidof {PKG}").strip())


def healthy(name):
    """Crash buffer empty and process alive; saves any crash text next to the screenshots."""
    c = crashes()
    if c.strip():
        ok(name + ": crash buffer empty", False)
        path = os.path.join(SP, "crash_" + re.sub(r"\W+", "_", name)[:50] + ".txt")
        with open(path, "w", encoding="utf-8") as f:
            f.write(c)
        print("  crash saved:", path)
        print(c[-3000:])
        clear_logs()
        return False
    if not alive():
        ok(name + ": process alive", False)
        print(shell("logcat -d -t 60 | grep -iE 'lrrviewer|lowmemory|am_kill|am_proc_died|signal' | tail -15"))
        return False
    return True


def nodes(retries=5):
    for _ in range(retries):
        n = dump()
        if n:
            return n
        time.sleep(0.8)
    return []


def label(ns=None):
    ns = nodes() if ns is None else ns
    if find("서버 재추출", ns):  # the detail screen's progress row reads the same way
        return None
    for n in ns:
        m = LABEL.match(n["text"])
        if m:
            return int(m.group(1)), int(m.group(2))
    return None


def cur(ns=None):
    lab = label(ns)
    return lab[0] if lab else None


def chrome(ns=None):
    return find("새로고침", nodes() if ns is None else ns) is not None


def key(code, pause=1.0):
    shell(f"input keyevent KEYCODE_{code}")
    time.sleep(pause)


def combo(*codes, pause=1.0):
    shell("input keycombination " + " ".join("KEYCODE_" + c for c in codes))
    time.sleep(pause)


def tap_xy(x, y, pause=1.0):
    shell(f"input tap {x} {y}")
    time.sleep(pause)


def dtap(x, y):
    """Two taps ~150 ms apart: two separate input commands in a row are too slow to count as a double tap."""
    shell(f"input tap {x} {y} & sleep 0.15; input tap {x} {y}; wait")


def size():
    """Current logical display size, honouring rotation."""
    out = shell("dumpsys window displays | grep -m1 -E ' cur='")
    m = re.search(r"cur=(\d+)x(\d+)", out)
    return (int(m.group(1)), int(m.group(2))) if m else (2560, 1600)


def start_app():
    shell(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)


def to_library():
    for _ in range(7):
        ns = nodes()
        if find("보기 방식 전환", ns):
            return True
        if not alive() or (ns and ns[0]["pkg"] != PKG):  # crashed, or backed out to the launcher
            start_app()
            continue
        key("BACK", 1.2)
    return find("보기 방식 전환") is not None


def wait_reader(timeout=40):
    t0 = time.time()
    while time.time() - t0 < timeout:
        ns = nodes(retries=2)
        if label(ns):
            return ns
        if not alive():
            return None
        time.sleep(1)
    return None


def scroll_find(title, tries=8):
    w, h = size()
    for i in range(tries):
        n = None
        for c in nodes():
            if title in c["text"] and c["y"] > h * 0.12:
                n = c
        if n:
            return n
        shell(f"input swipe {w // 2} {int(h * 0.75)} {w // 2} {int(h * 0.3)} 400")
        time.sleep(1)
    return None


def open_detail(title):
    if not to_library():
        ok(f"reach library for {title}", False)
        return False
    n = scroll_find(title)
    if not n:
        ok(f"find {title} in library", False)
        return False
    tap_xy(n["x"], n["y"], 2.5)
    return True


def open_reader(title):
    """Opens the archive from the library (via the detail screen) and waits for the page label."""
    if not open_detail(title):
        return False
    ns = nodes()
    if not label(ns):
        n = find("이어 읽기", ns) or find("다시 읽기", ns) or find("읽기", ns, exact=True)
        if not n:
            ok(f"read button of {title}", False)
            show(ns)
            return False
        tap_xy(n["x"], n["y"], 1.5)
    ns = wait_reader()
    return ok(f"reader opens: {title}", ns is not None, label(ns) if ns else "no label")


def ensure_chrome(want=True):
    ns = nodes()
    if chrome(ns) != want:
        key("M", 1.0)


def set_mode(part, tries=4):
    """Picks this archive's reading mode [part] in the menu of the bottom bar button."""
    for _ in range(tries):
        ensure_chrome(True)
        time.sleep(0.5)
        n = find("이 작품의 읽기 방향 전환")
        if n is None:
            time.sleep(1.0)
            continue
        if part in n["desc"]:
            return True
        tap_xy(n["x"], n["y"], 1.2)
        # Not "기본값 따름 (…)", which names a mode too.
        n = next((x for x in nodes() if part in x["text"] and "기본값" not in x["text"]), None)
        if n:
            tap_xy(n["x"], n["y"], 2.0)
        else:
            key("BACK", 1.0)
    return False


def end_card():
    """The end card on the last page: only with the menus, or after a step past the end."""
    ensure_chrome(True)
    time.sleep(0.6)
    return find("다 읽었어요") is not None


# ---------------------------------------------------------------------------------------------------- scenarios


def all_archives():
    """Every fixture: open, step forward with the arrow key, jump to the end, come back."""
    clear_logs()
    for title, total in ARCHIVES:
        if not open_reader(title):
            healthy(title)
            continue
        shot_name = "all_" + title[:2]
        lab = label()
        ok(f"{title}: page count", lab and lab[1] == total, lab)
        key("MOVE_HOME", 1.2)
        for i in range(min(5, max(0, total // 2 - 1))):  # stay inside the book: spreads hold two pages
            key("DPAD_RIGHT", 1.3)
        healthy(title + " stepping")
        print("  ", shot(shot_name + "_mid"))
        key("MOVE_END", 2.0)
        ns = nodes()
        ok(f"{title}: End reaches the last page", cur(ns) == total, label(ns))
        ok(f"{title}: end card shown", end_card())
        print("  ", shot(shot_name + "_end"))
        healthy(title + " end")
        key("ESCAPE", 1.5)
        healthy(title + " exit")


def keys():
    """Every mapped key on a two-page spread reader."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    ok("Home → page 1", cur() == 1, cur())
    key("DPAD_RIGHT", 1.3)
    a = cur()
    ok("→ leaves the cover", a == 2, a)
    for code, sign in [("SPACE", 1), ("ENTER", 1), ("PAGE_DOWN", 1), ("DPAD_DOWN", 1), ("MEDIA_NEXT", 1), ("DPAD_CENTER", 1),
                       ("PAGE_UP", -1), ("DPAD_UP", -1), ("DPAD_LEFT", -1), ("DEL", -1), ("MEDIA_PREVIOUS", -1)]:
        before = cur()
        key(code, 1.3)
        after = cur()
        ok(f"{code} turns {'forward' if sign > 0 else 'back'}", before and after and (after - before) * sign > 0, f"{before}→{after}")
    before = cur()
    combo("SHIFT_LEFT", "SPACE", pause=1.3)
    after = cur()
    ok("Shift+Space goes back", before and after and after < before, f"{before}→{after}")
    before = cur()
    combo("SHIFT_LEFT", "ENTER", pause=1.3)
    after = cur()
    ok("Shift+Enter goes back", before and after and after < before, f"{before}→{after}")
    before = cur()
    key("VOLUME_DOWN", 1.3)
    after = cur()
    ok("Volume down = next", before and after and after > before, f"{before}→{after}")
    before = cur()
    key("VOLUME_UP", 1.3)
    after = cur()
    ok("Volume up = previous", before and after and after < before, f"{before}→{after}")
    healthy("page keys")

    before = chrome()
    key("M", 1.0)
    ok("M toggles the menus", chrome() != before)
    key("M", 1.0)
    ok("M toggles back", chrome() == before)

    key("G", 2.0)
    ns = nodes()
    ok("G opens the page grid", find("전체 페이지", ns) is not None)
    print("  ", shot("keys_grid"))
    healthy("grid open")
    key("BACK", 1.5)
    ns = nodes()
    ok("Back closes the grid and stays in the reader", find("새로고침", ns) is not None or label(ns) is not None)
    healthy("grid closed")

    key("W", 2.0)
    ensure_chrome(True)
    ns = nodes()
    t = next((n["text"] for n in ns if LABEL.match(n["text"]) and "웹툰" in n["text"]), "")
    ok("W → webtoon override", "웹툰" in t or find("자동 스크롤", ns) is not None, t)
    print("  ", shot("keys_webtoon"))
    healthy("W webtoon")
    key("A", 3.0)
    print("  ", shot("keys_autoscroll"))
    healthy("A auto-scroll on")
    key("A", 1.0)
    key("W", 2.0)
    ensure_chrome(True)
    ns = nodes()
    ok("W → back to paging", find("자동 스크롤", ns) is None)
    healthy("W back")

    key("ESCAPE", 1.5)
    ns = nodes()
    ok("Esc leaves the reader", label(ns) is None or find("새로고침", ns) is None)
    healthy("Esc")


def touch():
    """Tap zones, centre tap, swipes, long-press menu."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    w, h = size()
    ensure_chrome(False)
    time.sleep(0.5)
    tap_xy(w // 2, h // 2, 1.2)
    ok("centre tap shows the menus", chrome())
    tap_xy(w // 2, h // 2, 1.2)
    ok("centre tap hides the menus", not chrome())
    a = cur()
    tap_xy(int(w * 0.08), h // 2, 1.5)  # RTL: left = forward
    b = cur()
    ok("left zone = forward in RTL", a and b and b > a, f"{a}→{b}")
    tap_xy(int(w * 0.92), h // 2, 1.5)
    c = cur()
    ok("right zone = back in RTL", b and c and c < b, f"{b}→{c}")
    a = cur()
    shell(f"input swipe {int(w * 0.2)} {h // 2} {int(w * 0.8)} {h // 2} 250")  # RTL: drag right = forward
    time.sleep(1.5)
    b = cur()
    ok("swipe turns the page", a and b and b != a, f"{a}→{b}")
    healthy("taps and swipes")
    shell(f"input swipe {w // 3} {h // 2} {w // 3} {h // 2} 900")
    time.sleep(1.5)
    ns = nodes()
    ok("long press opens the page menu", find("이 페이지를 썸네일로 지정", ns) is not None)
    print("  ", shot("touch_menu"))
    key("BACK", 1.2)
    healthy("long press")
    key("ESCAPE", 1.5)


def interrupt():
    """A key press during a finger drag must not kill the key/tap navigation."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    key("DPAD_RIGHT", 1.3)
    a = cur()
    key("DPAD_RIGHT", 1.3)
    b = cur()
    ok("arrow works before the drag", a and b and b > a, f"{a}→{b}")
    w, h = size()
    p = subprocess.Popen([ADB, "-s", SERIAL, "shell", f"input swipe {int(w * 0.45)} {h // 2} {int(w * 0.55)} {h // 2} 3000"])
    time.sleep(1.2)
    key("DPAD_RIGHT", 0.3)
    p.wait()
    time.sleep(1.5)
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("arrow still works after key-during-drag", a and b and b > a, f"{a}→{b}")
    tap_xy(int(w * 0.08), h // 2, 1.5)
    c = cur()
    ok("tap zone still works after key-during-drag", b and c and c > b, f"{b}→{c}")
    # And the other order: a drag interrupting the key's page-turn animation.
    a = cur()
    shell(f"input keyevent KEYCODE_DPAD_RIGHT & input swipe {int(w * 0.3)} {h // 2} {int(w * 0.7)} {h // 2} 300; wait")
    time.sleep(1.5)
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("arrow still works after drag-during-key", a and b and b > a, f"{a}→{b}")
    healthy("interrupt paged")
    # Webtoon: scrollEvents never re-keys, so one interruption would kill it for the whole session.
    key("W", 2.5)
    p = subprocess.Popen([ADB, "-s", SERIAL, "shell", f"input swipe {w // 2} {int(h * 0.7)} {w // 2} {int(h * 0.3)} 3000"])
    time.sleep(1.2)
    key("DPAD_DOWN", 0.3)
    p.wait()
    time.sleep(1.2)
    print("  ", shot("interrupt_webtoon_a"))
    a = shot_hash()
    key("DPAD_DOWN", 2.0)
    print("  ", shot("interrupt_webtoon_b"))
    b = shot_hash()
    ok("webtoon scroll key still works after key-during-drag", a != b)
    key("W", 2.0)
    healthy("interrupt webtoon")
    key("ESCAPE", 1.5)


def shot_hash():
    import hashlib
    data = adb("exec-out", "screencap -p", binary=True, timeout=60)
    return hashlib.md5(data).hexdigest()


def modes():
    """All six reading modes through the bottom bar, with keys in each."""
    clear_logs()
    if not open_reader("03 mixed"):
        return
    key("MOVE_HOME", 1.2)
    ensure_chrome(True)
    seen = []
    for i, m in enumerate(("좌→우 넘김", "우→좌 넘김", "세로 넘김", "웹툰", "가로 연속 (좌→우", "가로 연속 (우→좌")):
        if not ok(f"mode {m} picked", set_mode(m)):
            show(nodes())
            continue
        seen.append(m)
        healthy(f"switch to {m}")
        key("DPAD_RIGHT", 1.5)
        key("DPAD_RIGHT", 1.5)
        print("  ", shot(f"mode_{i}"))
        healthy(f"mode {m} keys")
        key("MOVE_END", 2.0)
        key("MOVE_HOME", 2.0)
        healthy(f"mode {m} jump")
    ok("six modes picked", len(seen) == 6, seen)
    key("ESCAPE", 1.5)


def rotate():
    """Spreads rebuilt by rotation, on the first, a middle and the last page; several rounds."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    shell("settings put system accelerometer_rotation 0")
    natural = shell("settings get system user_rotation").strip()
    print("   user_rotation was", natural)
    for jump in ("MOVE_HOME", None, "MOVE_END"):
        if jump:
            key(jump, 1.5)
        else:
            for _ in range(5):
                key("DPAD_RIGHT", 1.0)
        before = cur()
        for rot in (1, 0, 3, 0):
            shell(f"settings put system user_rotation {rot}")
            time.sleep(2.5)
            after = cur()
            print(f"   rotation {rot}: size {size()} page {after}")
            if not healthy(f"rotate {rot} at {before}"):
                return
            # A spread may report either of its pages, and the last page must stay last.
            ok(f"rotation {rot} keeps the place (was {before})", after is not None and abs(after - before) <= 1, after)
        print("  ", shot("rotate_" + str(before)))
    key("MOVE_HOME", 1.5)
    # Portrait is rotation 1 on the landscape tablet but rotation 0 under phone()'s 1080x2340 override.
    for rot in (1, 0):
        shell(f"settings put system user_rotation {rot}")
        time.sleep(2.5)
        w, h = size()
        if h > w:
            break
    print("  ", shot("rotate_portrait"))
    key("DPAD_RIGHT", 1.3)
    a = cur()
    key("DPAD_RIGHT", 1.3)
    b = cur()
    ok("portrait: one page per key", a and b and b - a == 1, f"{a}→{b}")
    shell("settings put system user_rotation 0")
    time.sleep(2.5)
    healthy("rotate end")
    key("ESCAPE", 1.5)


def recreate():
    """Activity recreation (the path a keyboard attach takes): state, page and keys must survive."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    for _ in range(4):
        key("DPAD_RIGHT", 1.0)
    before = cur()
    shell("settings put system font_scale 1.15")
    time.sleep(4)
    healthy("font scale change")
    after = cur()
    ok("page survives recreation", after == before, f"{before}→{after}")
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("keys work after recreation", a and b and b > a, f"{a}→{b}")
    print("  ", shot("recreate"))
    shell("settings put system font_scale 1.0")
    time.sleep(4)
    healthy("font scale restore")
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("keys work after the second recreation", a and b and b > a, f"{a}→{b}")
    # Density change (DeX, display size slider)
    density = shell("wm density").strip()
    print("   density:", density)
    shell("wm density 240")
    time.sleep(4)
    healthy("density change")
    print("  ", shot("recreate_density"))
    shell("wm density reset")
    time.sleep(4)
    healthy("density restore")
    key("ESCAPE", 1.5)
    healthy("recreate exit")


def background():
    """Home and back, process death in the background, don't-keep-activities."""
    clear_logs()
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    for _ in range(3):
        key("DPAD_RIGHT", 1.0)
    before = cur()
    key("HOME", 1.5)
    start_app()
    time.sleep(1.5)
    ns = nodes()
    ok("home and back keeps the reader", label(ns) is not None, label(ns))
    healthy("home and back")
    key("HOME", 1.5)
    shell(f"am kill {PKG}")
    time.sleep(1.5)
    pid_gone = not alive()
    print("   process killed in background:", pid_gone)
    start_app()
    time.sleep(4)
    ns = nodes()
    print("   after process death:", label(ns), [n["desc"] or n["text"] for n in ns][:6])
    print("  ", shot("background_after_kill"))
    healthy("process death restore")
    a = cur(ns)
    if a:
        key("DPAD_RIGHT", 1.5)
        b = cur()
        ok("keys work after process death", b and b > a, f"{a}→{b}")
    to_library()
    if open_reader("01 portrait"):
        shell("settings put global always_finish_activities 1")
        key("HOME", 2)
        start_app()
        time.sleep(3)
        ns = nodes()
        print("   don't keep activities:", label(ns))
        print("  ", shot("background_dontkeep"))
        healthy("don't keep activities")
        shell("settings put global always_finish_activities 0")
        to_library()
    healthy("background end")


def webtoon():
    """Tall strip tiling, drag, keys, double-tap zoom, auto-scroll to the end, long press."""
    clear_logs()
    # Forget the page sizes so End meets a last page of unknown size, as on a new book (§I-15).
    shell(f"sqlite3 /data/data/{PKG}/databases/lrrviewer.db 'delete from page_info;'")
    if not open_reader("04 webtoon"):
        return
    print("  ", shot("webtoon_paged"))
    key("W", 3.0)
    print("  ", shot("webtoon_open"))
    healthy("webtoon open")
    w, h = size()
    ensure_chrome(False)
    for i in range(6):
        shell(f"input swipe {w // 2} {int(h * 0.85)} {w // 2} {int(h * 0.1)} 200")
        time.sleep(0.8)
    print("  ", shot("webtoon_scrolled"))
    healthy("webtoon drag")
    key("PAGE_DOWN", 1.2)
    key("PAGE_UP", 1.2)
    key("SPACE", 1.2)
    healthy("webtoon keys")
    # Double tap zoom in, drag, zoom out.
    dtap(w // 2, h // 2)
    time.sleep(2.5)
    print("  ", shot("webtoon_zoom2"))
    healthy("webtoon zoom")
    shell(f"input swipe {int(w * 0.7)} {h // 2} {int(w * 0.3)} {h // 2} 300")
    time.sleep(1.0)
    shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.2)} 300")
    time.sleep(1.5)
    print("  ", shot("webtoon_zoom2_panned"))
    healthy("webtoon zoomed pan")
    dtap(w // 2, h // 2)
    time.sleep(2.5)
    healthy("webtoon zoom out")
    shell(f"input swipe {w // 3} {h // 2} {w // 3} {h // 2} 900")
    time.sleep(1.5)
    ok("webtoon long press menu", find("이 페이지를 썸네일로 지정") is not None)
    key("BACK", 1.2)
    key("MOVE_END", 2.5)
    print("  ", shot("webtoon_end"))
    ns = nodes()
    ok("webtoon End reaches the last page", cur(ns) == 6, label(ns))
    key("MOVE_HOME", 2.0)
    key("A", 5.0)
    print("  ", shot("webtoon_auto"))
    healthy("webtoon auto-scroll")
    key("A", 1.0)
    key("W", 2.0)
    key("ESCAPE", 1.5)
    healthy("webtoon exit")


def huge():
    """Big pages: double-tap zoom through telephoto's tiling, turn pages, watch memory."""
    clear_logs()
    for title in ("02 large", "07 huge"):
        if not open_reader(title):
            continue
        key("MOVE_HOME", 1.5)
        time.sleep(4)
        w, h = size()
        ensure_chrome(False)
        dtap(w // 2, h // 2)
        time.sleep(4)
        print("  ", shot("huge_zoom_" + title[:2]))
        healthy(title + " double tap")
        dtap(w // 2, h // 2)
        time.sleep(2)
        for _ in range(4):
            key("DPAD_RIGHT", 2.0)
        print("  ", shot("huge_turn_" + title[:2]))
        healthy(title + " turns")
        print("   memory:", shell(f"dumpsys meminfo {PKG} | grep -E 'TOTAL PSS|Native Heap:|Graphics:' | head -4").strip().replace("\n", " | ")[:220])
        key("ESCAPE", 1.5)
    healthy("huge end")


def overview():
    """Detail screen → all pages overview → tap a page → reader at that page."""
    clear_logs()
    if not open_detail("01 portrait"):
        return
    ns = nodes()
    show(ns)
    n = find("전체 페이지", ns) or find("페이지 보기", ns) or find("모든 페이지", ns)
    if not ok("overview entry on the detail screen", n is not None):
        return
    tap_xy(n["x"], n["y"], 4.0)
    print("  ", shot("overview"))
    healthy("overview open")
    ns = nodes()
    show(ns)
    w, h = size()
    shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.3)} 300")
    time.sleep(2)
    healthy("overview scroll")
    shell("settings put system user_rotation 1")
    time.sleep(3)
    print("  ", shot("overview_portrait"))
    healthy("overview rotate")
    shell("settings put system user_rotation 0")
    time.sleep(3)
    # A page cell shows its number; tap one below the top bar.
    ns = nodes()
    cells = [c for c in ns if re.fullmatch(r"\d+", c["text"]) and c["y"] > h * 0.2]
    if ok("overview has page cells", bool(cells), len(cells)):
        target = cells[len(cells) // 2]
        print("   tapping page cell", target["text"])
        tap_xy(target["x"], target["y"], 1.0)
        ns = wait_reader()
        lab = label(ns) if ns else None
        ok("tap opens the reader at that page", lab and abs(lab[0] - int(target["text"])) <= 1, f"{target['text']} → {lab}")
        healthy("overview → reader")
        key("ESCAPE", 2.0)
        print("  ", shot("overview_back"))
        healthy("reader → overview")
    to_library()


def next_archive():
    """Two presses past the last page → next archive (without menus); session ref-count must keep keys and window state."""
    clear_logs()
    if not open_reader("09 odd"):
        return
    key("MOVE_END", 2.5)
    ns = nodes()
    print("  ", shot("next_end"))
    ensure_chrome(False)
    time.sleep(0.6)
    ok("no card over the last page by itself", find("다음 작품") is None)
    key("DPAD_RIGHT", 1.5)
    ns = nodes()
    ok("the first press past the end shows the card", find("다음 작품", ns) is not None and find("다 읽었어요", ns) is not None)
    shell("input keyevent --longpress KEYCODE_DPAD_RIGHT")  # one press and one repeat
    time.sleep(3.0)
    ns = nodes()
    lab = label(ns)
    title = next((n["text"] for n in ns if n["text"][:2].isdigit() and " " in n["text"] and not LABEL.match(n["text"])), "")
    print("   after past-edge:", title, lab)
    ok("past the last page opens the next archive", lab is not None and lab[1] != 7, lab)
    ok("the next reader starts without menus", not chrome(ns))
    healthy("next archive")
    a = cur(ns)
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("keys work in the next reader", a and b and b != a or lab[1] <= 2, f"{a}→{b}")
    key("ESCAPE", 2.0)
    ns = nodes()
    print("   after Esc:", label(ns), [n["desc"] or n["text"] for n in ns][:5])
    healthy("next archive exit")
    to_library()


def reader_flow():
    """Menus leave with the first page turn, the end card in webtoon mode, and the title opens the details (B2)."""
    clear_logs()
    if not open_reader("08 small"):
        return
    key("MOVE_HOME", 1.2)
    ok("menus shown after opening, also after a jump", chrome())
    key("DPAD_RIGHT", 1.5)
    ok("the first page turn hides them", not chrome())
    key("M", 1.0)
    key("DPAD_RIGHT", 1.5)
    ok("menus opened by hand stay", chrome())
    before = cur()
    n = find("08 small")
    if ok("title in the bar", n is not None):
        tap_xy(n["x"], n["y"], 3.0)
        ok("the title opens the details", find("서버 재추출") is not None)
        key("BACK", 3.0)
        ns = nodes()
        ok("Back returns to the same page", cur(ns) == before, f"{before}→{cur(ns)}")
        key("DPAD_RIGHT", 1.5)
        ok("keys work after the return", cur() != before)
        # From those details the same book once more: one reader, and Back does not find the old one.
        ensure_chrome(True)
        n = find("08 small")
        tap_xy(n["x"], n["y"], 3.0)
        n = find("이어 읽기")
        if ok("read on from the details", n is not None):
            tap_xy(n["x"], n["y"], 1.5)
            wait_reader()
            key("BACK", 2.5)
            ok("Back leaves to the first details", find("서버 재추출") is not None)
    healthy("title")
    if open_reader("08 small"):
        set_mode("웹툰")
        key("MOVE_END", 3.0)
        ensure_chrome(False)
        for _ in range(8):  # to the end of the tall last page, and one step further
            if find("다음 작품"):
                break
            key("DPAD_DOWN", 1.5)
        ok("webtoon: the card comes with a step past the end", find("다음 작품") is not None)
        n = find("끝 카드 닫기")
        if ok("the card has a close button", n is not None):
            tap_xy(n["x"], n["y"], 1.2)
            key("DPAD_UP", 1.5)
            key("MOVE_END", 2.0)
            ok("closed for this reader", not end_card())
        healthy("webtoon end")
        set_mode("우→좌 넘김")
        key("ESCAPE", 2.0)
    to_library()


def monkey(seed=7, events=2500):
    clear_logs()
    start_app()
    out = shell(f"monkey -p {PKG} -s {seed} --throttle 120 --pct-syskeys 2 --pct-anyevent 3 --pct-touch 45 --pct-motion 25 --pct-nav 15 --pct-majornav 10 -v {events} 2>&1 | tail -6", timeout=900)
    print(out[-800:])
    healthy(f"monkey seed {seed}")


def phone():
    """The whole point of a phone-size run: same paths in portrait with the small window."""
    shell("wm size 1080x2340")
    shell("wm density 420")
    shell("settings put system accelerometer_rotation 0")
    shell("settings put system user_rotation 0")
    time.sleep(5)
    print("   size:", shell("wm size").strip().replace("\n", " "), size())
    start_app()
    to_library()
    try:
        keys()
        touch()
        rotate()
        modes()
        webtoon()
    finally:
        shell("wm size reset")
        shell("wm density reset")
        time.sleep(4)


SCENARIOS = {f.__name__: f for f in (all_archives, keys, touch, interrupt, modes, rotate, recreate, background, webtoon, huge, overview, next_archive, reader_flow, monkey, phone)}

if __name__ == "__main__":
    for name in sys.argv[1:]:
        print(f"===== {name} =====", flush=True)
        SCENARIOS[name]()
    passed = sum(1 for _, c, _ in RESULTS if c)
    failed = [r for r in RESULTS if not r[1]]
    print(f"\n{passed}/{len(RESULTS)} passed")
    for n, _, d in failed:
        print("  FAILED:", n, d)
