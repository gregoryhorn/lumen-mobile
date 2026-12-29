#!/usr/bin/env python3
"""Local synthetic Xtream portal. Run: python3 scripts/fixture-portal.py [--port 8765].

Requires ffmpeg with libx264. Emulator URL: http://10.0.2.2:8765.
Channel 101 is MPEG-TS (orange bars move horizontally over blue); 102 is HLS
(magenta bars move vertically over teal); 103 returns 503; 104 has no guide.
All other channels use the 101 clip. /fixture-state exposes only fixed counters.
"""

import argparse
import base64
from collections import Counter
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import signal
import subprocess
from tempfile import TemporaryDirectory
from threading import Lock
import time
from urllib.parse import parse_qs, unquote, urlsplit


GROUPS = (("1", "Fixture One"), ("2", "Fixture Two"), ("3", "FR| Fixture Hidden"))
CHANNEL_IDS = range(101, 121)
SEGMENT_NAME = re.compile(r"fixture-102-\d{3}\.ts")
BYTE_RANGE = re.compile(r"bytes=(\d*)-(\d*)")
HLS_MIME = "application/vnd.apple.mpegurl"
TS_MIME = "video/mp2t"


def make_media(root):
    # Crop a moving 640x360 window from original repeating solid-color bars.
    # The period aliases exactly at the edge; no fonts, files or audio as inputs.
    for channel, source, bars, window, output in (
        (101, "0x1359c0:s=800x360", "x={p}:y=0:w=48:h=ih:color=0xf48d24",
         "x=mod(t*180\\,160):y=0", ["-f", "mpegts", "101.ts"]),
        (102, "0x00887c:s=640x480", "x=0:y={p}:w=iw:h=40:color=0xf449ac",
         "x=0:y=mod(t*120\\,120)", ["-f", "hls", "-hls_time", "2", "-hls_playlist_type", "vod",
                                    "-hls_flags", "independent_segments", "-hls_segment_filename",
                                    "fixture-102-%03d.ts", "102.m3u8"]),
    ):
        horizontal = channel == 101
        period, span = (160, 800) if horizontal else (120, 480)
        filters = [f"color=c={source}:r=24:d=48"]
        filters += [f"drawbox={bars.format(p=p)}:t=fill" for p in range(0, span, period)]
        filters.append(f"crop=w=640:h=360:{window}")
        subprocess.run([
            "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-filter_threads", "1",
            "-f", "lavfi", "-i", ",".join(filters), "-an", "-c:v", "libx264", "-threads", "2",
            "-preset", "veryfast", "-profile:v", "baseline", "-pix_fmt", "yuv420p",
            "-g", "48", "-keyint_min", "48", "-sc_threshold", "0", *output,
        ], cwd=root, check=True)
    return {path.name: path.read_bytes() for path in root.iterdir()}


def group_for(channel):
    return GROUPS[(channel - 101) // 10][0]


def channel_listing(channel):
    extension = "m3u8" if channel == 102 else "ts"
    return {
        "num": channel - 100,
        "stream_id": channel,
        "name": ("Channel 111 – A deliberately long regional station name to check readable TV rows end to end"
                 if channel == 111 else f"Channel {channel}"),
        "stream_type": "live",
        "stream_icon": "",
        "category_id": group_for(channel),
        "epg_channel_id": f"fixture-{channel}",
        "container_extension": extension,
        "tv_archive": 0,
        "tv_archive_duration": 0,
    }


def to_base64(text):
    return base64.b64encode(text.encode()).decode("ascii")


def epg(channel, now):
    if channel not in CHANNEL_IDS or channel == 104:
        return []
    anchor = now // 1800 * 1800
    start = anchor - 900 - (channel % 4) * 360
    change = anchor + 2400 + (channel % 5) * 180
    end = change + 1500 + (channel % 3) * 300
    return [
        {
            "id": f"{channel}{begin}",
            "channel_id": f"fixture-{channel}",
            "title": to_base64(f"Fixture {label} {channel}"),
            "description": to_base64(f"Synthetic {label.lower()} programme for Channel {channel}."),
            "start_timestamp": str(begin),
            "stop_timestamp": str(stop),
            "start": datetime.fromtimestamp(begin, timezone.utc).strftime("%Y-%m-%d %H:%M:%S"),
            "end": datetime.fromtimestamp(stop, timezone.utc).strftime("%Y-%m-%d %H:%M:%S"),
            "now_playing": int(begin <= now < stop),
        }
        for label, begin, stop in (("Now", start, change), ("Next", change, end))
    ]


class Portal(ThreadingHTTPServer):
    def __init__(self, port, media):
        super().__init__(("127.0.0.1", port), Handler)
        self.media = media
        self.counts = Counter()
        self.lock = Lock()

    def count(self, key):
        with self.lock:
            self.counts[key] += 1

    def state(self):
        with self.lock:
            return dict(self.counts)

    def handle_error(self, request, client_address):
        # Never reflect caller-controlled request paths or query parameters.
        pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format, *args):
        pass

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        try:
            url = urlsplit(self.path)
            if url.path == "/fixture-state":
                self.json_response(200, self.server.state())
            elif url.path == "/player_api.php":
                self.api(parse_qs(url.query))
            elif url.path.startswith("/live/"):
                self.live(url.path.split("/"))
            elif url.path.startswith(("/movie/", "/series/")):
                self.demand_media(url.path.split("/"))
            else:
                self.json_response(404, {"error": "Not found"})
        except (BrokenPipeError, ConnectionResetError):
            pass  # A player may close the connection as soon as the viewer leaves.

    def api(self, query):
        def param(name):
            return query.get(name, [""])[0]

        action = param("action")
        allowed = param("username") == "viewer" and param("password") == "demo"
        if not allowed:
            self.server.count("auth.denied")
            self.json_response(200 if not action else 401, {"user_info": {"auth": 0, "status": "Disabled"}})
            return

        now = int(time.time())
        if not action:
            self.server.count("auth.accepted")
            payload = {
                "user_info": {"auth": 1, "status": "Active", "exp_date": str(now + 30 * 86400),
                              "allowed_output_formats": ["ts", "m3u8"], "max_connections": "1"},
                "server_info": {"timezone": "UTC", "timestamp_now": now},
            }
        elif action == "get_live_categories":
            self.server.count("api.categories")
            payload = [{"category_id": key, "category_name": label, "parent_id": 0} for key, label in GROUPS]
        elif action == "get_live_streams":
            group = param("category_id")
            if group not in {key for key, _ in GROUPS}:
                self.server.count("api.streams.unscoped")
                self.json_response(400, {"error": "A known category is required"})
                return
            self.server.count("api.streams")
            self.server.count(f"api.streams.{group}")
            payload = [channel_listing(c) for c in CHANNEL_IDS if group_for(c) == group]
        elif action in ("get_vod_categories", "get_series_categories"):
            kind = "movies" if action == "get_vod_categories" else "series"
            self.server.count(f"api.{kind}.categories")
            payload = [{"category_id": "10" if kind == "movies" else "20",
                        "category_name": "Fixture Movies" if kind == "movies" else "Fixture Series"}]
        elif action in ("get_vod_streams", "get_series"):
            movie = action == "get_vod_streams"
            kind = "movies" if movie else "series"
            group = "10" if movie else "20"
            if param("category_id") != group:
                self.server.count(f"api.{kind}.unscoped")
                self.json_response(400, {"error": "A known category is required"})
                return
            self.server.count(f"api.{kind}.titles")
            payload = ([{"stream_id": 201, "name": "Fixture Movie", "category_id": group, "container_extension": "ts"}]
                       if movie else [{"series_id": 301, "name": "Fixture Show", "category_id": group}])
        elif action == "get_vod_info" and param("vod_id") == "201":
            self.server.count("api.movies.details")
            payload = {"info": {"genre": "Adventure", "releasedate": "2025-03-12",
                                "plot": "A silent color study in motion.", "rating": "8.2"},
                       "movie_data": {"stream_id": 201, "name": "Fixture Movie"}}
        elif action == "get_series_info" and param("series_id") == "301":
            self.server.count("api.series.episodes")
            payload = {"info": {"genre": "Documentary", "releaseDate": "2024-08-09",
                                "plot": "A series of silent movement studies.", "rating": "8.6"},
                       "episodes": {"1": [{"id": "401", "episode_num": 1, "season": 1,
                                            "title": "Fixture Episode", "container_extension": "ts"}]}}
        elif action == "get_short_epg":
            self.server.count("api.epg")
            stream_id = param("stream_id")
            channel = int(stream_id) if re.fullmatch(r"[0-9]{1,8}", stream_id) else 0
            limit = param("limit")
            limit = int(limit) if re.fullmatch(r"[0-9]{1,4}", limit) else 2
            payload = {"epg_listings": epg(channel, now)[:limit]}
        else:
            self.json_response(400, {"error": "Unsupported action"})
            return
        self.json_response(200, payload)

    def demand_media(self, path):
        if len(path) != 5 or (unquote(path[2]), unquote(path[3])) != ("viewer", "demo"):
            self.json_response(401, {"error": "Access denied"})
            return
        if (path[1], path[4]) not in {("movie", "201.ts"), ("series", "401.ts")}:
            self.json_response(404, {"error": "Not found"})
            return
        self.server.count("media.movie" if path[1] == "movie" else "media.episode")
        self.media_response("101.ts", TS_MIME)

    def live(self, path):
        if len(path) != 5 or (unquote(path[2]), unquote(path[3])) != ("viewer", "demo"):
            self.json_response(401, {"error": "Access denied"})
            return
        name = path[4]
        if SEGMENT_NAME.fullmatch(name) and name in self.server.media:
            self.server.count("media.102.segment")
            self.media_response(name, TS_MIME)
            return
        match = re.fullmatch(r"([0-9]{3})\.(ts|m3u8)", name)
        if not match or int(match[1]) not in CHANNEL_IDS:
            self.json_response(404, {"error": "Not found"})
            return
        channel, extension = int(match[1]), match[2]
        self.server.count(f"media.{channel}.{extension}")
        if channel == 103:
            self.json_response(503, {"error": "Stream unavailable"})
        elif channel == 102 and extension == "m3u8":
            self.media_response("102.m3u8", HLS_MIME)
        elif channel != 102 and extension == "ts":
            self.media_response("101.ts", TS_MIME)
        else:
            self.json_response(404, {"error": "Stream format unavailable"})

    def media_response(self, name, mime):
        content = self.server.media[name]
        header = self.headers.get("Range")
        if header is None:
            self.respond(200, content, mime, {"Accept-Ranges": "bytes"})
            return
        match = BYTE_RANGE.fullmatch(header)
        if not match or not any(match.groups()) or any(len(text) > 18 for text in match.groups()):
            self.respond(416, b"", mime, {"Content-Range": f"bytes */{len(content)}"})
            return
        first, last = match.groups()
        if first:
            start, stop = int(first), min(int(last) + 1, len(content)) if last else len(content)
        else:
            start, stop = max(0, len(content) - int(last)), len(content)
        if start >= stop:
            self.respond(416, b"", mime, {"Content-Range": f"bytes */{len(content)}"})
        else:
            self.respond(206, content[start:stop], mime, {
                "Accept-Ranges": "bytes", "Content-Range": f"bytes {start}-{stop - 1}/{len(content)}",
            })

    def json_response(self, status, value):
        self.respond(status, json.dumps(value).encode(), "application/json")

    def respond(self, status, body, mime, headers=None):
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)


def stop(_signal, _frame):
    raise KeyboardInterrupt


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=8765, help="loopback port (0 for ephemeral, default 8765)")
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, stop)
    try:
        with TemporaryDirectory(prefix="lumen-fixture-") as scratch:
            media = make_media(Path(scratch))
            with Portal(args.port, media) as server:
                print(f"Fixture ready: http://127.0.0.1:{server.server_port}", flush=True)
                server.serve_forever()
    except KeyboardInterrupt:
        pass
    except (OSError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"fixture startup failed: {error}\n")


if __name__ == "__main__":
    main()
