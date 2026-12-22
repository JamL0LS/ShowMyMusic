#!/usr/bin/env python3
"""In-game test of the finished mod jar: launches the real game on a virtual display, plays pretend songs from a local
fake music service and checks the screen by itself. Writes build/test-report/ (read by tools/release.py).

  python3 tools/test.py fabric-1.21.1 neoforge-1.21.1 [--jobs 2] [--service "Web Scrobbler"]
  python3 tools/test.py --all
  python3 tools/test.py fabric-1.21.1 --live Last.fm username
"""
import argparse
import concurrent.futures as cf
import gzip
import hashlib
import io
import json
import math
import os
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import traceback
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageGrab

from release import jar_path, lead_of

ROOT = Path(__file__).resolve().parent.parent
REPORT = ROOT / "build" / "test-report"
SERVICES = ["stats.fm", "Last.fm", "ListenBrainz", "Web Scrobbler"]
GUI, GW, GH = 2, 640, 360  # GUI scale 2 on a 1280x720 window
TOKEN = uuid.uuid4().hex  # every process we start carries TOKEN-<target>, so cleanup finds them by it
LABEL, TITLE, GOOD = (0xCD, 0xD2, 0xE2), (255, 255, 255), (0x92, 0xDB, 0xAF)
MAGENTA, ORANGE = (255, 0, 255), (255, 128, 0)  # not found in a superflat world
SONG_A = dict(key="A", title="Magenta Anthem", artist="Test Band", color=MAGENTA, ms=24000, mbid="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
SONG_B = dict(key="B", title="Orange Sunrise", artist="Other Band", color=ORANGE, ms=14000, mbid="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
USER = "smmtest"


class Fail(Exception):
    pass


def log(*a):
    print(*a, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- fake music service

class Service:
    """One fake music service per game. The test driver decides what plays."""

    def __init__(self, kind):
        self.kind, self.song, self.t0, self.requests = kind, None, 0.0, {}
        self.lock = threading.Lock()
        svc = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *args):
                pass

            def do_GET(self):
                svc.handle(self)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.url = "http://127.0.0.1:%d" % self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        # Web Scrobbler is the other way round: the game listens and is told what plays. A free port for each game.
        self.port, self.closed = None, False
        if kind == "Web Scrobbler":
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                self.port = s.getsockname()[1]
            threading.Thread(target=self.repeat, daemon=True).start()

    def play(self, song):
        with self.lock:
            self.song, self.t0 = song, time.time()
        self.post("nowplaying", song)

    def stop(self):
        with self.lock:
            song, self.song = self.song, None
        self.post("paused", song)

    def repeat(self):
        """The extension sends nowplaying again each time a song on repeat starts over."""
        while not self.closed:
            time.sleep(0.2)
            with self.lock:
                again = self.song and time.time() - self.t0 >= self.song["ms"] / 1000
                if again:
                    self.t0, song = time.time(), self.song
            if again:
                self.post("nowplaying", song)

    def post(self, event, song):
        """The extension's webhook request, if the game is the one listening."""
        if not self.port or not song:
            return
        data = {"parsed": {"track": song["title"], "artist": song["artist"], "duration": song["ms"] / 1000, "currentTime": 0},
                "processed": {}, "metadata": {"trackArtUrl": "https://resources.tidal.com/image/%s.png" % song["key"]}}
        request = urllib.request.Request("http://127.0.0.1:%d" % self.port, headers={"Content-Type": "application/json"},
                                         data=json.dumps({"eventName": event, "time": int(time.time() * 1000), "data": {"song": data}}).encode())
        try:
            urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=5).close()
        except OSError as e:
            log("  webhook %s failed: %s" % (event, e))

    def close(self):
        self.closed = True
        self.server.shutdown()
        self.server.server_close()

    @staticmethod
    def png(color):
        out = io.BytesIO()
        Image.new("RGB", (64, 64), color).save(out, "PNG")
        return out.getvalue()

    def handle(self, h):
        path, _, query = h.path.partition("?")
        host, _, rest = path.lstrip("/").partition("/")
        rest = "/" + rest
        with self.lock:
            song, elapsed = self.song, (time.time() - self.t0) * 1000
            self.requests[host] = self.requests.get(host, 0) + 1
        status, ctype, body, headers = 404, "text/plain", b"not found", {}
        key = {"A": SONG_A, "B": SONG_B}
        m = re.match(r"/(?:cover|i/u/300x300|image)/([AB])\.png$", rest)
        if m:
            # Last.fm's CDN answers a cached 404 until the URL has a query string; the mod has to get past it.
            if host.startswith("lastfm") and not query:
                pass
            else:
                status, ctype, body = 200, "image/png", self.png(key[m.group(1)]["color"])
        elif host == "coverartarchive.org" and (m := re.match(r"/release/(\w{8}-\w{4}-\w{4}-\w{4}-\w{12})/front-250$", rest)):
            k = "A" if m.group(1) == SONG_A["mbid"] else "B"
            status, ctype, body = 307, "text/plain", b""
            headers["Location"] = "https://ia800000.us.archive.org/cover/%s.png" % k
        elif host == "api.stats.fm" and rest.endswith("/streams/current"):
            if song:
                item = {"isPlaying": True, "progressMs": int(elapsed % song["ms"]), "track": {
                    "name": song["title"], "durationMs": song["ms"], "artists": [{"name": song["artist"]}],
                    "albums": [{"image": "https://cdn.stats.fm/cover/%s.png" % song["key"]}]}}
            else:
                item = None
            status, ctype, body = 200, "application/json", json.dumps({"item": item}).encode()
        elif rest.startswith("/v1/lastfm/"):
            data = {"active": False}
            if song:
                data = {"active": True, "title": song["title"], "artist": song["artist"], "service": "Last.fm", "progress": -1,
                        "duration": song["ms"], "artwork": "https://lastfm.freetls.fastly.net/i/u/300x300/%s.png" % song["key"]}
            status, ctype, body = 200, "application/json", json.dumps(data).encode()
        elif host == "api.listenbrainz.org" and rest.endswith("/playing-now"):
            listens = []
            if song:
                listens = [{"track_metadata": {"track_name": song["title"], "artist_name": song["artist"],
                                               "additional_info": {"duration_ms": song["ms"], "release_mbid": song["mbid"]}}}]
            status, ctype, body = 200, "application/json", json.dumps({"payload": {"listens": listens}}).encode()
        h.send_response(status)
        h.send_header("Content-Type", ctype)
        h.send_header("Content-Length", str(len(body)))
        for k, v in headers.items():
            h.send_header(k, v)
        h.end_headers()
        h.wfile.write(body)


# ---------------------------------------------------------------- image checks (numpy on RGB, window pixels)

def arr(img):
    return np.asarray(img.convert("RGB")).astype(np.int16)


def near(a, rgb, tol):
    return np.abs(a - np.array(rgb, dtype=np.int16)).max(axis=2) <= tol


def count(a, rgb, tol=0, box=None):
    if box:
        a = a[int(box[1]):int(box[3]), int(box[0]):int(box[2])]
    return int(near(a, rgb, tol).sum())


def bbox_of(mask):
    ys, xs = np.nonzero(mask)
    return None if len(xs) == 0 else (xs.min(), ys.min(), xs.max() + 1, ys.max() + 1)


def main_run(n):
    """(start, end) of the heaviest run of dense lines in a line count, gaps of up to 8 px bridged; None without one."""
    idx = np.nonzero(n >= max(3, n.max() * 0.3))[0]
    if not len(idx):
        return None
    best = max(np.split(idx, np.nonzero(np.diff(idx) > 8)[0] + 1), key=lambda r: n[r].sum())
    return best[0], best[-1] + 1


def blob(a, rgb, tol=24, min_px=300):
    """Bounding box of the largest region of one colour, rows and columns trimmed of stray pixels."""
    mask = near(a, rgb, tol)
    if mask.sum() < min_px:
        return None
    xs = main_run(mask.sum(axis=0))
    ys = xs and main_run(mask[:, xs[0]:xs[1]].sum(axis=1))  # only these columns: another patch's rows drop out
    xs = ys and main_run(mask[ys[0]:ys[1]].sum(axis=0))
    return (xs[0], ys[0], xs[1], ys[1]) if xs else None


def median(z):
    return np.median(z.reshape(-1, 3), axis=0)


def uniform(z, tol=14):
    """(share of pixels within tol of the zone's own median, that median)."""
    med = median(z)
    return float((np.abs(z - med).max(axis=2) <= tol).mean()), med


def segment_mask(z, p, q, tol=30):
    """Pixels near the straight colour line p..q (what a fade between two opaque colours looks like)."""
    p, q = np.array(p, float), np.array(q, float)
    d = q - p
    t = np.clip(((z - p) @ d) / max(float(d @ d), 1.0), 0, 1)
    proj = p + t[..., None] * d
    return np.abs(z - proj).max(axis=2) <= tol


def on_segment(z, p, q, tol=30):
    """Share of pixels near the colour line p..q."""
    return float(segment_mask(z, p, q, tol).mean())


def flip_shares(z, old_cover, new_cover, old_plate, new_plate):
    """
    The cover square while the cover turns over: (share that is card, share that is the old cover, share that is the new
    one). Card means either cover, or the plate that shows beside a narrowed one, or the pale frame turning with it.
    """
    old, new = [np.abs(z - np.array(c)).max(axis=2) <= 30 for c in (old_cover, new_cover)]
    card = old | new
    for white in (0, 0.35, 0.58):  # plate, frame, and the frame's two sides on top of each other
        card |= segment_mask(z, np.array(old_plate) * (1 - white) + 255 * white, np.array(new_plate) * (1 - white) + 255 * white)
    return float(card.mean()), float(old.mean()), float(new.mean())


class Card:
    """Where a card's parts are on screen: origin and pixels per card unit (the card is 480x132 units)."""

    def __init__(self, ox, oy, s):
        self.ox, self.oy, self.s = ox, oy, s

    @classmethod
    def popup(cls, pos, size=1):
        w = min(168, GW * 0.55) * (0.75, 1, 1.25)[size]
        s = w / 480
        return cls(0, (8 + max(0, GH - 132 * s - 16) * pos / 100) * GUI, s * GUI)

    @classmethod
    def from_cover(cls, box):
        s = (box[2] - box[0]) / 104
        return cls(box[0] - 14 * s, box[1] - 14 * s, s)

    def zone(self, a, x0, y0, x1, y1):
        h, w = a.shape[:2]
        return a[max(0, round(self.oy + y0 * self.s)):min(h, max(round(self.oy + y1 * self.s), round(self.oy + y0 * self.s) + 1)),
                 max(0, round(self.ox + x0 * self.s)):min(w, max(round(self.ox + x1 * self.s), round(self.ox + x0 * self.s) + 1))]

    def zones(self, a):
        return {"cover": self.zone(a, 18, 18, 114, 114), "gap": self.zone(a, 122, 16, 134, 116),
                "left": self.zone(a, 2, 16, 10, 116), "top": self.zone(a, 24, 2, 456, 10), "bottom": self.zone(a, 24, 120, 456, 130)}

    def text_zone(self, a):
        return self.zone(a, 136, 14, 458, 62)


def card_shown(a, card, rgb):
    """Cover colour fills the cover square, and there is white title text next to it."""
    cover = near(card.zones(a)["cover"], rgb, 40).mean()
    text = int((card.text_zone(a) >= 235).all(axis=2).sum())
    return cover >= 0.95 and text >= 40, "cover %.0f%% of the right colour, %d text pixels" % (cover * 100, text)


def solid_check(a, rgb):
    """The cover square and the plate's text-free margins must each be one clean colour (no sky, cloud or mob showing)."""
    box = blob(a, rgb, 40, 200)
    if not box:
        return "no cover found"
    w, h = box[2] - box[0], box[3] - box[1]
    if w < 20 or not 0.8 < w / h < 1.25:
        return "cover blob is %dx%d, not a square" % (w, h)
    card = Card.from_cover(box)
    full = near(a[box[1]:box[3], box[0]:box[2]], rgb, 40).mean()
    if full < 0.97:
        return "cover only %.0f%% its colour" % (full * 100)
    meds = []
    for name, z in card.zones(a).items():
        share, med = uniform(z, 14)
        if share < 0.97:
            return "%s zone only %.0f%% one colour" % (name, share * 100)
        meds.append(med)
    plate = meds[1:]
    if max(np.abs(m - plate[0]).max() for m in plate) > 20:
        return "plate zones differ in colour"
    return ""


def text_pixels(a, box, rgb):
    return count(a, rgb, 6, box)  # Minecraft's glyph textures are 252 white, not 255


def bare_view(a):
    """The game itself, with no menu over it: the selected hotbar slot's light frame is at full brightness (menus dim and blur it)."""
    return int((a[676:720, 456:504] >= 235).all(axis=2).sum()) >= 40


def pause_menu(a):
    return text_pixels(a, (560, 76, 720, 100), TITLE) > 30


# ---------------------------------------------------------------- self check of the image checks

def self_check():
    def scene(sky=(120, 170, 255)):
        img = Image.new("RGB", (1280, 720), sky)
        d = ImageDraw.Draw(img)
        d.rectangle([0, 500, 1280, 720], fill=(90, 140, 60))
        d.rectangle([500, 150, 500 + 240, 150 + 66], fill=(150, 75, 0))  # plate, 0.5 px per unit
        d.rectangle([507, 157, 507 + 52, 157 + 52], fill=ORANGE)  # cover at units 14..118
        for i in range(3):
            d.rectangle([570, 165 + i * 12, 700, 170 + i * 12], fill=(255, 255, 255))  # text
        return img

    good = arr(scene())
    assert solid_check(good, ORANGE) == "", solid_check(good, ORANGE)
    flower = scene()
    ImageDraw.Draw(flower).rectangle([515, 540, 544, 569], fill=ORANGE)  # a second, smaller patch lower down
    assert blob(arr(flower), ORANGE) == (507, 157, 560, 210), blob(arr(flower), ORANGE)
    for name, patch in (("cloud", [545, 140, 640, 165]), ("sky", [505, 195, 700, 215]), ("cover", [515, 170, 545, 190])):
        img = scene()
        ImageDraw.Draw(img).ellipse(patch, fill=(250, 250, 250) if name == "cloud" else (120, 170, 255))
        assert solid_check(arr(img), ORANGE), "a %s patch must fail" % name
    blank = arr(Image.new("RGB", (1280, 720), (30, 30, 40)))
    assert text_pixels(blank, (0, 0, 1280, 720), LABEL) == 0, "a screen without text has no text pixels"
    shown = Image.new("RGB", (1280, 720), (30, 30, 40))
    ImageDraw.Draw(shown).rectangle([300, 100, 400, 110], fill=LABEL)
    assert text_pixels(arr(shown), (0, 0, 1280, 720), LABEL) == 1111
    ImageDraw.Draw(shown).rectangle([300, 200, 400, 210], fill=(252, 252, 252))  # how Minecraft's white text really comes out
    assert text_pixels(arr(shown), (0, 0, 1280, 720), TITLE) == 1111
    hud = Image.new("RGB", (1280, 720), (30, 30, 40))
    assert not bare_view(arr(hud)) and not pause_menu(arr(hud))
    ImageDraw.Draw(hud).rectangle([458, 678, 500, 718], fill=(255, 255, 255))
    assert bare_view(arr(hud))
    bright = Image.new("RGB", (1280, 720), (135, 177, 255))
    d = ImageDraw.Draw(bright)
    d.rectangle([0, 16, 335, 107], fill=(186, 77, 67))  # a bright popup plate
    d.rectangle([100, 35, 200, 45], fill=(252, 252, 252))  # title
    assert live_card(arr(bright)) is False, "a flat cover square is the placeholder"
    for i in range(20):  # a cover whose background is the plate's own colour
        d.rectangle([20 + i * 2, 40, 21 + i * 2, 80], fill=(i * 12, 90, 60))
    assert live_card(arr(bright)) is True
    popup = Card.popup(0)
    cx, cy = popup.ox + 66 * popup.s, popup.oy + 66 * popup.s
    for cell in range(11, 1, -1):  # the disc's record, grooves alternating, with many colours around it
        rad = cell * 4 * popup.s
        d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], fill=VINYL[cell % 2])
    d.ellipse([cx - 9, cy - 9, cx + 9, cy + 9], fill=(230, 40, 90))
    for i in range(10):  # and in the corner
        d.point((popup.ox + 20 * popup.s + i, popup.oy + 20 * popup.s), fill=(i * 20, 200 - i * 10, 40))
    assert live_card(arr(bright)) is False, "the music disc is not a cover"
    # fades: a card that lets the world through leaves the colour line
    a, b = np.full((20, 20, 3), (100, 0, 100), np.int16), np.full((20, 20, 3), (150, 75, 0), np.int16)
    assert on_segment((a + b) // 2, (100, 0, 100), (150, 75, 0)) == 1
    half = np.full((20, 20, 3), (100, 0, 100), np.int16)
    half[:, 5:15] = MAGENTA  # the old cover, narrowed
    assert flip_shares(half, MAGENTA, ORANGE, (100, 0, 100), (150, 75, 0)) == (1, 0.5, 0)
    half[:, :5] = (120, 170, 255)  # sky beside it
    assert flip_shares(half, MAGENTA, ORANGE, (100, 0, 100), (150, 75, 0))[0] == 0.75
    assert on_segment((a + np.array((120, 170, 255))) // 2, (100, 0, 100), (150, 75, 0)) == 0


# ---------------------------------------------------------------- processes, display, input

def descendants(tag=""):
    """Pids of every process started for tag's target (or for any target), however it was started."""
    mine = []
    want = ("SMM_TEST=" + TOKEN + ("-" + tag if tag else "")).encode()
    for p in Path("/proc").iterdir():
        if p.name.isdigit() and int(p.name) != os.getpid():
            try:
                if any(e == want if tag else e.startswith(want) for e in (p / "environ").read_bytes().split(b"\0")):
                    mine.append(int(p.name))
            except OSError:
                pass
    return mine


def kill_ours(tag=""):
    pids = None
    for sig in (signal.SIGTERM, signal.SIGKILL):
        pids = descendants(tag)
        for pid in pids:
            try:
                os.kill(pid, sig)
            except OSError:
                pass
        deadline = time.time() + 6
        while sig == signal.SIGTERM and time.time() < deadline and descendants(tag):
            time.sleep(0.3)


_display_lock = threading.Lock()
_taken = set()


def start_xvfb(tag):
    with _display_lock:
        n = 120
        while n in _taken or Path("/tmp/.X%d-lock" % n).exists() or Path("/tmp/.X11-unix/X%d" % n).exists():
            n += 1
        _taken.add(n)
    env = dict(os.environ, SMM_TEST=TOKEN + "-" + tag)
    proc = subprocess.Popen(["Xvfb", ":%d" % n, "-screen", "0", "1280x720x24", "-nolisten", "tcp"], env=env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    for _ in range(50):
        if Path("/tmp/.X11-unix/X%d" % n).exists():
            return n, proc
        time.sleep(0.1)
    raise Fail("Xvfb did not start")


class Screen:
    def __init__(self, display):
        self.display = ":%d" % display
        self.env = dict(os.environ, DISPLAY=self.display)

    def shot(self):
        return ImageGrab.grab(xdisplay=self.display).convert("RGB")

    def xd(self, *args):
        subprocess.run(["xdotool", *map(str, args)], env=self.env, check=False, timeout=20,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def key(self, name):
        self.xd("key", "--delay", 40, name)

    def move(self, gx, gy):
        self.xd("mousemove", round(gx * GUI), round(gy * GUI))

    def click(self, gx, gy):
        self.move(gx, gy)
        time.sleep(0.3)  # let the game see the pointer there before it is pressed
        self.xd("mousedown", 1)
        time.sleep(0.1)
        self.xd("mouseup", 1)

    def drag(self, gx, gy0, gy1):
        self.move(gx, gy0)
        self.xd("mousedown", 1)
        for i in range(1, 11):
            self.move(gx, gy0 + (gy1 - gy0) * i / 10)
            time.sleep(0.05)
        time.sleep(0.2)
        self.xd("mouseup", 1)

    def chat(self, command):
        self.key("slash")
        time.sleep(0.3)
        self.xd("type", "--delay", 40, command)
        time.sleep(0.2)
        self.key("Return")

    def wait(self, test, timeout, interval=0.25, what="the screen"):
        """Polls screenshots until test(array) returns a truthy value; Fail with its last reason at the timeout."""
        end, last = time.time() + timeout, None
        while True:
            img = self.shot()
            last = test(arr(img))
            if (last[0] if isinstance(last, tuple) else last):
                return img, last
            if time.time() > end:
                raise Fail("timed out waiting for %s (%s)" % (what, last[1] if isinstance(last, tuple) else last))
            time.sleep(interval)


# ---------------------------------------------------------------- reading the saved stats

def read_nbt(raw):
    buf, pos = io.BytesIO(raw), 0

    def r(fmt):
        size = struct.calcsize(fmt)
        return struct.unpack(">" + fmt, buf.read(size))[0]

    def string():
        return buf.read(r("H")).decode("utf-8", "replace")

    def payload(t):
        if t in (1, 2, 3, 4, 5, 6):
            return r("bhiqfd"[t - 1])
        if t == 7:
            return list(buf.read(r("i")))
        if t == 8:
            return string()
        if t == 9:
            inner, n = r("b"), r("i")
            return [payload(inner) for _ in range(n)]
        if t == 10:
            out = {}
            while (k := r("b")) != 0:
                name = string()
                out[name] = payload(k)
            return out
        if t == 11:
            return [r("i") for _ in range(r("i"))]
        if t == 12:
            return [r("q") for _ in range(r("i"))]
        raise ValueError("bad NBT tag %d" % t)

    assert r("b") == 10
    string()
    return payload(10)


def fnv(text):
    h = 0xcbf29ce484222325
    for c in text.lower():
        h = ((h ^ ord(c)) * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    return h - (1 << 64) if h >= 1 << 63 else h


def stats_file(run):
    for pattern in ("saves/*/**/listeningtags_stats.dat", "saves/*/dimensions/minecraft/overworld/data/listeningtags/*.dat"):
        found = sorted(run.glob(pattern), key=lambda p: p.stat().st_mtime)
        if found:
            return found[-1]
    return None


def plays_of(file, song):
    root = read_nbt(gzip.decompress(file.read_bytes()))
    best = 0
    for player in root.get("data", root).values():
        if isinstance(player, dict) and fnv(song["title"] + "\0" + song["artist"]) in player.get("songs", []):
            best = max(best, player.get("plays", 0))
    return best


# ---------------------------------------------------------------- one target

def read_props(path):
    out = {}
    for line in Path(path).read_text().splitlines():
        if "=" in line and not line.startswith("#"):
            k, _, v = line.partition("=")
            out[k.strip()] = v.strip()
    return out


def write_run_files(files, service_name, live=None):
    """Writes options.txt and the mod config into build/test-files; gradle copies them into build/test-run once it starts."""
    shutil.rmtree(files.parent / "test-run", ignore_errors=True)  # build/test-run is ours; the developer's run/ is never touched
    shutil.rmtree(files, ignore_errors=True)
    run = files
    (run / "config").mkdir(parents=True, exist_ok=True)
    (run / "logs").mkdir(parents=True, exist_ok=True)
    (run / "options.txt").write_text("\n".join([
        "guiScale:2", "overrideWidth:1280", "overrideHeight:720", "renderDistance:6", "simulationDistance:5", "maxFps:30",
        "soundCategory_master:0.0", "narrator:0", "onboardAccessibility:false", "tutorialStep:none",
        "skipMultiplayerWarning:true", "joinedFirstServer:true", "pauseOnLostFocus:false", ""]))
    (run / "config" / "listeningtags.json").write_text(json.dumps({
        "service": live[0] if live else service_name, "profile": live[1] if live else USER, "enabled": True,
        "showOwn": True, "alwaysShowPopup": True, "popupY": 0, "popupSize": 1, "showOthers": True, "cardDistance": 0}))


def launch(target, display, jvm_args, run, logfile):
    """Starts gradle running the release client; returns (process, gradle log path). Retries online if offline fails."""
    loader = target.split("-")[0]
    task = ":%s:%s" % (target, "releaseClient" if loader == "fabric" else "runReleaseClient")
    env = dict(os.environ, DISPLAY=":%d" % display, SMM_TEST=TOKEN + "-" + target, SDL_VIDEO_FORCE_EGL="1", MESA_GL_VERSION_OVERRIDE="4.6",
               MESA_GLSL_VERSION_OVERRIDE="460", LIBGL_ALWAYS_SOFTWARE="1")
    env.setdefault("JAVA_HOME", "/usr/lib/jvm/java-25-openjdk-amd64")
    glog = run.parent / "test-gradle.log"
    for offline in (True, False):
        cmd = [str(ROOT / "gradlew"), "--console=plain"] + (["--offline"] if offline else []) + [
            task, "-PtestJvmArgs=" + " ".join(jvm_args)]
        out = open(glog, "w")
        proc = subprocess.Popen(cmd, cwd=ROOT, env=env, stdout=out, stderr=subprocess.STDOUT, start_new_session=True)
        end = time.time() + 300
        while time.time() < end:
            if logfile.exists() and "joined the game" in logfile.read_text(errors="replace"):
                return proc, glog
            if proc.poll() is not None:
                break
            time.sleep(0.5)
        else:
            raise Fail("game did not reach the world in 300 s")
        text = glog.read_text(errors="replace")
        if offline and "offline mode" in text:
            continue
        reason = re.search(r"What went wrong:\s*\n(.*\n.*)", text)
        raise Fail("gradle failed: " + (reason.group(1).replace("\n", " ") if reason else text[-300:]))
    raise Fail("gradle failed")


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def run_target(target, service_name, live=None):
    """Plays the whole scenario for one target. Returns the results.json entry."""
    started = time.time()
    loader = target.split("-", 1)[0]
    tdir = ROOT / "versions" / target
    run = tdir / "build" / "test-run"
    out = REPORT / (("live-" if live else "") + target)
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    version = read_props(ROOT / "gradle.properties")["mod_version"]
    jar = Path(jar_path(lead_of(target), version))  # versions that share a jar play the lead's
    entry = {"jar": jar.name, "sha256": "", "passed": False, "service": "live " + live[0] if live else service_name, "seconds": 0, "checks": {}}
    checks = entry["checks"]
    display = xvfb = svc = proc = None
    shots = {}
    try:
        display, xvfb = start_xvfb(target)
        svc = Service(service_name)
        write_run_files(tdir / "build" / "test-files", service_name, live)
        classload = out / "classload.txt"
        jvm = ["-Dshowmymusic.testWorld=true", "-Xlog:class+load:file=%s" % classload]
        if not live:
            jvm.append("-Dshowmymusic.testService=" + svc.url)
        if svc.port:
            jvm.append("-Dshowmymusic.testPort=%d" % svc.port)
        latest = run / "logs" / "latest.log"
        proc, glog = launch(target, display, jvm, run, latest)
        if not jar.exists():
            raise Fail("no jar at %s" % jar)
        entry["sha256"] = sha256(jar)
        screen = Screen(display)
        screen.xd("mousemove", 640, 360)
        joined = time.time()
        if not live:
            svc.play(SONG_A)  # starts now, so its progress doesn't wrap while the server is counting plays

        def save(name, img):
            img.save(out / (name + ".png"))
            shots[name] = img

        if live:
            return live_run(screen, out, entry, save, started)

        scenario(screen, svc, run, out, checks, save, joined, entry, jar, latest, classload, version, loader)
    except Fail as e:
        checks.setdefault("launch", str(e))
        for name in ("popup", "crossfade", "overhead", "solid", "settings", "drag", "tab", "stats", "stop", "log"):
            checks.setdefault(name, "not run: " + str(e))
    except Exception as e:  # a bug in this tool must not read as a pass
        traceback.print_exc()
        checks.setdefault("launch", "tool error: %r" % e)
    finally:
        if display is not None and not live:
            try:
                save_img = ImageGrab.grab(xdisplay=":%d" % display)
                save_img.save(out / "final.png")
            except Exception:
                pass
        kill_ours(target)
        if (run.parent / "test-gradle.log").exists():
            shutil.copy(run.parent / "test-gradle.log", out / "gradle.log")
        if svc:
            svc.close()
        if xvfb:
            xvfb.kill()
        if (run / "logs" / "latest.log").exists():
            shutil.copy(run / "logs" / "latest.log", out / "latest.log")
    entry["passed"] = bool(checks) and all(v == "ok" for v in checks.values())
    entry["seconds"] = round(time.time() - started)
    make_sheet(out, shots)
    return entry


def make_sheet(out, shots):
    names = [n for n in ("popup", "crossfade", "overhead", "solid", "settings", "drag", "tab", "stats", "stop") if n in shots]
    if not names:
        return
    thumbs = []
    for n in names:
        im = shots[n].resize((427, 240))
        ImageDraw.Draw(im).text((6, 4), n, fill=(255, 255, 0))
        thumbs.append(im)
    rows = (len(thumbs) + 2) // 3
    sheet = Image.new("RGB", (427 * 3, 240 * rows), (20, 20, 20))
    for i, im in enumerate(thumbs):
        sheet.paste(im, (427 * (i % 3), 240 * (i // 3)))
    sheet.save(out / "sheet.png")


VINYL = ((0x17, 0x17, 0x1C), (0x2E, 0x2E, 0x36), (0x55, 0x55, 0x5F), (0x8B, 0x8B, 0x99))  # CardPainter.disc's record


def is_disc(a, card):
    """The mod's own music disc, drawn for a song without a cover: its fixed greys ring the middle of the cover square."""
    pixels = np.array([a[round(card.oy + (66 + 4 * r * math.sin(t)) * card.s), round(card.ox + (66 + 4 * r * math.cos(t)) * card.s)]
                       for r in (7.5, 8.5, 9.5, 10.5) for t in np.linspace(0, 2 * math.pi, 64, endpoint=False)])
    greys = [np.abs(pixels - np.array(g)).max(axis=1) <= 8 for g in VINYL]
    # both groove greys as well, so that a plain dark cover doesn't count
    return np.any(greys, axis=0).mean() >= 0.85 and greys[0].mean() >= 0.15 and greys[1].mean() >= 0.15


def live_card(a):
    """What a real account's popup shows: None for no card, else whether it has a cover. No colour is assumed."""
    card = Card.popup(0)
    share, plate = uniform(card.zones(a)["gap"], 14)
    text = int((card.text_zone(a) >= 235).all(axis=2).sum())
    # a card stands out from what is just right of it and below it; flat sky with white cloud pixels does not
    around = (card.zone(a, 492, 16, 520, 116), card.zone(a, 24, 144, 456, 160))
    if share < 0.9 or text < 40 or any(np.abs(median(z) - plate).max() <= 30 for z in around):
        return None
    if is_disc(a, card):
        return False
    # shortcut: a cover of only a few flat colours counts as the placeholder; compare shapes if one shows up
    colours = np.unique((card.zones(a)["cover"] >> 3).reshape(-1, 3), axis=0)
    return len(colours) > 8


def live_run(screen, out, entry, save, started):
    """Joins with a real account and reports whether a card with a cover appears. Never touches results.json."""
    end, seen = time.time() + 60, None
    while time.time() < end:
        img = screen.shot()
        cover = live_card(arr(img))
        if cover:
            time.sleep(1.5)  # a disc that is still fading in looks like neither, so look again
            img = screen.shot()
            cover = live_card(arr(img))
        if cover is not None:
            seen = (cover, img)
            if cover:
                break
        time.sleep(1)
    img = seen[1] if seen else screen.shot()
    save("live", img)
    entry["live"] = "card with cover" if seen and seen[0] else ("card without cover" if seen else "no card within 60 s")
    entry["seconds"] = round(time.time() - started)
    entry["passed"] = bool(seen and seen[0])
    return entry


# ---------------------------------------------------------------- the checks

def scenario(screen, svc, run, out, checks, save, joined, entry, jar, latest, classload, version, loader):
    state = {}

    def close_screens():
        """A failed check can leave a mod screen open; it would swallow the next check's keys."""
        for _ in range(3):
            a = arr(screen.shot())
            if text_pixels(a, (400, 10, 880, 36), TITLE) > 30 or text_pixels(a, (700, 630, 900, 660), TITLE) > 40:  # title, or the position screen's hint
                screen.key("Escape")
                time.sleep(0.7)

    def check(name, fn):
        close_screens()
        try:
            fn()
            checks[name] = "ok"
        except Fail as e:
            checks[name] = str(e)
        except Exception as e:
            traceback.print_exc()
            checks[name] = "tool error: %r" % e
        if checks[name] != "ok":
            try:
                screen.shot().save(out / ("fail-" + name + ".png"))
            except Exception:
                pass
        log("  %s: %s" % (name, checks[name]))

    popup0 = Card.popup(0)

    def popup():
        img, r = screen.wait(lambda a: card_shown(a, popup0, MAGENTA), 30, what="song A's popup")
        save("popup", img)

    def settings():
        screen.chat("showmymusic")
        img, _ = screen.wait(lambda a: text_pixels(a, (400, 10, 880, 36), TITLE) > 30, 10, what="the settings screen")
        time.sleep(1.5)  # the status line fills in after the first lookup
        a = arr(screen.shot())
        save("settings", Image.fromarray(a.astype(np.uint8)))
        left = (GW - 380) // 2
        missing = []
        if text_pixels(a, (400, 10, 880, 36), TITLE) < 30:
            missing.append("title")
        for i, label in enumerate(("Music service", "Webhook address" if svc.kind == "Web Scrobbler" else "Profile link", "Share my music")):
            y = 50 + i * 26
            if text_pixels(a, ((left + 4) * GUI, (y + 6) * GUI, (left + 120) * GUI, (y + 18) * GUI), LABEL) < 15:
                missing.append("label " + label)
        if text_pixels(a, (left * GUI, 258, (left + 380) * GUI, 296), LABEL) < 100:
            missing.append("help text")
        if text_pixels(a, (left * GUI, 304, (left + 380) * GUI, 330), GOOD) < 40:
            missing.append("green Connected line")
        if text_pixels(a, (left * GUI, 330, (left + 380) * GUI, 370), TITLE) < 30:
            missing.append("status line")
        screen.click(left + 187 + 6 + 90, 32)  # Display tab
        time.sleep(0.8)
        b = arr(screen.shot())
        for i, label in enumerate(("Show my card", "Keep popup on screen", "Popup size", "Other players' cards", "Card view distance",
                                   "Card weight")):
            y = 50 + i * 26
            if text_pixels(b, ((left + 4) * GUI, (y + 6) * GUI, (left + 160) * GUI, (y + 18) * GUI), LABEL) < 15:
                missing.append("display label " + label)
        if missing:
            raise Fail("text not drawn: " + ", ".join(missing))

    def drag():
        screen.chat("showmymusic")
        screen.wait(lambda a: text_pixels(a, (400, 10, 880, 36), TITLE) > 30, 10, what="the settings screen")
        screen.click(413, 32)  # Display tab
        time.sleep(0.8)
        screen.click(223, 232)  # Adjust Popup Position
        screen.wait(lambda a: text_pixels(a, (300, 620, 980, 660), TITLE) > 100, 8, what="the position screen")
        screen.drag(150, 40, 200)
        time.sleep(1.2)  # the card glides to the pointer
        card_h = 132 * (168 / 480)
        expect = (200 - card_h / 2 - 8) / (GH - card_h - 16) * 100
        img = screen.shot()
        save("drag", img)
        a = arr(img)
        want = Card.popup(expect)
        top_ok, why = card_shown(a, want, state.get("song_color", MAGENTA))
        screen.click(267, 342)  # Done
        time.sleep(0.8)
        screen.click(416, 232)  # Done on the Display tab
        time.sleep(0.8)
        cfg = json.loads((run / "config" / "listeningtags.json").read_text())
        if abs(cfg.get("popupY", 0) - expect) > 3:
            raise Fail("popupY is %s, expected about %d" % (cfg.get("popupY"), round(expect)))
        if not top_ok:
            raise Fail("popup not drawn at the dragged position (%s)" % why)
        state["popupY"] = cfg["popupY"]

    def tab():
        """The Tab list's cover comes from an optional mixin, so a hook that no longer matches only shows up here."""
        # Singleplayer only opens the list when it has a score column.
        screen.chat("scoreboard objectives add smm dummy")
        screen.chat("scoreboard objectives setdisplay list smm")
        time.sleep(1)
        screen.xd("keydown", "Tab")
        try:
            def listed(a):
                box = bbox_of(near(a[:80, 330:950], MAGENTA, 40))  # the popup, left of this, has the cover too
                if not box:
                    return False, "no cover in the Tab list"
                x0, y0, x1, y1 = box[0] + 330, box[1], box[2] + 330, box[3]
                if not (14 <= x1 - x0 <= 18 and 14 <= y1 - y0 <= 18 and near(a[y0:y1, x0:x1], MAGENTA, 40).mean() >= 0.95):
                    return False, "the cover in the Tab list is %dx%d or covered up" % (x1 - x0, y1 - y0)
                face = a[y0:y1, x0 - 18:x0 - 2] >> 3
                if len(np.unique(face.reshape(-1, 3), axis=0)) < 4:
                    return False, "no face in front of the cover"
                if text_pixels(a, (x1 + 2, y0, x1 + 200, y1), TITLE) < 30 or text_pixels(a, (x1, y0, x1 + 4, y1), TITLE):
                    return False, "no name after the cover, or no gap before it"
                return True, ""

            img, _ = screen.wait(listed, 10, what="the cover in the Tab list")
            save("tab", img)
        finally:
            screen.xd("keyup", "Tab")
            screen.chat("scoreboard objectives remove smm")

    def crossfade():
        pos = Card.popup(state.get("popupY", 0))
        a0 = arr(screen.shot())
        if not card_shown(a0, pos, MAGENTA)[0]:
            raise Fail("song A's popup is not on screen before the change")
        z0 = pos.zones(a0)
        a_cover, a_plate = median(z0["cover"]), median(z0["gap"])
        svc.play(SONG_B)
        frames, settled, prev, t0 = [], 0, None, time.time()
        while settled < 4:
            if time.time() - t0 > 40:
                raise Fail("song B's popup never settled")
            img = screen.shot()
            a = arr(img)
            frames.append(img)
            gap = median(pos.zones(a)["gap"])
            settled = settled + 1 if prev is not None and np.abs(gap - prev).max() <= 3 and card_shown(a, pos, ORANGE)[0] else 0
            prev = gap
        last = pos.zones(arr(frames[-1]))
        b_cover, b_plate = median(last["cover"]), median(last["gap"])
        bad, worst, trans, turning = 0, (1.0, None, -1), [], 0
        for i, img in enumerate(frames):
            z = pos.zones(arr(img))
            plate_mid = median(z["gap"])
            if np.abs(plate_mid - a_plate).max() > 6 and np.abs(plate_mid - b_plate).max() > 6:
                trans.append(i)
            card, old, new = flip_shares(z["cover"], a_cover, b_cover, a_plate, b_plate)
            turning += 0.05 < old + new < 0.9  # a narrowed cover, with the plate beside it
            if old > 0.05 and new > 0.05:
                raise Fail("both covers at once in frame %d: the cover should turn over" % i)
            for name, share in [("cover", card)] + [(n, on_segment(z[n], a_plate, b_plate)) for n in ("gap", "left", "top", "bottom")]:
                if share < worst[0]:
                    worst = (share, name, i)
                if share < 0.97:
                    bad += 1
        save("crossfade", frames[trans[len(trans) // 2]] if trans else frames[len(frames) // 2])
        if bad:
            i = worst[2]
            frames[i].save(out / "crossfade_bad.png")
            raise Fail("the world shows through the card: %s zone only %.0f%% on the colour fade in frame %d of %d" % (worst[1], worst[0] * 100, i, len(frames)))
        if len(trans) < 3:
            raise Fail("saw only %d frames of the fade, cannot judge it" % len(trans))
        if not turning:
            raise Fail("never saw the cover turning over in %d frames" % len(frames))
        state["song_color"] = ORANGE

    def to_overhead():
        screen.key("F5")
        time.sleep(0.4)
        screen.key("F5")

    def overhead():
        to_overhead()

        def seen(a):
            box = blob(a, ORANGE, 40, 300)
            if not box:
                return False, "no orange cover on screen"
            w, h = box[2] - box[0], box[3] - box[1]
            cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
            if not (0.8 < w / h < 1.25 and w >= 20):
                return False, "cover blob %dx%d" % (w, h)
            if not (400 < cx < 700 and cy < 300):
                return False, "cover at (%d,%d), not above the player" % (cx, cy)
            return True, ""

        img, _ = screen.wait(seen, 15, what="song B's card above the player")
        save("overhead", img)
        state["front"] = img

    def solid():
        # Fly up and look up at the card so the sky is behind it, with a big slime parked behind it too. A second picture
        # with the card hidden (spectator mode) shows what really is behind the card, so the scenario can prove it has
        # something to cut the card with.
        screen.key("space")
        time.sleep(0.15)
        screen.key("space")
        time.sleep(0.5)
        why = "no tilt put clouds or the slime behind the card"
        for pitch, yaw in ((55, 0), (70, 0), (40, 90), (80, 180), (60, 270), (25, 45)):
            screen.chat("tp @s ~ ~12 ~ %d %d" % (yaw, pitch))
            time.sleep(1.5)
            screen.chat("kill @e[type=slime]")
            screen.chat("summon minecraft:slime ~ ~3 ~ {Size:3,NoAI:1b,NoGravity:1b,Silent:1b}")
            time.sleep(2)
            a = arr(screen.shot())
            box = blob(a, ORANGE, 40, 300)
            if not box:
                why = "card not visible after tilting the camera"
                continue
            screen.chat("gamemode spectator")
            time.sleep(1.5)
            ref = arr(screen.shot())
            screen.chat("gamemode creative")
            time.sleep(1.5)
            card = Card.from_cover(box)
            plate = card.zone(ref, 0, 0, 480, 132)
            other = (plate[..., 0] >= 150) | ((plate[..., 1] > plate[..., 0] + 25) & (plate[..., 1] > plate[..., 2]))
            if count(ref, ORANGE, 40) > 100 or other.mean() < 0.15:
                why = "only %.0f%% of what is behind the card is cloud or mob" % (other.mean() * 100)
                continue
            img = screen.shot()
            save("solid", img)
            reason = solid_check(arr(img), ORANGE)
            if reason:
                raise Fail(reason)
            state["behind"] = other.mean()
            return
        raise Fail(why)

    def stats():
        screen.chat("showallmusic")
        img, _ = screen.wait(lambda a: text_pixels(a, (400, 10, 880, 36), TITLE) > 30 and text_pixels(a, (260, 144, 1020, 184), TITLE) > 30, 15,
                             what="your row in /showallmusic")
        screen.click(320, 82)  # expand the first row
        img, _ = screen.wait(lambda a: text_pixels(a, (260, 190, 1020, 330), LABEL) > 80, 10, what="the expanded row's text")
        # The song list is fetched separately and shows "Loading…" until it arrives: wait for the first song's cover and title.
        def song_row(a):
            cover = count(a, MAGENTA, 40, (220, 190, 1050, 330))
            return cover >= 300, "no song row with song A's cover (%d cover pixels)" % cover
        img, _ = screen.wait(song_row, 10, what="the player's song list")
        save("stats", img)
        a = arr(img)
        if text_pixels(a, (260, 190, 1020, 330), (0x8A, 0x90, 0xA0)) < 30:
            raise Fail("expanded row has no top-artist line")
        screen.key("Escape")
        screen.wait(bare_view, 10, what="the stats screen to close")
        state["stats_t0"] = time.time()
        screen.key("Escape")  # pause menu: the integrated server saves
        screen.wait(pause_menu, 10, what="the pause menu")
        file = None
        end = time.time() + 20
        while time.time() < end:
            file = stats_file(run)
            if file and file.stat().st_mtime > state["stats_t0"]:
                break
            time.sleep(0.5)
        else:
            raise Fail("world was not saved after opening the pause menu")
        time.sleep(0.5)
        n = plays_of(file, SONG_A)
        screen.key("Escape")
        screen.wait(bare_view, 10, what="the pause menu to close")
        if n < 1:
            raise Fail("song A has %d plays in %s" % (n, file.name))

    def stop():
        # The service went quiet before the stats check, which takes a while, so the card may be gone already; what
        # matters is that it was up when the music stopped and is gone by now, for 3 s in a row on the bare game view.
        if not state["card_before_stop"]:
            raise Fail("card was not on screen when the music stopped")
        # shortcut: the mod needs two empty polls (Last.fm: the song's length) to clear the card, so this waits up to 90 s.
        end, since, why = time.time() + 90, None, ""
        while time.time() < end:
            img = screen.shot()
            a = arr(img)
            if bare_view(a) and count(a, ORANGE, 30) < 40:
                since = since or time.time()
                if time.time() - since >= 3:
                    save("stop", img)
                    return
            else:
                since, why = None, ("menu over the game" if not bare_view(a) else "card still up")
            time.sleep(0.25)
        raise Fail("the card did not go away after the music stopped (%s)" % why)

    def log_check():
        text = latest.read_text(errors="replace")
        problems = []
        if re.search(r"(?i)crash report|This crash report|Crash report saved", text) or list(run.glob("crash-reports/*")):
            problems.append("crash")
        bad = [l for l in text.splitlines() if "dev.listeningtags" in l and re.search(r"Exception|Error", l)]
        bad += [l for l in text.splitlines() if re.match(r"\s*at dev\.listeningtags", l)]
        if bad:
            problems.append("exception: " + bad[0].strip()[:120])
        if re.search(r"(?i)InvalidMixin|MixinApplyError|MixinTransformerError|Mixin apply for mod|Critical injection failure|Mixin .* failed", text):
            problems.append("mixin failure")
        m = re.search(r"Show My Music (\S+) \(listeningtags\)", text) or re.search(r"listeningtags (\d[\w.+-]*)", text)
        if not m:
            problems.append("mod version not in the log")
        elif m.group(1) != version:
            problems.append("log says version %s, gradle.properties %s" % (m.group(1), version))
        sources = [l for l in classload.read_text(errors="replace").splitlines() if "dev.listeningtags." in l and " source: " in l and "$$Lambda" not in l]
        if len(sources) < 10:
            problems.append("mod classes never loaded (%d)" % len(sources))
        elif any(jar.name not in l for l in sources):
            other = next(l for l in sources if jar.name not in l)
            problems.append("a mod class came from somewhere other than the jar: " + other.split(" source: ")[-1][:100])
        if sha256(jar) != entry["sha256"]:
            problems.append("jar changed while testing")
        if problems:
            raise Fail("; ".join(problems))

    check("popup", popup)
    check("settings", settings)
    check("drag", drag)
    check("tab", tab)
    wait = joined + 28 - time.time()  # a play counts after 90% of 24 s heard (stats.fm), with up to 3 s lost to the first poll and the repeat
    time.sleep(max(0, wait))
    check("crossfade", crossfade)
    check("overhead", overhead)
    check("solid", solid)
    state["card_before_stop"] = count(arr(screen.shot()), ORANGE, 30) > 200
    svc.stop()
    check("stats", stats)
    check("stop", stop)
    check("log", log_check)


# ---------------------------------------------------------------- main

def all_targets():
    return sorted(p.name for p in (ROOT / "versions").iterdir() if p.is_dir() and re.match(r"(fabric|neoforge)-\d", p.name))


def build_shared(targets):
    """Games of one group run at the same time, and their Gradle runs must not build the lead's jar at once."""
    leads = sorted({lead_of(t) for t in targets if lead_of(t) != t})
    if not leads:
        return
    env = dict(os.environ)
    env.setdefault("JAVA_HOME", "/usr/lib/jvm/java-25-openjdk-amd64")
    for offline in (["--offline"], []):
        if subprocess.run([str(ROOT / "gradlew"), "--console=plain", *offline, *[":%s:assemble" % l for l in leads]],
                          cwd=ROOT, env=env, stdout=sys.stderr).returncode == 0:
            return
    sys.exit("could not build the shared jars")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("targets", nargs="*")
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--jobs", type=int, default=2)
    ap.add_argument("--service", choices=SERVICES)
    ap.add_argument("--live", nargs=2, metavar=("SERVICE", "USERNAME"))
    args = ap.parse_args()
    if not args.targets and not args.all:
        ap.print_help()
        return 0
    known = all_targets()
    targets = sorted(known if args.all else args.targets)
    for t in targets:
        if t not in known:
            ap.error("unknown target " + t)
    self_check()
    log("image self-check passed")
    signal.signal(signal.SIGTERM, lambda *a: (_ for _ in ()).throw(KeyboardInterrupt()))
    results_file = REPORT / "results.json"
    REPORT.mkdir(parents=True, exist_ok=True)
    results = json.loads(results_file.read_text()) if results_file.exists() and not args.live else {}
    failed = False
    build_shared(targets)
    try:
        with cf.ThreadPoolExecutor(max(1, args.jobs)) as pool:
            futures = {}
            for i, t in enumerate(targets):
                service = args.service or SERVICES[i % len(SERVICES)]
                futures[pool.submit(run_target, t, service, args.live)] = t
            for f in cf.as_completed(futures):
                t, entry = futures[f], f.result()
                failed |= not entry["passed"]
                if not args.live:
                    results[t] = entry
                    results_file.write_text(json.dumps(results, indent=2, sort_keys=True))
                bad = {k: v for k, v in entry["checks"].items() if v != "ok"} if "checks" in entry else {}
                print("%-18s %s  %3ds  %-12s %s" % (t, "PASS" if entry["passed"] else "FAIL", entry["seconds"], entry["service"],
                                                    entry.get("live") or "; ".join("%s: %s" % kv for kv in bad.items())), flush=True)
    except KeyboardInterrupt:
        log("interrupted")
        failed = True
    finally:
        kill_ours()
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
