#!/usr/bin/env python3
"""Listy command line: a todo list stored in ~/todo.md (markdown checkboxes).

  listy                 print the list
  listy add TEXT...     add an item
  listy done N|toggle N toggle item N (number from the list)
  listy rm N            delete item N
  listy clear           remove all done items
  listy json            machine output for the Plasma widget
  listy -l NAME ...     use ~/NAME.md instead (e.g. -l shopping)
"""
import datetime, json, os, re, sys

PATH = os.path.expanduser(os.environ.get("LISTY_FILE", "~/todo.md"))
TASK = re.compile(r"^(\s*)[-*] \[( |x|X)\] ?(.*)$")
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

def load(path=None):
    path = path or PATH
    if not os.path.exists(path):
        return ["# Todo", ""]
    with open(path, encoding="utf-8") as f:
        return f.read().splitlines()

def save(lines, path=None):
    path = path or PATH
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write("\n".join(lines).rstrip("\n") + "\n")
    os.replace(tmp, path)

def parse(lines):
    """Items for the widget / web page."""
    items = []
    for i, l in enumerate(lines):
        m = TASK.match(l)
        if m:
            text, info = due_info(m.group(3))
            item = {"line": i, "kind": "task", "done": m.group(2) != " ", "text": text, "raw": m.group(3)}
            if info:
                item.update(info)
            items.append(item)
        elif l.startswith("#"):
            kind = "title" if i == 0 and l.startswith("# ") else "heading"
            items.append({"line": i, "kind": kind, "text": l.lstrip("#").strip()})
        elif l.strip():
            items.append({"line": i, "kind": "text", "text": l.strip()})
    return sort_by_due(items)


def sort_by_due(items):
    """Within each block of consecutive tasks (between headings/notes), order by next-step date;
    undated tasks keep their file order after the dated ones. Lists without dates are unchanged."""
    out, block = [], []
    def flush():
        if any("due" in t for t in block):
            block.sort(key=lambda t: (0, t["due"]) if "due" in t else (1, ""))  # stable sort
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

def find(lines, num):
    for t in tasks(lines):
        if t[1] == num:
            return t
    sys.exit(f"no item {num}")

def main(a):
    global PATH
    if a[:1] in (["-l"], ["--list"]) and len(a) > 1:
        PATH = os.path.expanduser(f"~/{a[1]}.md"); a = a[2:]
    lines = load()
    cmd = a[0] if a else "list"
    if cmd == "list":
        n = 0
        for l in lines:
            m = TASK.match(l)
            if m:
                n += 1
                text, info = due_info(m.group(3))
                due = f"  → {info['dueText']} ({info['status']})" if info else ""
                print(f"{n:3}. [{'x' if m.group(2) != ' ' else ' '}] {text}{due}")
            elif l.strip():
                print(l)
    elif cmd == "json":
        print(json.dumps(parse(lines), ensure_ascii=False))
    elif cmd == "add":
        text = " ".join(a[1:]).strip()
        if not text: sys.exit("nothing to add")
        while lines and not lines[-1].strip(): lines.pop()
        lines.append(f"- [ ] {text}")
        save(lines)
    elif cmd in ("done", "toggle"):
        i, _, done, text = find(lines, int(a[1]))
        lines[i] = TASK.sub(lambda m: f"{m.group(1)}- [{' ' if done else 'x'}] {m.group(3)}", lines[i])
        save(lines)
    elif cmd == "rm":
        i = find(lines, int(a[1]))[0]
        del lines[i]
        save(lines)
    # line-based variants used by the widget (it knows file line numbers)
    elif cmd in ("toggle-line", "rm-line"):
        i = int(a[1])
        if i >= len(lines) or not TASK.match(lines[i]): sys.exit("line changed")
        if cmd == "rm-line":
            del lines[i]
        else:
            lines[i] = TASK.sub(lambda m: f"{m.group(1)}- [{' ' if m.group(2) != ' ' else 'x'}] {m.group(3)}", lines[i])
        save(lines)
    elif cmd == "clear":
        done = {t[0] for t in tasks(lines) if t[2]}
        save([l for i, l in enumerate(lines) if i not in done])
    else:
        print(__doc__); sys.exit(1)

if __name__ == "__main__":
    main(sys.argv[1:])
