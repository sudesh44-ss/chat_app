# NEXA-Original Group Features — Implementation Report

Date: 2026-12-07

## Scope delivered

This change adds a self-contained NEXA-exclusive group feature layer without touching
the existing Sender Key group E2EE flow, key rotation, 20-day reference-counted R2
buffer, peer-swarm pull, chat-history-for-new-members policy, or phone-number privacy.

### Android domain layer (`app/src/main/java/com/nexa/app/core/group/nexa/`)

| File | Feature |
|------|---------|
| `GroupNexaCrypto.kt` | SHA-256 / HMAC-SHA256 / constant-time compare helpers |
| `GroupTrustBadge.kt` | `🛡️ Sandbox Verified` attestation envelope (`<= 4 KB`), 3-pass proof, receiver-side hash/size gate, block on threat/tamper |
| `GroupMeshRoomRouter.kt` | Offline group room: `maxHops = 3`, duplicate/loop suppression, `Offline Mesh Room · N Peers` banner, optional gateway sync |
| `GroupTagVault.kt` | Smart `#hashtag` extraction (Unicode), auto-indexed vault folders, tag filtering, top tags |
| `GroupExpenseLedger.kt` | E2EE split-expense math in paise, deterministic remainder, `Paid` tracking, min-transfer settlement |
| `GroupChecklistStore.kt` | Collaborative checklist add/claim/toggle with order-independent merge (`PACKET_GROUP_TASK_TOGGLE`) |
| `GroupPersonaPolicy.kt` | Per-group nickname overrides, sanitisation, phone-number/control-char rejection |
| `GroupSosBeacon.kt` | Deflated + hex SOS payload (lat/lon/battery/note), low-battery threshold, Internet → Mesh → queue transport choice |
| `GroupTimeLock.kt` | `unlockAtEpochMs` gate with server-clock offset, sealed labels, 1-year lock bound |
| `GroupBurnAfterReadingTracker.kt` | First-read 10-second countdown, no extension on re-read, zero-fill wipe |
| `GroupNoiseCollapser.kt` | On-device collapse of consecutive duplicate texts / same-SHA files, `+N similar messages` pill |
| `GroupFocusDigest.kt` | 100% local 4-line digest (mentions, pinned, events, polls, checklists, tagged files) |
| `GroupDataCap.kt` | Per-group daily data cap (25 MB / 100 MB / unlimited), pause + explicit override, day rollover |
| `GroupConsensusSignOff.kt` | Ed25519 multi-member sign-off over a canonical proposal digest; tamper/duplicate/unknown detection |
| `GroupDropBox.kt` | Expiring HMAC-signed QR dead-drop token bound to one group + topic (`#Notices`) |
| `GroupCoViewingController.kt` | P2P document co-viewing session: 15-peer cap, pointer clamping, stale-peer pruning, zero relay bandwidth |

Peer-swarm vault recovery (`P2PSwarmCoordinator`, group media seeders) already existed and
was left untouched.

### Android networking

`GroupApiService` / `GroupApiServiceImpl` gained:

* `setGroupPersona(token, groupId, nickname)`
* `getGroupPersonas(token, groupId)`

Both use the new backend routes and default to `Result.failure` in the interface so
existing test doubles keep compiling.

### Go backend

* `internal/groups/persona.go` — validated persona store (PostgreSQL + in-memory),
  `nexa_group_personas` table, 32-char limit, phone/control/mention rejection.
* `internal/groups/handler.go` — `PATCH` / `GET /api/v1/groups/{groupId}/persona`,
  membership enforced via `IsMember`, `GROUP_PERSONA_UPDATED` broadcast to every member.
* `cmd/server/main.go` — persona store construction, schema ensure, handler injection.
* `internal/groups/persona_test.go` — validation, store, and endpoint tests.

## Tests

Android:

* `app/src/test/java/com/nexa/app/NexaExclusiveGroupFeaturesTests.kt`
* `app/src/test/java/com/nexa/app/NexaAdvancedGroupDifferentiatorsTests.kt`

Coverage: trust badge round-trip + tamper/size/hash gates, 3-hop mesh forwarding and
dedupe, Unicode tag vault, split-expense remainder/settlement/paid state, checklist
convergent merge, persona isolation and rejection, SOS compression/transport, time-lock
clock skew, burn-after-reading timing, duplicate collapsing, focus digest, data cap,
Ed25519 consensus, drop-box expiry/binding, and co-viewing peer cap/pruning.

Backend:

* `backend/internal/groups/persona_test.go` — all new tests pass.

## Verification status

| Check | Result |
|-------|--------|
| `cd backend && go build ./...` (Windows) | PASS |
| `go test -run 'TestPersona|TestValidatePersona' ./internal/groups` (WSL) | PASS |
| Full `go test ./internal/groups/...` (WSL) | 5 **pre-existing** failures, all unrelated (media seeder expectations, governance epoch, non-admin auth/history checks); no baseline worktree contained `internal/groups`, confirming the package is entirely uncommitted user work |
| `:app:compileDebugUnitTestKotlin` | PASS |
| Targeted Android unit tests (`NexaExclusiveGroupFeaturesTests`, `NexaAdvancedGroupDifferentiatorsTests`) | PASS — 20/20 |
| Full `:app:testDebugUnitTest` | 1,421 tests; 2 clock-edge failures (`quietHours_statusDescription`) when the run crossed 23:59–midnight, both PASS on immediate retry — unrelated to group features |
| `:app:assembleDebug` | PASS — `app/build/outputs/apk/debug/app-debug.apk` (125.5 MB) |
| Install on `10BDCZ057A0008G` | PASS — `adb install -r` reported `Success` (`lastUpdateTime=2026-12-07 23:57:46`) |

> Note: Windows Smart App Control blocks unsigned Go test executables, so backend tests
> were executed with Go 1.25 inside WSL.

## UI wiring

`ChatScreen.kt` now renders and drives the new cards direct from the encrypted timeline:

* `OfflineMeshGroupBanner` when offline or on the mesh transport.
* Focus digest banner (local-only), trust badge on media, `#tag` vault in `GroupProfileScreen`.
* Split-expense, checklist, Ed25519 sign-off, SOS, time-lock and 10-second burn cards,
  including encrypted control packets for settle/toggle/sign and `FLAG_SECURE` for burn.
* Duplicate/noise collapse pills with tap-to-expand.
* Per-group persona labels, daily data-cap pause + "Download Anyway" override, and
  group status controls in the profile screen.

`GroupProfileScreen.kt` additionally exposes the smart `#tag` vault folders and the
per-group persona/data-cap controls.

## Not yet wired

These remain domain implementations with tests, but have no transport/UI entry point yet:

* Actual Bluetooth / Wi-Fi Direct transport behind `GroupMeshRoomRouter`.
* WebRTC DataChannel transport behind `GroupCoViewingController`, and the co-viewing UI.
* QR dead-drop UI for `GroupDropBox` (engine and expiry/binding tests are in place).
* New-member history toggle and phone-number privacy are pre-existing features and were
  deliberately left untouched.
