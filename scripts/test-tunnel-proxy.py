#!/usr/bin/env python3
# test-tunnel-proxy.py — 测试环境单入口反向代理（test.fleexspace.com）
# 路由：/api/* → 应用 18080；/omp/ /oms/ /wms/ → www-tunnel/{omp,oms,wms}
# 静态文件（构建 base=/omp/ 等、VITE_API_BASE='' 相对 API）；/ 落地页三端入口。
# SPA 深链回退 index.html。仅回环监听，由 cloudflared 隧道转发公网流量。
import http.client, mimetypes, os, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlparse

ENV_HOME = os.environ.get("FLEEX_TESTENV_HOME", os.path.expanduser("~/workspace/fleexspace-testenv"))
WWW = os.path.join(ENV_HOME, "www-tunnel")
APP = ("127.0.0.1", 18080)
ENDS = ("omp", "oms", "wms")
LANDING = ("<!doctype html><html lang=zh-CN><meta charset=utf-8>"
           "<title>飞思博物流管理体系 · 测试环境</title>"
           "<h1>飞思博物流管理体系 · 测试环境</h1><ul>"
           "<li><a href=/omp/>OMP 运营中台</a></li>"
           "<li><a href=/oms/>OMS 客户门户</a></li>"
           "<li><a href=/wms/>WMS 仓库作业</a></li></ul>").encode()

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def _send(self, code, body, ctype="text/html; charset=utf-8"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD": self.wfile.write(body)
    def _api(self, path):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else None
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() not in ("host", "connection", "content-length")}
        conn = http.client.HTTPConnection(*APP, timeout=60)
        try:
            conn.request(self.command, path, body=body, headers=headers)
            r = conn.getresponse(); data = r.read()
        except OSError:
            return self._send(502, b'{"code":"BAD_GATEWAY","message":"app unavailable"}', "application/json")
        self.send_response(r.status)
        for k, v in r.getheaders():
            if k.lower() not in ("connection", "transfer-encoding", "content-length"):
                self.send_header(k, v)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD": self.wfile.write(data)
    def _static(self, end, rel):
        root = os.path.realpath(os.path.join(WWW, end))
        target = os.path.realpath(os.path.join(root, rel.lstrip("/")))
        if not target.startswith(root) or not os.path.isfile(target):
            target = os.path.join(root, "index.html")  # SPA 回退
        if not os.path.isfile(target):
            return self._send(503, "前端未构建：先跑 scripts/test-tunnel.sh prepare".encode())
        with open(target, "rb") as f: data = f.read()
        self._send(200, data, mimetypes.guess_type(target)[0] or "application/octet-stream")
    def _handle(self):
        path = urlparse(self.path).path
        if path == "/": return self._send(200, LANDING)
        if path.startswith("/api/") or path == "/api": return self._api(self.path)
        for end in ENDS:
            if path == f"/{end}":
                self.send_response(301); self.send_header("Location", f"/{end}/")
                self.send_header("Content-Length", "0"); self.end_headers(); return
            if path.startswith(f"/{end}/"):
                return self._static(end, unquote(path[len(end) + 1:]))
        self._send(404, b"not found", "text/plain")
    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_HEAD = _handle

if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18090
    ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()
