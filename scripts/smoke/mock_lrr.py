# -*- coding: utf-8 -*-
"""Mock LANraragi server for reproducing reader problems on an emulator (emulator reaches the host at 10.0.2.2)."""
import io
import json
import os
import sys
import random
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

from PIL import Image, ImageDraw

CACHE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "mock_cache")
os.makedirs(CACHE, exist_ok=True)
LOG = threading.Lock()
GEN = threading.Lock()

# id -> (title, list of (width, height, format))
def portrait(n, w, h, fmt="JPEG"):
    return [(w, h, fmt)] * n

ARCHIVES = {
    "a" * 39 + "1": ("01 portrait 1400x2000", portrait(40, 1400, 2000)),
    "a" * 39 + "2": ("02 large 5000x7000", portrait(24, 5000, 7000)),
    "a" * 39 + "3": ("03 mixed wide pages", [(1400, 2000, "JPEG")] * 3 + [(2800, 2000, "JPEG")] + [(1400, 2000, "JPEG")] * 4 + [(2800, 2000, "JPEG")] * 2 + [(1400, 2000, "JPEG")] * 8),
    "a" * 39 + "4": ("04 webtoon strip 800x20000", portrait(6, 800, 20000)),
    "a" * 39 + "5": ("05 webp 2000x3000", portrait(20, 2000, 3000, "WEBP")),
    "a" * 39 + "6": ("06 png 1200x1800", portrait(16, 1200, 1800, "PNG")),
    "a" * 39 + "7": ("07 huge 9000x13000", portrait(8, 9000, 13000)),
    "a" * 39 + "8": ("08 small 600x900", portrait(30, 600, 900)),
    "a" * 39 + "9": ("09 odd pages 7", portrait(7, 1000, 1500)),
    "b" * 39 + "1": ("10 two pages", portrait(2, 1000, 1500)),
    "b" * 39 + "2": ("11 one page", portrait(1, 1000, 1500)),
    "b" * 39 + "3": ("12 wide first", [(2800, 2000, "JPEG")] + [(1400, 2000, "JPEG")] * 10),
    # page: 1 good, 2 cut at 50%, 3 cut at 90%, 4 header + garbage, 5 HTML with status 200, 6 empty, 7 cut on the first request only, 8 good
    "b" * 39 + "4": ("13 corrupt pages", portrait(8, 1400, 2000)),
    "b" * 39 + "5": ("14 progressive 6000x8500", portrait(10, 6000, 8500, "PROG")),
    "b" * 39 + "6": ("15 thin 300x9000", portrait(6, 300, 9000)),
    "b" * 39 + "7": ("16 panorama 9000x500", portrait(6, 9000, 500)),
    "b" * 39 + "8": ("17 png16 3000x4200", portrait(4, 3000, 4200, "PNG16")),
    "b" * 39 + "9": ("18 animated gif", portrait(4, 500, 700, "GIF")),
}
CORRUPT = "b" * 39 + "4"
# Control through GET /__mode?race=1&nonce=1&late_max=600&slow=3000. scan_fail=1: scan requests answer 200 with success 0.
# flaky=N: the first N GETs of every URL fail, with HTTP 503 or (cut=1) a closed connection. write_fail=1: every write answers 503.
# Setting either starts counting anew; the answer reports `writes`, the number of write requests since then.
# redirect=1: page files answer with a redirect to another host. foreign=1: the second page of every book has an address on
# another host. Both must end as an error on that page, without a request to FOREIGN.
# archives=300: fills the library up to N books ("F000 filler"...), three volumes of a series and a tankoubon among them;
# archives=0 takes them out again. The answer reports `searches` and `metadata`, requests of that kind since the last reset=1.
FOREIGN = "http://foreign.invalid"
MODE = {"archives": 0, "redirect": 0, "foreign": 0, "race": 0, "nonce": 0, "late_max": 600, "slow": 3000, "corrupt_ok": 0, "scan_fail": 0, "flaky": 0, "cut": 0, "write_fail": 0}
FAILED = {}
WRITES = [0]
NONCE = [0]
FIRST = {}
FIRST_LOCK = threading.Lock()
SEEN_CORRUPT = {}
STATS = {"requests": 0, "duplicates": 0, "urls": set()}

PROGRESS = {}
ISNEW = {k: True for k in ARCHIVES}
TAGS = {k: "artist:mock, language:korean, date_added:1700000000" for k in ARCHIVES}
SUMMARY = {k: "" for k in ARCHIVES}
CATEGORIES = [{"id": "SET_1", "name": "Alpha", "pinned": "0", "search": "", "archives": []}]
BOOKMARK = ""
COUNTS = {"searches": 0, "metadata": 0}
TANKS = {}  # id -> archive ids in order
JOBS = {}
THUMB_READY = set()

# LRR_MOCK_PASSWORD=1: the server reports a password and refuses scan requests without an Authorization header.
HAS_PASSWORD = os.environ.get("LRR_MOCK_PASSWORD", "0") == "1"

# Server scan (docs/design/2026-12-bundle-a.md A4): the count stays the same for N /api/info polls and then grows. A watcher
# restart ("새 파일 찾기") adds 2 untagged NEW archives after 2 polls, a full rescan 3 after 4 polls, each only once.
# Plugin jobs finish after 2 detail polls, every third one fails (success 0).
SCAN = {"kind": None, "polls": 0, "added": set(), "plugin_jobs": {}, "next_job": 5000}
SCAN_ADDS = {
    "restart": (2, {"d" * 39 + str(i): (f"3{i} found {i}", portrait(5, 1000, 1500)) for i in range(1, 3)}),
    "rescan": (4, {"c" * 39 + str(i): (f"2{i} rescanned {i}", portrait(5, 1000, 1500)) for i in range(1, 4)}),
}
PLUGINS = [{"namespace": "mockmeta", "name": "Mock Metadata", "type": "metadata", "author": "smoke", "version": "1.0",
            "description": "Adds mock:tagged", "oneshot_arg": "Gallery URL (optional)", "icon": "", "parameters": [],
            "future_field": {"ignored": True}}]


def fill_library(total):
    """MODE archives=N. Volumes 1-3 are found by their titles, "zz tank ..." only by the order of the tankoubon."""
    for k in [k for k in ARCHIVES if k[0] in "ef"]:
        for d in (ARCHIVES, ISNEW, TAGS, SUMMARY):
            d.pop(k, None)
        PROGRESS.pop(k, None)
    TANKS.clear()
    if total <= 0:
        return
    extra = {"f" * 39 + str(i): (f"zz series {i}권", portrait(4, 1000, 1500)) for i in range(1, 4)}
    extra.update({"f" * 39 + str(3 + i): (f"zz tank {name}", portrait(4, 1000, 1500)) for i, name in enumerate(("omega", "alpha"), 1)})
    TANKS["TANK_1700000001"] = ["f" * 39 + "4", "f" * 39 + "5"]
    for i in range(max(0, total - len(ARCHIVES) - len(extra))):
        extra["e" * 37 + f"{i:03d}"] = (f"F{i:03d} filler", portrait(6, 600, 900))
    for k, v in extra.items():
        ARCHIVES[k] = v
        ISNEW[k] = k[0] == "f"
        TAGS[k] = "artist:filler, date_added:1700000000"
        SUMMARY[k] = ""


def matches(arc, text):
    """The part of LANraragi's search the scenarios need: comma-separated terms, "exact" or term$, -term, ? and _ for one character."""
    import re
    title, tags = ARCHIVES[arc][0].lower(), [t.strip().lower() for t in TAGS[arc].split(",")]
    for term in (t.strip().lower() for t in text.split(",")):
        neg = term.startswith("-")
        term = term[1:] if neg else term
        exact = term.endswith("$") or (term.startswith('"') and term.endswith('"'))
        term = term.strip('"').rstrip("$")
        if not term:
            continue
        rx = re.compile("".join("." if c in "?_" else ".*" if c in "*%" else re.escape(c) for c in term))
        hit = any((rx.fullmatch if exact else rx.search)(x) for x in [title, *tags])
        if hit == neg:
            return False
    return True


def is_untagged(arc):
    return all(t.strip().split(":")[0] in ("date_added", "") for t in TAGS[arc].split(","))


def scan_tick():
    """Called on each /api/info: a requested scan registers its archives once enough polls have passed."""
    kind = SCAN["kind"]
    if kind is None:
        return
    SCAN["polls"] += 1
    quiet, archives = SCAN_ADDS[kind]
    if SCAN["polls"] <= quiet:
        return
    if kind not in SCAN["added"]:
        SCAN["added"].add(kind)
        for k, v in archives.items():
            ARCHIVES[k] = v
            ISNEW[k] = True
            TAGS[k] = "date_added:1760000000"
            SUMMARY[k] = ""
    SCAN["kind"] = None


def page_image(arc, index):
    w, h, fmt = ARCHIVES[arc][1][index]
    ext = {"JPEG": "jpg", "WEBP": "webp", "PNG": "png", "PROG": "prog.jpg", "PNG16": "16.png", "GIF": "gif"}[fmt]
    path = os.path.join(CACHE, f"{arc[-2:]}_{index}.{ext}")
    with GEN:
      if not os.path.exists(path):
        img = Image.effect_noise((max(w // 8, 16), max(h // 8, 16)), 40).convert("RGB").resize((w, h), Image.BILINEAR)
        d = ImageDraw.Draw(img)
        hue = (index * 37) % 200
        d.rectangle([0, 0, w, min(h // 6, 2000)], fill=(40 + hue // 2, 90, 200 - hue // 2))
        d.rectangle([w // 10, h // 10, w * 9 // 10, h * 9 // 10], outline=(255, 255, 0), width=max(w // 200, 2))
        d.text((w // 8, h // 8), f"{ARCHIVES[arc][0]}  p{index + 1}  {w}x{h}", fill=(255, 255, 255), font_size=max(w // 20, 16))
        tmp = path + ".tmp"
        if fmt == "PROG":
            img.save(tmp, "JPEG", quality=85, progressive=True)
        elif fmt == "PNG16":
            write_png16(tmp, img)
        elif fmt == "GIF":
            frames = [img.rotate(a).convert("P") for a in (0, 8, 16, 24)]
            frames[0].save(tmp, "GIF", save_all=True, append_images=frames[1:], duration=150, loop=0)
        else:
            img.save(tmp, fmt, **({"quality": 80} if fmt in ("JPEG", "WEBP") else {}))
        os.replace(tmp, path)  # atomic: a concurrent request must never read a half-written file
    return path, {"JPEG": "image/jpeg", "WEBP": "image/webp", "PNG": "image/png", "PROG": "image/jpeg", "PNG16": "image/png", "GIF": "image/gif"}[fmt]


def write_png16(path, img):
    """16 bits per channel RGB PNG (PIL cannot write it): 8 bytes per pixel once decoded on Android."""
    import struct
    import zlib

    w, h = img.size
    px = img.tobytes()
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    comp = zlib.compressobj(1)
    out = [b"\x89PNG\r\n\x1a\n", chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 16, 2, 0, 0, 0))]
    body = bytearray()
    for y in range(h):
        row = px[y * w * 3:(y + 1) * w * 3]
        wide = bytearray(len(row) * 2)
        wide[0::2] = row
        wide[1::2] = row
        body += comp.compress(b"\x00" + bytes(wide))
    body += comp.flush()
    out += [chunk(b"IDAT", bytes(body)), chunk(b"IEND", b"")]
    with open(path, "wb") as f:
        f.write(b"".join(out))


def corrupt_body(index, data):
    """Fixture for archive 13. Returns (bytes, content type)."""
    n = len(data)
    if index == 1:
        return data[:n // 2], "image/jpeg"
    if index == 2:
        return data[:n * 9 // 10], "image/jpeg"
    if index == 3:
        return data[:600] + os.urandom(n - 600), "image/jpeg"
    if index == 4:
        return b"<html><body>502 Bad Gateway</body></html>", "text/html"
    if index == 5:
        return b"", "image/jpeg"
    if index == 6 and not MODE["corrupt_ok"]:  # the "server" recovers when the test sets corrupt_ok=1
        return b"<html><body>503 Service Unavailable</body></html>", "text/html"
    return data, "image/jpeg"


def thumb(arc, index=0):
    path = os.path.join(CACHE, f"t_{arc[-2:]}_{index}.jpg")
    if not os.path.exists(path):
        w, h, _ = ARCHIVES[arc][1][min(index, len(ARCHIVES[arc][1]) - 1)]
        img = Image.new("RGB", (300, max(int(300 * h / w), 1) if h < w * 3 else 900), ((index * 37) % 255, 120, 90))
        ImageDraw.Draw(img).text((10, 10), f"{ARCHIVES[arc][0][:12]} p{index + 1}", fill=(255, 255, 255), font_size=24)
        img.save(path, "JPEG", quality=70)
    return path


def archive_json(arc):
    title, pages = ARCHIVES[arc]
    return {
        "arcid": arc, "title": title, "filename": title + ".zip", "tags": TAGS[arc], "summary": SUMMARY[arc],
        "isnew": "true" if ISNEW[arc] else "false", "extension": "zip", "progress": PROGRESS.get(arc, 0),
        "pagecount": len(pages), "lastreadtime": 0, "size": 12345678, "toc": [],
    }


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _send(self, code, body=b"", ctype="application/json"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            try:
                self.wfile.write(body)
            except OSError:
                pass

    def _json(self, obj, code=200):
        self._send(code, json.dumps(obj).encode("utf-8"))

    def _race(self, path, ctype):
        """The first request for a URL is served at once. A later one answers shortly after the first has finished and
        then streams slowly: the app sees a late response for a page it already has, and keeps a cache editor open."""
        with FIRST_LOCK:
            ev = FIRST.get(self.path)
            first = ev is None
            if first:
                ev = FIRST[self.path] = threading.Event()
        with open(path, "rb") as f:
            data = f.read()
        if first:
            self._send(200, data, ctype)
            ev.set()
            return
        ev.wait(30)
        time.sleep(random.uniform(0, MODE["late_max"] / 1000))
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        steps = 30
        try:
            for i in range(steps):
                self.wfile.write(data[len(data) * i // steps:len(data) * (i + 1) // steps])
                time.sleep(MODE["slow"] / 1000 / steps)
        except OSError:
            pass

    def _file(self, path, ctype):
        with open(path, "rb") as f:
            self._send(200, f.read(), ctype)

    def _flaky(self):
        """True when this request was made to fail (MODE flaky / cut / write_fail)."""
        with FIRST_LOCK:
            if self.command != "GET":
                WRITES[0] += 1
                fail, cut = MODE["write_fail"], False
            else:
                n = FAILED.get(self.path, 0)
                fail, cut = n < MODE["flaky"], MODE["cut"]
                if fail:
                    FAILED[self.path] = n + 1
        if not fail:
            return False
        if cut:
            self.close_connection = True
            self.connection.shutdown(socket.SHUT_RDWR)
        else:
            self._json({"error": "mock: temporarily unavailable"}, 503)
        return True

    def handle_any(self):
        global BOOKMARK
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        parts = [p for p in u.path.split("/") if p]
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(n) if n else b""
        with LOG:
            print(time.strftime("%H:%M:%S"), self.command, self.path[:110], flush=True)
        if parts[:1] == ["__mode"]:
            for k, v in q.items():
                MODE[k] = int(v)
            if "archives" in q:
                fill_library(MODE["archives"])
            if "flaky" in q or "write_fail" in q:
                with FIRST_LOCK:
                    FAILED.clear()
                    WRITES[0] = 0
            if "reset" in q:
                STATS.update(requests=0, duplicates=0, urls=set())
                SEEN_CORRUPT.clear()
                COUNTS.update(searches=0, metadata=0)
            return self._json({**MODE, "requests": STATS["requests"], "duplicates": STATS["duplicates"], "urls": len(STATS["urls"]), "writes": WRITES[0], **COUNTS})
        if parts[:1] != ["api"]:
            return self._send(404, b"{}")
        p = parts[1:]
        if self._flaky():
            return
        if p == ["info"]:
            scan_tick()
            return self._json({"name": "Mock LRR", "motd": "", "version": "0.9.50", "version_name": "Mock", "has_password": "1" if HAS_PASSWORD else "0", "nofun_mode": "0", "archives_per_page": 100, "server_resizes_images": "0", "server_tracks_progress": "1", "authenticated_progress": "0", "total_archives": len(ARCHIVES), "total_pages_read": 0})
        if p == ["search"] or p == ["search", "random"]:
            COUNTS["searches"] += 1
            arcs = sorted(ARCHIVES, key=lambda k: ARCHIVES[k][0])
            arcs = [a for a in arcs if matches(a, q.get("filter", ""))]
            cat = next((c for c in CATEGORIES if c["id"] == q.get("category")), None)
            if cat:
                arcs = [a for a in arcs if a in cat["archives"]]
            if q.get("hidecompleted") == "true":
                arcs = [a for a in arcs if PROGRESS.get(a, 0) <= len(ARCHIVES[a][1]) * 0.85]
            if q.get("newonly") == "true":
                arcs = [a for a in arcs if ISNEW[a]]
            if q.get("untaggedonly") == "true":
                arcs = [a for a in arcs if is_untagged(a)]
            data = [archive_json(a) for a in arcs]
            if p == ["search", "random"]:
                return self._json({"data": data[:1]})
            start = int(q.get("start", 0))
            page = data if start == -1 else data[start:start + 100]
            return self._json({"data": page, "draw": 0, "recordsFiltered": len(data), "recordsTotal": len(data)})
        if p == ["categories"] and self.command == "PUT":
            CATEGORIES.append({"id": f"SET_{len(CATEGORIES) + 1}", "name": q.get("name", ""), "pinned": q.get("pinned", "0"), "search": "", "archives": []})
            return self._json({"operation": "create_category", "success": 1, "category_id": CATEGORIES[-1]["id"]})
        if p == ["categories"]:
            return self._json(CATEGORIES)
        if p == ["categories", "bookmark_link"]:
            return self._json({"operation": "get_bookmark_link", "success": 1, "category_id": BOOKMARK})
        if p[:2] == ["categories", "bookmark_link"] and len(p) == 3:
            BOOKMARK = p[2]
            return self._json({"operation": "update_bookmark_link", "success": 1, "category_id": BOOKMARK})
        if p[:1] == ["categories"] and len(p) == 3:
            cat = next((c for c in CATEGORIES if c["id"] == p[1]), None)
            if cat is None:
                return self._json({"error": "The given category does not exist."}, 400)
            cat["archives"] = [a for a in cat["archives"] if a != p[2]] + ([p[2]] if self.command == "PUT" else [])
            return self._json({"operation": "category", "success": 1})
        if p[:1] == ["tankoubons"] and p[1:2] and p[1] in TANKS and len(p) == 2:
            return self._json({"id": p[1], "name": "zz tank", "summary": "", "tags": "", "archives": TANKS[p[1]], "progress": 0})
        if p == ["database", "stats"]:
            return self._json([{"namespace": "artist", "text": "mock", "weight": 12}, {"namespace": "language", "text": "korean", "weight": 12}])
        if p == ["shinobu"]:
            return self._json({"operation": "shinobu_status", "success": 1, "is_alive": 1, "pid": 4242})
        if p in (["shinobu", "rescan"], ["shinobu", "restart"]):
            if HAS_PASSWORD and not self.headers.get("Authorization"):
                return self._json({"error": "This API is protected and requires login or an API Key."}, 401)
            if MODE["scan_fail"]:
                return self._json({"operation": "shinobu_" + p[1], "success": 0, "error": "mock: watcher did not start"})
            SCAN.update(kind=p[1], polls=0)
            return self._json({"operation": "shinobu_" + p[1], "success": 1, "new_pid": 4243})
        if p == ["archives", "untagged"]:
            return self._json([a for a in sorted(ARCHIVES) if is_untagged(a)])
        if p == ["plugins", "metadata"]:
            return self._json(PLUGINS)
        if p == ["plugins", "queue"]:
            SCAN["next_job"] += 1
            job = str(SCAN["next_job"])
            SCAN["plugin_jobs"][job] = {"arc": q.get("id", ""), "polls": 0, "fail": SCAN["next_job"] % 3 == 0}
            return self._json({"operation": "queue_plugin_exec", "success": 1, "job": int(job)})
        if p == ["regen_thumbs"]:
            job = str(1000 + len(JOBS))
            JOBS[job] = time.time()
            return self._json({"operation": "regen_thumbnails", "success": 1, "job": int(job)})
        if p == ["search", "cache"]:
            return self._json({"operation": "clear_cache", "success": 1})
        if p[:1] == ["minion"] and p[2:] == ["detail"]:
            pj = SCAN["plugin_jobs"].get(p[1])
            if pj is None:
                return self._json({"error": "No job with this ID."}, 404)
            pj["polls"] += 1
            base = {"task": "run_plugin", "args": ["mockmeta", pj["arc"], None]}  # the app checks args[1] == arcid
            if pj["polls"] < 2:
                return self._json({**base, "state": "active", "result": None})
            if pj["fail"]:
                return self._json({**base, "state": "finished", "result": {"type": "metadata", "success": 0, "error": "mock: no match", "data": {"error": "mock: no match"}}})
            return self._json({**base, "state": "finished", "result": {"type": "metadata", "success": 1, "error": None, "data": {"new_tags": " mock:tagged"}}})
        if p[:1] == ["minion"]:
            job = JOBS.get(p[1])
            if job and time.time() - job > 2:
                return self._json({"state": "finished", "task": "x", "error": None})
            return self._json({"state": "active", "task": "x", "error": None})
        if p[:1] == ["archives"] and len(p) >= 3:
            arc = p[1]
            if arc not in ARCHIVES:
                return self._json({"error": "no such archive"}, 400)
            sub = p[2:]
            if sub == ["tankoubons"]:
                return self._json({"operation": "find_arc_tankoubons", "success": 1, "tankoubons": [t for t, ids in TANKS.items() if arc in ids]})
            if sub == ["metadata"]:
                COUNTS["metadata"] += self.command == "GET"
                if self.command == "PUT":
                    form = {k: v[0] for k, v in parse_qs(body.decode("utf-8"), keep_blank_values=True).items()}
                    TAGS[arc] = form.get("tags", TAGS[arc])
                    SUMMARY[arc] = form.get("summary", SUMMARY[arc])
                    return self._json({"operation": "update_metadata", "success": 1})
                return self._json(archive_json(arc))
            if sub == ["files"]:
                suffix = ""
                if MODE["nonce"]:  # every open gets new URLs, so the app's disk cache is always cold
                    NONCE[0] += 1
                    suffix = f"&n={NONCE[0]}"
                pages = [f"./api/archives/{arc}/page?path={i:04d}.img{suffix}" for i in range(len(ARCHIVES[arc][1]))]
                if MODE["foreign"] and len(pages) > 1:
                    pages[1] = f"{FOREIGN}/1.jpg"
                return self._json({"job": 0, "pages": pages})
            if sub == ["files", "thumbnails"]:
                job = str(1000 + len(JOBS))
                if arc in THUMB_READY:
                    return self._json({"operation": "generate_page_thumbnails", "success": 1, "message": "No job queued, all thumbnails already exist."})
                JOBS[job] = time.time()
                THUMB_READY.add(arc)
                return self._json({"job": int(job), "operation": "generate_page_thumbnails", "success": 1}, 202)
            if sub == ["page"] and MODE["redirect"]:
                self.send_response(302)
                self.send_header("Location", f"{FOREIGN}/page.jpg")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            if sub == ["page"]:
                idx = int(q["path"].split(".")[0])
                path, ctype = page_image(arc, idx)
                STATS["requests"] += 1
                if self.path in STATS["urls"]:
                    STATS["duplicates"] += 1
                STATS["urls"].add(self.path)
                if arc == CORRUPT:
                    with open(path, "rb") as f:
                        data, ctype = corrupt_body(idx, f.read())
                    return self._send(200, data, ctype)
                if MODE["race"]:
                    return self._race(path, ctype)
                return self._file(path, ctype)
            if sub == ["thumbnail"]:
                if self.command == "PUT":
                    return self._json({"operation": "update_thumbnail", "success": 1})
                idx = max(int(q.get("page", 1)) - 1, 0)
                return self._file(thumb(arc, idx), "image/jpeg")
            if sub == ["isnew"]:
                ISNEW[arc] = self.command == "PUT"
                return self._json({"operation": "clear_new", "success": 1})
            if sub[:1] == ["progress"]:
                PROGRESS[arc] = int(sub[1])
                return self._json({"operation": "update_progress", "success": 1, "progress": PROGRESS[arc]})
        return self._json({"error": "not found: " + u.path}, 404)

    do_GET = do_POST = do_PUT = do_DELETE = do_HEAD = handle_any


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else int(os.environ.get("LRR_MOCK_PORT", "39300"))
    # Pre-generate the slow ones lazily; only announce the port here.
    print("mock LRR on", port, flush=True)
    ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
