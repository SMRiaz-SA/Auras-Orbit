"""Disposable loopback Stremio catalogue. Pair with adb reverse tcp:18766 tcp:18766."""
import argparse
import functools
import json
import struct
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

PORT = 18766
BASE = f"http://127.0.0.1:{PORT}"
CATALOGS = ("films", "series", "documentaries")
TYPES = ("movie", "series", "movie")


def preview(catalog, index):
    ci = CATALOGS.index(catalog)
    ident = f"matched-{catalog}-{index}"
    return {
        "id": ident, "type": TYPES[ci],
        "name": f"{catalog.title()} {index + 1:03d}",
        "poster": f"{BASE}/art/{ci * 80 + index}.png",
        "description": f"Deterministic catalogue story {index + 1} from {catalog}.",
        "releaseInfo": str(2000 + index % 25),
        "genres": ["Adventure", "Drama"],
    }


@functools.lru_cache(maxsize=240)
def artwork(index):
    # Distinct deterministic RGB PNGs, with realistic poster dimensions.
    width, height = 320, 480
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        for x in range(width):
            rows.extend(((x // 3 + index * 17) % 256,
                         (y // 3 + index * 29) % 256,
                         ((x + y) // 5 + index * 43) % 256))
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 3)) + chunk(b"IEND", b""))


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        path = urlsplit(self.path).path
        payload = None
        content_type = "application/json"
        if path == "/manifest.json":
            value = {"id": "com.auras.orbit.fixture.matched", "name": "Orbit matched catalogue",
                     "version": "1.0.0", "description": "Disposable qualification catalogue",
                     "types": ["movie", "series"], "resources": ["catalog", "meta"],
                     "catalogs": [{"type": TYPES[i], "id": name, "name": name.title()}
                                  for i, name in enumerate(CATALOGS)]}
            payload = json.dumps(value).encode()
        elif path.startswith("/art/") and path.endswith(".png"):
            try:
                index = int(path[5:-4])
                if not 0 <= index < 240:
                    raise ValueError()
                payload = artwork(index)
                content_type = "image/png"
            except ValueError:
                pass
        else:
            for i, catalog in enumerate(CATALOGS):
                if path == f"/catalog/{TYPES[i]}/{catalog}.json":
                    payload = json.dumps({"metas": [preview(catalog, n) for n in range(80)]}).encode()
                for n in range(80):
                    if path == f"/meta/{TYPES[i]}/matched-{catalog}-{n}.json":
                        payload = json.dumps({"meta": preview(catalog, n)}).encode()
        if payload is None:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Connection", "close")
        self.close_connection = True
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", PORT), Handler) as server:
        print(f"Serving {BASE}/manifest.json", flush=True)
        server.serve_forever()
