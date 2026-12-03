#!/usr/bin/env python3
"""A stand-in player for the downloads check: plexamp-web's own files (its web/
folder), as the container serves them, at http://0.0.0.0:PORT/ (the emulator's
10.0.2.2), with its Plex proxy, /pms/, passed on to a Plex server (the mock's)
at UPSTREAM, as the container's nginx passes it on to yours. Its config.js says
it has the proxy, as the container's does. The service's /api/ isn't here (404).

Every request is written to LOG as it's answered, one JSON line each:
{"t": seconds since the epoch, "method", "path", "status", "bytes"}, so the check
can tell what the app asked of the server, and when.

    python3 standin.py WEB_DIR PORT UPSTREAM LOG [TOKEN=MOCKS]

TOKEN=MOCKS: a token as long as Plex's (the app takes none shorter than 8
characters, rightly), passed on to the mock as the one it knows (its "t").
"""
import functools
import http.client
import http.server
import json
import sys
import threading
import time
import urllib.parse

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

# (As the container's: its Plex proxy, and no WebSockets, which this doesn't pass on.)
CONFIG = b'window.PW_CONFIG = { serverProxy: "pms/", websockets: false };\n'

# What's passed on, each way.
ASKED = ("accept", "range", "if-range", "content-type", "x-plex-token", "x-plex-client-identifier",
         "x-plex-product", "x-plex-version", "x-plex-platform", "x-plex-device", "x-plex-device-name",
         "x-plex-session-identifier", "x-plex-provides")
ANSWERED = ("content-type", "content-length", "content-range", "accept-ranges", "cache-control",
            "x-plex-protocol", "last-modified", "etag")

lock = threading.Lock()


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, **TYPES}
    upstream = None
    log_file = None
    alias = None  # (token as asked, token as the mock knows it)

    def note(self, status, size):
        line = json.dumps({"t": round(time.time(), 3), "method": self.command, "path": self.path, "status": status, "bytes": size})
        with lock:
            with open(self.log_file, "a", encoding="utf-8") as f:
                f.write(line + "\n")

    def end_headers(self):
        if not self.path.startswith("/pms/"):
            self.send_header("Cache-Control", "no-cache")
        super().end_headers()

    def log_message(self, fmt, *args):
        pass

    def send_response(self, code, message=None):
        self._status = code
        super().send_response(code, message)

    def do_GET(self):
        self.answer()

    def do_HEAD(self):
        self.answer()

    def do_POST(self):
        self.answer()

    def do_PUT(self):
        self.answer()

    def do_DELETE(self):
        self.answer()

    def answer(self):
        self._status = 0
        path = urllib.parse.urlsplit(self.path).path
        try:
            if path.startswith("/pms/"):
                return self.proxy()
            if path == "/config.js":
                self.send_response(200)
                self.send_header("Content-Type", "text/javascript; charset=utf-8")
                self.send_header("Content-Length", str(len(CONFIG)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(CONFIG)
                return self.note(200, len(CONFIG))
            if path.startswith("/api/") or self.command not in ("GET", "HEAD"):
                self.send_error(404)
                return self.note(404, 0)
            if self.command == "HEAD":
                super().do_HEAD()
            else:
                super().do_GET()
            self.note(self._status, 0)
        except (BrokenPipeError, ConnectionResetError):
            self.note(self._status or 499, 0)

    def proxy(self):
        rest = self.path[len("/pms"):]
        host, port = self.upstream
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else None
        headers = {k: v for k, v in self.headers.items() if k.lower() in ASKED}
        if self.alias:
            ours, mocks = self.alias
            rest = rest.replace(f"X-Plex-Token={ours}", f"X-Plex-Token={mocks}")
            headers = {k: (mocks if k.lower() == "x-plex-token" and v == ours else v) for k, v in headers.items()}
        try:
            conn = http.client.HTTPConnection(host, port, timeout=30)
            conn.request(self.command, rest, body=body, headers=headers)
            res = conn.getresponse()
        except OSError:
            # (As nginx does where your Plex server isn't answering.)
            self.send_error(502)
            return self.note(502, 0)
        self.send_response(res.status, res.reason)
        for k, v in res.getheaders():
            if k.lower() in ANSWERED:
                self.send_header(k, v)
        self.end_headers()
        sent = 0
        if self.command != "HEAD":
            try:
                while True:
                    chunk = res.read1(64 * 1024)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    self.wfile.flush()
                    sent += len(chunk)
            except OSError:
                pass
        conn.close()
        self.note(res.status, sent)


def main():
    web, port, upstream, log = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
    u = urllib.parse.urlsplit(upstream)
    Handler.upstream = (u.hostname, u.port or 80)
    Handler.log_file = log
    if len(sys.argv) > 5:
        ours, _, mocks = sys.argv[5].partition("=")
        Handler.alias = (ours, mocks)
    handler = functools.partial(Handler, directory=web)
    server = http.server.ThreadingHTTPServer(("0.0.0.0", port), handler)
    server.daemon_threads = True
    server.serve_forever()


if __name__ == "__main__":
    main()
