// fleexspace-test-relay: long-poll relay to local test env (cloudflared blocked by egress policy)
const HOP = new Set(["connection","keep-alive","proxy-authenticate","proxy-authorization","te","trailer","transfer-encoding","upgrade","host","content-length"]);
const MAX_BODY = 8 * 1024 * 1024;

function b64encode(buf) {
  let s = ""; const bytes = new Uint8Array(buf);
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}
function b64decode(b64) {
  const s = atob(b64 || ""); const bytes = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) bytes[i] = s.charCodeAt(i);
  return bytes;
}

export class RelayDO {
  constructor(state, env) {
    this.env = env;
    this.queue = [];        // pending browser requests awaiting agent
    this.waiters = new Map(); // id -> resolve(responsePayload)
    this.pollers = [];      // resolve(payload|null)
  }
  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === "/__relay/poll") return this.poll(request);
    if (url.pathname === "/__relay/respond") return this.respond(request);
    return this.enqueue(request, url);
  }
  authorized(request) {
    return this.env.RELAY_KEY && request.headers.get("x-relay-key") === this.env.RELAY_KEY;
  }
  async poll(request) {
    if (!this.authorized(request)) return new Response("forbidden", { status: 403 });
    if (this.queue.length) return Response.json(this.queue.shift());
    const payload = await new Promise((resolve) => {
      const entry = { resolve };
      this.pollers.push(entry);
      setTimeout(() => {
        const i = this.pollers.indexOf(entry);
        if (i >= 0) { this.pollers.splice(i, 1); resolve(null); }
      }, 10000);
    });
    if (!payload) return new Response(null, { status: 204 });
    return Response.json(payload);
  }
  async respond(request) {
    if (!this.authorized(request)) return new Response("forbidden", { status: 403 });
    const data = await request.json();
    const resolve = this.waiters.get(data.id);
    if (resolve) { this.waiters.delete(data.id); resolve(data); }
    return Response.json({ ok: true, delivered: !!resolve });
  }
  async enqueue(request, url) {
    const body = await request.arrayBuffer();
    if (body.byteLength > MAX_BODY) return new Response("request too large for test relay (8MB)", { status: 413 });
    const headers = [];
    for (const [k, v] of request.headers) if (!HOP.has(k.toLowerCase())) headers.push([k, v]);
    const id = crypto.randomUUID();
    const payload = { id, method: request.method, path: url.pathname + url.search, headers, body_b64: b64encode(body) };
    const responsePromise = new Promise((resolve) => this.waiters.set(id, resolve));
    const poller = this.pollers.shift();
    if (poller) poller.resolve(payload); else this.queue.push(payload);
    const data = await Promise.race([
      responsePromise,
      new Promise((resolve) => setTimeout(() => resolve(null), 45000)),
    ]);
    if (!data) {
      this.waiters.delete(id);
      const qi = this.queue.findIndex((q) => q.id === id);
      if (qi >= 0) this.queue.splice(qi, 1);
      return new Response("test relay timeout: local agent/test-env not responding", { status: 504 });
    }
    const respHeaders = new Headers();
    for (const [k, v] of data.headers || []) if (!HOP.has(k.toLowerCase())) respHeaders.append(k, v);
    return new Response(b64decode(data.body_b64), { status: data.status || 502, headers: respHeaders });
  }
}

export default {
  async fetch(request, env) {
    const id = env.RELAY.idFromName("main");
    return env.RELAY.get(id).fetch(request);
  },
};
