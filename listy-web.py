#!/usr/bin/env python3
"""Listy web page and API, for other devices (e.g. over Tailscale).

Bind it to one private address (e.g. the server's Tailscale IP) so it is unreachable from elsewhere.
Reads and writes the same files as the Plasma widget and the `todo` CLI.

  listy-web.py [--host IP] [--port 8770] [--config ~/.config/listy/web.json]

Config file (all keys optional):
  {"host": "100.x.y.z", "port": 8770,
   "allowed_hosts": ["myserver"],              # names the page is opened by (Host header check)
   "lists": {"todo": "~/todo.md", "reminders": "~/reminders.md"},   # id -> file, in column order
   "dated": ["reminders"]}                     # lists whose add form has start date + weeks
"""
import argparse, json, os, socket, sys, threading
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
import listy as todo  # noqa: E402

CONFIG = os.path.expanduser("~/.config/listy/web.json")
LISTS = {"todo": os.path.expanduser("~/todo.md")}  # id -> file; order = column order on the page
DATED = set()  # lists whose add form has start date + weeks
ALLOWED_HOSTS = {"localhost", "127.0.0.1"}  # + the bind address, config names and their *.ts.net forms
LOCK = threading.Lock()
PAGE = os.path.join(os.path.dirname(os.path.realpath(__file__)), "web")


def snapshot():
    out = []
    for lid, path in LISTS.items():
        items = todo.parse(todo.load(path))
        title = items[0]["text"] if items and items[0]["kind"] == "title" else lid
        out.append({"id": lid, "title": title, "dated": lid in DATED,
                    "items": [i for i in items if i["kind"] != "title"]})
    return out


def act(lid, action, data):
    path = LISTS[lid]
    lines = todo.load(path)
    if action == "add":
        text = " ".join(str(data.get("text", "")).split())
        if not text:
            return "empty"
        if data.get("unique"):  # e.g. Home Assistant: don't add a second copy while one is still open
            for _, _, done, t in todo.tasks(lines):
                if not done and todo.due_info(t)[0].strip().lower() == text.lower():
                    return None
        while lines and not lines[-1].strip():
            lines.pop()
        lines.append(f"- [ ] {text}")
    elif action == "edit":  # rename: {line, text: current raw text, new: new raw text}
        i = int(data.get("line", -1))
        m = todo.TASK.match(lines[i]) if 0 <= i < len(lines) else None
        if not m or m.group(3) != data.get("text"):
            return "changed"
        new = " ".join(str(data.get("new", "")).split())
        if not new:
            return "empty"
        lines[i] = f"{m.group(1)}- [{m.group(2)}] {new}"
    elif action in ("toggle", "delete"):
        i = int(data.get("line", -1))
        # the file may have changed since the page loaded: only act if the line still is that item
        m = todo.TASK.match(lines[i]) if 0 <= i < len(lines) else None
        if not m or m.group(3) != data.get("text"):
            return "changed"
        if action == "delete":
            del lines[i]
        else:
            mark = " " if m.group(2) != " " else "x"
            lines[i] = f"{m.group(1)}- [{mark}] {m.group(3)}"
    elif action == "clear":
        done = {t[0] for t in todo.tasks(lines) if t[2]}
        lines = [l for n, l in enumerate(lines) if n not in done]
    else:
        return "bad action"
    todo.save(lines, path)
    return None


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
        if path == "/api/lists":
            with LOCK:
                return self.send(200, snapshot())
        files = {"/": ("index.html", "text/html; charset=utf-8"),
                 "/manifest.json": ("manifest.json", "application/manifest+json"),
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
        parts = self.path.strip("/").split("/")  # api/<list>/<action>
        if len(parts) != 3 or parts[0] != "api" or parts[1] not in LISTS:
            return self.send(404, {"error": "not found"})
        try:
            n = min(int(self.headers.get("Content-Length") or 0), 10000)
            data = json.loads(self.rfile.read(n) or b"{}")
            with LOCK:
                err = act(parts[1], parts[2], data)
                lists = snapshot()
        except Exception as e:  # noqa: BLE001
            return self.send(400, {"error": str(e)})
        self.send(409 if err == "changed" else 400 if err else 200, {"error": err, "lists": lists})


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def server_bind(self):
        # IP_FREEBIND: bind the Tailscale address even if tailscale0 isn't up yet at boot
        self.socket.setsockopt(socket.SOL_IP, getattr(socket, "IP_FREEBIND", 15), 1)
        super().server_bind()


def load_config(path):
    """Apply the config file (if any); returns it so main can take host/port from it."""
    global LISTS, DATED
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8") as f:
        cfg = json.load(f)
    if cfg.get("lists"):
        LISTS = {k: os.path.expanduser(v) for k, v in cfg["lists"].items()}
    DATED = set(cfg.get("dated", []))
    ALLOWED_HOSTS.update(h.lower() for h in cfg.get("allowed_hosts", []))
    return cfg


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--host")
    ap.add_argument("--port", type=int)
    ap.add_argument("--config", default=CONFIG)
    a = ap.parse_args()
    cfg = load_config(a.config)
    a.host = a.host or cfg.get("host", "127.0.0.1")
    a.port = a.port or cfg.get("port", 8770)
    ALLOWED_HOSTS.add(a.host)
    print(f"listy-web on http://{a.host}:{a.port}", flush=True)
    Server((a.host, a.port), Handler).serve_forever()
