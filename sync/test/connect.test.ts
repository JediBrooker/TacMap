import { SELF, env, runInDurableObject } from "cloudflare:test"
import { beforeEach, describe, expect, it, vi } from "vitest"
import worker, { type Env } from "../src/index"
import {
  A, B, SD, CHAT_SD_B_RAW, exchangeChatKeys, signedChat, base64urlBytes,
  V3, WIRE_ID, SD_2, del, drainSnapshot, headers, hello, hello2, helloOn,
  put, collectUntil, roomUrl, v3Headers, v3RoomUrl,
} from "./support"

const connect = "https://test/v3/connect"
const bearer = () => headers(V3.auth_token_base64url)

async function join(legacy = false) {
  const response = await SELF.fetch(legacy ? v3RoomUrl() : connect, { headers: legacy ? v3Headers() : bearer() })
  expect(response.status).toBe(101)
  const ws = response.webSocket!
  ws.accept()
  return { ws, snapshot: await drainSnapshot(ws) }
}

async function send(ws: WebSocket, frame: Record<string, unknown>) {
  const ack = collectUntil(ws, message => message.t === "op-ack" && message.rid === frame.rid)
  ws.send(JSON.stringify(frame))
  expect(await ack).toMatchObject({ id: WIRE_ID, vs: frame.vs })
}

describe("v3 private upgrade", () => {
  // All signed vectors bind the same room. Each case starts with its own
  // admission and session history, independent of test execution order.
  beforeEach(async () => {
    const stub = env.SYNC_ROOM.get(env.SYNC_ROOM.idFromName("v3:" + V3.room_id))
    await runInDurableObject(stub, async (_, state) => {
      await state.storage.deleteAll()
      await state.storage.deleteAlarm()
    })
  })

  it("serves an existing legacy-path room and returns new edits and deletes to old clients", async () => {
    const original = await join(true)
    await helloOn(original.ws, hello())
    await send(original.ws, put(1))
    original.ws.close()
    const current = await join()
    expect(current.snapshot.begin.seq).toBe(1)
    expect(current.snapshot.items).toMatchObject([{ id: WIRE_ID, kind: "waypoint" }])
    await helloOn(current.ws, hello2())
    const peer = await join(true)
    expect(peer.snapshot.begin.seq).toBe(current.snapshot.begin.seq)
    expect(peer.snapshot.items).toEqual(current.snapshot.items)
    const received = collectUntil(peer.ws, frame => frame.t === "del")
    await send(current.ws, del(2, { sd: SD_2 }))
    expect(await received).toMatchObject({ id: WIRE_ID, deleted: true })
    const late = await join(true)
    expect(late.snapshot.begin.seq).toBe(2)
    expect(late.snapshot.items).toMatchObject([{ id: WIRE_ID, deleted: true }])
    current.ws.close(); peer.ws.close(); late.ws.close()
  })

  it("keeps selected-unit chat on the exact session across paths, including offline replies", async () => {
    const { ws: old } = await join(true)
    const { ws: current } = await join()
    const { keyA, keyB } = await exchangeChatKeys(old, current)
    const target = { identity: B, session: CHAT_SD_B_RAW, kid: keyB.kid }
    const direct = await signedChat(A, base64urlBytes(SD), keyA.kid, 1, { scope: "direct", target })
    const { ws: observer } = await join()
    const received = collectUntil(current, frame => frame.t === "chat")
    const routed = collectUntil(old, frame => frame.t === "chat-ack")
    const other = collectUntil(observer, frame => frame.t === "chat", 250)
    old.send(JSON.stringify(direct))
    expect(await received).toEqual(direct)
    expect(await routed).toMatchObject({ scope: "direct", to: B.actor_id, toKid: keyB.kid })
    const stale = await signedChat(A, base64urlBytes(SD), keyA.kid, 2, {
      scope: "direct", target: { ...target, session: base64urlBytes(SD_2) },
    })
    const refused = collectUntil(old, frame => frame.t === "chat-nack")
    old.send(JSON.stringify(stale))
    expect(await refused).toMatchObject({ code: "recipient_offline" })
    expect(await other).toBeNull()
    old.close(); current.close(); observer.close()
  })

  it("never aliases the v2 namespace and never uses client routing headers", async () => {
    const v2 = await SELF.fetch(roomUrl(V3.room_id), { headers: headers() })
    expect(v2.status).toBe(101)
    v2.webSocket!.accept()
    await drainSnapshot(v2.webSocket!)
    const spoofed = bearer()
    spoofed.set("X-Protocol", "2")
    spoofed.set("X-Room-Id", "a".repeat(43))
    const result = await SELF.fetch(connect, { headers: spoofed })
    expect(result.status).toBe(101)
    result.webSocket!.accept()
    await drainSnapshot(result.webSocket!)
    await helloOn(result.webSocket!, hello())
    await send(result.webSocket!, put(1))
    const reader = await join(true)
    expect(reader.snapshot.items).toMatchObject([{ id: WIRE_ID }])
    reader.ws.close(); result.webSocket!.close(); v2.webSocket!.close()
  })

  it("requires a canonical bearer and enforces path binding before looking up a Durable Object", async () => {
    const noLookup = { SYNC_ROOM: { idFromName: () => { throw Error("unexpected room lookup") } } } as unknown as Env
    const attempt = (url: string, h: Headers) => worker.fetch(new Request(url, { headers: h }), noLookup)
    for (const value of ["", "Basic placeholder", V3.auth_token_base64url, "Bearer abc", "Bearer " + "x".repeat(43)]) {
      const h = bearer()
      if (value) h.set("Authorization", value)
      else h.delete("Authorization")
      expect((await attempt(connect, h)).status).toBe(401)
    }
    expect((await attempt(v3RoomUrl("A".repeat(43)), bearer())).status).toBe(403)
    expect((await attempt(connect + "?room=marker", bearer())).status).toBe(400)
    expect((await attempt(connect, new Headers())).status).toBe(426)
    const badOrigin = bearer()
    badOrigin.set("Origin", "https://test.invalid")
    expect((await attempt(connect, badOrigin)).status).toBe(403)
    const limited = { ...noLookup, CONN_LIMITER: { limit: async () => ({ success: false }) } } as unknown as Env
    expect((await worker.fetch(new Request(connect, { headers: bearer() }), limited)).status).toBe(429)
  })

  it("forwards only a constant URL and required headers, using one IP bucket across routes", async () => {
    const forwarded: Request[] = []
    const names: string[] = []
    const buckets: string[] = []
    const services = {
      SYNC_ROOM: {
        idFromName: (name: string) => names.push(name),
        get: () => ({ fetch: (req: Request) => { forwarded.push(req); return new Response() } }),
      },
      CONN_LIMITER: { limit: async ({ key }: { key: string }) => { buckets.push(key); return { success: true } } },
      ROOM_LIMITER: env.ROOM_LIMITER ?? { limit: async () => ({ success: true }) },
    } as unknown as Env
    for (const [url, h] of [[connect, bearer()], [v3RoomUrl(), v3Headers()], [roomUrl(), headers()]] as const) {
      h.set("Cookie", "synthetic-marker")
      h.set("User-Agent", "synthetic-marker")
      h.set("X-Forwarded-For", "synthetic-marker")
      h.set("X-Protocol", "synthetic-marker")
      h.set("X-Room-Id", "synthetic-marker")
      h.set("CF-Connecting-IP", "192.0.2.42")
      await worker.fetch(new Request(url, { headers: h }), services)
    }
    expect(buckets).toEqual(Array(3).fill("192.0.2.42"))
    expect(names.slice(0, 2)).toEqual(Array(2).fill("v3:" + V3.room_id))
    expect(names[2]).toBe(new URL(roomUrl()).pathname.split("/").pop())
    for (const [index, req] of forwarded.entries()) {
      expect(req.url).toBe("https://sync.internal/socket")
      expect([...req.headers.keys()].sort()).toEqual(["authorization", "cf-connecting-ip", "upgrade", "x-protocol", "x-room-id"])
      expect(req.headers.get("x-protocol")).toBe(index === 2 ? "2" : "3")
      expect(req.headers.get("x-room-id")).toBe(index === 2 ? names[2] : V3.room_id)
      expect(req.headers.get("cf-connecting-ip")).toBe("192.0.2.42")
    }
  })

  it("charges creation only once and omits identifiers and precise byte counts from metrics", async () => {
    const stub = env.SYNC_ROOM.get(env.SYNC_ROOM.idFromName("v3:" + V3.room_id))
    const charged: string[] = []
    const log = vi.spyOn(console, "log").mockImplementation(() => {})
    try {
      await runInDurableObject(stub, instance => {
        ;(instance as any).env = { ...env, ROOM_LIMITER: {
          limit: async ({ key }: { key: string }) => { charged.push(key); return { success: true } },
        } }
      })
      const a = await join()
      const b = await join(true)
      expect(charged).toHaveLength(1)
      const closed = new Promise<void>(resolve => a.ws.addEventListener("close", () => resolve()))
      a.ws.send("synthetic-marker".repeat(76000))
      await closed
      b.ws.close()
      expect(log.mock.calls.some(([value]) => String(value).includes("frame_rejected"))).toBe(true)
      const printed = JSON.stringify(log.mock.calls)
      for (const marker of [V3.auth_token_base64url, V3.room_id, "synthetic-marker", "1216000", "bytes"]) {
        expect(printed.includes(marker)).toBe(false)
      }
    } finally {
      log.mockRestore()
      await runInDurableObject(stub, instance => { (instance as any).env = env })
    }
  })
})
