# File-Sharing Scenarios — Gap Closure Report

Scope: the 23-scenario 1-to-1 / group file-sharing reference sheet, audited against the Android
client (`app/src/main`) and the Go backend (`backend/internal/groups`).

This report lists only the behaviour that was **missing or inconsistent**, what was changed, and
what is still intentionally out of scope. Existing guarantees (E2EE, 20-day ephemeral buffer,
quarantine → 3-pass scan → release, group send/reply permissions, leave/kick rotation) were
re-verified and left intact.

## Closed gaps

| Area | Previous behaviour | Fix |
| --- | --- | --- |
| Attachment ceiling | Sandbox scanner allowed **500 MB**, group policy allowed 100 MB, security-policy manager 1 GB | New `core/transfer/TransferLimits.MAX_FILE_BYTES` = 100 MB, referenced by `FileSecurityManager`, `OnDeviceMediaSecurityScanner`, `QuarantineVaultManager`, `SecurityPolicyManager`, `LocalMediaSandboxManager` and `GroupMediaPolicy` |
| Free-space guard | Required only `fileSize * 1.5` | New `StorageHeadroomPolicy` requires the stricter of `1.5x` and `fileSize + 200 MB`; `QuarantineVaultManager.hasSufficientStorage` now delegates to it, so an on-demand download cannot fill the disk mid-write |
| Single-frame corruption | One flipped bit failed chunk MAC/size checks and could stall the whole transfer | `FileChunk` now carries an `NX` magic + per-frame CRC32 (19-byte header) while still parsing legacy 13-byte frames; `ChunkIntegrityVerifier` returns `CorruptChunk(indices)` and does **not** mark the frame received |
| Repair after corruption | Whole file had to restart | New `SignalingMessage.RequestChunks` / `ACTION_REQUEST_CHUNKS`, `FileDataChannelBridge.streamChunks` re-streams only the rejected indices, receiver re-requests them, sender repairs without touching verified chunks |
| Recovery after reboot | `BOOT_COMPLETED` resumed mailbox sync only | `BootResumePlanner` gained `isResumableStatus` / `fromTransfer`; `FileTransferDao.getInterruptedTransfers`; `P2PTransferRepository.resumeInterruptedTransfersAfterBoot()` relaunches partial ephemeral downloads, expires >20-day partials, re-arms `WAITING_FOR_SENDER` pulls and flushes queued outgoing transfers from `NexaBootSyncReceiver` |
| Forwarding the same file | Re-scanned, re-scrubbed and re-copied the 100 MB payload for every recipient | `LocalMediaSandboxManager.promoteToVerifiedLocalCopy` is content-addressed (`verified/<sha256>.<ext>`); sender path consults `VaultDedupIndex` and skips scan/compress/copy on a hit, shredding the duplicate |
| Revoke media | Tombstone written, but receiver kept the cached attachment row and file | `MessageRevokePolicy` now drives both outgoing and incoming delete-for-everyone; `wipeMessageAttachmentMedia` shreds vault/thumbnail files and removes the attachment rows |
| Group R2 object lifetime | Group attachment uploaded once, but the backend never learned about the object, so the 20-day TTL and per-member download ref-count never ran | `P2PTransferRepositoryImpl` now exposes `groupMediaRegistrar` / `groupMediaDownloadConfirmer`, wired in `NexaApplication` to `GroupSyncRepository.registerGroupMediaRemote` and `confirmGroupMediaDownloadRemote`. Sender registers `objectId`/`sha256`/coarse category after upload; each member confirms on download so the backend deletes the blob when `remainingDownloads` hits zero |

## Tests added

- `app/src/test/java/com/nexa/app/FileTransferGapClosureTests.kt`
  - 100 MB ceiling identical on every transfer path
  - `fileSize + 200 MB` storage guard (and the stricter-of rule)
  - CRC32 wire round-trip, single-byte bit-flip detection, legacy 13-byte frame compatibility
  - `CorruptChunk` repair does not mark the frame received; valid resend accepted; second copy is a duplicate
  - `RequestChunks` JSON round-trip
  - boot-resume row mapping, completed-status filtering and >20-day expiry
  - content-addressed vault promotion reuses one verified file and shreds duplicates
  - coarse group-media category registration (no filename/extension leakage)

## Still out of scope (documented, not silently broken)

1. **Group peer-swarm pull after 20 days.** `GroupMediaSharingPolicy.resolveDownload` already returns
   `PeerSwarmPull(sha256, preferredPeerNxId, candidates)` once the card expires, but no repository
   consumes it yet. Today an expired group card falls back to the sender-only `SILENT_P2P_PULL`
   request path (`requestFileAgain`) instead of the multi-holder swarm. Wiring it requires a group
   card broadcast channel plus a per-member holder registry; it is a feature, not a one-line fix.
2. **In-app physical-device install.** `10BDCZ057A0008G` is not attached to ADB, so the freshly built
   APK could not be installed in this session.

All other scenarios in the sheet are covered by the existing `NexaThreeLayerFileSecurityTests`,
`NexaAdaptiveFileSecurityTests`, `TwentyDayBufferAndChunkResumeTests` and
`AdvancedEdgeCaseHardeningTests` suites.
