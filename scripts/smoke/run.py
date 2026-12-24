# -*- coding: utf-8 -*-
"""Runtime smoke test of the reader on a running emulator. See README.md.

  python -X utf8 run.py setup              first run after installing the APK or clearing app data
  python -X utf8 run.py all                everything except monkey and phone
  python -X utf8 run.py keys touch rii     only these
  python -X utf8 run.py                    lists the scenarios
"""
import sys
import time

from smoke import RESULTS, find, key, nodes, ok, shell, show, start_app, tap
from ui import MOCK_PORT
from smoke_extra import SCENARIOS
from smoke_library import library_back
from smoke_misc import lock, search, sheet
from smoke_net import flaky
from smoke_race import race
from smoke_rii import rii
from smoke_scan import scan

SERVER = f"http://10.0.2.2:{MOCK_PORT}"


def setup():
    """Types the mock server's address into the first-run screen."""
    start_app()
    n = find("서버 주소")
    shell(f"input tap {n['x']} {n['y']}")
    time.sleep(1)
    shell(f"input text '{SERVER}'")
    time.sleep(1)
    key("BACK", 1.0)
    ok("server saved", tap("저장하고 시작", wait=4))
    ok("library shown", find("보기 방식 전환") is not None)


SCENARIOS.update({f.__name__: f for f in (setup, search, sheet, lock, race, rii, scan, flaky, library_back)})
ALL = ["race", "all_archives", "keys", "touch", "interrupt", "double_esc", "closing_wheel", "mouse_back", "corrupt", "webtoon_retry", "rii", "modes", "rotate", "recreate",
       "background", "webtoon", "huge", "overview", "next_archive", "reader_flow", "search", "sheet", "extremes", "flaky", "library_back", "native_exit", "lock"]

if __name__ == "__main__":
    names = sys.argv[1:]
    if not names:
        print("scenarios:", ", ".join(sorted(SCENARIOS)))
        sys.exit(0)
    if names == ["all"]:
        names = ALL
    for name in names:
        print(f"===== {name} =====", flush=True)
        SCENARIOS[name]()
    print(f"\n{sum(1 for _, c, _ in RESULTS if c)}/{len(RESULTS)} passed")
    failed = [(n, d) for n, c, d in RESULTS if not c]
    for n, d in failed:
        print("  FAILED:", n, d)
    sys.exit(1 if failed else 0)
