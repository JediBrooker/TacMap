import { env, runInDurableObject } from "cloudflare:test"
import { expect, it } from "vitest"
import worker, { type Env } from "../src/index"
import { V3, drainSnapshot, headers, roomUrl, sleep, v3Headers, v3RoomUrl } from "./support"

const fixed = "https://test/v3/connect"
const ip1 = "192.0.2.42"
const ip2 = "2001:db8::45"

async function exercise(name: string, test: (ctx: {
  stub: DurableObjectStub
  services: Env
  join: (path: string, ip: string, h?: Headers) => Promise<number>
  forwarded: (string | null)[]
  connections: string[]
  creations: string[]
  limit: { allow: boolean; fail: boolean }
}) => Promise<void>) {
  const stub = env.SYNC_ROOM.get(env.SYNC_ROOM.idFromName("address-" + name))
  const forwarded: (string | null)[] = []
  const received: (string | null)[] = []
  const connections: string[] = []
  const creations: string[] = []
  const limit = { allow: true, fail: false }
  const limiter = {
    async limit({ key }: { key: string }) {
      creations.push(key)
      await sleep(10) // Allow competing first requests to reach admission.
      if (limit.fail) throw new Error("limiter unavailable")
      return { success: limit.allow }
    },
  }
  const services = {
    SYNC_ROOM: {
      idFromName: (name: string) => name,
      get: () => ({
        fetch(req: Request) {
          forwarded.push(req.headers.get("CF-Connecting-IP"))
          return stub.fetch(req)
        },
      }),
    },
    CONN_LIMITER: { limit: async ({ key }: { key: string }) => { connections.push(key); return { success: true } } },
    ROOM_LIMITER: limiter,
  } as unknown as Env
  await runInDurableObject(stub, instance => {
    const room = instance as any
    room.env = { ...env, ROOM_LIMITER: limiter }
    const original = room.fetch.bind(room)
    room.fetch = (req: Request) => {
      received.push(req.headers.get("CF-Connecting-IP"))
      return original(req)
    }
  })
  async function join(path: string, ip: string, h = headers(V3.auth_token_base64url)) {
    const request = new Request(path, { headers: h })
    request.headers.set("CF-Connecting-IP", ip)
    request.headers.set("X-Requires-Creation", "1")
    request.headers.set("X-Protocol", "2")
    const res = await worker.fetch(request, services)
    expect(res.headers.has("X-Requires-Creation")).toBe(false)
    if (res.status === 101) {
      res.webSocket!.accept()
      await drainSnapshot(res.webSocket!)
      res.webSocket!.close()
    }
    return res.status
  }
  try {
    await test({ stub, services, join, forwarded, connections, creations, limit })
    expect(received).toEqual(forwarded)
  } finally {
    await runInDurableObject(stub, instance => {
      const room = instance as any
      room.env = env
      delete room.fetch
    })
  }
}

for (const [tag, url, other, h] of [
  ["v2", roomUrl(), roomUrl(), headers()],
  ["fixed", fixed, v3RoomUrl(), headers(V3.auth_token_base64url)],
  ["legacy", v3RoomUrl(), fixed, v3Headers()],
] as const) {
  it("sends an address on creation only for " + tag, () =>
    exercise(tag, async ({ stub, join, limit, creations, connections, forwarded }) => {
      limit.allow = false
      expect(await join(url, ip1, h)).toBe(429)
      await runInDurableObject(stub, async (_, state) => expect(await state.storage.get("meta:auth")).toBeUndefined())
      limit.allow = true
      expect(await join(url, ip1, h)).toBe(101)
      limit.allow = false
      expect(await join(other, ip2, h)).toBe(101)
      expect(await join(url, ip1, h)).toBe(101)
      expect(creations).toEqual([ip1, ip1])
      expect(connections).toEqual([ip1, ip1, ip2, ip1])
      expect(forwarded).toEqual([null, ip1, null, ip1, null, null])
      if (tag === "v2") {
        expect(await join(url, ip2, headers("different-synthetic-credential-123456"))).toBe(403)
        expect(creations).toHaveLength(2)
        expect(forwarded.slice(6)).toEqual([null])
      }
    }))
}

it("charges one creation across simultaneous joins and both rollout modes", () =>
  exercise("concurrent", async ({ services, join, creations, connections, forwarded }) => {
    expect(await Promise.all([join(fixed, ip1), join(v3RoomUrl(), ip2)])).toEqual([101, 101])
    expect(creations).toHaveLength(1)
    expect(connections).toEqual([ip1, ip2])
    services.RELAY_JOIN_MODE = "compat"
    expect(await join(fixed, ip2)).toBe(101)
    expect(forwarded.at(-1)).toBe(ip2)
    delete services.RELAY_JOIN_MODE
    expect(await join(fixed, ip1)).toBe(101)
    expect(forwarded.at(-1)).toBeNull()
    expect(creations).toHaveLength(1)
  }))

it("fails closed on limiter errors, then accepts an old Worker and a private rejoin", () =>
  exercise("error", async ({ services, stub, join, limit, creations, forwarded }) => {
    limit.fail = true
    expect(await join(fixed, ip1)).toBe(503)
    await runInDurableObject(stub, async (_, state) => expect((await state.storage.list()).size).toBe(0))
    limit.fail = false
    services.RELAY_JOIN_MODE = "compat"
    expect(await join(v3RoomUrl(), ip2)).toBe(101)
    delete services.RELAY_JOIN_MODE
    expect(await join(fixed, ip1)).toBe(101)
    expect(creations).toEqual([ip1, ip2])
    expect(forwarded).toEqual([null, ip1, ip2, null])
  }))

it("never retries other errors with the address, including an older room's protocol rejection", async () => {
  for (const status of [401, 403, 409, 426, 429, 503]) {
    const sent: (string | null)[] = []
    const services = {
      ROOM_LIMITER: { limit: async () => ({ success: true }) },
      SYNC_ROOM: {
        idFromName: (name: string) => name,
        get: () => ({
          fetch(req: Request) {
            sent.push(req.headers.get("CF-Connecting-IP"))
            // Neither the status alone nor the marker on a different status is enough.
            return new Response(null, {
              status, headers: status === 409 ? {} : { "X-Requires-Creation": "1" },
            })
          },
        }),
      },
    } as unknown as Env
    const h = v3Headers()
    h.set("CF-Connecting-IP", ip1)
    const response = await worker.fetch(new Request(fixed, { headers: h }), services)
    expect(response.status).toBe(status)
    expect(sent).toEqual([null])
  }
})

it("refuses incomplete metadata without disclosing an address or changing the pin", () =>
  exercise("incomplete", async ({ stub, join, creations, forwarded }) => {
    await runInDurableObject(stub, async (_, state) => state.storage.put("meta:protocol", 3))
    expect(await join(fixed, ip1)).toBe(503)
    expect(creations).toEqual([])
    expect(forwarded).toEqual([null])
    await runInDurableObject(stub, async (_, state) => {
      expect(Object.fromEntries(await state.storage.list())).toEqual({ "meta:protocol": 3 })
    })
  }))

it("keeps conflicting first v2 joins in one quota bucket and admits only the winner", () =>
  exercise("competing", async ({ join, creations, connections }) => {
    const credentials = [headers(), headers("different-synthetic-credential-123456")]
    const statuses = await Promise.all(credentials.map(h => join(roomUrl(), ip1, h)))
    expect([...statuses].sort()).toEqual([101, 403])
    expect(connections).toEqual([ip1, ip1])
    expect(await join(roomUrl(), ip2, credentials[statuses.indexOf(101)])).toBe(101)
    expect(await join(roomUrl(), ip2, credentials[statuses.indexOf(403)])).toBe(403)
    expect(creations).toEqual([ip1])
  }))

it("creates and rejoins without an address or a retry when self-hosted without a creation limiter", () =>
  exercise("unlimited", async ({ services, stub, join, creations, forwarded }) => {
    delete services.ROOM_LIMITER
    await runInDurableObject(stub, instance => { (instance as any).env = { ...env, ROOM_LIMITER: undefined } })
    expect(await join(v3RoomUrl(), ip1)).toBe(101)
    expect(await join(fixed, ip2)).toBe(101)
    expect(creations).toEqual([])
    expect(forwarded).toEqual([null, null])
  }))

it("identifies the rollout mode on the uncached health response", async () => {
  for (const mode of ["private", "compat"]) {
    const req = new Request("https://test/health")
    const res = await worker.fetch(req, { ...env, RELAY_JOIN_MODE: mode } as unknown as Env)
    expect(res.headers.get("X-TacMap-Join-Mode")).toBe(mode)
    expect(res.headers.get("Cache-Control")).toBe("no-store")
  }
})
