#!/usr/bin/env python3
"""Listy web page and API, for other devices (e.g. over Tailscale).

Bind it to one private address (e.g. the server's Tailscale IP) so it is unreachable from elsewhere.
Reads and writes the same folder as the Plasma widget and the `listy` command.

  listy-web.py [--host IP] [--port 8770] [--config ~/.config/listy/web.json]

Config file (all keys optional):
  {"host": "100.x.y.z", "port": 8770,
   "allowed_hosts": ["myserver"],     # names the page is opened by (Host header check)
   "dir": "~/Listy"}                  # the folder with all lists and notes
"""
import argparse, json, os, socket, sys, threading
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
import listy  # noqa: E402

STORE = listy.Store()
MAX_BODY = 1_000_000  # bytes in one request
ALLOWED_HOSTS = {"localhost", "127.0.0.1"}  # + the bind address, config names and their *.ts.net forms
LOCK = threading.Lock()
PAGE = os.path.join(os.path.dirname(os.path.realpath(__file__)), "web")


class Handler(BaseHTTPRequestHandler):
    server_version = "listy-web"

    def log_message(self, fmt, *args):  # quiet: journal only gets errors
        pass

    def host_ok(self):
        host = (self.headers.get("Host") or "").rsplit(":", 1)[0].lower()
        return host in ALLOWED_HOSTS or (host.endswith(".ts.net") and host.split(".", 1)[0] in ALLOWED_HOSTS)

    def send(self, code, body, ctype="application/json; charset=utf-8"):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False)
        if isinstance(body, str):
            body = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if not self.host_ok():
            return self.send(403, {"error": "host"})
        path = self.path.split("?", 1)[0]
        if path in ("/api/lists", "/api/secrets"):
            with LOCK:
                return self.send(*STORE.api(path.removeprefix("/api/")))
        files = {"/": ("index.html", "text/html; charset=utf-8"),
                 "/manifest.json": ("manifest.json", "application/manifest+json"),
                 "/secret.js": ("secret.js", "text/javascript; charset=utf-8"),
                 "/icon.svg": ("icon.svg", "image/svg+xml")}
        if path in files:
            name, ctype = files[path]
            with open(os.path.join(PAGE, name), "rb") as f:
                return self.send(200, f.read(), ctype)
        self.send(404, {"error": "not found"})

    def do_POST(self):
        # custom header + JSON body: a page on another site can't send this without a CORS preflight,
        # which we never answer, so other websites open in the same browser can't edit the lists
        if not self.host_ok() or self.headers.get("X-Todo") != "1":
            return self.send(403, {"error": "forbidden"})
        path = self.path.strip("/")  # api/<id>/<action> or api/new
        if not path.startswith("api/"):
            return self.send(404, {"error": "not found"})
        n = int(self.headers.get("Content-Length") or 0)
        if n > MAX_BODY:
            self.close_connection = True
            return self.send(413, {"error": "too long"})
        try:
            data = json.loads(self.rfile.read(n) or b"{}")
            with LOCK:
                code, body = STORE.api(path.removeprefix("api/"), data)
        except Exception as e:  # noqa: BLE001
            return self.send(400, {"error": str(e)})
        self.send(code, body)


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def server_bind(self):
        # IP_FREEBIND: bind the Tailscale address even if tailscale0 isn't up yet at boot
        self.socket.setsockopt(socket.SOL_IP, getattr(socket, "IP_FREEBIND", 15), 1)
        super().server_bind()


def load_config(path):
    """Apply the config file (if any); returns it so main can take host/port from it."""
    global STORE
    cfg = listy.read_config(path)
    STORE = listy.Store(cfg)
    ALLOWED_HOSTS.update(h.lower() for h in cfg.get("allowed_hosts", []))
    return cfg


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--host")
    ap.add_argument("--port", type=int)
    ap.add_argument("--config", default=listy.CONFIG)
    a = ap.parse_args()
    cfg = load_config(a.config)
    a.host = a.host or cfg.get("host", "127.0.0.1")
    a.port = a.port or cfg.get("port", 8770)
    ALLOWED_HOSTS.add(a.host)
    print(f"listy-web on http://{a.host}:{a.port}", flush=True)
    Server((a.host, a.port), Handler).serve_forever()
