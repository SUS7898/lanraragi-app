# -*- coding: utf-8 -*-
"""Bad network (docs/design/2026-12-bundle-b.md B1): the mock fails the first requests of every URL. The app repeats a GET twice
(after 1 s and 3 s), says so on its loading screens, never repeats a write, and offers "다시 시도" when the server stays away.
Then a server that points to another host (B5): refused, shown as an error on that page."""
import json
import time
import urllib.request

from smoke import PKG, find, healthy, key, label, nodes, ok, open_reader, shell, start_app, tap, to_library
from ui import MOCK_PORT, clear_logs, shot


def mock(query):
    with urllib.request.urlopen(f"http://127.0.0.1:{MOCK_PORT}/__mode?{query}", timeout=10) as r:
        return json.loads(r.read())


def restart_app():
    shell(f"am force-stop {PKG}")
    start_app()


def wait_text(*texts, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        ns = nodes(retries=1)
        for t in texts:
            if find(t, ns):
                return t
        time.sleep(0.4)
    return None


def flaky():
    clear_logs()
    to_library()
    try:
        for cut in (0, 1):
            kind = "cut connections" if cut else "HTTP 503"
            mock(f"flaky=2&cut={cut}&nonce=1")
            restart_app()
            ok(f"{kind}: the library loads by itself", wait_text("01 portrait", seconds=25) is not None)
            mock(f"flaky=2&cut={cut}")
            ok(f"{kind}: a book opens by itself", open_reader("08 small"))
            time.sleep(6)
            ok(f"{kind}: the page is there without a retry button", label() is not None and find("다시 시도") is None, label())
            key("ESCAPE", 2.0)
            to_library()

        # Three failures: the message, then the button brings the library and its categories back.
        mock("flaky=99&cut=0")
        restart_app()
        ok("the loading screen tells about the retries", wait_text("서버 응답을 기다리는 중", seconds=6) is not None)
        ok("a server that stays away ends in an error", wait_text("다시 시도", seconds=25) == "다시 시도" and find("HTTP 503") is not None)
        print("  ", shot("flaky_error"))
        mock("flaky=0")
        ok("retry pressed", tap("다시 시도", wait=3.0, exact=True))
        ok("the library is back", wait_text("01 portrait", seconds=10) is not None)

        # A write that fails is sent once. Turning pages sends progress; each page is one request.
        mock("write_fail=1")
        if open_reader("09 odd"):
            time.sleep(8)  # longer than the 0.7 s save delay plus both retry pauses
            writes = mock("reset=1")["writes"]
            ok("failed writes are not repeated", writes <= 2, writes)  # progress and NEW
        healthy("flaky")
        key("ESCAPE", 2.0)

        # A server that sends the app elsewhere: an error on the page, never a request to the other host.
        mock("write_fail=0&nonce=1&redirect=1")
        if open_reader("09 odd"):
            ok("a redirect to another host is refused", wait_text("다른 주소로 넘기려는", seconds=10) is not None)
            print("  ", shot("net_redirect"))
            key("ESCAPE", 2.0)
        mock("redirect=0&foreign=1")
        if open_reader("08 small"):
            key("MOVE_HOME", 1.5)
            key("DPAD_RIGHT", 2.0)
            ok("a page address on another host is refused", wait_text("다른 서버를 가리키는", seconds=10) is not None)
            key("DPAD_RIGHT", 2.0)
            ok("the other pages still work", label() is not None and find("foreign") is None, label())
        healthy("foreign addresses")
        key("ESCAPE", 2.0)
    finally:
        mock("flaky=0&cut=0&write_fail=0&nonce=0&redirect=0&foreign=0")
        to_library()
