import http.client
import importlib.util
import json
import os
import shutil
import tempfile
import threading
import unittest

HERE = os.path.dirname(__file__)
spec = importlib.util.spec_from_file_location("listy_web", os.path.join(HERE, "..", "listy-web.py"))
web = importlib.util.module_from_spec(spec)
spec.loader.exec_module(web)


class Web(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        cfg = os.path.join(cls.dir.name, "web.json")
        with open(cfg, "w") as f:
            json.dump({"lists": {k: os.path.join(cls.dir.name, f"{k}.md") for k in ("todo", "reminders")},
                       "dated": ["reminders"], "allowed_hosts": ["myserver"],
                       "notes_dir": os.path.join(cls.dir.name, "notes")}, f)
        web.load_config(cfg)
        cls.srv = web.Server(("127.0.0.1", 0), web.Handler)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.dir.cleanup()

    def setUp(self):
        web.todo.save(["# Personal", "- [ ] one"], web.LISTS["todo"])
        web.todo.save(["# Reminders", "- [ ] Water filter @10.10.2026+6w"], web.LISTS["reminders"])
        shutil.rmtree(web.NOTES_DIR, ignore_errors=True)

    def req(self, method, path, body=None, headers=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        h = {"Host": "localhost", **(headers or {})}
        c.request(method, path, json.dumps(body) if body is not None else None, h)
        r = c.getresponse()
        data = r.read()
        c.close()
        return r.status, data

    def post(self, path, body, **kw):
        return self.req("POST", path, body, {"X-Todo": "1", "Content-Type": "application/json", **kw})

    def test_page_and_lists(self):
        self.assertEqual(self.req("GET", "/")[0], 200)
        code, data = self.req("GET", "/api/lists")
        lists = json.loads(data)
        self.assertEqual([lst["title"] for lst in lists], ["Personal", "Reminders"])
        self.assertTrue(lists[1]["dated"])
        self.assertEqual(lists[1]["items"][0]["due"], "2026-11-21")

    def test_host_check(self):
        self.assertEqual(self.req("GET", "/api/lists", headers={"Host": "evil.example"})[0], 403)

    def test_allowed_host_from_config(self):
        for h in ("myserver:8770", "myserver.tail1234.ts.net", "localhost"):
            self.assertEqual(self.req("GET", "/api/lists", headers={"Host": h})[0], 200, h)
        self.assertEqual(self.req("GET", "/api/lists", headers={"Host": "other.tail1234.ts.net"})[0], 403)

    def test_post_needs_header(self):
        code, _ = self.req("POST", "/api/todo/add", {"text": "x"}, {"Content-Type": "application/json"})
        self.assertEqual(code, 403)

    def test_add_unique_toggle_delete(self):
        self.assertEqual(self.post("/api/todo/add", {"text": "two"})[0], 200)
        self.post("/api/todo/add", {"text": "TWO", "unique": True})
        self.assertEqual(web.todo.load(web.LISTS["todo"]).count("- [ ] two"), 1)
        self.assertEqual(self.post("/api/todo/toggle", {"line": 1, "text": "one"})[0], 200)
        self.assertEqual(web.todo.load(web.LISTS["todo"])[1], "- [x] one")
        self.assertEqual(self.post("/api/todo/delete", {"line": 1, "text": "one"})[0], 200)
        self.assertNotIn("- [x] one", web.todo.load(web.LISTS["todo"]))

    def test_stale_line_conflict(self):
        self.assertEqual(self.post("/api/todo/toggle", {"line": 1, "text": "other"})[0], 409)

    def test_edit(self):
        self.post("/api/todo/edit", {"line": 1, "text": "one", "new": "uno"})
        self.assertEqual(web.todo.load(web.LISTS["todo"])[1], "- [ ] uno")

    def test_unknown_list(self):
        self.assertEqual(self.post("/api/nope/add", {"text": "x"})[0], 404)

    def note(self, nid):
        return next((x for x in json.loads(self.req("GET", "/api/lists")[1]) if x["id"] == nid), None)

    def new(self, title, text=""):
        code, data = self.post("/api/new-note", {"title": title, "text": text})
        self.assertEqual(code, 200, data)
        return json.loads(data)["id"]

    def test_note_round_trip(self):
        text = "Zażółć gęślą jaźń\n\n  indented\n# not a title\n- [ ] not a task @10.10.2026"
        nid = self.new("Łódź trip", text)
        self.assertEqual(nid, "note-lodz-trip")
        n = self.note(nid)
        self.assertEqual((n["type"], n["title"], n["text"]), ("note", "Łódź trip", text))
        self.assertEqual({i["kind"] for i in n["items"]}, {"text"})  # what clients without notes support show
        self.assertEqual(self.post(f"/api/{nid}/save", {"title": "Trip", "text": "\nnew\n", "rev": n["rev"]})[0], 200)
        n2 = self.note(nid)
        self.assertEqual((n2["title"], n2["text"]), ("Trip", "\nnew"))
        # stale rev: refused, unless sent without a rev
        self.assertEqual(self.post(f"/api/{nid}/save", {"title": "Trip", "text": "old", "rev": n["rev"]})[0], 409)
        self.assertEqual(self.note(nid)["text"], "\nnew")
        self.assertEqual(self.post(f"/api/{nid}/save", {"title": "Trip", "text": "old"})[0], 200)
        self.assertEqual(self.note(nid)["text"], "old")

    def test_note_same_title_and_delete(self):
        a, b = self.new("Codes", "one"), self.new("Codes", "two")
        self.assertNotEqual(a, b)
        self.assertEqual(self.post(f"/api/{a}/delete", {"rev": self.note(a)["rev"]})[0], 200)
        self.assertIsNone(self.note(a))
        self.assertEqual(self.note(b)["text"], "two")
        self.assertEqual(len(os.listdir(os.path.join(web.NOTES_DIR, ".trash"))), 1)

    def test_note_files_added_by_hand(self):
        os.makedirs(web.NOTES_DIR)
        for name, data in {"My file.txt": b"a\r\nb", "bad.md": b"\xff\xfe\x00", "x.jpg": b"", ".hidden.md": b"x"}.items():
            with open(os.path.join(web.NOTES_DIR, name), "wb") as f:
                f.write(data)
        found = [x for x in json.loads(self.req("GET", "/api/lists")[1]) if x["type"] == "note"]
        self.assertEqual([(x["title"], x["text"]) for x in found], [("My file", "a\nb")])
        self.assertRegex(found[0]["id"], r"^note-[a-z0-9-]+$")
        self.assertEqual(self.post(f"/api/{found[0]['id']}/save", {"title": "My file", "text": "c"})[0], 200)

    def test_note_bad_requests(self):
        nid = self.new("N", "text")
        self.assertEqual(self.post(f"/api/{nid}/add", {"text": "x"})[0], 400)
        self.assertEqual(self.post("/api/new-note", {"title": "  "})[0], 400)
        self.assertEqual(self.post("/api/note-../save", {"text": "x"})[0], 404)
        self.assertEqual(self.req("POST", "/api/new-note", {"title": "x"})[0], 403)
        self.assertEqual(self.post("/api/new-note", {"title": "big", "text": "x" * 20000})[0], 200)
        self.assertEqual(self.note(nid)["text"], "text")


if __name__ == "__main__":
    unittest.main()
