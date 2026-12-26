#!/usr/bin/env python3
"""Long-poll relay agent: polls Cloudflare Worker, forwards to local test-env proxy :18090."""
import base64, http.client, json, os, sys, threading, time, urllib.request, urllib.error

BASE = os.environ.get("RELAY_BASE", "https://test.fleexspace.com")
KEY_FILE = os.environ.get("RELAY_KEY_FILE", os.path.expanduser("~/workspace/fleexspace-testenv/relay-key"))
KEY = open(KEY_FILE).read().strip()
HOP = {"connection","keep-alive","proxy-authenticate","proxy-authorization","te","trailer","transfer-encoding","upgrade","host","content-length"}
proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
opener = urllib.request.build_opener(urllib.request.ProxyHandler({"https": proxy} if proxy else {}))

def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)

def worker_call(method, path, body=None, timeout=35):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method,
        headers={"x-relay-key": KEY, "Content-Type": "application/json",
                 "User-Agent": "fleexspace-relay-agent/1.0"})
    with opener.open(req, timeout=timeout) as r:
        raw = r.read()
        return r.status, (json.loads(raw) if raw else None)

def handle(payload):
    body = base64.b64decode(payload.get("body_b64") or "")
    conn = http.client.HTTPConnection("127.0.0.1", 18090, timeout=30)
    headers = {k: v for k, v in payload["headers"] if k.lower() not in HOP}
    try:
        conn.request(payload["method"], payload["path"], body=body if body else None, headers=headers)
        resp = conn.getresponse()
        data = resp.read()
        resp_headers = [[k, v] for k, v in resp.getheaders() if k.lower() not in HOP]
        out = {"id": payload["id"], "status": resp.status, "headers": resp_headers,
               "body_b64": base64.b64encode(data).decode()}
    except Exception as e:
        out = {"id": payload["id"], "status": 502, "headers": [["content-type", "text/plain"]],
               "body_b64": base64.b64encode(f"relay agent origin error: {e}".encode()).decode()}
    finally:
        conn.close()
    for attempt in range(8):
        try:
            worker_call("POST", "/__relay/respond", out, timeout=15)
            break
        except Exception as e:
            log(f"respond attempt{attempt} failed:", str(e)[:120])
            time.sleep(0.5 * (attempt + 1))

def poller(n):
    backoff = 1
    while True:
        try:
            status, payload = worker_call("GET", "/__relay/poll", timeout=35)
            backoff = 1
            if status == 200 and payload:
                handle(payload)
        except Exception as e:
            log(f"poller{n} error:", str(e)[:160], "retry in", backoff)
            time.sleep(backoff)
            backoff = min(backoff * 2, 30)

if __name__ == "__main__":
    log("relay agent starting, base:", BASE)
    threads = [threading.Thread(target=poller, args=(i,), daemon=True) for i in range(4)]
    for t in threads: t.start()
    for t in threads: t.join()
