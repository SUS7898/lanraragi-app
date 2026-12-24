# -*- coding: utf-8 -*-
"""Search field after reading, viewer settings sheet (filters, fit, background), app lock over the reader."""
import time

from smoke_extra import *


def search_works(tag):
    to_library()
    n = find("검색 (예")
    tap_xy(n["x"], n["y"], 1.5)
    shell("input text zzq")
    time.sleep(1.5)
    text = [x["text"] for x in nodes() if "zzq" in x["text"]]
    ok(f"{tag}: the search field takes text", bool(text), text[:1])
    key("BACK", 1.0)
    for _ in range(4):
        if find("검색 (예"):
            break
        key("BACK", 1.0)
        if any("zzq" in x["text"] for x in nodes()):
            shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL; input keyevent KEYCODE_DEL; input keyevent KEYCODE_DEL")
            time.sleep(0.8)
    to_library()


def search():
    clear_logs()
    search_works("before reading")
    open_reader("08 small")
    key("ESCAPE", 2.0)
    search_works("after a plain reader")
    open_reader("09 odd")
    key("MOVE_END", 2.5)
    key("DPAD_RIGHT", 1.5)  # the end card
    key("DPAD_RIGHT", 4.0)
    print("   next reader:", label())
    key("ESCAPE", 2.5)
    search_works("after next archive")
    healthy("search")


def sheet():
    clear_logs()
    if not open_reader("03 mixed"):
        return
    set_mode("우→좌 넘김")
    time.sleep(1.0)
    ok("settings button", find("뷰어 설정") is not None)
    n = find("뷰어 설정")
    tap_xy(n["x"], n["y"], 2.0)
    ns = nodes()
    print("   sheet texts:", [x["text"] for x in ns if x["text"]][:40])
    w, h = size()
    seen = 0
    for name in ("흑백", "세피아", "따뜻하게", "없음", "흰색", "회색", "검정", "가로 채움", "세로 채움", "화면 맞춤"):
        for _ in range(4):
            n = find(name, exact=False)
            if n:
                break
            shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.35)} 300")
            time.sleep(0.7)
        if n:
            tap_xy(n["x"], n["y"], 1.2)
            seen += 1
            print("   chose", name, shot("sheet_" + name).split(chr(92))[-1])
            if not healthy("sheet " + name):
                return
    ok("sheet options exercised", seen >= 8, seen)
    key("BACK", 1.5)
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("keys work after the sheet", a and b and b != a, f"{a}→{b}")
    print("  ", shot("sheet_after").split(chr(92))[-1])
    key("ESCAPE", 2.0)
    healthy("sheet exit")


def lock():
    """App lock over an open book: keys are blocked, the prompt unlocks, the book is still there."""
    clear_logs()
    print("   set pin:", shell("locksettings set-pin 1234").strip()[:60])
    time.sleep(1.5)
    to_library()
    n = find("설정", exact=True)
    tap_xy(n["x"], n["y"], 2.0)
    w, h = size()
    item = None
    for _ in range(8):  # the settings list keeps its scroll position
        shell(f"input swipe {w // 2} {int(h * 0.25)} {w // 2} {int(h * 0.85)} 200")
    time.sleep(1.0)
    for _ in range(14):
        item = find("지문·얼굴")
        if item:
            break
        shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.25)} 300")
        time.sleep(0.8)
    if not ok("app lock setting found", item is not None):
        return
    tap_xy(item["x"], item["y"], 2.5)
    print("  ", shot("lock_prompt_on").split(chr(92))[-1], [x["text"] or x["desc"] for x in nodes() if x["text"] or x["desc"]][:6], "focus:", shell('dumpsys window | grep -m1 mCurrentFocus').strip()[:90])
    shell("input text 1234")
    time.sleep(0.6)
    key("ENTER", 3.0)
    print("   after pin:", [x["text"] or x["desc"] for x in nodes() if x["text"] or x["desc"]][:5])
    to_library()
    if not open_reader("08 small"):
        return
    before = cur()
    key("HOME", 2.0)
    start_app()
    time.sleep(3.0)
    print("  ", shot("lock_screen").split(chr(92))[-1], "focus:", shell('dumpsys window | grep -m1 mCurrentFocus').strip()[:90])
    shell("input keyevent KEYCODE_ESCAPE")  # the prompt may take it
    time.sleep(2.0)
    print("  ", shot("lock_after_esc").split(chr(92))[-1], [x["text"] or x["desc"] for x in nodes() if x["text"] or x["desc"]][:5])
    healthy("lock shown")
    n = find("잠금 해제") or find("다시 시도") or find("인증")
    if n:
        tap_xy(n["x"], n["y"], 2.5)
    shell("input text 1234")
    time.sleep(0.6)
    key("ENTER", 3.5)
    ns = nodes()
    print("   after unlock:", label(ns), [x["text"] or x["desc"] for x in ns if x["text"] or x["desc"]][:4])
    ok("the book is still open after unlocking", label(ns) is not None and abs(label(ns)[0] - before) <= 1, label(ns))
    a = cur()
    key("DPAD_RIGHT", 1.5)
    b = cur()
    ok("keys work after unlocking", a and b and b != a, f"{a}→{b}")
    healthy("unlock")
    key("ESCAPE", 2.0)
    shell("locksettings clear --old 1234")
