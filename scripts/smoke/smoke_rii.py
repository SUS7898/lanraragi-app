# -*- coding: utf-8 -*-
"""Rii scenario: plug the virtual receiver while reading, use it, unplug it, on the current build."""
import time

from smoke import *
from rii import Rii, pointer_position


def config():
    return shell("am get-config | head -1").split("-")[-6:]


def activity_token():
    return shell("dumpsys activity activities | grep -m1 topResumedActivity").strip()[:70]


def rii():
    clear_logs()
    print("config before:", config())
    if not open_reader("01 portrait"):
        return
    key("MOVE_HOME", 1.2)
    for _ in range(4):
        key("DPAD_RIGHT", 1.0)
    before = cur()
    token_before = activity_token()
    print("page", before, token_before)

    r = Rii()
    r.plug()
    time.sleep(2)
    print("config after plug:", config())
    token_after = activity_token()
    print("activity:", token_after)
    print("   recreated on plug:", token_before != token_after)
    healthy("plug")
    after = cur()
    ok("page survives plugging the keyboard", after == before, f"{before}→{after}")
    print("  ", shot("rii_plugged"))

    # keyboard
    a = cur()
    r.press("KEY_RIGHT", 1.5)
    b = cur()
    ok("real key: right arrow turns the page", a and b and b > a, f"{a}→{b}")
    r.press("KEY_LEFT", 1.5)
    c = cur()
    ok("real key: left arrow goes back", b and c and c < b, f"{b}→{c}")
    r.press("KEY_SPACE", 1.5)
    d = cur()
    ok("real key: space turns the page", c and d and d > c, f"{c}→{d}")
    r.press("KEY_SPACE", 1.5, shift=True)
    e = cur()
    ok("real key: shift+space goes back", d and e and e < d, f"{d}→{e}")
    r.press("KEY_HOME", 1.5)
    ok("real key: Home", cur() == 1, cur())
    r.press("KEY_END", 1.8)
    ok("real key: End", cur() == 40, cur())
    r.press("KEY_HOME", 1.5)
    r.press("KEY_RIGHT", 1.2)
    # Keys that are not mapped must not break anything: focus traversal and telephoto's own shortcuts.
    for k in ("KEY_TAB", "KEY_TAB", "KEY_EQUAL", "KEY_MINUS", "KEY_B", "KEY_1"):
        r.press(k, 0.6)
        if not healthy("unmapped key " + k):
            return
    print("  ", shot("rii_unmapped"))
    a = cur()
    r.press("KEY_RIGHT", 1.5)
    b = cur()
    ok("arrow still turns after Tab focus traversal", a and b and b > a, f"{a}→{b}")

    # mouse: right click toggles the menus, wheel turns pages, left click on the edges
    w, h = size()
    ensure_chrome(False)
    time.sleep(0.5)
    r.corner()
    for _ in range(14):
        r.move(60, 40, pause=0.03)
    time.sleep(0.5)
    print("   pointer:", pointer_position()[:120])
    was = chrome()
    token = activity_token()
    lab_before = label()
    r.click("BTN_RIGHT", 1.5)
    ns = nodes()
    print("   after right click:", label(ns), "chrome", chrome(ns))
    print("  ", shot("rii_right_click"))
    ok("right click stays in the reader", label(ns) is not None, label(ns))
    ok("right click toggles the menus", chrome(ns) != was, f"{was}→{chrome(ns)}")
    healthy("right click")
    if label(ns) is None:
        return
    r.click("BTN_RIGHT", 1.5)
    ok("second right click toggles back", chrome() == was)
    ensure_chrome(False)
    a = cur()
    r.wheel(-1, 1.5)
    b = cur()
    ok("wheel down turns forward", a and b and b > a, f"{a}→{b}")
    r.wheel(1, 1.5)
    c = cur()
    ok("wheel up turns back", b and c and c < b, f"{b}→{c}")
    a = cur()
    r.wheel(-3, 2.0)
    b = cur()
    print("   burst of 3 wheel notches:", a, "→", b)
    ok("a wheel burst turns one page per gesture", a and b and 0 < b - a <= 2, f"{a}→{b}")
    healthy("wheel")
    r.click("BTN_MIDDLE", 1.2)
    ns = nodes()
    print("   after middle click:", label(ns))
    healthy("middle click")
    if label(ns) is None:
        print("   middle click left the reader; going back in")
        return

    # Left click: tap zones through telephoto with a mouse pointer
    r.corner()
    for _ in range(4):
        r.move(40, 60, pause=0.03)
    time.sleep(0.4)
    a = cur()
    r.click("BTN_LEFT", 1.5)
    b = cur()
    print("   left click near the left edge:", a, "→", b)
    ok("left click on the left edge = forward in RTL", a and b and b > a, f"{a}→{b}")
    healthy("left click")

    # Webtoon: the wheel scrolls natively
    r.press("KEY_W", 6.0)
    h1 = shot_hash()
    r.wheel(-3, 2.0)
    h2 = shot_hash()
    ok("webtoon: the wheel scrolls", h1 != h2)
    r.press("KEY_PAGEDOWN", 1.5)
    h3 = shot_hash()
    ok("webtoon: Page Down scrolls", h2 != h3)
    r.press("KEY_A", 3.0)
    h4 = shot_hash()
    time.sleep(1.0)
    h5 = shot_hash()
    ok("webtoon: A starts the auto-scroll", h4 != h5)
    r.press("KEY_A", 1.0)
    r.press("KEY_W", 2.0)
    healthy("webtoon with rii")

    # Horizontal strip: wheel pans
    ok("strip mode reached", set_mode("가로 연속"))
    ensure_chrome(False)
    time.sleep(2.5)
    h1 = shot_hash()
    r.wheel(-2, 2.0)
    h2 = shot_hash()
    ok("horizontal strip: the wheel pans", h1 != h2)
    healthy("strip wheel")
    ok("back to RTL", set_mode("우→좌 넘김"))

    # Esc leaves, the keyboard stays attached, the library and detail screens take the keys normally
    r.press("KEY_ESC", 1.8)
    ns = nodes()
    ok("Esc leaves the reader", find("새로고침", ns) is None)
    healthy("esc")
    token = activity_token()
    # Unplug while reading, the path a sleeping Bluetooth keyboard or a pulled dongle takes
    if open_reader("08 small"):
        key("MOVE_HOME", 1.2)
        for _ in range(3):
            key("DPAD_RIGHT", 1.0)
        before = cur()
        r.unplug()
        time.sleep(2)
        print("config after unplug:", config())
        healthy("unplug")
        after = cur()
        ok("page survives unplugging", after == before, f"{before}→{after}")
        key("DPAD_RIGHT", 1.5)
        b = cur()
        ok("keys still work after unplug", b and after and b > after, f"{after}→{b}")
        # Repeated plug/unplug while reading
        for i in range(3):
            r.plug()
            time.sleep(1.5)
            healthy(f"replug {i}")
            r.press("KEY_RIGHT", 1.2)
            r.unplug()
            time.sleep(1.5)
            healthy(f"reunplug {i}")
        print("   after replugging:", label())
        key("ESCAPE", 1.5)
    r.unplug()
    healthy("rii end")
