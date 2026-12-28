"""Loopback-only Stremio fixture. Run with --media pointing to an existing MP4."""
import argparse
import json
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlsplit


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_HEAD(self):
        self.respond(False)

    def do_GET(self):
        self.respond(True)

    def respond(self, body):
        path = unquote(urlsplit(self.path).path)
        if path == "/fixture.mp4":
            size = self.server.media.stat().st_size
            start, end = 0, size - 1
            requested = self.headers.get("Range")
            if requested:
                match = re.fullmatch(r"bytes=(\d+)-(\d*)", requested)
                if not match or int(match[1]) >= size:
                    self.send_error(416)
                    return
                start = int(match[1])
                end = min(int(match[2]) if match[2] else end, end)
                if end < start:
                    self.send_error(416)
                    return
            self.send_response(206 if requested else 200)
            self.send_header("Connection", "close")
            self.close_connection = True
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            if requested:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            if body:
                with self.server.media.open("rb") as media:
                    media.seek(start)
                    remaining = end - start + 1
                    while remaining:
                        chunk = media.read(min(65536, remaining))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        remaining -= len(chunk)
            return
        result = None
        if path == "/manifest.json":
            result = {"id": "com.auras.orbit.fixture.tv.cold", "name": "Orbit TV cold fixture",
                      "description": "Disposable local TV launcher qualification", "version": "1.0.0",
                      "types": ["movie", "series"], "resources": ["meta", "stream"], "catalogs": []}
        elif path == "/meta/movie/orbit-cold-movie.json":
            result = {"meta": {"id": "orbit-cold-movie", "type": "movie", "name": "Cold fixture movie"}}
        elif path == "/meta/series/orbit-cold-series.json":
            result = {"meta": {"id": "orbit-cold-series", "type": "series", "name": "Cold fixture series",
                               "videos": [{"id": "orbit-cold-episode", "title": "Fixture episode 1",
                                           "season": 1, "episode": 1}]}}
        elif path == "/meta/movie/orbit-featured-movie.json":
            result = {"meta": {"id": "orbit-featured-movie", "type": "movie", "name": "Featured fixture movie",
                               "background": "https://image.tmdb.org/t/p/w1280/fixture.jpg"}}
        elif path == "/meta/series/orbit-featured-series.json":
            result = {"meta": {"id": "orbit-featured-series", "type": "series", "name": "Featured fixture series",
                               "videos": [{"id": "orbit-featured-episode", "title": "Featured episode 1",
                                           "season": 1, "episode": 1}]}}
        elif path in ("/stream/movie/orbit-cold-movie.json", "/stream/series/orbit-cold-episode.json",
                      "/stream/movie/orbit-featured-movie.json", "/stream/series/orbit-featured-episode.json"):
            result = {"streams": [{"name": "Local fixture", "url": "http://127.0.0.1:18765/fixture.mp4"}]}
        if result is None:
            self.send_error(404)
            return
        payload = json.dumps(result).encode("utf-8")
        self.send_response(200)
        self.send_header("Connection", "close")
        self.close_connection = True
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        if body:
            self.wfile.write(payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--media", type=Path, required=True)
    args = parser.parse_args()
    if not args.media.is_file() or args.media.stat().st_size == 0:
        parser.error("--media must be a nonempty MP4 file")
    with ThreadingHTTPServer(("127.0.0.1", 18765), Handler) as server:
        server.media = args.media
        print("Serving TV fixture on 127.0.0.1:18765", flush=True)
        server.serve_forever()
