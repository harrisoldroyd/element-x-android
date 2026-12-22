# Element XX shared settings sync contract

This is the wire contract between Element X Android and Element XX Desktop for syncing the
fork-local appearance, pinned-room order and manual agent overrides. It is implemented by
`libraries/hxsettings/api` on Android; desktop has its own equivalent implementation.

## Transport

Three **separate global (unencrypted) Matrix account-data events**:

| Event type | Content |
| --- | --- |
| `io.harris.elementxx.appearance` | Colours and message bubble radius |
| `io.harris.elementxx.pins` | Ordered pinned room IDs with tombstones |
| `io.harris.elementxx.agent_overrides` | Manual AI-agent room overrides with tombstones |

Keeping the sections separate means a write to one section cannot clobber another section, since
Matrix account data has no compare-and-swap. All documents are JSON objects with `"schema": 1`.
Readers must reject malformed JSON or `schema > 1` and **must not overwrite** such an event.

### Envelope, stamps and merge rules

Every written value is a last-writer-wins register carrying a stamp:

```json
[17, "a3f19c02"]
```

- Element 0: non-negative integer Lamport counter, bounded by the JS safe-integer limit
  `9007199254740991`.
- Element 1: stable ASCII writer ID, 1-64 characters `[0-9A-Za-z-]`, generated once per
  account/local store and persisted. Android uses 32 lowercase hex characters; desktop uses 16.
- Ordering: higher counter wins; equal counter compares writer IDs lexicographically by ASCII
  code point. (For a defensive tie with identical stamps, implementations resolve deterministically
  by value: boolean `true` > `false` > `null`, otherwise lexicographically greater encoded value.
  This state should never be produced by correct writers.)
- Writers use `max(persisted local clock, max counter in local and remote documents) + 1`.
- A missing field/room entry means "never written". An explicit `null` value (or pin
  `present: false`) is a tombstone that participates in LWW and must be preserved.
- Merge is commutative, associative and idempotent. Unknown fields inside `schema: 1` are ignored;
  breaking changes require a new schema number.

### `io.harris.elementxx.appearance`

```json
{
  "schema": 1,
  "accentColor": { "value": "#0DBD8B", "stamp": [4, "a3f19c02"] },
  "sentBubbleColor": { "value": "#E0453C", "stamp": [5, "a3f19c02"] },
  "receivedBubbleColor": { "value": null, "stamp": [6, "a3f19c02"] },
  "bubbleRadius": { "value": 12, "stamp": [7, "a3f19c02"] }
}
```

- Colour values are canonical uppercase `#RRGGBB` strings. `null` means use the app/theme default.
- Radius is a finite number clamped to `[0, 24]` on read and before write. Missing/null radius
  means default `12`. Resetting radius writes `12` with a fresh stamp.
- Invalid colour strings are ignored by UI but retained in the document/stamp; readers do not
  delete an existing stamped item just because its value is not renderable.

### `io.harris.elementxx.pins`

```json
{
  "schema": 1,
  "pins": {
    "!abc:example.org": { "present": true, "stamp": [1, "a3f19c02"] },
    "!def:example.org": { "present": false, "stamp": [3, "a3f19c02"] }
  }
}
```

- `present: true` = pinned; `present: false` = unpin tombstone.
- Merge per room ID; never drop tombstones.
- Live pins are sorted ascending by stamp `(counter, writerId)`, with room ID as a deterministic
  final tie-breaker. Pinning/re-pinning writes a fresh stamp and appends to the end.
- Concurrent pins of different rooms union; concurrent pin/unpin of the same room resolves by stamp.
- No single ordered array is uploaded, so concurrent pin actions cannot overwrite each other.
- Manual reordering, if added later, uses schema 2 with fractional order keys; do not overload the
  pin stamp.

### `io.harris.elementxx.agent_overrides`

```json
{
  "schema": 1,
  "overrides": {
    "!abc:example.org": { "value": true, "stamp": [1, "a3f19c02"] },
    "!def:example.org": { "value": false, "stamp": [2, "a3f19c02"] },
    "!ghi:example.org": { "value": null, "stamp": [3, "a3f19c02"] }
  }
}
```

- `true` = force AI agent; `false` = force not an AI agent; `null` = explicit clear-override
  tombstone (fall back to local detection).
- Missing room ID means no entry; a null entry has a stamp and wins over older true/false entries.
- Detection caches, negative-resolution TTLs and `io.harris.agent` profile responses are derived
  local data and never uploaded.

## Local state, offline edits and sync algorithm

Per account (user ID), persist the three local documents, writer ID, per-document Lamport clock,
dirty flags and pending-echo metadata. Local edits:

1. Stamp and persist the document atomically, updating flows immediately (works offline).
2. Mark the document dirty; clear any previous pending-echo marker for that document.
3. Never rely on the homeserver/SDK echoing writes back to local storage.

For each document, serialized per account:

1. Wait for remote state to be known (Android: initial sync `RoomListService.State.Running` /
   `isInitialSyncDone`; desktop: account ready/direct fetch). Never treat an unready `null` as
   "remote absent".
2. Read the remote event. Malformed or newer schema: log/surface error, **do not overwrite**, keep
   local pending state.
3. Merge remote and local (plus unresolved migration input, see below); persist the merged local
   document, dirty flag and bumped local clock past all seen stamps **before** any upload, so
   cancellation during upload cannot lose migration stamps or reuse a counter. Network I/O must
   not hold the local-state lock; reconcile against the latest local snapshot after network calls.
4. If a pending upload marker exists and the remote cache still equals the pre-upload snapshot
   within the echo grace period, wait for the echo instead of blindly re-uploading. A changed remote
   snapshot, a dominating remote document, or an expired grace period clears the marker and
   proceeds to merge/repair.
5. If the merged document differs from remote, upload it, then persist a separate checkpoint:
   mark dirty false and record a pending echo marker (canonical content + pre-upload remote
   snapshot) only if no newer local edit replaced the uploaded document. If the write fails, keep
   dirty and retry on foreground/network/backoff.
6. If remote already contains the merged state, clear dirty. If remote later loses local stamps,
   merging local with that snapshot yields the repair document and re-uploads it.

Without server CAS, concurrent writes can transiently overwrite the other writer; merge-and-repair
on the next sync converges once a device holding both states writes the merged document. Do not
promise atomic multi-device writes.

## Initial migration from device-global legacy storage

Legacy preferences are device-global and unattributable:

- Android: SharedPreferences `element_xx_customisation` (colors stored as ARGB longs, radius float),
  `element_xx_pins` (`pinned_room_ids_ordered` newline-separated, or legacy unordered set
  `pinned_room_ids`), `element_xx_agents` (`manual_ai_rooms`, `manual_not_ai_rooms` sets).
- Desktop: device-level appearance settings, `localStorage["element_xx_agents"]` manual sets, and
  its `element_xx_pins` local pins store.

Rules:

1. **Ownership**: use the latest session when present; if there is no session, leave legacy data
   unclaimed for the first account that signs in. Persist a global claim marker (`owner`, `copied`)
   before copying. Only the owner account imports; other accounts start from remote/defaults.
   A session-storage lookup failure must fail closed (do not authorize a claim) and retry ownership
   resolution later; it is distinct from a successful “no session” lookup.
2. **Copy durable then clear**: copy legacy values into the owner's per-account pending migration
   state, persist it durably, durably mark the claim copied, then remove legacy keys. Commit/write
   failures must retain both the legacy keys and an uncopied claim so the import retries. Keep local
   pending state if upload must wait for connectivity. On crash, the owner can safely resume; other
   accounts never import and only clean up after `copied=true`.
3. **Conversion**: appearance ARGB/hex → `#RRGGBB`, radius clamped. Ordered pins keep their order;
   unordered legacy pins wait for room-list display order (`orderLegacyPinsAfterMigration`) before
   conversion to stamped entries; remember the displayed room order so resolution occurs regardless
   of whether room summaries or legacy import arrive first. Agent overrides: `manual_ai_rooms` → true,
   `manual_not_ai_rooms` → false; if both contain a room, `true` wins (manual-AI precedence).
   Detection cache is not migrated/uploaded.
4. **Remote conflict**: remote wins wherever it has a field/room entry, including null/false
   tombstones. Legacy fills only fields/rooms absent from remote (and absent from post-upgrade
   local edits); legacy pins append in legacy order after the merged max stamp. Upload only if
   legacy filled something. If remote is confirmed absent, create/upload the migrated document.
5. Never copy legacy pins or manual room-ID overrides to every account: that would leak room IDs
   into another account's homeserver account data.

## Android implementation notes and limitations

- `MatrixClient.getAccountData` reads the Rust SDK local state store; `setAccountData` sends a
  direct HTTP request and is not queued offline. The repository owns local write-through, dirty
  flags and retries.
- The pinned Android SDK only exposes `observeAccountDataEvent` for six built-in event types, so
  custom `io.harris.elementxx.*` events cannot be observed live. Android polls the cached local SDK
  store while the app is foregrounded and connected (plus immediate triggers on initial sync,
  foreground/network transitions, sync-state changes and local pending writes). This is local read
  traffic, no extra network requests.
- `RustRoomListService` enables sliding sync's global account-data extension. Android waits for
  initial sync completion before treating `null` as absent. There is no direct `fetchAccountData`
  FFI binding today; adding custom-event observation and direct fetch requires matrix-rust-sdk FFI
  changes.
- Android provides one repository per Matrix user ID (`SessionScope` binding), a sync coordinator
  attached/detached with `MatrixSessionCache`, and an active-account appearance view for root
  theme/activities/notifications. OS notification channel colour remains global; per-notification
  colour uses the notification's account store.
- Desktop should use `setAccountDataRaw` (or an equivalent queued write) and subtract its own
  pre-upload snapshot for echo tracking; subscribe to `ClientEvent.AccountData` for live remote
  merges.
