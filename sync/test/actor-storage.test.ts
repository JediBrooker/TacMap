import { env, runInDurableObject, evictDurableObject } from "cloudflare:test"
import { it, expect } from "vitest"
import { RELAY_LIMITS } from "../src/limits"
import { A, hello, hello2, openV3Socket, drainSnapshot, helloOn, waitForClose, collectUntil } from "./support"

const pinKey = "actor:" + A.actor_id
const size = (pin: unknown) => new TextEncoder().encode(pinKey + JSON.stringify(pin)).length
const room = (s: string) => env.SYNC_ROOM.get(env.SYNC_ROOM.idFromName("privacy-" + s))

async function joined(stub: DurableObjectStub) {
  const ws = await openV3Socket(stub)
  await drainSnapshot(ws)
  return ws
}

it("upgrades a shipped pin only on a strictly newer hello and preserves quota and live announcements after hibernation", async () => {
  const stub = room("upgrade")
  const old = await joined(stub)
  const before = await runInDurableObject(stub, async (_, state) => {
    // The 3.1 writer included both the signed announcement and an exact timestamp.
    const now = Date.now()
    const row = {
      pubkey: A.pubkey_base64url, firstSeen: now, lastSeen: now - now % 3_600_000,
      helloEpoch: "0000000000000001", hello: hello(),
    }
    await state.storage.put({ [pinKey]: row, "meta:bytes": size(row), "meta:totalRecords": 1 })
    return row
  })
  const closed = waitForClose(old)
  old.send(JSON.stringify(hello()))
  expect((await closed)?.code).toBe(4014)
  await runInDurableObject(stub, async (_, state) => expect(await state.storage.get(pinKey)).toEqual(before))
  const live = await joined(stub)
  await helloOn(live, hello2())
  await runInDurableObject(stub, async (_, state) => {
    const pin = await state.storage.get<any>(pinKey)
    expect(pin).toEqual({ pubkey: A.pubkey_base64url, helloEpoch: "0000000000000002", lastSeen: expect.any(Number) })
    expect(pin.lastSeen % 3600000).toBe(0)
    expect(await state.storage.get("meta:bytes")).toBe(size(pin))
    expect(await state.storage.get("meta:totalRecords")).toBe(1)
    expect(await state.storage.get("meta:seq") ?? 0).toBe(0)
    expect([size(before), size(pin)]).toEqual([527, 162])
  })
  await evictDurableObject(stub)
  const late = await openV3Socket(stub)
  const received = collectUntil(late, m => m.t === "hello")
  await drainSnapshot(late)
  expect(await received).toEqual(hello2())
  live.close()
  late.close()
})

it("accepts the next session at the storage cap without expanding a compact pin", async () => {
  const stub = room("cap")
  const ws = await joined(stub)
  await helloOn(ws, hello())
  ws.close()
  await runInDurableObject(stub, async (_, state) => {
    await state.storage.put("meta:bytes", RELAY_LIMITS.MAX_STORED_BYTES)
  })
  const newer = await joined(stub)
  await helloOn(newer, hello2())
  await runInDurableObject(stub, async (_, state) => {
    expect(await state.storage.get("meta:bytes")).toBe(RELAY_LIMITS.MAX_STORED_BYTES)
    expect((await state.storage.get<any>(pinKey)).helloEpoch).toBe("0000000000000002")
  })
  newer.close()
})
