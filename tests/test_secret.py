"""The web page's own encryption (web/secret.js), against a note made with Python's cryptography library."""
import os
import shutil
import subprocess
import unittest

JS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "web", "secret.js")
NOTE = "listy-secret-1.1000.1YNmZV6oU6nEamo53euHTw.cV_IPmAVXFyTI-yS.fJArH0roGXA1X6sXyp1zZaawyEQg2SScUqjB9i0eWgRxci1G2RZvldW2cg"


@unittest.skipUnless(shutil.which("node"), "needs node")
class Secret(unittest.TestCase):
    def test_known_note_and_round_trip(self):
        js = """
            const L = require(process.argv[1]), blob = process.argv[2], assert = require("assert");
            const prefix = L.prefixOf(blob), key = L.deriveKey("zażółć 1", prefix);
            assert.strictEqual(L.decrypt(key, blob), "Gęślą jaźń\\nline 2 😀");
            assert.strictEqual(L.decrypt(L.deriveKey("zazolc 1", prefix), blob), null);
            assert.strictEqual(L.decrypt(key, blob.replace(".1000.", ".1001.")), null);
            const mine = L.encrypt(key, prefix, "x".repeat(1000));
            assert.match(mine, /^listy-secret-1\\.\\d+\\.[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{16}\\.[A-Za-z0-9_-]{22,}$/);
            assert.strictEqual(L.decrypt(key, mine), "x".repeat(1000));
            assert.notStrictEqual(mine, L.encrypt(key, prefix, "x".repeat(1000)));
        """
        r = subprocess.run(["node", "-e", js, JS, NOTE], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)


if __name__ == "__main__":
    unittest.main()
