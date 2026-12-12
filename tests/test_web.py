import http.client
import importlib.util
import json
import os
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
                       "dated": ["reminders"], "allowed_hosts": ["myserver"]}, f)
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


if __name__ == "__main__":
    unittest.main()
