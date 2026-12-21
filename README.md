# ARIX CALL

Android Kotlin + Jetpack Compose app foundation and FastAPI WebSocket signaling prototype.

## Current Android build: 0.5.0

- Black/gold Calls, Chats and Contacts navigation.
- Local 10-character invite-code generation and copy action.
- User-initiated microphone and camera permission requests.
- Local ARIX ID contact book: add, duplicate validation, list and delete.
- Live Android network diagnostics for offline, Wi-Fi, mobile-data and unverified internet states.

The network panel reports Android connectivity only. It does not prove that the ARIX signaling server is reachable. Local contacts are not verified ARIX accounts.

**Not production-ready:** WebRTC audio/video, authenticated accounts, ticket issuance, connected room joining, persistent/network chat, LAN discovery, incoming-call notifications, secure chat and verified end-to-end encryption are not implemented and tested. Do not use this build for private conversations or real credentials.

## Signaling deployment

The Render Blueprint is in `render.yaml`. Set `ARIX_SIGNALING_SECRET` to a random secret of at least 32 characters in Render environment settings. Never put the secret in Android or source control. The WebSocket endpoint requires a short-lived room ticket; a secure authenticated ticket issuer is still required.

## Build Android

```bash
cd android
gradle assembleDebug
```

APK output: `android/app/build/outputs/apk/debug/app-debug.apk`.
