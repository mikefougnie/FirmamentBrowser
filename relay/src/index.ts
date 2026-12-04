/**
 * Firmament relay.
 *
 * Claude's custom connectors call MCP servers from Anthropic's cloud, so they can't reach
 * a phone directly. The phone opens an outgoing WebSocket to this Worker (/phone), and
 * Claude talks MCP over Streamable HTTP to /mcp. The Durable Object pairs the two.
 *
 * Auth: a secret the phone makes. Either the header  Authorization: Bearer <secret>  (the phone
 * uses this), or the secret in the address:  https://…/mcp/<secret>  (for Claude's connector form).
 * No setup needed: the first Firmament that connects claims the relay and its secret is kept
 * (trust on first use). An optional SECRET variable still works and takes priority.
 */

export interface Env {
  RELAY: DurableObjectNamespace;
  SECRET?: string;
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    // No OAuth: Claude uses the fixed header you configure on the connector.
    if (url.pathname.startsWith("/.well-known/")) return new Response("Not found", { status: 404 });
    if (url.pathname === "/") return new Response("Firmament relay is running.", { status: 200 });
    const m = url.pathname.match(/^\/mcp\/([^/]+)\/?$/);
    const bearer = (req.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "");
    const given = m ? m[1] : bearer;
    if (!given) return new Response("Unauthorized", { status: 401 });
    const stub = env.RELAY.get(env.RELAY.idFromName("default"));
    // The Durable Object checks the secret (it remembers the one the phone claimed).
    const fwd = new Request(url.toString().replace(/\/mcp\/[^/]+\/?$/, "/mcp"), req);
    fwd.headers.set("X-Fm-Secret", given);
    return stub.fetch(fwd);
  },
};

type Pending = { resolve: (v: unknown) => void; timer: ReturnType<typeof setTimeout> };

export class Relay {
  private phone: WebSocket | null = null;
  private pending = new Map<string, Pending>();
  private seq = 0;

  constructor(private state: DurableObjectState, private env: Env) {}

  /** The relay's secret: the SECRET variable, else the one the first phone claimed. */
  private async authorised(given: string, claim: boolean): Promise<boolean> {
    if (this.env.SECRET) return given === this.env.SECRET;
    const kept = await this.state.storage.get<string>("secret");
    if (kept) return given === kept;
    if (claim && given.length >= 24) { await this.state.storage.put("secret", given); return true; }
    return false;
  }

  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const given = req.headers.get("X-Fm-Secret") || "";
    if (!(await this.authorised(given, url.pathname === "/phone"))) return new Response("Unauthorized", { status: 401 });
    if (url.pathname === "/phone") return this.acceptPhone(req);
    if (url.pathname === "/mcp") return this.mcp(req);
    return new Response("Not found", { status: 404 });
  }

  private acceptPhone(req: Request): Response {
    if (req.headers.get("Upgrade") !== "websocket") return new Response("Expected WebSocket", { status: 426 });
    const [client, server] = Object.values(new WebSocketPair());
    server.accept();
    try { this.phone?.close(4000, "replaced by a newer connection"); } catch {}
    this.phone = server;
    server.addEventListener("message", (e) => {
      try {
        const { rid, msg } = JSON.parse(e.data as string);
        const p = this.pending.get(rid);
        if (p) { clearTimeout(p.timer); this.pending.delete(rid); p.resolve(msg); }
      } catch {}
    });
    const gone = () => { if (this.phone === server) this.phone = null; };
    server.addEventListener("close", gone);
    server.addEventListener("error", gone);
    return new Response(null, { status: 101, webSocket: client });
  }

  private ask(msg: unknown): Promise<unknown> {
    const phone = this.phone;
    if (!phone) return Promise.resolve(undefined);
    const rid = String(++this.seq);
    return new Promise((resolve) => {
      // Approvals on the phone can take a while; give up after 115 s.
      const timer = setTimeout(() => { this.pending.delete(rid); resolve(undefined); }, 115_000);
      this.pending.set(rid, { resolve, timer });
      phone.send(JSON.stringify({ rid, msg }));
    });
  }

  private async mcp(req: Request): Promise<Response> {
    if (req.method === "GET") return new Response("SSE not supported", { status: 405 });
    if (req.method === "DELETE") return new Response(null, { status: 204 });
    if (req.method !== "POST") return new Response("Method not allowed", { status: 405 });

    const body = await req.json<any>();
    const msgs: any[] = Array.isArray(body) ? body : [body];
    const out: any[] = [];

    for (const m of msgs) {
      if (m.id === undefined || m.id === null) continue; // notifications need no reply
      if (m.method === "initialize") {
        // Answer locally so the connector can be added even while the phone is offline.
        out.push({ jsonrpc: "2.0", id: m.id, result: {
          protocolVersion: m.params?.protocolVersion ?? "2025-06-18",
          capabilities: { tools: {} },
          serverInfo: { name: "firmament-relay", version: "0.1" },
          instructions: "Controls the Firmament browser on the user's Android phone (via this relay).",
        } });
        continue;
      }
      const reply: any = await this.ask(m);
      if (reply) {
        if (m.method === "tools/list") await this.state.storage.put("tools", reply);
        out.push(reply);
      } else if (m.method === "tools/list") {
        const cached: any = await this.state.storage.get("tools");
        out.push(cached ? { ...cached, id: m.id } : { jsonrpc: "2.0", id: m.id, result: { tools: [] } });
      } else if (m.method === "tools/call") {
        out.push({ jsonrpc: "2.0", id: m.id, result: { isError: true, content: [{ type: "text",
          text: "Firmament isn't connected. Ask the user to open Firmament on their phone and turn on the Claude connector." }] } });
      } else {
        out.push({ jsonrpc: "2.0", id: m.id, result: {} });
      }
    }

    if (!out.length) return new Response(null, { status: 202 });
    return Response.json(Array.isArray(body) ? out : out[0]);
  }
}
