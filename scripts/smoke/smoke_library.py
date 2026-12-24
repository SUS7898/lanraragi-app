# -*- coding: utf-8 -*-
"""The library with 300 books (docs/design/2026-12-bundle-b.md B3, B4): Back returns to the same place, a book read replaces only
its own card, the quick sheet, categories, and the next volume by title and by tankoubon."""
import time

from smoke import clear_logs, ensure_chrome, find, healthy, key, nodes, ok, open_reader, shell, size, tap, tap_xy, to_library
from smoke_net import mock, restart_app
from ui import shot


def titles():
    return [n["text"] for n in nodes() if n["text"].startswith("F") and n["text"].endswith("filler")]


def swipe_up(times):
    w, h = size()
    for _ in range(times):
        shell(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.25)} 250")
        time.sleep(0.8)


def search(text):
    n = find("검색 (예")
    tap_xy(n["x"], n["y"], 1.2)
    shell(f"input text '{text}'")
    time.sleep(0.8)
    key("ENTER", 2.5)


def library_back():
    clear_logs()
    mock("archives=300")
    try:
        restart_app()
        to_library()
        swipe_up(14)  # past the second result page
        before = titles()
        ok("scrolled deep into 300 books", bool(before) and int(before[0][1:4]) > 60, before[:2])

        # A book and back: the same place, one card read again, no search.
        mock("reset=1")
        n = find(before[len(before) // 2])
        tap_xy(n["x"], n["y"], 2.5)
        n = find("읽기", exact=True)
        if ok("read button", n is not None):
            tap_xy(n["x"], n["y"], 5.0)
            for _ in range(3):
                key("DPAD_RIGHT", 1.2)
            key("ESCAPE", 2.5)
            key("BACK", 4.0)
        counts = mock("")
        ok("back at the same place after reading", titles() == before, f"{before[:2]} → {titles()[:2]}")
        ok("no search for it", counts["searches"] == 0, counts["searches"])
        print("  ", shot("library_after_book"))

        # A search, a chip and a category: each undone by Back.
        search("zz")
        ok("the search shows other books", find("zz series 1") is not None and not titles())
        key("BACK", 2.0)
        ok("Back restores the place after a search", titles() == before, titles()[:2])
        if tap("신규", wait=2.5, exact=True):
            ok("the chip shows other books", titles() != before)
            key("BACK", 2.0)
            ok("Back restores the place after a chip", titles() == before, titles()[:2])
        healthy("library back")

        # Quick sheet of a card: read on, categories, finished.
        n = find(before[0])
        shell(f"input swipe {n['x']} {n['y']} {n['x']} {n['y']} 900")
        time.sleep(1.5)
        ns = nodes()
        ok("quick sheet with read and details on top", find("읽기", ns) is not None and find("상세 보기", ns) is not None)
        print("  ", shot("library_sheet"))
        if tap("카테고리에 추가…", wait=2.5):
            ok("the category list opens", find("Alpha") is not None)
            tap("Alpha", wait=1.5)
            tap("닫기", wait=1.0, exact=True)
            ok("the list of the library stays", titles() == before)
        healthy("quick sheet")
        next_volume()
    finally:
        mock("archives=0")
        restart_app()
        to_library()


def end_of(title):
    """Opens [title] through a search and goes past its end once; returns the nodes with the end card."""
    to_library()
    if not open_reader(title):
        return []
    key("MOVE_END", 3.0)
    ensure_chrome(False)
    key("DPAD_RIGHT", 2.5)
    return nodes()


def next_volume():
    """Needs the books of archives=300."""
    to_library()
    search("zz")
    ns = end_of("zz series 1")
    ok("the next volume by title", find("다음 권", ns) is not None and find("zz series 2", ns) is not None)
    key("DPAD_RIGHT", 4.0)
    key("MOVE_END", 3.0)
    key("DPAD_RIGHT", 2.5)
    ok("and the one after it", find("zz series 3") is not None)
    key("ESCAPE", 2.0)
    ns = end_of("zz tank omega")
    ok("the next volume by tankoubon order", find("다음 권", ns) is not None and find("zz tank alpha", ns) is not None)
    key("ESCAPE", 2.0)
    healthy("next volume")
