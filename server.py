#!/usr/bin/env python3
"""Local server for the Personal Knowledge Graph page.

- Serves index.html and lib/ from this folder.
- GET/PUT /api/graph  -> reads/writes graph.json (entities, triples, embeddings).
- /ollama/<path>      -> proxied to the local Ollama server (avoids CORS issues).

Run:  python3 server.py   then open http://localhost:8765
"""
import json
import os
import sys
import tempfile
import urllib.error
import urllib.request
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.dirname(os.path.abspath(__file__))
GRAPH_FILE = os.path.join(ROOT, "graph.json")
PHOTOS_DIR = os.path.join(ROOT, "photos")
OLLAMA = os.environ.get("OLLAMA_HOST_URL", "http://127.0.0.1:11434")
PORT = int(os.environ.get("PORT", "8765"))

EMPTY_GRAPH = {"version": 1, "entities": {}, "triples": [], "sources": [], "positions": {}}


class Handler(SimpleHTTPRequestHandler):
    # Windows takes file types from the registry, which can serve .js as text/plain; pin the ones the app uses.
    extensions_map = {**SimpleHTTPRequestHandler.extensions_map,
                      ".js": "text/javascript", ".html": "text/html", ".json": "application/json",
                      ".css": "text/css", ".jpg": "image/jpeg", ".png": "image/png", ".svg": "image/svg+xml"}

    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=ROOT, **kwargs)

    def end_headers(self):
        # Always serve the latest index.html instead of a stale cached copy.
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def log_message(self, fmt, *args):
        sys.stderr.write("[%s] %s\n" % (self.log_date_time_string(), fmt % args))

    # ---- helpers -------------------------------------------------------
    def _send_json(self, status, obj):
        body = json.dumps(obj).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_body(self):
        length = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(length) if length else b""

    def _proxy(self, method):
        target = OLLAMA + self.path[len("/ollama"):]
        data = self._read_body() if method == "POST" else None
        req = urllib.request.Request(target, data=data, method=method,
                                     headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=600) as resp:
                payload = resp.read()
                self.send_response(resp.status)
                self.send_header("Content-Type", resp.headers.get("Content-Type", "application/json"))
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
        except urllib.error.HTTPError as e:
            payload = e.read()
            self.send_response(e.code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        except Exception as e:  # Ollama not running, etc.
            self._send_json(502, {"error": f"Could not reach Ollama at {OLLAMA}: {e}"})

    # ---- routes --------------------------------------------------------
    def do_GET(self):
        if self.path == "/api/graph":
            if os.path.exists(GRAPH_FILE):
                with open(GRAPH_FILE, "r", encoding="utf-8") as f:
                    try:
                        return self._send_json(200, json.load(f))
                    except json.JSONDecodeError:
                        return self._send_json(500, {"error": "graph.json is corrupt"})
            return self._send_json(200, EMPTY_GRAPH)
        if self.path.startswith("/ollama/"):
            return self._proxy("GET")
        if self.path == "/graph.json":  # don't serve raw store as static
            self.send_error(404)
            return
        return super().do_GET()

    def do_POST(self):
        if self.path.startswith("/ollama/"):
            return self._proxy("POST")
        if self.path == "/api/photos":
            return self._save_photo()
        self.send_error(404)

    def _save_photo(self):
        """Body: {"id": "<a-z0-9>", "data": "<base64 JPEG>"} -> photos/<id>.jpg"""
        import base64, re
        try:
            body = json.loads(self._read_body() or b"{}")
            pid = str(body.get("id", ""))
            if not re.fullmatch(r"[a-z0-9]{6,40}", pid):
                return self._send_json(400, {"error": "bad photo id"})
            raw = base64.b64decode(body.get("data", ""), validate=True)
        except Exception:
            return self._send_json(400, {"error": "invalid upload"})
        if not raw.startswith(b"\xff\xd8") or len(raw) > 15 * 1024 * 1024:
            return self._send_json(400, {"error": "expected a JPEG under 15 MB"})
        os.makedirs(PHOTOS_DIR, exist_ok=True)
        with open(os.path.join(PHOTOS_DIR, pid + ".jpg"), "wb") as f:
            f.write(raw)
        return self._send_json(200, {"ok": True, "url": f"/photos/{pid}.jpg"})

    def do_PUT(self):
        if self.path != "/api/graph":
            return self.send_error(404)
        try:
            data = json.loads(self._read_body() or b"{}")
        except json.JSONDecodeError:
            return self._send_json(400, {"error": "invalid JSON"})
        # atomic write so a crash never leaves a half-written file
        fd, tmp = tempfile.mkstemp(dir=ROOT, prefix=".graph-", suffix=".json")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f)
        os.replace(tmp, GRAPH_FILE)
        return self._send_json(200, {"ok": True})


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print(f"Knowledge graph server: http://localhost:{PORT}  (Ollama: {OLLAMA}, store: {GRAPH_FILE})")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
