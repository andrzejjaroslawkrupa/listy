#!/usr/bin/env python3
"""Listy web page and API, for other devices (e.g. over Tailscale).

Bind it to one private address (e.g. the server's Tailscale IP) so it is unreachable from elsewhere.
Reads and writes the same files as the Plasma widget and the `todo` CLI.

  listy-web.py [--host IP] [--port 8770] [--config ~/.config/listy/web.json]

Config file (all keys optional):
  {"host": "100.x.y.z", "port": 8770,
   "allowed_hosts": ["myserver"],              # names the page is opened by (Host header check)
   "lists": {"todo": "~/todo.md", "reminders": "~/reminders.md"},   # id -> file, in column order
   "dated": ["reminders"],                     # lists whose add form has start date + weeks
   "notes_dir": "~/notes"}                     # plain text notes: every .md/.txt file in here is one
"""
import argparse, hashlib, json, os, re, socket, sys, threading, time, unicodedata
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
import listy as todo  # noqa: E402

CONFIG = os.path.expanduser("~/.config/listy/web.json")
LISTS = {"todo": os.path.expanduser("~/todo.md")}  # id -> file; order = column order on the page
DATED = set()  # lists whose add form has start date + weeks
NOTES_DIR = None  # folder with the plain text notes; None = notes are off
MAX_BODY = 1_000_000  # bytes in one request
ALLOWED_HOSTS = {"localhost", "127.0.0.1"}  # + the bind address, config names and their *.ts.net forms
LOCK = threading.Lock()
PAGE = os.path.join(os.path.dirname(os.path.realpath(__file__)), "web")


def snapshot():
    out = []
    for lid, path in LISTS.items():
        items = todo.parse(todo.load(path))
        title = items[0]["text"] if items and items[0]["kind"] == "title" else lid
        out.append({"id": lid, "title": title, "dated": lid in DATED,
                    "type": "list", "items": [i for i in items if i["kind"] != "title"]})
    return out + [note_json(nid, path) for nid, path in notes()]


# --- notes: one plain text file each; an optional first line "# Title" names it, else the file name does ---

def slug(title):
    t = unicodedata.normalize("NFKD", title.replace("ł", "l").replace("Ł", "L")).encode("ascii", "ignore").decode()
    return re.sub(r"[^a-z0-9]+", "-", t.lower()).strip("-")[:50].strip("-")


def note_id(name):
    """File name -> id that is safe in URLs (names that aren't already get a short hash to stay unique)."""
    stem, ext = os.path.splitext(name)
    s = slug(stem)
    return f"note-{s}" if ext == ".md" and s == stem else f"note-{s or 'x'}-{hashlib.sha1(name.encode()).hexdigest()[:6]}"


def read_note(path):
    """(title, text, rev). rev changes with every change of the file."""
    with open(path, "rb") as f:
        raw = f.read()
    title = os.path.splitext(os.path.basename(path))[0]
    body = raw.decode("utf-8").replace("\r\n", "\n")
    first, _, rest = body.partition("\n")
    if first.startswith("# ") and first[2:].strip():
        title, body = first[2:].strip(), rest.removeprefix("\n")
    return title, body.rstrip(), hashlib.sha1(raw).hexdigest()[:16]


def notes():
    """[(id, path)] sorted by title; files that can't be read as text are left out."""
    if not NOTES_DIR or not os.path.isdir(NOTES_DIR):
        return []
    out = []
    for name in os.listdir(NOTES_DIR):
        path = os.path.join(NOTES_DIR, name)
        if name.startswith(".") or not name.endswith((".md", ".txt")) or not os.path.isfile(path):
            continue
        try:
            out.append((read_note(path)[0].casefold(), note_id(name), path))
        except (OSError, UnicodeDecodeError):
            continue
    return [(nid, path) for _, nid, path in sorted(out)]


def note_json(nid, path):
    title, text, rev = read_note(path)
    # items: the same text line by line, for clients that don't know notes yet
    items = [{"line": n, "kind": "text", "text": line.strip()} for n, line in enumerate(text.split("\n")) if line.strip()]
    return {"id": nid, "title": title, "dated": False, "type": "note", "text": text, "rev": rev, "items": items}


def write_note(path, title, text):
    text = text.replace("\r\n", "\n").rstrip()
    todo.save([f"# {title}", "", *text.split("\n")] if text else [f"# {title}"], path)


def new_note(data):
    """Returns (error, id)."""
    title = " ".join(str(data.get("title", "")).split())
    if not NOTES_DIR:
        return "notes are off: set notes_dir in web.json", None
    if not title:
        return "empty", None
    os.makedirs(NOTES_DIR, exist_ok=True)
    base = slug(title) or "note"
    name, n = f"{base}.md", 2
    while os.path.exists(os.path.join(NOTES_DIR, name)):
        name, n = f"{base}-{n}.md", n + 1
    write_note(os.path.join(NOTES_DIR, name), title, str(data.get("text", "")))
    return None, note_id(name)


def act_note(path, action, data):
    """save {title, text, rev} / delete {rev}; without rev it applies whatever the file holds now."""
    title, _, rev = read_note(path)
    if action not in ("save", "delete"):
        return "bad action"
    if data.get("rev") and data["rev"] != rev:
        return "changed"
    if action == "save":
        write_note(path, " ".join(str(data.get("title", "")).split()) or title, str(data.get("text", "")))
    else:  # kept in .trash, never really deleted
        trash = os.path.join(NOTES_DIR, ".trash")
        os.makedirs(trash, exist_ok=True)
        stamp = f"{time.strftime('%Y%m%d-%H%M%S')}-{time.time_ns() % 10**6:06d}"
        os.replace(path, os.path.join(trash, f"{stamp}-{os.path.basename(path)}"))
    return None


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
        parts = self.path.strip("/").split("/")  # api/<list or note>/<action> or api/new-note
        n = int(self.headers.get("Content-Length") or 0)
        if n > MAX_BODY:
            self.close_connection = True
            return self.send(413, {"error": "too long"})
        try:
            data = json.loads(self.rfile.read(n) or b"{}")
            extra = {}
            with LOCK:
                if parts == ["api", "new-note"]:
                    err, extra["id"] = new_note(data)
                elif len(parts) != 3 or parts[0] != "api":
                    return self.send(404, {"error": "not found"})
                elif parts[1] in LISTS:
                    err = act(parts[1], parts[2], data)
                elif parts[1] in (found := dict(notes())):
                    err = act_note(found[parts[1]], parts[2], data)
                else:
                    return self.send(404, {"error": "not found"})
                lists = snapshot()
        except Exception as e:  # noqa: BLE001
            return self.send(400, {"error": str(e)})
        self.send(409 if err == "changed" else 400 if err else 200, {"error": err, "lists": lists, **extra})


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def server_bind(self):
        # IP_FREEBIND: bind the Tailscale address even if tailscale0 isn't up yet at boot
        self.socket.setsockopt(socket.SOL_IP, getattr(socket, "IP_FREEBIND", 15), 1)
        super().server_bind()


def load_config(path):
    """Apply the config file (if any); returns it so main can take host/port from it."""
    global LISTS, DATED, NOTES_DIR
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8") as f:
        cfg = json.load(f)
    if cfg.get("lists"):
        LISTS = {k: os.path.expanduser(v) for k, v in cfg["lists"].items()}
    DATED = set(cfg.get("dated", []))
    NOTES_DIR = os.path.expanduser(cfg["notes_dir"]) if cfg.get("notes_dir") else None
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
