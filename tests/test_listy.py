import datetime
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


class Cli(unittest.TestCase):
    def setUp(self):
        fd, self.path = tempfile.mkstemp(suffix=".md")
        os.close(fd)
        todo.save(["# T", "- [ ] one", "- [x] two"], self.path)
        todo.PATH = self.path

    def tearDown(self):
        os.unlink(self.path)

    def test_add_toggle_rm_clear(self):
        todo.main(["add", "three"])
        self.assertEqual(todo.load(self.path)[-1], "- [ ] three")
        todo.main(["done", "1"])
        self.assertEqual(todo.load(self.path)[1], "- [x] one")
        todo.main(["rm", "3"])
        self.assertNotIn("- [ ] three", todo.load(self.path))
        todo.main(["clear"])
        self.assertEqual(todo.load(self.path), ["# T"])

    def test_line_guard(self):
        with self.assertRaises(SystemExit):
            todo.main(["toggle-line", "0"])  # heading, not a task


if __name__ == "__main__":
    unittest.main()
