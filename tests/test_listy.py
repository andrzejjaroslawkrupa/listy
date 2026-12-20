import contextlib
import datetime
import io
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import listy as todo  # noqa: E402

D = datetime.date


class DueInfo(unittest.TestCase):
    def test_no_date(self):
        self.assertEqual(todo.due_info("Vacuum"), ("Vacuum", None))

    def test_formats(self):
        for raw in ("@2026-10-10", "@10.10.2026", "@10.10.26"):
            text, info = todo.due_info(f"Water filter {raw}", today=D(2026, 10, 1))
            self.assertEqual(text, "Water filter")
            self.assertEqual(info["due"], "2026-10-10")
            self.assertEqual(info["status"], "future")

    def test_offset_weeks_and_days(self):
        _, info = todo.due_info("x @10.10.2026+6w", today=D(2026, 11, 21))
        self.assertEqual(info["due"], "2026-11-21")
        self.assertEqual(info["startText"], "10.10.2026")
        self.assertEqual(info["span"], "6 tyg.")
        self.assertEqual((info["start"], info["spanN"], info["spanUnit"]), ("2026-10-10", 6, "w"))
        _, info = todo.due_info("x @10.10.2026 +6t", today=D(2026, 1, 1))
        self.assertEqual(info["due"], "2026-11-21")
        _, info = todo.due_info("x @10.10.2026+10d", today=D(2026, 1, 1))
        self.assertEqual(info["due"], "2026-10-20")
        self.assertEqual((info["spanN"], info["spanUnit"]), (10, "d"))

    def test_colour_rule(self):
        due = D(2026, 11, 21)
        cases = {-1: "future", 0: "green", 6: "green", 7: "yellow", 13: "yellow", 14: "red"}
        for days, status in cases.items():
            _, info = todo.due_info("x @2026-11-21", today=due + datetime.timedelta(days=days))
            self.assertEqual(info["status"], status, days)

    def test_invalid_date_is_text(self):
        self.assertEqual(todo.due_info("x @31.02.2026"), ("x @31.02.2026", None))


class Parse(unittest.TestCase):
    def test_kinds(self):
        items = todo.parse(["# Title", "## Sec", "- [ ] a", "- [x] b", "note"])
        self.assertEqual([i["kind"] for i in items], ["title", "heading", "task", "task", "text"])
        self.assertTrue(items[3]["done"])

    def test_sort_by_due_within_block(self):
        lines = ["- [ ] undated", "- [ ] late @2026-01-10", "- [ ] early @2026-01-01", "# H", "- [ ] z", "- [ ] a"]
        texts = [i["text"] for i in todo.parse(lines)]
        self.assertEqual(texts, ["early", "late", "undated", "H", "z", "a"])

    def test_ticked_items_shown_last(self):
        lines = ["- [x] ticked", "- [ ] a", "- [x] old @2026-01-01", "- [ ] new", "## H", "- [x] h1", "- [ ] h2"]
        texts = [i["text"] for i in todo.parse(lines)]
        self.assertEqual(texts, ["a", "new", "old", "ticked", "H", "h2", "h1"])
        dated = ["- [x] d1 @2026-01-01", "- [ ] late @2026-02-01", "- [ ] early @2026-01-05"]
        self.assertEqual([i["text"] for i in todo.parse(dated)], ["early", "late", "d1"])


class Sections(unittest.TestCase):
    BASE = ["---", "type: list", "---", "# P", "- [ ] a", "- [ ] b", "", "## Quick", "- [ ] q1", ""]
    QUICK = {"line": 7, "text": "Quick"}

    def run_edit(self, action, data):
        lines = list(self.BASE)
        return todo.edit(lines, action, data), lines

    def test_add_goes_to_the_top_part(self):
        err, lines = self.run_edit("add", {"text": "c"})
        self.assertIsNone(err)
        self.assertEqual(lines[4:8], ["- [ ] a", "- [ ] b", "- [ ] c", ""])

    def test_add_to_section(self):
        _, lines = self.run_edit("add", {"text": "q2", "section": self.QUICK})
        self.assertEqual(lines[7:], ["## Quick", "- [ ] q1", "- [ ] q2", ""])

    def test_section_found_by_text_or_refused(self):
        _, lines = self.run_edit("add", {"text": "q2", "section": {"line": 3, "text": "Quick"}})
        self.assertEqual(lines[9], "- [ ] q2")
        self.assertEqual(self.run_edit("add", {"text": "x", "section": {"line": 7, "text": "Gone"}})[0], "changed")

    def test_move(self):
        _, lines = self.run_edit("move", {"line": 4, "text": "a", "section": self.QUICK})
        self.assertEqual(lines[4:], ["- [ ] b", "", "## Quick", "- [ ] q1", "- [ ] a", ""])
        _, lines = self.run_edit("move", {"line": 8, "text": "q1", "section": None})
        self.assertEqual(lines[4:], ["- [ ] a", "- [ ] b", "- [ ] q1", "", "## Quick", ""])
        self.assertEqual(self.run_edit("move", {"line": 4, "text": "a"})[0], "nothing")

    def test_new_rename_delete_section(self):
        err, lines = self.run_edit("section", {"text": "New"})
        self.assertEqual(lines[-2:], ["", "## New"])
        self.assertEqual(self.run_edit("section", {"text": "quick"})[0], "exists")
        _, lines = self.run_edit("section-rename", {**self.QUICK, "new": "Checks"})
        self.assertEqual(lines[7], "## Checks")
        _, lines = self.run_edit("section-delete", self.QUICK)
        self.assertEqual(lines[4:], ["- [ ] a", "- [ ] b", "- [ ] q1", ""])

    def test_empty_top_part(self):
        lines = ["# T", "## A"]
        todo.edit(lines, "add", {"text": "m"})
        self.assertEqual(lines, ["# T", "- [ ] m", "## A"])


class Header(unittest.TestCase):
    def test_read(self):
        self.assertEqual(todo.header(["---", "type: dated", "x-y: a b", "---", "# T"]), ({"type": "dated", "x-y": "a b"}, 4))
        for lines in ([], ["# T"], ["---", "type: list"], ["---", "some text", "---"]):
            self.assertEqual(todo.header(lines), ({}, 0))

    def test_set_keeps_the_rest(self):
        lines = todo.set_header(["---", "tags: a", "type: list", "---", "# T"], type="dated", order=2)
        self.assertEqual(lines, ["---", "tags: a", "type: dated", "order: 2", "---", "# T"])
        self.assertEqual(todo.set_header(["# T"], type="note"), ["---", "type: note", "---", "# T"])

    def test_not_shown_as_items(self):
        items = todo.parse(["---", "type: list", "---", "# T", "- [ ] a"])
        self.assertEqual([(i["kind"], i["line"]) for i in items], [("title", 3), ("task", 4)])


class Folder(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = os.path.join(self.tmp.name, "Listy")
        os.makedirs(self.dir)
        self.store = todo.Store({"dir": self.dir})

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, name, text):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
        return path

    def read(self, name):
        with open(os.path.join(self.dir, name), encoding="utf-8") as f:
            return f.read()

    def cli(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            todo.main(list(args), self.store)
        return out.getvalue()

    def test_type_without_header(self):
        self.write("a.md", "# A\n- [ ] x\n")
        self.write("b.md", "# B\ntext\n")
        self.assertEqual([(d.id, d.kind) for d in self.store.docs()], [("a", "list"), ("b", "note")])

    def test_emptied_list_stays_a_list(self):
        self.write("a.md", "# A\n- [x] x\n")
        self.store.api("a/clear", {})
        self.assertEqual(self.store.get("a").kind, "list")

    def test_order(self):
        self.write("z.md", "---\ntype: list\norder: 1\n---\n# Z\n")
        self.write("a.md", "- [ ] no order")
        self.write("n.md", "---\ntype: note\norder: 0\n---\n# N\n")
        _, body = self.store.api("new", {"type": "list", "title": "Next"})
        self.assertEqual([x["id"] for x in body["lists"]], ["z", "next", "a", "n"])

    def test_cli(self):
        self.cli("new", "dated", "Nalewki", "domowe")
        self.assertEqual(self.read("nalewki-domowe.md"), "---\ntype: dated\norder: 1\n---\n# Nalewki domowe\n")
        self.cli("add", "one")
        self.cli("-l", "nalewki DOMOWE", "add", "two", "words")
        self.cli("done", "1")
        self.assertIn("1. [x] one\n  2. [ ] two words", self.cli())
        self.cli("rm", "2")
        self.cli("clear")
        self.assertNotIn("[", self.cli())
        self.cli("-l", "nalewki-domowe", "rename", "Nalewki")
        self.assertIn("dated  Nalewki", self.cli("lists"))
        self.cli("-l", "Nalewki", "trash")
        self.assertEqual(self.cli("lists"), "")
        for bad in (["done", "1"], ["new", "thing", "x"], ["trash"], ["-l", "nope"]):
            with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
                todo.main(bad, self.store)

    def test_symlink_is_kept(self):
        real = self.write("a.md", "# A\n- [ ] x\n")
        link = os.path.join(self.tmp.name, "link.md")
        os.symlink(real, link)
        todo.save(["# B"], link)
        self.assertTrue(os.path.islink(link))
        self.assertEqual(self.read("a.md"), "# B\n")


class Migrate(unittest.TestCase):
    def test_migrate(self):
        with tempfile.TemporaryDirectory() as t:
            def p(*x):
                return os.path.join(t, *x)
            os.makedirs(p("notes", ".trash"))
            for name, text in {"todo.md": "# Todo\n- [ ] a\n", "brew.md": "# Brew\n- [ ] b @10.10.2026+6w\n",
                               "notes/n.md": "# N\n\n- [ ] text\n", "notes/todo.md": "x", "notes/.trash/old.md": "o"}.items():
                with open(p(name), "w") as f:
                    f.write(text)
            cfg = {"port": 1, "dir": p("Listy"), "lists": {"todo": p("todo.md"), "brew": p("brew.md"), "gone": p("no.md")},
                   "dated": ["brew"], "notes_dir": p("notes")}
            with open(p("web.json"), "w") as f:
                json.dump(cfg, f)
            before = [(d["id"], d["dated"], [i["raw"] for i in d["items"]]) for d in todo.Store(cfg).snapshot()]
            with contextlib.redirect_stdout(io.StringIO()) as out:
                todo.migrate(p("web.json"))
                todo.migrate(p("web.json"))
            self.assertIn("nothing to migrate", out.getvalue())
            new = todo.read_config(p("web.json"))
            self.assertEqual(new, {"port": 1, "dir": p("Listy")})
            docs = todo.Store(new).docs()
            self.assertEqual([(d.id, d.kind, d.order) for d in docs],
                             [("todo", "list", 1), ("brew", "dated", 2), ("n", "note", 3), ("todo-2", "note", 4)])
            after = [(d["id"], d["dated"], [i["raw"] for i in d["items"]]) for d in todo.Store(new).snapshot()[:2]]
            self.assertEqual(after, before)
            self.assertEqual(docs[2].text, "- [ ] text")
            self.assertEqual(os.path.realpath(p("todo.md")), os.path.realpath(p("Listy", "todo.md")))
            self.assertEqual(os.listdir(p("Listy", ".trash")), ["old.md"])
            self.assertFalse(os.path.exists(p("notes")))


if __name__ == "__main__":
    unittest.main()
