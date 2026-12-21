# ARIX CALL

Android Kotlin + Jetpack Compose app foundation and FastAPI WebSocket signaling prototype.

## Current Android build: 0.3.0

- Black/gold Calls, Chats and Contacts navigation.
- Local 10-character invite-code generation and copy action.
- Room-code entry UI; joining remains disabled until authenticated signaling is connected.
- User-initiated Android microphone and camera permission requests.
- Permission state is shown in the Calls screen.

**Important:** Camera/microphone permission is not media capture. WebRTC audio/video, authenticated accounts, ticket issuance, connected room joining, persistent chat, LAN discovery, incoming-call notifications, secure chat and verified end-to-end encryption are not implemented and tested. Do not use this build for private conversations or real credentials.

## Signaling deployment

The Render Blueprint is in `render.yaml`. Set `ARIX_SIGNALING_SECRET` to a random secret of at least 32 characters in Render environment settings. Never put the secret in Android or source control. The WebSocket endpoint requires a short-lived room ticket; a secure authenticated ticket issuer is still required.

## Build Android

```bash
cd android
gradle assembleDebug
```

APK output: `android/app/build/outputs/apk/debug/app-debug.apk`.
