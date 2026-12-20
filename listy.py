#!/usr/bin/env python3
"""Listy: todo lists and plain text notes, one Markdown file each, all in one folder (~/Listy).

  listy lists                       all lists and notes
  listy [-l NAME]                   print a list or note (NAME = id or title; default: the first list)
  listy [-l NAME] add TEXT...       add an item (to the part above the first ## heading)
  listy [-l NAME] add -s SEC TEXT   add an item under the heading SEC (start of its text is enough)
  listy [-l NAME] move N SEC        move item N under heading SEC ("-" = the part above the first heading)
  listy [-l NAME] section TITLE     add a section (## heading) at the end
  listy [-l NAME] done N            toggle item N (number from the list)
  listy [-l NAME] rm N              delete item N
  listy [-l NAME] clear             remove all done items
  listy new list|dated|note TITLE   new list, list with dates, or note
  listy -l NAME rename TITLE        rename a list or note
  listy -l NAME trash               move a whole list or note to the folder's .trash
  listy -l NAME path                print where the file is
  listy migrate                     move lists named in an older web.json into the folder
  listy api lists | api PATH JSON   same answers as the web API (used by the Plasma widget)

Every file starts with a small header that says what it is, then its title:

  ---
  type: list        (or: dated = list with dates, note, secret = encrypted note)
  order: 1          (position among the others; optional)
  ---
  # Shopping
  - [ ] milk

Without a header, a file with checkboxes is a list and any other file is a note. The folder is "dir" in
~/.config/listy/web.json ($LISTY_CONFIG), or $LISTY_DIR.
"""
import contextlib, datetime, fcntl, hashlib, json, os, re, sys, time, unicodedata

CONFIG = os.path.expanduser(os.environ.get("LISTY_CONFIG", "~/.config/listy/web.json"))
TYPES = ("list", "dated", "note", "secret")
# An encrypted note's text. Encrypted and decrypted only in the Android app and the browser (see "Encrypted notes" in the README);
# here it is checked to be in this form, so that readable text is never stored by mistake.
SECRET = re.compile(r"listy-secret-1\.\d+\.[A-Za-z0-9_-]{22}\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]{22,}")
TASK = re.compile(r"^(\s*)[-*] \[( |x|X)\] ?(.*)$")
META = re.compile(r"^([A-Za-z_][\w-]*):\s*(.*?)\s*$")
# optional date at the end of an item: @2026-11-21, @21.11.2026, @21.11.26, plus an offset +6w / +6t (tygodnie) / +10d
DATE = re.compile(r"\s+@(\d{4}-\d{1,2}-\d{1,2}|\d{1,2}\.\d{1,2}\.\d{2}(?:\d{2})?)(?:\s*\+\s*(\d+)\s*([wWtTdD]))?\s*$")


def due_info(text, today=None):
    """(text without the date, info dict or None). status: future / green (due week) / yellow (2nd week) / red."""
    m = DATE.search(text)
    if not m:
        return text, None
    raw = m.group(1)
    try:
        if "-" in raw:
            d = datetime.date.fromisoformat("-".join(f"{int(x):02d}" if i else x for i, x in enumerate(raw.split("-"))))
        else:
            dd, mm, yy = (int(x) for x in raw.split("."))
            d = datetime.date(yy + 2000 if yy < 100 else yy, mm, dd)
    except ValueError:
        return text, None
    base = d
    if m.group(2):
        n = int(m.group(2))
        d += datetime.timedelta(weeks=n) if m.group(3).lower() in "wt" else datetime.timedelta(days=n)
    days = ((today or datetime.date.today()) - d).days
    status = "future" if days < 0 else "green" if days < 7 else "yellow" if days < 14 else "red"
    info = {"due": d.isoformat(), "dueText": d.strftime("%d.%m.%Y"), "status": status, "daysPast": days}
    if m.group(2):
        # language-neutral fields for the clients to word themselves: start, spanN, spanUnit (w = weeks, d = days);
        # span / from / startText are the older Polish wording, kept for clients that still use them
        info["start"] = base.isoformat()
        info["spanN"] = int(m.group(2))
        info["spanUnit"] = "w" if m.group(3).lower() in "wt" else "d"
        span = f"{m.group(2)} {'tyg.' if m.group(3).lower() in 'wt' else 'dni'}"
        info["from"] = f"{base.strftime('%d.%m.%Y')} + {span}"
        info["startText"] = base.strftime("%d.%m.%Y")
        info["span"] = span
    return text[:m.start()].rstrip(), info


# --- files ---

def split(text):
    """Lines of a file (not splitlines(), which also breaks at rare characters that belong to the text)."""
    return text.replace("\r\n", "\n").rstrip("\n").split("\n") if text.strip("\r\n") else []


def load(path):
    with open(path, encoding="utf-8") as f:
        return split(f.read())


def save(lines, path):
    path = os.path.realpath(path)  # keep symlinks: write the file they point to
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write("\n".join(lines).rstrip("\n") + "\n")
    os.replace(tmp, path)


def header(lines):
    """(settings from the header, number of header lines)."""
    if not lines or lines[0].strip() != "---":
        return {}, 0
    meta = {}
    for n, line in enumerate(lines[1:], 1):
        if line.strip() == "---":
            return meta, n + 1
        m = META.match(line)
        if line.strip() and not m:
            break
        if m:
            meta[m.group(1).lower()] = m.group(2)
    return {}, 0  # never closed, or something else between the lines: just text that starts with ---


def set_header(lines, **values):
    """Lines with these header values set; the header's other lines stay as they are."""
    _, n = header(lines)
    head = lines[1:n - 1] if n else []
    for key, value in values.items():
        at = next((i for i, line in enumerate(head) if (m := META.match(line)) and m.group(1).lower() == key), None)
        if at is None:
            head = [*head, f"{key}: {value}"]
        else:
            head = [*head[:at], f"{key}: {value}", *head[at + 1:]]
    return ["---", *head, "---", *lines[n:]]


def one_line(text):
    return " ".join(str(text or "").split())


class Doc:
    """One file: a list or a note."""
    def __init__(self, did, path, kind=None):
        self.id, self.path = did, path
        with open(path, "rb") as f:
            raw = f.read()
        self.rev = hashlib.sha1(raw).hexdigest()[:16]  # changes with every change of the file
        self.lines = split(raw.decode("utf-8"))
        self.meta, self.start = header(self.lines)
        self.kind = self.meta.get("type") or kind or ("list" if any(map(TASK.match, self.lines)) else "note")
        if self.kind not in TYPES:
            self.kind = "note"
        self.order = int(self.meta["order"]) if self.meta.get("order", "").isdigit() else None
        first = self.lines[self.start] if self.start < len(self.lines) else ""
        self.titled = first.startswith("# ") and bool(first[2:].strip())
        self.title = first[2:].strip() if self.titled else os.path.splitext(os.path.basename(path))[0]

    @property
    def is_note(self):
        return self.kind in ("note", "secret")

    @property
    def is_secret(self):
        return self.kind == "secret"

    @property
    def text(self):
        """A note's text: everything below the title."""
        body = self.lines[self.start + self.titled:]
        if self.titled and body and not body[0].strip():
            body = body[1:]
        return "\n".join(body).rstrip()

    def json(self):
        if self.is_secret:
            return {"id": self.id, "title": self.title, "type": "secret", "rev": self.rev, "text": self.text}
        out = {"id": self.id, "title": self.title, "type": "note" if self.is_note else "list",
               "dated": self.kind == "dated", "rev": self.rev}
        if self.is_note:
            # items: the same text line by line, for clients older than notes
            out["items"] = [{"line": n, "kind": "text", "text": x.strip()}
                            for n, x in enumerate(self.text.split("\n")) if x.strip()]
            out["text"] = self.text
        else:
            out["items"] = [i for i in parse(self.lines) if i["kind"] != "title"]
        return out

    def retitle(self, title):
        self.lines[self.start:self.start + self.titled] = [f"# {title}"]
        self.title, self.titled = title, True


def slug(title):
    t = unicodedata.normalize("NFKD", title.replace("ł", "l").replace("Ł", "L")).encode("ascii", "ignore").decode()
    return re.sub(r"[^a-z0-9]+", "-", t.lower()).strip("-")[:50].strip("-")


def file_id(name):
    """File name -> id that is safe in URLs (names that aren't already get a short hash to stay unique)."""
    stem, ext = os.path.splitext(name)
    if ext == ".md" and re.fullmatch(r"[a-z0-9][a-z0-9_-]*", stem):
        return stem
    return f"{slug(stem) or 'x'}-{hashlib.sha1(name.encode()).hexdigest()[:6]}"


class Store:
    """All lists and notes: the files in the folder, plus single files from an older config's "lists"."""
    def __init__(self, cfg=None):
        cfg = cfg or {}
        self.dir = os.path.expanduser(os.environ.get("LISTY_DIR") or cfg.get("dir") or "~/Listy")
        self.extra = {k: os.path.expanduser(v) for k, v in (cfg.get("lists") or {}).items()}
        self.extra_dated = set(cfg.get("dated") or [])

    @contextlib.contextmanager
    def lock(self):
        """One change at a time, also between the web server, the widget and the command line."""
        os.makedirs(self.dir, exist_ok=True)
        with open(os.path.join(self.dir, ".lock"), "w") as f:
            fcntl.flock(f, fcntl.LOCK_EX)
            yield

    def docs(self):
        """Lists first, then notes; by "order", those without one by title. Unreadable files are left out."""
        found = [(k, p, "dated" if k in self.extra_dated else "list") for k, p in self.extra.items()]
        if os.path.isdir(self.dir):
            found += [(file_id(n), os.path.join(self.dir, n), None) for n in sorted(os.listdir(self.dir))
                      if n.endswith((".md", ".txt")) and not n.startswith(".")]
        out, seen = [], set()
        for did, path, kind in found:
            real = os.path.realpath(path)
            if did in seen or real in seen or not os.path.isfile(path):
                continue
            try:
                out.append(Doc(did, path, kind))
            except (OSError, UnicodeDecodeError):
                continue
            seen |= {did, real}
        pos = {k: n for n, k in enumerate(self.extra)}
        return sorted(out, key=lambda d: (d.is_note, d.order if d.order is not None else pos.get(d.id, 10**6),
                                          d.title.casefold(), d.id))

    def get(self, did):
        return next((d for d in self.docs() if d.id == did), None)

    def find(self, name):
        """By id, else by title."""
        docs = self.docs()
        return next((d for d in docs if d.id == name), None) or \
            next((d for d in docs if d.title.casefold() == name.casefold()), None)

    def snapshot(self):
        """Everything except encrypted notes: those are only given out by "secrets", so that widgets and other
        clients that show whatever is in here never get one."""
        return [d.json() for d in self.docs() if not d.is_secret]

    def new(self, data):
        """{type, title, text}; returns (error, id)."""
        kind, title = data.get("type") or "list", one_line(data.get("title"))
        if kind not in TYPES:
            return "bad type", None
        if not title:
            return "empty", None
        if kind == "secret" and not SECRET.fullmatch(str(data.get("text") or "")):
            return "not encrypted", None
        os.makedirs(self.dir, exist_ok=True)
        docs = self.docs()
        base, n = slug(title) or kind, 1
        did = base
        while did in {d.id for d in docs} or os.path.exists(os.path.join(self.dir, f"{did}.md")):
            n += 1
            did = f"{base}-{n}"
        order = max([d.order or 0 for d in docs] + [len(docs) if self.extra else 0]) + 1
        text = str(data.get("text") or "").rstrip() if kind in ("note", "secret") else ""
        save(["---", f"type: {kind}", f"order: {order}", "---", f"# {title}", "", *split(text)],
             os.path.join(self.dir, f"{did}.md"))
        return None, did

    def trash(self, doc):
        """Kept in .trash, never really deleted."""
        folder = os.path.join(self.dir, ".trash")
        os.makedirs(folder, exist_ok=True)
        name = f"{time.strftime('%Y%m%d-%H%M%S')}-{time.time_ns() % 10**6:06d}-{os.path.basename(doc.path)}"
        real = os.path.realpath(doc.path)
        shutil_move(real, os.path.join(folder, name))
        if os.path.islink(doc.path):
            os.unlink(doc.path)

    def act(self, doc, action, data):
        """Runs a web API action; returns None or an error ("changed" = the file isn't what the caller saw)."""
        if data.get("rev") and data["rev"] != doc.rev:
            return "changed"
        if action == "remove" or (doc.is_note and action == "delete"):
            return self.trash(doc)
        if action == "rename":  # {title, dated}: lists can also switch between with and without dates
            doc.retitle(one_line(data.get("title")) or doc.title)
            lines = doc.lines
            if not doc.is_note and "dated" in data:
                lines = set_header(lines, type="dated" if data["dated"] else "list")
            elif "type" not in doc.meta:
                lines = set_header(lines, type=doc.kind)
            return save(lines, doc.path)
        if doc.is_note:
            if action != "save":
                return "bad action"
            if doc.is_secret and not SECRET.fullmatch(str(data.get("text") or "")):
                return "not encrypted"
            doc.retitle(one_line(data.get("title")) or doc.title)
            lines = [*doc.lines[:doc.start + 1], "", *split(str(data.get("text") or "").rstrip())]
            return save(lines if "type" in doc.meta else set_header(lines, type="note"), doc.path)
        lines = doc.lines
        err = edit(lines, action, data)
        if err:
            return None if err == "nothing" else err
        if "type" not in doc.meta and not any(map(TASK.match, lines)):
            lines = set_header(lines, type=doc.kind)  # without checkboxes it would now look like a note
        return save(lines, doc.path)

    def api(self, path, data=None):
        """(HTTP status, answer) for "lists", "secrets", "new" or "<id>/<action>": the web API, also used by the widget."""
        if path == "lists" and data is None:
            return 200, self.snapshot()
        if path == "secrets" and data is None:
            return 200, [d.json() for d in self.docs() if d.is_secret]
        data, extra = data or {}, {}
        with self.lock():
            did, _, action = path.partition("/")
            if path in ("new", "new-note"):
                err, extra["id"] = self.new({**data, "type": "note"} if path == "new-note" else data)
            elif action and (doc := self.get(did)):
                err = self.act(doc, action, data)
            else:
                return 404, {"error": "not found", "lists": self.snapshot()}
            return 409 if err == "changed" else 400 if err else 200, {"error": err, "lists": self.snapshot(), **extra}


def shutil_move(src, dst):
    import shutil  # rarely needed
    shutil.move(src, dst)


def edit(lines, action, data):
    """Changes a list's lines in place. The file may have changed since the caller read it, so actions on
    an item only go ahead if that line still is the item."""
    if action == "add":
        text = one_line(data.get("text"))
        if not text:
            return "empty"
        if data.get("unique"):  # e.g. Home Assistant: don't add a second copy while one is still open
            for _, _, done, t in tasks(lines):
                if not done and due_info(t)[0].strip().lower() == text.lower():
                    return "nothing"
        sec = find_section(lines, data.get("section"))
        if sec is None:
            return "changed"
        insert(lines, sec, f"- [ ] {text}")
    elif action == "section":  # new section {text} at the end
        text = one_line(data.get("text")).lstrip("#").strip()
        if not text:
            return "empty"
        if any(s[1].lower() == text.lower() for s in sections(lines)[1:]):
            return "exists"
        while lines and not lines[-1].strip():
            lines.pop()
        lines.extend(["", f"## {text}"])
    elif action in ("section-rename", "section-delete"):  # {line, text: heading text[, new]}
        sec = find_section(lines, data)
        if not sec or sec[0] < 0:
            return "changed"
        i = sec[0]
        if action == "section-delete":  # only the heading goes: its items join the section above
            del lines[i]
            if 0 < i <= len(lines) and not lines[i - 1].strip():
                del lines[i - 1]
        else:
            new = one_line(data.get("new")).lstrip("#").strip()
            if not new:
                return "empty"
            lines[i] = lines[i][:len(lines[i]) - len(lines[i].lstrip("#"))] + " " + new
    elif action in ("edit", "toggle", "delete", "move"):
        i = int(data.get("line", -1))
        m = TASK.match(lines[i]) if 0 <= i < len(lines) else None
        if not m or m.group(3) != data.get("text"):
            return "changed"
        if action == "move":  # {line, text, section}: to the end of another section
            target = find_section(lines, data.get("section"))
            if target is None:
                return "changed"
            if target[2] <= i < target[3]:
                return "nothing"
            del lines[i]
            insert(lines, find_section(lines, data.get("section")), f"- [{m.group(2)}] {m.group(3)}")
        elif action == "delete":
            del lines[i]
        elif action == "toggle":
            lines[i] = f"{m.group(1)}- [{' ' if m.group(2) != ' ' else 'x'}] {m.group(3)}"
        else:  # rename: {line, text: current raw text, new: new raw text}
            new = one_line(data.get("new"))
            if not new:
                return "empty"
            lines[i] = f"{m.group(1)}- [{m.group(2)}] {new}"
    elif action == "clear":
        done = {t[0] for t in tasks(lines) if t[2]}
        lines[:] = [x for n, x in enumerate(lines) if n not in done]
    else:
        return "bad action"
    return None


def sections(lines):
    """[(heading line, heading text, first line, end)]: the part before the first heading comes first,
    with heading line -1 and no text."""
    start = header(lines)[1]
    body = start + 1 if start < len(lines) and lines[start].startswith("# ") else start
    heads = [i for i in range(body, len(lines)) if lines[i].startswith("#")]
    marks = [(-1, "", body)] + [(h, lines[h].lstrip("#").strip(), h + 1) for h in heads]
    return [(h, t, b, heads[k] if k < len(heads) else len(lines)) for k, (h, t, b) in enumerate(marks)]


def find_section(lines, ref):
    """The section a client means: None/-1 = the part before the first heading, else {line, text} of its
    heading (found by its text if lines moved). None if it isn't there any more."""
    secs = sections(lines)
    if not isinstance(ref, dict) or int(ref.get("line", -1)) < 0:
        return secs[0]
    text = str(ref.get("text") or "").strip()
    same = [s for s in secs[1:] if s[1] == text]
    return next((s for s in same if s[0] == int(ref["line"])), same[0] if same else None)


def insert(lines, sec, line):
    """Adds a line at the end of a section, before the blank lines that separate it from the next one."""
    i = sec[3]
    while i > sec[2] and not lines[i - 1].strip():
        i -= 1
    lines.insert(i, line)


def parse(lines):
    """A list's items for the clients; "line" is the line number in the file."""
    items = []
    start = header(lines)[1]
    for i, l in enumerate(lines):
        m = TASK.match(l)
        if i < start:
            continue
        if m:
            text, info = due_info(m.group(3))
            item = {"line": i, "kind": "task", "done": m.group(2) != " ", "text": text, "raw": m.group(3)}
            if info:
                item.update(info)
            items.append(item)
        elif l.startswith("#"):
            kind = "title" if i == start and l.startswith("# ") else "heading"
            items.append({"line": i, "kind": kind, "text": l.lstrip("#").strip()})
        elif l.strip():
            items.append({"line": i, "kind": "text", "text": l.strip()})
    return sort_by_due(items)


def sort_by_due(items):
    """Within each block of consecutive tasks (between headings/notes), open tasks come before ticked ones;
    each group is ordered by next-step date, undated tasks keeping their file order after the dated ones.
    Only the display order changes: the file and the CLI's numbering keep file order."""
    out, block = [], []
    def flush():
        dated = any("due" in t for t in block)
        block.sort(key=lambda t: (t["done"],) + (((0, t["due"]) if "due" in t else (1, "")) if dated else ()))
        out.extend(block); block.clear()
    for it in items:
        if it["kind"] == "task":
            block.append(it)
        else:
            flush(); out.append(it)
    flush()
    return out

def tasks(lines):
    """[(file line index, item number, done, text)]"""
    out, n = [], 0
    for i, l in enumerate(lines):
        m = TASK.match(l)
        if m:
            n += 1
            out.append((i, n, m.group(2) != " ", m.group(3)))
    return out


def read_config(path=None):
    path = path or CONFIG
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def migrate(path=None):
    """Older versions named every list in web.json and kept notes in their own folder: move those files into the
    one folder, with a header saying what they are, and leave links at the lists' old places."""
    path = path or CONFIG
    cfg = read_config(path)
    if not (cfg.get("lists") or cfg.get("notes_dir")):
        return print("nothing to migrate")
    store, plan = Store({"dir": cfg.get("dir")}), []
    for did, old in (cfg.get("lists") or {}).items():
        old = os.path.expanduser(old)
        if os.path.isfile(old):
            plan.append((old, f"{did}.md", "dated" if did in (cfg.get("dated") or []) else "list"))
    notes = os.path.expanduser(cfg.get("notes_dir") or "")
    if notes and os.path.isdir(notes) and os.path.realpath(notes) != os.path.realpath(store.dir):
        plan += [(os.path.join(notes, n), n, "note") for n in sorted(os.listdir(notes))
                 if n.endswith((".md", ".txt")) and not n.startswith(".")]
    with store.lock():
        used = {n for n in os.listdir(store.dir)}
        steps = []
        for old, name, kind in plan:
            stem, ext = os.path.splitext(name)
            n = 1
            while name in used:
                if kind != "note":
                    sys.exit(f"{store.dir}/{name} already exists; nothing was moved")
                n += 1
                name = f"{stem}-{n}{ext}"
            used.add(name)
            load(old)  # stop before moving anything if a file can't be read
            steps.append((old, os.path.join(store.dir, name), kind))
        for order, (old, new, kind) in enumerate(steps, 1):
            real = os.path.realpath(old)
            save(set_header(load(real), type=kind, order=order), new)
            os.unlink(real)
            if os.path.islink(old):
                os.unlink(old)
            if kind != "note":
                os.symlink(new, old)
            print(f"{old} -> {new}")
        if notes and os.path.isdir(os.path.join(notes, ".trash")):
            os.makedirs(os.path.join(store.dir, ".trash"), exist_ok=True)
            for n in os.listdir(os.path.join(notes, ".trash")):
                shutil_move(os.path.join(notes, ".trash", n), os.path.join(store.dir, ".trash", n))
            os.rmdir(os.path.join(notes, ".trash"))
        if notes and os.path.isdir(notes) and not os.listdir(notes):
            os.rmdir(notes)
    with open(path, encoding="utf-8") as f:
        before = f.read()
    with open(path + ".before-migrate", "w", encoding="utf-8") as f:
        f.write(before)
    cfg = {k: v for k, v in cfg.items() if k not in ("lists", "dated", "notes_dir")}
    cfg.setdefault("dir", "~/Listy")
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)
        f.write("\n")
    os.replace(path + ".tmp", path)


def show(doc):
    if doc.is_secret:
        return print(f"# {doc.title}\n\n(encrypted: open it in the Android app or on the web page)")
    if doc.is_note:
        return print(f"# {doc.title}\n\n{doc.text}".rstrip())
    n = 0
    for l in doc.lines[doc.start:]:
        m = TASK.match(l)
        if m:
            n += 1
            text, info = due_info(m.group(3))
            due = f"  → {info['dueText']} ({info['status']})" if info else ""
            print(f"{n:3}. [{'x' if m.group(2) != ' ' else ' '}] {text}{due}")
        elif l.strip():
            print(l)


def main(a, store=None):
    if a[:1] == ["migrate"]:
        return migrate()
    store = store or Store(read_config())
    if a[:1] == ["api"] and len(a) > 1:
        status, body = store.api(a[1], json.loads(a[2]) if len(a) > 2 else None)
        return print(json.dumps({"status": status, "body": body}, ensure_ascii=False))
    name = None
    if a[:1] in (["-l"], ["--list"]) and len(a) > 1:
        name, a = a[1], a[2:]
    cmd, rest = (a[0], a[1:]) if a else ("show", [])
    if cmd == "lists":
        for d in store.docs():
            print(f"{d.id:20} {d.kind:6} {d.title}")
        return None
    if cmd == "new" and len(rest) > 1 and rest[0] in TYPES[:3]:
        path, data = "new", {"type": rest[0], "title": " ".join(rest[1:])}
    else:
        doc = store.find(name) if name else next((d for d in store.docs() if not d.is_note), None)
        if not doc:
            sys.exit(f"no list or note called {name}" if name else "no lists yet: listy new list TITLE")
        if cmd in ("show", "list"):
            return show(doc)
        if cmd == "path":
            return print(os.path.realpath(doc.path))
        data = {}
        def section(name):
            if name == "-":
                return None
            found = [x for x in sections(doc.lines)[1:] if x[1].lower().startswith(name.lower())]
            exact = [x for x in found if x[1].lower() == name.lower()]
            if len(exact or found) != 1:
                sys.exit(f"no single section called {name}: " + ", ".join(x[1] for x in sections(doc.lines)[1:]))
            return {"line": (exact or found)[0][0], "text": (exact or found)[0][1]}
        if cmd == "add" and rest[:1] == ["-s"] and len(rest) > 2:
            data = {"text": " ".join(rest[2:]), "section": section(rest[1])}
        elif cmd in ("add", "rename", "section") and rest:
            data = {"title" if cmd == "rename" else "text": " ".join(rest)}
        elif cmd == "move" and len(rest) > 1 and rest[0].isdigit():
            item = next((t for t in tasks(doc.lines) if t[1] == int(rest[0])), None)
            if not item:
                sys.exit(f"no item {rest[0]}")
            data = {"line": item[0], "text": item[3], "section": section(" ".join(rest[1:]))}
        elif cmd in ("done", "toggle", "rm") and len(rest) == 1 and rest[0].isdigit():
            item = next((t for t in tasks(doc.lines) if t[1] == int(rest[0])), None)
            if not item:
                sys.exit(f"no item {rest[0]}")
            data = {"line": item[0], "text": item[3]}
        elif cmd not in ("clear", "trash") or rest or (cmd == "trash" and not name):
            print(__doc__); sys.exit(1)
        path = f"{doc.id}/" + {"done": "toggle", "rm": "delete", "trash": "remove"}.get(cmd, cmd)
    status, body = store.api(path, data)
    if status != 200:
        sys.exit(body["error"])
    return None


if __name__ == "__main__":
    main(sys.argv[1:])
