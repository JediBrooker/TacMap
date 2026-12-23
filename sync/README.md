# TacMap sync backend

Real-time shared-tactical-picture sync for TacMap — a Cloudflare **Worker + Durable
Object** that relays **end-to-end-encrypted** overlay changes between devices in a
unit. The server is **E2E-blind**: it stores and forwards opaque ciphertext and
never holds the keys.

Newly generated join codes use protocol v3 (the `3:` code prefix). Updated
iOS and Android builds use `/v3/connect` on the hosted relay. Older clients
continue to use `/v3/room/<roomId>` for the same room.
The `/room/<roomId>` v2 route is kept for legacy
`2:` rooms. The apps only generate `3:` codes, but a user can still enter a
legacy `2:` code after a warning, and the relay creates a v2 room on first use of
an unknown v2 room ID (trust-on-first-use token pin). The
v3 design and cross-platform requirements are specified in
[`ADR-001`](../docs/security/ADR-001-sync-protocol-v3.md).

## Architecture

- **Worker** (`src/index.ts`, default export) routes WebSocket upgrades to
  protocol-separated Durable Objects. V2 uses the raw room ID. Both v3 paths
  use the same internal name `v3:<roomId>`, preserving admission pins, sequence
  numbers, encrypted records, deletion records and session epochs.
- **`SyncRoom`** Durable Object: one per unit room. Holds the connected sockets
  (hibernatable WebSockets) and the latest blob per object id in DO storage.
  - **Store-and-forward**: on connect a client receives a sequence-fenced,
    byte-bounded snapshot of every current record, so a device that was offline
    catches up without any frame exceeding the client ceiling.
  - **Last-write-wins merge**: an incoming change is kept only if it's newer than
    the stored one — `v` first, then client-id (`by`) as a deterministic
    tie-break. Accepted changes are broadcast to the other sockets.
  - **Tombstones**: deletes are retained (`deleted: true`) and count toward
    record and byte quotas, so they reach late joiners without enabling
    unbounded storage. They survive idle expiry and are compacted only once
    they are 30 days old and their author has been away for 30 days (v2: the
    whole room unused for 30 days), and the whole room goes after 90 idle days
    (see *Retention* below).

Human-friendly room names are client-local display metadata. They are not part
of the join code or derived room ID, are not sent in relay URLs, headers, or wire
frames, and are not stored or synchronized by the relay. Devices sharing a join
code may therefore use different local names for the same cryptographic room.

## Connection privacy and compatibility

| WebSocket path | Client sends | Room selection |
| --- | --- | --- |
| `/v3/connect` | Existing v3 Bearer token, no query, room header or protocol header | Worker computes the existing v3 room ID from the token |
| `/v3/room/<roomId>` | Existing v3 upgrade and admission credentials | Worker verifies the path against the same token binding |
| `/room/<roomId>` | Existing v2 upgrade and admission credentials | Legacy v2 namespace and first-use pinning |

Both v3 routes check the binding before room lookup. The Worker sends the
Durable Object a fresh request at a constant internal URL with upgrade and
admission headers, the authoritative room and protocol, and the connection
address only when a room needs first admission and the creation limiter is
configured. The room verifies the binding again. With the limiter enabled,
private mode first uses an internal `2-existing` or `3-existing` request
without the IP. Only a 409 with `X-Requires-Creation: 1` triggers one retry
with the original address. The room rechecks admission under a concurrency
gate. A competing first join cannot overwrite a pin or incur a duplicate
creation charge. The per-IP connection limit (60 per minute) and creation
limit (10 per minute) keep their original buckets across routes. Cloudflare
still sees every source address.

The fixed path reduces accidental exposure in URL logs. The relay still
receives the admission token and sees the room, IP, timing, membership and
direct-message routing metadata at runtime. Keep Worker observability,
invocation logs and Logpush off. Check account exports, live tails, reverse
proxies and client diagnostics separately. Never record authorization headers,
requests, room URLs, raw frames or per-device identifiers. Application
diagnostics emit fixed event categories. Do not enable production request
logging to measure rollout. The local soak reports aggregate joins, snapshot
completion, reconnect latency and HTTP responses using synthetic clients.

### Deploying and self-hosting

1. Release the Worker with both v3 paths before enabling the new route in
   a client build. Check the release ID and `X-TacMap-V3-Connect: 1` on
   `GET /health`. No change to the Durable Object namespace, migrations,
   join codes, signed frames, stored keys or session counters is required.
2. For a self-hosted build, configure the canonical WSS origin in
   `OpsecSettings.defaultRelay` (iOS) or `OpsecSettings.DEFAULT_RELAY`
   (Android). Add that exact origin to `RelayEndpointPolicy.fixedV3Origins`
   in both apps only after confirming support. Use no path, trailing slash
   or default port. Existing unlisted origins keep the compatible v3 path.
   The origin-only preference format stays unchanged.
3. Join a synthetic room from both client versions. Check offline catch-up,
   deletes, room and direct chat, background presence and restart recovery.
   The opt-in native interop tests accept `TACMAP_FIXED_V3=1` as an iOS test
   environment variable or Android instrumentation argument for a test relay.
4. Keep both server routes active while shipping or reverting client builds.
   If rollout pauses, retain the dual-route Worker. A server rollback to a
   build without the fixed path would disconnect updated clients. Moving back
   to an identifying URL requires an explicit build configuration change.
   Timeouts, redirects, rate limits and authentication errors never cause
   automatic path or protocol fallback.

### Upgrading a 3.1 relay

1. Run the tests, fixture checks, type checks, and dry run below. Stage two
   versions of this same source with `wrangler versions upload`. Set
   `--var RELAY_JOIN_MODE:compat` for the first version and omit the override
   for the second. Neither upload changes live traffic. Record both version IDs.
2. Deploy the **compat** version to all traffic first. It accepts both
   internal protocols, writes compact member records, and keeps the old
   address handling. Wait for propagation. Check the deployed version and
   `X-TacMap-Join-Mode: compat` on `/health` alongside both v3 routes, v2,
   and a room created before the deploy. A single health response does not
   establish that all requests use the new version.
3. Only then switch to **private** mode. Check `X-TacMap-Join-Mode: private`,
   first creation, reconnects, stale-session rejection, and existing snapshots.
   Both versions tolerate each other. A pre-3.2 room rejects an existing-only
   request with 426, so do not mix 3.1 directly with private mode.
4. Roll back to **compat** if necessary. Keep this version available or
   rebuild it from the same pinned release. Avoid the old 3.1 writer. At
   the storage limit, expanding a compact pin can prevent an existing member
   from rejoining. Never restore room data to roll back code.

## Legacy v2 wire protocol (JSON over WebSocket)

Client → server:

| msg | fields | meaning |
|-----|--------|---------|
| `put` | `id`, `v`, `by`, `kind`, `ct` | upsert object `id` with base64 ciphertext `ct` at version `v` |
| `del` | `id`, `v`, `by`, `ct` (`kind` optional, must be `del`) | tombstone object `id` at version `v`; the sealed, signed delete proof is required |
| `ping` | — | keepalive; server replies `{t:"pong"}` |

Server → client:

| msg | fields | meaning |
|-----|--------|---------|
| `snapshot` | `items: [record…]` | full current state, sent once on connect |
| `put` / `del` | `id`, `v`, `by`, `kind`, `ct`, `deleted` | a change from another device |
| `pong` | — | keepalive reply |

- `id` — a random per-object UUID (no content leak).
- `v` — a client logical clock (Lamport / hybrid logical clock) so versions are
  comparable across devices.
- `kind` — coarse routing hint (`waypoint` | `drawing` | `layer`); everything
  meaningful is inside `ct`.
- `ct` — base64 of the AEAD-encrypted object JSON. **Server never decrypts.**

Every snapshot is framed by `snapshot-begin {seq}` and matching
`snapshot-end {seq}`. Mutations accepted after that fence carry a larger `seq`.
Snapshot pages are capped at 900,000 encoded UTF-8 bytes; a page can hold any
number of records under that cap. (Storage reads behind the snapshot adapt to
the record sizes already seen and are not visible on the wire.) In a v2 room
the member list rides on the first page; if it and the first record do not fit
together, the first page carries only the member list.

Writes that carry a `rid` get exactly one `op-ack` or `op-nack`. Codes, retry
flags, leave variants, close codes and every limit are specified in ADR-001 §15
and published in `testdata/sync_protocol_v3.json` under `relayLimits`, which the
relay suite pins to `src/limits.ts`.

### Active v3 protocol

V3 uses string `VersionStamp`s, room-scoped self-certifying actor IDs, and
room-scoped wire object IDs. Before a socket can send put/delete/presence it
must submit a signed proof-of-possession announcement:

```json
{"t":"hello","by":"<actorId>","pub":"<32-byte base64url>",
 "sd":"<32-byte base64url>","vs":"<positive-u64-epoch-hex>:<actorId>",
 "sig":"<64-byte Ed25519 base64url>"}
```

The relay recomputes `actorId` from the room and public key, verifies this
signature, and transactionally requires the signed session epoch to be newer
than the actor's durable epoch. That epoch outlives idle expiry as the actor's
epoch floor (see *Retention*), so a captured older hello stays refused until
the room's 90-day idle purge. The acknowledgement echoes `by`, `sd`, and `vs`.
The actor record (and the floor that replaces it) shares the same total
record/byte quota as objects and tombstones. Durable put/delete records carry
both `pub` and `sd`, so a late joiner has all context needed to authenticate
the encrypted inner signature. Presence counters are session-local and cannot advance the durable
room high-water. The exact preimages and state-machine rules are normative in
ADR-001 and `testdata/sync_protocol_v3.json`.

After the pin and per-socket binding are complete, the relay replies on the
announcing socket with
`{"t":"hello-ack","by":"<actorId>","sd":"<sessionDomain>","vs":"<helloEpoch>:<actorId>"}`.
Clients remain snapshot-gated and send no put/delete/presence until that frame
matches their current actor, connection session domain, and signed epoch.

V3 presence uses this outer relay-visible frame:

```json
{"t":"loc","by":"<actorId>","pub":"<32-byte base64url>",
 "sd":"<32-byte base64url>","vs":"<presenceStamp>","ct":"<base64>"}
```

Decrypting `ct` with the v3 presence AAD yields an inner envelope shaped as
follows:

```json
{
  "pv": 1,
  "p": "<standard base64 of the exact presence-payload bytes>",
  "lat": 0.0,
  "lon": 0.0,
  "heading": 0.0,
  "speed": 0.0,
  "callsign": "",
  "affiliation": "UNKNOWN",
  "echelon": "TEAM",
  "function": "INFANTRY",
  "isHQ": false,
  "pub": "<32-byte base64url>",
  "sig": "<64-byte Ed25519 base64url>",
  "prv": 1,
  "pr": "<standard base64 of exact {\"ttl\":seconds} bytes>",
  "prsig": "<64-byte Ed25519 base64url>"
}
```

`pv: 1` selects the exact-payload encoding. `p` is canonical standard Base64
(including padding) and decodes to the exact UTF-8 JSON bytes created by the
sender for the presence payload. The signed preimage's `payloadHash` is
`SHA-256(decodeBase64(p))`; a receiver MUST hash those bytes directly and MUST
NOT parse and reserialize them before verification. After verification, current
clients parse those authenticated bytes as the authoritative presence value.

`prv` / `pr` / `prsig` are an optional backwards-compatible retention
advertisement. If any one is present, all three must validate. `prv` is `1`;
`pr` contains exact JSON bytes with only an integer `ttl` from 45 through 3900
seconds. `prsig` signs the normal v3 preimage using domain `0x03`, the same
actor/session/counter, kind `loc-retention`, and
`SHA-256(decodeBase64(pr))`. A receiver extends a marker beyond 45 seconds only
after this signature verifies and only while the exact authenticated session
remains active. Missing fields retain legacy 45-second behavior; malformed or
invalidly signed fields reject the frame.

The flat `lat` through `isHQ` fields duplicate the payload for compatibility
with legacy v3 clients. `pub` and `sig` remain in the encrypted inner envelope;
the outer `pub` supplies relay/session verification context, while the inner
copy is bound to the encrypted message. Senders include both the exact `p`
encoding and the flat compatibility fields during the migration.

Active-session metadata is not durable. A newly connected or reconnecting v3
observer first receives its durable `snapshot-begin` / `snapshot` /
`snapshot-end` fence, then each currently connected peer's latest signed
`hello`, immediately followed by that peer's current `loc` when one exists.

### TacMap Chat v1 (v3 live extension)

TacMap Chat is enabled only after a verified v3 `hello-ack`. Each socket then
advertises one fresh, memory-only X25519 public key:

```json
{"t":"chat-key","cv":1,"by":"<actorId>","sd":"<session>",
 "kx":"<raw-32 base64url>","kid":"<raw-32 base64url>",
 "sig":"<Ed25519 base64url>"}
```

The relay checks the exact keys, canonical encodings, room/actor/session-bound
`kid`, and signed v3 actor proof before replying:

```json
{"t":"chat-key-ack","cv":1,"by":"<actorId>","sd":"<session>","kid":"<key ID>"}
```

Clients keep Chat unavailable until that exact acknowledgement. An identical
advert retry is acknowledged idempotently; a different key on the same socket
gets `chat-key-nack` with `key_already_announced`. Other key-advert failures use
`invalid` or `invalid_signature`.

An **Entire room** message has these exact outer keys:

```json
{"t":"chat","cv":1,"scope":"room","by":"<sender actor>",
 "sd":"<sender session>","vs":"<counterHex16>:<sender actor>",
 "mid":"<raw-16 base64url>","fromKid":"<sender key ID>",
 "ct":"<padded standard base64>","sig":"<Ed25519 base64url>"}
```

A **Selected unit** message uses `scope:"direct"` and adds the required exact
recipient tuple:

```json
{"to":"<recipient actor>","toSd":"<recipient session>",
 "toKid":"<recipient key ID>"}
```

Room frames must omit the recipient fields; direct frames must include all
three. `cv`, scope, room, sender/session/counter/message/key IDs, and the direct
recipient tuple form one binary header bound into both AES-GCM associated data
and the sender's Ed25519 signature. Entire-room payloads use a
domain-separated room chat key and remain readable by all join-code holders.
Selected-unit payloads use X25519 + HKDF-SHA256 between the two exact live
sessions, so the relay and other room members cannot decrypt them.

The relay verifies the sender signature before advancing its independent Chat
counter. It forwards room frames only to currently connected, Chat-capable v3
sockets, and direct frames only to the exact live `(to,toSd,toKid)` socket. It
never writes a Chat key or frame to Durable Object storage or snapshot pages,
and it never broadens an offline direct target to the room.

Successful handling returns the frame-bound acknowledgement below; direct
acknowledgements also echo `to`, `toSd`, and `toKid`:

```json
{"t":"chat-ack","cv":1,"by":"<sender actor>","sd":"<sender session>",
 "vs":"<chat stamp>","mid":"<message ID>","scope":"room",
 "fromKid":"<sender key ID>"}
```

This is only an untrusted relay transport acknowledgement: the UI may call it
**Routed** or **Sent to room**, never delivered or read. TacMap Chat v1 supports
only encrypted `text` and `report` payloads and has no endpoint receipts or
offline mailbox. Failures use `chat-nack` with `invalid`, `invalid_signature`,
`session_unavailable`, `recipient_offline`, or `counter_rejected`, plus a
bounded `retry` boolean.

The normative key-ID, signature preimage, binary header, AAD, KDF, ciphertext,
counter, storage, and UI rules are in
[`ADR-004`](../docs/security/ADR-004-tacmap-chat-v1.md). Byte-exact Android,
iOS, and relay vectors are in [`testdata/tacmap_chat_v1.json`](../testdata/tacmap_chat_v1.json).

## Legacy v2 end-to-end encryption (client responsibility)

The unit shares a **join code** (a high-entropy secret, ~80 bits, generated
on-device). On each device the key hierarchy is derived in a single PBKDF2 pass
followed by purpose-keyed HMACs:

1. `master = PBKDF2-HMAC-SHA256(joinCode, "tacmap-sync-salt-v2", 210000)` — 32 bytes.
   The high iteration count makes offline brute-force of a captured `roomId`
   impractical even for a short code.
2. `roomId   = base64url(HMAC-SHA256(master, "tacmap-roomid-v2"))` — 43 chars.
   Used only for routing; knowing it lets you relay ciphertext, never read it.
3. `roomKey  = HMAC-SHA256(master, "tacmap-roomkey-v2")` — 32-byte symmetric key.
   Each object is sealed with AES-256-GCM under `roomKey` with a fresh random
   96-bit nonce; `ct` carries nonce‖ciphertext‖tag.
4. `authToken = base64url(HMAC-SHA256(master, "tacmap-auth-v2"))` — 43 chars.
   Sent in the `Authorization: Bearer` header on every WebSocket handshake.
   The relay pins the first token it sees per room (trust-on-first-use) and
   rejects any socket that doesn't match — a leaked `roomId` alone cannot
   connect.

So two devices with the same join code converge; the server (and anyone who only
learns the `roomId`) cannot decrypt. This scheme is implemented in the client
increments (iOS `SyncCrypto.swift`, Android `SyncCrypto.kt`); the backend is
intentionally oblivious to the content.

## Security properties & accepted limitations

Documented so the trade-offs are explicit rather than surprising:

- **AEAD nonce reuse (random 96-bit nonce).** Each object is sealed with a fresh
  cryptographically-random 12-byte nonce. With a single per-room key, the
  birthday bound puts collision risk below 2⁻³² only under ~2³² messages
  (`√(2·2⁹⁶·2⁻³²)`); a unit exchanges a few thousand objects over a room's life,
  so the margin is enormous. We keep random nonces (not a counter) deliberately:
  a counter would have to survive app reinstalls and multi-device races without
  ever repeating, which is *harder* to get right than random at this volume. A
  room that somehow approached that scale should rotate its join code.
- **No forward secrecy / post-compromise security.** The room key is derived
  deterministically from the long-lived join code, so a device (or join code)
  compromised today exposes past *and* future traffic for that code. This is the
  price of a zero-server-trust, offline-capable, no-account design (no key
  exchange to run when devices are off-grid). **Mitigation: rotating the join
  code** re-keys the room — do it on suspected compromise or personnel change.
  A future increment could layer per-epoch ratcheting keyed off a rotation
  counter without changing the relay.
- **Inbound resource ceilings.** The relay caps each WebSocket frame at 1 MiB
  and each socket at 200 frames / 4 MiB per *fixed* 10-second window (it opens
  at the socket's first frame and resets on the first frame after it expires, so
  up to 400 frames can pass across one boundary), including malformed and
  unknown frames. Going over closes the socket with 4008 and drops its queued
  frames without an ack or nack, so clients must pace below the window (the
  fixture's `relayLimits.clientPacing` is 150 frames / 3 MiB). Across the whole
  room at most 512 frames / 8 MiB may wait for processing; when that is hit the
  socket with the largest backlog is closed, not whoever sent the next frame.
  A room admits 64 open sockets; sockets the relay already closed do not count,
  but all accepted sockets (open, or closed and never echoed) are hard-capped
  at 128. When the room is full a v3 socket with no accepted `hello` by its
  deadline (one still being verified counts as none) is closed with 1013 to
  make room; the deadline is 60 s plus the
  time to drain its snapshot at 100 KB/s, since clients say `hello` only after
  `snapshot-end`. Insider caveat: shedding the largest backlog is a heuristic,
  and a member running several device identities can arrange for an honest
  peer's reconnect burst to be the largest (ADR-001 §15).
- **Snapshot memory.** Builds run one at a time. Storage reads behind them
  adapt to the average record size of the previous read (first read 4 records,
  then about 4 MiB worth, at most 100). That is best effort, not a cap: with
  uniformly large records the largest read measured 4.0 MB, but small records
  sorting before large ones can still pull up to 100 large records in one read
  (measured 40 MB), bounded only by the 50 MB byte quota, the same worst case
  as before SP1. The pages themselves, up to ~50.4 MB for a full room, are
  queued on the joining socket before the 101 and drain at the client's pace;
  the relay can't see drain progress, so slow concurrent joiners of a full room
  each hold a copy. Resume-from-seq (SP4) is the planned fix. A protocol `ping` must be exactly
  `{\"t\":\"ping\"}`; padded pings are ignored. Both clients also cap messages
  at 1 MiB and process them serially. Android rejects an oversized declared
  frame before allocating its payload, disables compression and redirects,
  caps fragmented messages at 128 frames, and bounds every raw data/control
  frame during an initial-snapshot allowance of 10,000 frames / 54,525,952 bytes,
  lasting until `hello-ack`. This is separate from the 512-frame / 8 MiB
  waiting queue. iOS configures
  the native WebSocket task's maximum message size and rejects redirects; its
  public API handles Ping/Pong internally, so individual control frames cannot
  be included in the app-level budget. Clients rely on transport keepalive
  where possible, because a valid protocol ping still wakes the Durable Object
  and costs a `pong`.

## Retention

The relay stores, per room: a hash of the admission token, the protocol, the
room `seq` and counter `highWater`, record/byte counters, the last-activity
time, the latest sealed record per object, tombstones, and one pin per v3 actor
(public key, hour of the latest accepted hello, and latest hello epoch).
The verified announcement stays on the live socket through hibernation.
Older pins can include an exact first-seen time and a signed hello. Leave
them intact until the next strictly newer, verified hello replaces the row
and adjusts its byte charge, or until idle expiry. A continuously active
room can retain old rows indefinitely. Idle expiry swaps each pin for its
epoch floor (`epoch:<actorId>`, just the latest 16-hex epoch). Relay-only bookkeeping
rows (`tomb:<id>` delete hour, `meta:tombIndexAt`, `meta:expiredAt`,
`meta:horizonSeq`, `meta:droppedPinsSeen`, and `meta:expiring` while an
expiry pass is unfinished) and the floors are never sent to clients and never
change the record shape in snapshots. `meta:tombIndexAt` is 0 for new
rooms. Rooms from before SP1 get the hour they were first indexed. Updated
apps start only a newly generated room key at a random positive epoch.
Existing keys keep advancing. Older clients and recovery can still use
Unix minutes, which can reveal an approximate join time. Presence, chat,
and chat keys are never written to the room database.

**Provider recovery.** These timers govern active storage. Cloudflare’s
[point-in-time recovery](https://developers.cloudflare.com/durable-objects/api/sqlite-storage-api/#pitr-point-in-time-recovery-api)
covers the previous 30 days of SQL and key-value data. A disposable hosted
test recovered synthetic records even after `deleteAll()` and `deleteAlarm()`.
Restoration rewrites the same object and can undo later deletes, sequence
numbers, and replay floors. The production Worker has no restore handler.

- **No write per frame.** `meta:lastActivity` is written at most once an hour
  for joins, hellos, accepted writes, relayed presence, routed chat and
  answered pings, whenever the relay sees the last open socket go (its own
  close, the client's close, or a transport error), and by the maintenance
  alarm (daily while anyone is connected). So while devices are sending
  anything it is at most an hour behind, even if a deploy or restart then drops
  their sockets without a close callback. Rejected frames never write it, no
  frame traffic writes it more than once an hour, presence and chat cause no
  other storage write, and a failed activity write never closes a socket or
  fails a join. The last-socket-gone write is only skipped when the stored
  value is under a minute old with nothing newer pending, so a device that
  keeps reconnecting writes it once per disconnect.
- **Idle expiry.** About 7 days after the last recorded activity, with no
  socket open, the relay deletes live object records and swaps every actor pin
  for its epoch floor. It keeps the token hash, protocol, `seq` (advanced),
  `highWater`, counters, last-activity time, the bookkeeping rows, the floors
  and all tombstones, so returning devices are not rolled back, not locked out
  by the 10,000 counter window, and cannot resurrect deletes, and nobody
  holding the join code can replay another device's older session (ADR-001
  §14): a hello still has to beat the floor, which a device's next session
  always does, and that hello turns the floor back into a pin. A floor is one
  row per device counted against the room quota like the pin was, and no hello
  writes anything extra for it. These rows hold no mission content, but the
  token hash still confirms join-code guesses like the room ID does, until the
  idle purge takes them. A room that never accepted a write and has no hello
  epoch to keep (v2, or nobody said hello) is deleted entirely. One whose
  devices only shared positions or chatted keeps its floors like any other
  room and its `seq` moves to 1, otherwise a captured session's presence and
  chat would be accepted again after 7 days. A pass that fails half way has already
  advanced `seq` and stores every floor before it drops any pin; the alarm
  retries within an hour and a join in between recounts the counters.
- **Idle purge.** About 90 days after the last recorded activity (after the
  last expiry if none was ever recorded), with no socket open, the relay
  deletes everything left for the room, meta rows, tombstones and epoch floors
  included, in one atomic `deleteAll`, then its alarm. Any activity in between restarts the
  clock, and a failed purge leaves the room whole and is retried within an
  hour. A device returning after the purge finds a fresh live room at
  `seq` 0, which shipped clients report as a rollback, and if
  its counters had passed 10,000 its writes are nacked `counter-window`; it
  has to move to a new join code (SP2 clients say so plainly). In v2
  whoever connects first afterwards pins the fresh room, as before SP1. A join that
  passed its auth check just before a wipe gets 503 `Room reset during join`
  and its reconnect pins the fresh room. A room whose first join failed right
  after pinning still gets an alarm and is wiped like any drive-by room.
- **Tombstone compaction.** A tombstone is dropped once it is 30 days old and
  its author has not said `hello` for 30 days and is not connected. A v3 author
  whose pin was dropped at expiry counts as last seen at the newest hello among
  the dropped pins (one stored hour, no per-device time survives expiry); v2
  authors count as last seen at the room's last activity, so v2 tombstones only
  go once the whole room has been unused for 30 days. Current clients resend
  their own tombstones whenever a snapshot does not confirm them, so an active
  author's tombstones are kept. A departed author that does come back resends
  every compacted tombstone after `hello-ack`. Shipped clients send an unpaced
  burst that trips the rate window about once per 200. SP2 clients pace the
  resends below the relay budget; both versions store those tombstones again. A device offline for more than 30 days can resurrect an object whose
  tombstone was compacted; see ADR-001 §16.
- **Clients must not assume these rules.** Pre-SP1 relays (including older
  self-hosted ones) wipe the whole room at idle expiry and there is no in-band
  capability yet, so client behaviour that depends on this section has to be
  gated on a negotiated capability (ADR-001 §16).

## Deployed instance

The hosted v3 upgrade URL is
**`wss://tacmap-sync.christianbrooker.workers.dev/v3/connect`**.
The two compatibility paths above remain available on the same origin.
The health endpoint returns `ok` with a no-store
`X-TacMap-Relay-Release` header. A release is not deployment-verified until
that header matches `RELAY_RELEASE_ID` in `src/release.ts`; an `ok` body alone is
only a liveness check. Every change to `src/index.ts`, `src/limits.ts` or
`wrangler.jsonc` needs a new id: `test/contract.test.ts` hashes those files and
fails until `src/release.ts` carries the new hash. Every id that has shipped is
in one of two lists: ids from after the hash pin are pinned to the hash they
shipped with (`SHIPPED_RELEASES`), and the two that shipped before it
(`tacmap-sync-2.0.0-64-fifo1`, `tacmap-sync-2.1.0-sp1`) are refused outright
(`RETIRED_RELEASE_IDS`). The test fails when the current id is unpinned, when
its pinned hash differs from the current source (a new hash under an id that
already shipped), or when the id is retired. Bump the id and add the new
`{id: hash}` pair; never edit a pinned one.

Verified end-to-end against the deployed Durable Object (two-client WebSocket
test): snapshot-on-connect, peer broadcast with the opaque `ct` preserved, no
self-echo, last-write-wins (stale `v` dropped, newer `v` wins), and
store-and-forward (a late joiner receives current state in its snapshot).

## Run / deploy

```bash
cd sync
npm ci
npm run typecheck
npm test          # required Workers/Vitest protocol suite
npm run check     # wrangler deploy --dry-run — validate config + bundle (no deploy)
npm run fixtures:check   # regenerate testdata/sync_protocol_v3.json vectors and diff
npm run soak -- --spawn --route mixed --clients 8 --seconds 90 --restart-at 30,60
                  # --route fixed (default), legacy or mixed. Use synthetic data only.
npm run dev       # local: ws://127.0.0.1:8787/v3/connect
npm run deploy    # first installation only when ready to serve traffic
```

For a new self-hosted instance, use your own Cloudflare account. For an
existing instance, follow [Upgrading a 3.1 relay](#upgrading-a-31-relay).
`wrangler versions upload` stages code on Cloudflare. An explicit
`wrangler versions deploy` or `wrangler deploy` sends it live.
