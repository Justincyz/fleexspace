#!/usr/bin/env node
/**
 * serve.mjs — E2E 静态托管 + /api 反向代理（单文件、无依赖）。
 *
 * 为什么自带代理：后端无 CORS 配置，前端构建产物以相对基址（VITE_API_BASE='')
 * 发请求；由本站点同源转发 /api/* 到 E2E 后端，浏览器侧零跨域——纯测试
 * 基建，不改产品任何口径。
 *
 * 用法：node serve.mjs --dir <dist 目录> --port <端口> --backend <后端基址>
 * SPA 回退：非文件路径一律回 index.html（vue-router history 模式）。
 */
import * as fs from 'node:fs';
import * as http from 'node:http';
import * as path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const DIR = path.resolve(arg('dir', '.'));
const PORT = Number(arg('port', '5183'));
const BACKEND = (arg('backend', 'http://localhost:18082') ?? '').replace(/\/$/, '');

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.map': 'application/json',
};

function proxy(req, res) {
  const target = new URL(req.url ?? '/', BACKEND);
  const upstream = http.request(
    target,
    { method: req.method, headers: { ...req.headers, host: target.host } },
    (up) => {
      res.writeHead(up.statusCode ?? 502, up.headers);
      up.pipe(res);
    },
  );
  upstream.on('error', (e) => {
    res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end(`E2E proxy upstream error: ${e.message}`);
  });
  req.pipe(upstream);
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url ?? '/', `http://localhost:${PORT}`);
  if (url.pathname.startsWith('/api/') || url.pathname.startsWith('/actuator/')) {
    proxy(req, res);
    return;
  }
  let file = path.join(DIR, decodeURIComponent(url.pathname));
  if (!file.startsWith(DIR)) {
    res.writeHead(403).end();
    return;
  }
  if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) {
    file = path.join(DIR, 'index.html'); // SPA 回退
  }
  const ext = path.extname(file).toLowerCase();
  res.writeHead(200, { 'Content-Type': MIME[ext] ?? 'application/octet-stream' });
  fs.createReadStream(file).pipe(res);
});

server.listen(PORT, () => {
  console.log(`[e2e-serve] ${DIR} → http://localhost:${PORT}（/api 代理 → ${BACKEND}）`);
});
