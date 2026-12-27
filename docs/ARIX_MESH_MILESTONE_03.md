# ARIX CALL — Offline Mesh Milestone 3

Status: design and implementation plan. This document does not claim that BLE GATT transport or post-quantum E2EE is implemented.

## Goal

Move from BLE beacon discovery to a real, testable nearby data path while preserving the existing authenticated Nearby Connections path as the fallback.

## Current verified baseline

- BLE advertising/scanning discovers short-lived random node tokens and capability bits.
- BLE beacons do not contain account UIDs, profile names, keys, or messages.
- BLE discovery is currently discovery-only. It is not a GATT data channel.
- Text and public-room data still use the existing authenticated Nearby Connections transport.
- CI for the latest main commit completed successfully; this is a build/check result, not a two-device radio test.

## Work packages

### M3.1 — BLE runtime and lifecycle hardening
- Check Bluetooth adapter state and runtime permissions before starting.
- Make start/stop idempotent, including stop-during-start and permission-revoked cases.
- Ensure callbacks cannot update a disposed screen.
- Verify scan expiry and duplicate beacon handling.
- Add structured status/error codes for unsupported hardware, disabled Bluetooth, permission denial, and radio busy.

### M3.2 — GATT transport foundation
- Add a dedicated GATT service and a single bounded data characteristic.
- Implement client and server connection lifecycle with explicit timeout and disconnect handling.
- Negotiate MTU when supported; otherwise use conservative fragmentation.
- Add bounded reassembly, message identifiers, sequence numbers, duplicate suppression, and strict frame-size limits.
- Never put account UID, display name, or cryptographic secrets in advertisements.

### M3.3 — Secure payload boundary
- Treat BLE/GATT as an untrusted transport.
- Send only ciphertext produced by the established ARIX/libsignal session layer.
- Authenticate peer identity at the messaging layer; BLE pairing or a nearby radio connection alone is not proof of account identity.
- Do not invent a custom cipher, key exchange, or ratchet.
- Keep public-room traffic explicitly labelled public and separate from private E2EE messages.

### M3.4 — Reliability and persistence
- Add a bounded outgoing queue with retry/backoff and expiry.
- Persist message IDs and delivery state so app restarts do not silently duplicate messages.
- Add acknowledgement states: queued, sent-to-peer, received, and failed.
- Apply limits to queue size, message size, and retry duration.

### M3.5 — Test gates
- Unit tests: frame encoding/decoding, malformed frames, oversized payloads, fragmentation/reassembly, duplicate and out-of-order frames.
- Instrumented tests: GATT server/client lifecycle, permission denial, Bluetooth disabled, disconnect/reconnect.
- Two-physical-device tests: discovery, connection, message delivery, background/foreground transition, and recovery after radio loss.
- Security review before calling the path end-to-end encrypted.

## SPQR reference decision

Signal's Sparse Post-Quantum Ratchet is a Rust crate that provides message-key material for a messaging protocol; it is not a drop-in chat stack. Its repository declares AGPL-3.0-only and uses a Rust toolchain/dependency stack that needs a separate Android integration and licensing review. Do not copy its source into ARIX CALL or claim post-quantum protection until a compliant integration is designed, built, and independently tested.

For now:
1. Keep the current libsignal-based classical session path as the only enabled private-message crypto path.
2. Evaluate whether the selected libsignal Android release exposes a supported SPQR-capable API.
3. If not, prototype a separately isolated Rust/JNI integration only after checking license obligations, ABI/build support, state persistence, and interoperability.
4. Keep post-quantum mode disabled until both endpoints negotiate it and test vectors/interoperability pass.

## Definition of done

- GATT transfer works between at least two physical Android devices.
- Private payloads are encrypted and authenticated by the established session layer before transport.
- No message is displayed as delivered without a peer acknowledgement.
- CI passes unit and Android build checks.
- Security and two-device test results are recorded separately from CI results.

## Explicit non-goals for this milestone

- No claim of full Bluetooth mesh routing.
- No claim of offline audio/video calls.
- No claim of post-quantum E2EE.
- No APK release until CI and the required device tests pass.
