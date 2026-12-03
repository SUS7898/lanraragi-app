# -*- coding: utf-8 -*-
"""A virtual Rii-like receiver through the guest's uinput tool: one alphabetic keyboard plus one mouse/touchpad.
Plugging it in changes Configuration.keyboard exactly like the real USB dongle; closing stdin unplugs it."""
import json
import subprocess
import time

from ui import ADB, SERIAL, shell

# API 34's uinput tool takes numbers only (linux/input-event-codes.h, ioctl numbers of uinput.h).
CODES = {"EV_SYN": 0, "SYN_REPORT": 0, "EV_KEY": 1, "EV_REL": 2, "REL_X": 0, "REL_Y": 1, "REL_HWHEEL": 6, "REL_WHEEL": 8,
         "BTN_LEFT": 272, "BTN_RIGHT": 273, "BTN_MIDDLE": 274,
         "KEY_ESC": 1, "KEY_1": 2, "KEY_2": 3, "KEY_0": 11, "KEY_MINUS": 12, "KEY_EQUAL": 13, "KEY_BACKSPACE": 14, "KEY_TAB": 15,
         "KEY_ENTER": 28, "KEY_LEFTCTRL": 29, "KEY_LEFTSHIFT": 42, "KEY_LEFTALT": 56, "KEY_SPACE": 57,
         "KEY_HOME": 102, "KEY_UP": 103, "KEY_PAGEUP": 104, "KEY_LEFT": 105, "KEY_RIGHT": 106, "KEY_END": 107, "KEY_DOWN": 108, "KEY_PAGEDOWN": 109,
         "KEY_VOLUMEDOWN": 114, "KEY_VOLUMEUP": 115, "KEY_MENU": 139, "KEY_BACK": 158, "KEY_NEXTSONG": 163, "KEY_PLAYPAUSE": 164, "KEY_PREVIOUSSONG": 165}
for row, first in (("QWERTYUIOP", 16), ("ASDFGHJKL", 30), ("ZXCVBNM", 44)):
    for i, c in enumerate(row):
        CODES["KEY_" + c] = first + i
KEYS = sorted(v for k, v in CODES.items() if k.startswith("KEY_"))
UI_SET_EVBIT, UI_SET_KEYBIT, UI_SET_RELBIT = 100, 101, 102


class Rii:
    def __init__(self):
        self.p = None

    def plug(self):
        self.p = subprocess.Popen([ADB, "-s", SERIAL, "shell", "uinput", "-"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self._send({"id": 1, "command": "register", "name": "Rii Mini Keyboard", "vid": 7504, "pid": 24617, "bus": "usb",
                    "configuration": [{"type": UI_SET_EVBIT, "data": [CODES["EV_KEY"]]}, {"type": UI_SET_KEYBIT, "data": KEYS}]})
        self._send({"id": 2, "command": "register", "name": "Rii Mini Touchpad", "vid": 7504, "pid": 24618, "bus": "usb",
                    "configuration": [{"type": UI_SET_EVBIT, "data": [CODES["EV_KEY"], CODES["EV_REL"]]},
                                      {"type": UI_SET_KEYBIT, "data": [CODES["BTN_LEFT"], CODES["BTN_RIGHT"], CODES["BTN_MIDDLE"]]},
                                      {"type": UI_SET_RELBIT, "data": [CODES["REL_X"], CODES["REL_Y"], CODES["REL_WHEEL"], CODES["REL_HWHEEL"]]}]})
        time.sleep(2.5)

    def unplug(self):
        if self.p:
            self.p.stdin.close()
            self.p.wait(timeout=15)
            self.p = None
            time.sleep(2.5)

    def _send(self, obj):
        self.p.stdin.write((json.dumps(obj) + "\n").encode("utf-8"))
        self.p.stdin.flush()

    def _inject(self, dev, *events):
        self._send({"id": dev, "command": "inject", "events": [CODES[e] if isinstance(e, str) else e for e in events]})

    def _delay(self, dev, ms):
        self._send({"id": dev, "command": "delay", "duration": ms})

    def press(self, name, pause=1.0, shift=False):
        if shift:
            self._inject(1, "EV_KEY", "KEY_LEFTSHIFT", 1, "EV_SYN", "SYN_REPORT", 0)
            self._delay(1, 20)
        self._inject(1, "EV_KEY", name, 1, "EV_SYN", "SYN_REPORT", 0)
        self._delay(1, 40)
        self._inject(1, "EV_KEY", name, 0, "EV_SYN", "SYN_REPORT", 0)
        if shift:
            self._delay(1, 20)
            self._inject(1, "EV_KEY", "KEY_LEFTSHIFT", 0, "EV_SYN", "SYN_REPORT", 0)
        time.sleep(pause)

    def move(self, dx, dy, pause=0.2):
        self._inject(2, "EV_REL", "REL_X", dx, "EV_REL", "REL_Y", dy, "EV_SYN", "SYN_REPORT", 0)
        time.sleep(pause)

    def corner(self):
        """Pointer to the top-left corner: moves in many small steps so acceleration cannot matter."""
        for _ in range(45):
            self._inject(2, "EV_REL", "REL_X", -120, "EV_REL", "REL_Y", -120, "EV_SYN", "SYN_REPORT", 0)
            self._delay(2, 6)
        time.sleep(0.6)

    def click(self, button="BTN_LEFT", pause=1.0, hold_ms=60):
        self._inject(2, "EV_KEY", button, 1, "EV_SYN", "SYN_REPORT", 0)
        self._delay(2, hold_ms)
        self._inject(2, "EV_KEY", button, 0, "EV_SYN", "SYN_REPORT", 0)
        time.sleep(pause)

    def wheel(self, clicks, pause=1.0):
        """Positive = wheel up (REL_WHEEL +1), negative = wheel down."""
        step = 1 if clicks > 0 else -1
        for _ in range(abs(clicks)):
            self._inject(2, "EV_REL", "REL_WHEEL", step, "EV_SYN", "SYN_REPORT", 0)
            self._delay(2, 15)
        time.sleep(pause)


def pointer_position():
    out = shell("dumpsys input | grep -m2 -E 'Cursor Position|Cursor: |mLastCursor|Position:'")
    return out.strip()
