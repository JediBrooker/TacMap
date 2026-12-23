// Keep release metadata outside the Worker entry module. Cloudflare interprets
// every runtime export from index.ts as a handler or Durable Object class.
// /health sends the id, and a deploy only counts as verified once it matches,
// so every relay change needs a new one (README, Deployed instance).
export const RELAY_RELEASE_ID = "tacmap-sync-3.1.0-private-upgrade"
// sha256 of what that id ships: src/index.ts, src/limits.ts and wrangler.jsonc
// (test/contract.test.ts recomputes it). once it goes stale the suite fails,
// which is the reminder to move the id above as well
export const RELAY_RELEASE_SOURCE_SHA256 = "b0ada58262cb50b2df98b1ce1b3102095526300980837d9ce64f8c2bba106c5c"
