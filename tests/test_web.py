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
            json.dump({"dir": os.path.join(cls.dir.name, "Listy"), "allowed_hosts": ["myserver"]}, f)
        web.load_config(cfg)
        cls.srv = web.Server(("127.0.0.1", 0), web.Handler)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.dir.cleanup()

    def setUp(self):
        shutil.rmtree(web.STORE.dir, ignore_errors=True)
        os.makedirs(web.STORE.dir)
        self.write("todo.md", "---\ntype: list\norder: 1\n---\n# Personal\n- [ ] one\n")
        self.write("reminders.md", "---\ntype: dated\norder: 2\n---\n# Reminders\n- [ ] Water filter @10.10.2026+6w\n")

    def write(self, name, text):
        with open(os.path.join(web.STORE.dir, name), "wb") as f:
            f.write(text if isinstance(text, bytes) else text.encode())

    def lines(self, did="todo"):
        return web.STORE.get(did).lines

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
        self.assertEqual(self.lines().count("- [ ] two"), 1)
        self.assertEqual(self.post("/api/todo/toggle", {"line": 5, "text": "one"})[0], 200)
        self.assertEqual(self.lines()[5], "- [x] one")
        self.assertEqual(self.post("/api/todo/delete", {"line": 5, "text": "one"})[0], 200)
        self.assertNotIn("- [x] one", self.lines())

    def test_stale_line_conflict(self):
        self.assertEqual(self.post("/api/todo/toggle", {"line": 5, "text": "other"})[0], 409)

    def test_edit(self):
        self.post("/api/todo/edit", {"line": 5, "text": "one", "new": "uno"})
        self.assertEqual(self.lines()[5], "- [ ] uno")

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
        self.assertEqual(nid, "lodz-trip")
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
        self.assertEqual(len(os.listdir(os.path.join(web.STORE.dir, ".trash"))), 1)

    def test_note_files_added_by_hand(self):
        for name, data in {"My file.txt": b"a\r\nb", "bad.md": b"\xff\xfe\x00", "x.jpg": b"", ".hidden.md": b"x"}.items():
            self.write(name, data)
        found = [x for x in json.loads(self.req("GET", "/api/lists")[1]) if x["type"] == "note"]
        self.assertEqual([(x["title"], x["text"]) for x in found], [("My file", "a\nb")])
        self.assertRegex(found[0]["id"], r"^my-file-[0-9a-f]{6}$")
        self.assertEqual(self.post(f"/api/{found[0]['id']}/save", {"title": "My file", "text": "c"})[0], 200)

    def test_note_bad_requests(self):
        nid = self.new("N", "text")
        self.assertEqual(self.post(f"/api/{nid}/add", {"text": "x"})[0], 400)
        self.assertEqual(self.post("/api/new-note", {"title": "  "})[0], 400)
        self.assertEqual(self.post("/api/new", {"type": "x", "title": "y"})[0], 400)
        self.assertEqual(self.post("/api/../save", {"text": "x"})[0], 404)
        self.assertEqual(self.req("POST", "/api/new-note", {"title": "x"})[0], 403)
        self.assertEqual(self.post("/api/new-note", {"title": "big", "text": "x" * 20000})[0], 200)
        self.assertEqual(self.note(nid)["text"], "text")

    def test_secret_note(self):
        blob = "listy-secret-1.600000." + "a" * 22 + "." + "b" * 16 + "." + "c" * 40
        post = {"X-Todo": "1"}
        for bad in ("readable text", "", blob + "\nreadable"):
            self.assertEqual(self.req("POST", "/api/new", {"type": "secret", "title": "Diary", "text": bad}, post)[0], 400)
        status, body = self.req("POST", "/api/new", {"type": "secret", "title": "Diary", "text": blob}, post)[:2]
        body = body if isinstance(body, dict) else json.loads(body)
        self.assertEqual((status, body["id"]), (200, "diary"))
        self.assertNotIn("diary", [x["id"] for x in body["lists"]])  # widgets etc. never see it
        self.assertNotIn("diary", [x["id"] for x in web.STORE.snapshot()])
        s = web.STORE.api("secrets")[1]
        self.assertEqual([(x["id"], x["title"], x["text"]) for x in s], [("diary", "Diary", blob)])
        self.assertEqual(self.req("GET", "/api/secrets")[0], 200)
        self.assertEqual(self.req("POST", "/api/diary/save", {"title": "Diary", "text": "readable"}, post)[0], 400)
        self.assertEqual(self.req("POST", "/api/diary/add", {"text": "x"}, post)[0], 400)
        saved = self.req("POST", "/api/diary/save", {"title": "D", "text": blob + "d", "rev": s[0]["rev"]}, post)
        self.assertEqual(saved[0], 200)
        self.assertEqual(self.req("POST", "/api/diary/save", {"title": "D", "text": blob, "rev": s[0]["rev"]}, post)[0], 409)
        self.assertEqual(web.STORE.get("diary").text, blob + "d")
        self.assertEqual(self.req("POST", "/api/diary/remove", {}, post)[0], 200)
        self.assertEqual(web.STORE.api("secrets")[1], [])

    def test_new_rename_remove_list(self):
        code, data = self.post("/api/new", {"type": "dated", "title": " Zakupy\n na święta "})
        body = json.loads(data)
        self.assertEqual((code, body["id"]), (200, "zakupy-na-swieta"))
        x = self.note("zakupy-na-swieta")
        self.assertEqual((x["title"], x["type"], x["dated"], x["items"]), ("Zakupy na święta", "list", True, []))
        self.assertEqual([y["id"] for y in body["lists"]], ["todo", "reminders", "zakupy-na-swieta"])
        self.assertEqual(self.post("/api/zakupy-na-swieta/rename", {"title": "Zakupy", "dated": False})[0], 200)
        x = self.note("zakupy-na-swieta")  # the id (= file name) stays, so widgets keep showing it
        self.assertEqual((x["title"], x["dated"]), ("Zakupy", False))
        self.assertEqual(self.post("/api/zakupy-na-swieta/remove", {})[0], 200)
        self.assertIsNone(self.note("zakupy-na-swieta"))
        self.assertEqual(self.post("/api/zakupy-na-swieta/add", {"text": "x"})[0], 404)


if __name__ == "__main__":
    unittest.main()
