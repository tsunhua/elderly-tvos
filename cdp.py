#!/usr/bin/env python3
"""Minimal Chrome DevTools Protocol client (stdlib only). Run ON the TV: python3 cdp.py <target-substring> <method> [json-params]
Special: python3 cdp.py list"""
import sys, json, socket, base64, os, struct, urllib.request
def targets(): return json.load(urllib.request.urlopen("http://127.0.0.1:9222/json/list", timeout=5))
def ws_connect(url):
    host, port, path = "127.0.0.1", 9222, url.split("9222", 1)[1]
    s = socket.create_connection((host, port), timeout=15); key = base64.b64encode(os.urandom(16)).decode()
    s.sendall(f"GET {path} HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\nOrigin: http://localhost:9222\r\n\r\n".encode())
    buf = b""
    while b"\r\n\r\n" not in buf: buf += s.recv(4096)
    return s, buf.split(b"\r\n\r\n", 1)[1]
def send(s, text):
    d = text.encode(); h = bytearray([0x81]); n = len(d)
    if n < 126: h.append(0x80 | n)
    elif n < 65536: h += bytes([0x80 | 126]) + struct.pack(">H", n)
    else: h += bytes([0x80 | 127]) + struct.pack(">Q", n)
    m = os.urandom(4); s.sendall(bytes(h) + m + bytes(b ^ m[i % 4] for i, b in enumerate(d)))
def recv(s, buf):
    def need(n):
        nonlocal buf
        while len(buf) < n: buf += s.recv(1 << 20)
        out, buf = buf[:n], buf[n:]; return out
    msg = b""
    while True:
        b1, b2 = need(2); ln = b2 & 0x7F
        if ln == 126: ln = struct.unpack(">H", need(2))[0]
        elif ln == 127: ln = struct.unpack(">Q", need(8))[0]
        msg += need(ln)
        if b1 & 0x80: return msg.decode("utf-8", "ignore"), buf
def call(url, method, params=None, save=None):
    s, buf = ws_connect(url); send(s, json.dumps({"id": 1, "method": method, "params": params or {}}))
    while True:
        m, buf = recv(s, buf); d = json.loads(m)
        if d.get("id") == 1:
            if save and "result" in d and "data" in d["result"]: open(save, "wb").write(base64.b64decode(d["result"]["data"])); return "saved " + save
            return json.dumps(d, ensure_ascii=False)[:3000]
def batch(url, steps, prefix):
    s, buf = ws_connect(url); n = 0
    for i, (method, params) in enumerate(steps, 1):
        send(s, json.dumps({"id": i, "method": method, "params": params or {}}))
        while True:
            m, buf = recv(s, buf); d = json.loads(m)
            if d.get("id") == i:
                if method == "Page.captureScreenshot": open(f"{prefix}_{i}.png", "wb").write(base64.b64decode(d["result"]["data"])); n += 1
                break
        if method == "Page.navigate": __import__("time").sleep(2.5)
        if method == "Runtime.evaluate": __import__("time").sleep(0.4)
    return f"{n} shots"
if __name__ == "__main__":
    if sys.argv[1] == "list":
        for t in targets(): print(t["type"], t["url"][:80], t["title"][:30], t.get("webSocketDebuggerUrl", "")[-45:])
        sys.exit()
    if sys.argv[2] == "batch":
        t = next(x for x in targets() if sys.argv[1] in x["url"] and x["type"] == "page"); print(batch(t["webSocketDebuggerUrl"], json.loads(sys.argv[3]), os.environ["SAVE"])); sys.exit()
    t = next(x for x in targets() if sys.argv[1] in x["url"] and x["type"] in ("page", "service_worker", "background_page", "app"))
    save = os.environ.get("SAVE")
    print(call(t["webSocketDebuggerUrl"], sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else None, save))
