# ARIX BLE Signal Mesh — Milestone 04

## Implemented foundations

- Signal Protocol binary encrypt/decrypt APIs protect arbitrary mesh frame bytes.
- `ArixSignalMeshChannelFactory` binds reliable mesh DATA and ACK frames to the per-contact Signal session.
- `ArixSignalBleMeshLink` provides a single-peer API for encrypted text send, GATT packet chunk reassembly, authenticated receive, ACK/retry, and disconnect cleanup.
- Channel creation now requires a locally pinned peer identity and an existing device-1 Signal session.
- The session-readiness check is serialized on the same monitor used by Signal client operations.

## Not yet integrated into Offline Server UI

The current `OfflineServerScreen` still treats GATT callbacks as diagnostics and intentionally does not pass received GATT bytes to `ArixSignalBleMeshLink`. The link class is a reusable coordinator, not a completed UI integration.

Before enabling chat in the UI, both phones need:
1. Accepted ARIX contact relationship.
2. Independently compared Signal identity fingerprints and pinned identity keys.
3. Established Signal session for the exact peer UID.
4. A peer UID-to-GATT-connection binding on both central and peripheral roles.
5. Per-peer link lifecycle cleanup on disconnect, reject, contact removal, or identity change.

## Required two-device validation

- Verify both devices show the same independently compared identity fingerprint.
- Send text in both directions over GATT; verify only authenticated plaintext reaches chat.
- Reject tampered, malformed, replayed, and wrong-peer packets.
- Confirm ACK/retry after a dropped packet and no delivery after session revocation.
- Reconnect and verify stale partial packets and old session state are not reused.

## Security status

This milestone does not claim production-ready BLE E2EE. No plaintext fallback is provided by the link coordinator, but the current Offline Server UI is not yet wired to it. One-phone CI cannot validate real BLE interoperability or two-device identity verification.
