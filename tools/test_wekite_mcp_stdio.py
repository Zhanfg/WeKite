"""Local integration tests for the stdio adapter; no phone or account needed."""
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BRIDGE = Path(__file__).with_name("wekite_mcp_stdio.py")
TOKEN = "0" * 64  # synthetic test credential only

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if (self.path != "/mcp" or self.headers.get("Authorization") != "Bearer " + TOKEN
                or self.headers.get("Host") != "127.0.0.1:3001"):
            self.send_error(403)
            return
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if "id" not in request:
            self.send_response(202)
            self.end_headers()
            return
        method = request.get("method")
        if method == "redirect":
            self.send_response(302)
            self.send_header("Location", "http://127.0.0.1:1/")
            self.end_headers()
            return
        reply = {"jsonrpc": "2.0", "id": request["id"] if method != "wrong_id" else "wrong",
                 "result": {"method": method}}
        body = json.dumps(reply).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

class BridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(2)

    def run_bridge(self, requests, token=TOKEN):
        env = dict(os.environ, WEKITE_MCP_TOKEN=token)
        p = subprocess.run([sys.executable, str(BRIDGE), "--port", str(self.server.server_port)],
                           input="\n".join(requests) + "\n", text=True,
                           capture_output=True, timeout=10, env=env)
        self.assertNotIn(TOKEN, p.stderr)
        return p, [json.loads(line) for line in p.stdout.splitlines()]

    def rpc(self, method, id=1):
        return json.dumps({"jsonrpc": "2.0", "id": id, "method": method})

    def test_round_trip_and_notification(self):
        p, replies = self.run_bridge([self.rpc("ping"), '{"jsonrpc":"2.0","method":"notifications/initialized"}',
                                      self.rpc("tools/list", 2)])
        self.assertEqual(p.returncode, 0)
        self.assertEqual([r["id"] for r in replies], [1, 2])
        self.assertEqual(replies[0]["result"]["method"], "ping")

    def test_malformed_and_oversize(self):
        _, replies = self.run_bridge(["{", self.rpc("x" * 17000)])
        self.assertEqual([r["error"]["code"] for r in replies], [-32700, -32602])

    def test_bad_reply_and_redirect(self):
        _, replies = self.run_bridge([self.rpc("wrong_id"), self.rpc("redirect", 2)])
        self.assertEqual([r["error"]["code"] for r in replies], [-32000, -32000])

    def test_missing_token(self):
        p, replies = self.run_bridge([self.rpc("ping")], token="")
        self.assertNotEqual(p.returncode, 0)
        self.assertEqual(replies, [])

if __name__ == "__main__":
    unittest.main()
