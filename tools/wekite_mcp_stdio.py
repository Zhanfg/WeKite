#!/usr/bin/env python3
"""Line-delimited MCP stdio adapter for a local/ADB-forwarded WeKite server.

Set WEKITE_MCP_TOKEN in the client environment. Never pass it on the command
line. This adapter makes no remote connections, stores no data and retries no
operations. Forward TCP port 3001 explicitly with adb for a USB device.
"""
import argparse
import json
import os
import sys
import urllib.error
import urllib.request

MAX_BODY = 16384
MAX_RESPONSE = 2 * 1024 * 1024

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def emit(value):
    sys.stdout.write(json.dumps(value, ensure_ascii=False, separators=(",", ":")) + "\n")
    sys.stdout.flush()

def error(request, code, message):
    if isinstance(request, dict) and "id" not in request:
        return
    emit({"jsonrpc": "2.0", "id": request.get("id") if isinstance(request, dict) else None,
          "error": {"code": code, "message": message}})

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=3001)
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("invalid port")
    token = os.environ.get("WEKITE_MCP_TOKEN", "")
    if len(token) != 64 or any(c not in "0123456789abcdef" for c in token):
        parser.error("WEKITE_MCP_TOKEN must contain the current local token")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    url = f"http://127.0.0.1:{args.port}/mcp"
    # The Android server expects its original Host, even through adb forwarding.
    for raw in sys.stdin.buffer:
        try:
            request = json.loads(raw)
        except (ValueError, UnicodeError):
            error(None, -32700, "Parse error")
            continue
        if not isinstance(request, dict):
            error(None, -32600, "Expected one JSON-RPC object")
            continue
        payload = json.dumps(request, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        if len(payload) > MAX_BODY:
            error(request, -32602, "Request exceeds server limit")
            continue
        headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json",
                   "Accept": "application/json, text/event-stream", "Host": "127.0.0.1:3001"}
        try:
            with opener.open(urllib.request.Request(url, data=payload, headers=headers, method="POST"), timeout=15) as response:
                if response.status == 202:
                    if "id" in request:
                        error(request, -32000, "Unexpected empty server response")
                    continue
                data = response.read(MAX_RESPONSE + 1)
                if len(data) > MAX_RESPONSE:
                    raise ValueError("response limit exceeded")
                reply = json.loads(data)
                if "id" in request:
                    if not isinstance(reply, dict) or reply.get("id") != request["id"] or reply.get("jsonrpc") != "2.0":
                        raise ValueError("response id mismatch")
                    emit(reply)
        except (OSError, ValueError, urllib.error.URLError):
            error(request, -32000, "WeKite unavailable or response invalid; do not automatically retry writes")

if __name__ == "__main__":
    main()
