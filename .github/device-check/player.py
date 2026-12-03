#!/usr/bin/env python3
"""A stand-in player for the device check: plexamp-web's own files (its web/
folder), as the container serves them, at http://0.0.0.0:PORT/ (the emulator's
10.0.2.2). Anything else, the service's /api/ say, is a 404.

    python3 player.py WEB_DIR PORT
"""
import functools
import http.server
import sys

TYPES = {
    ".html": "text/html; charset=utf-8",
    ".js": "text/javascript; charset=utf-8",
    ".mjs": "text/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".json": "application/json",
    ".webmanifest": "application/manifest+json",
    ".svg": "image/svg+xml",
    ".png": "image/png",
    ".ico": "image/x-icon",
    ".woff2": "font/woff2",
    ".txt": "text/plain; charset=utf-8",
}


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, **TYPES}

    def end_headers(self):
        self.send_header("Cache-Control", "no-cache")
        super().end_headers()

    def log_message(self, fmt, *args):
        sys.stderr.write("player: " + (fmt % args) + "\n")


def main():
    web, port = sys.argv[1], int(sys.argv[2])
    handler = functools.partial(Handler, directory=web)
    http.server.ThreadingHTTPServer(("0.0.0.0", port), handler).serve_forever()


if __name__ == "__main__":
    main()
