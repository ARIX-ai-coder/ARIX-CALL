# ARIX CALL

ARIX CALL is an Android Kotlin + Jetpack Compose app foundation and a FastAPI WebSocket signaling prototype under development.

## Current build: 0.2.0

- Updated Calls screen with locally generated 10-character invite codes and copy action.
- Room-code entry UI is present, but joining is intentionally disabled until authenticated signaling is connected.
- FastAPI signaling prototype with room-scoped HMAC ticket validation.
- Render Blueprint configuration in `render.yaml`.

**Not production-ready:** Android WebRTC audio/video, authenticated ARIX ID accounts, ticket issuance, connected room joining, persistent chat, LAN discovery, incoming-call notifications, secure client-side chat, and verified end-to-end encryption are not implemented and tested. Do not use this build for private conversations or real credentials.

## Signaling deployment

1. Create the Render Blueprint from `render.yaml`.
2. Set `ARIX_SIGNALING_SECRET` to a random secret of at least 32 characters in Render environment settings.
3. Deploy and check `/health`.
4. Implement an authenticated ticket-issuing service before enabling Android room joining.

The WebSocket endpoint is `/ws/{room}` and requires a short-lived room ticket in the `ticket` query parameter. Never expose the HMAC secret in the Android app or source repository. Render free services may sleep after inactivity; dependable calling also requires suitable always-on hosting and TURN infrastructure.

## Build Android

Open `android/` in Android Studio, or run:

```bash
cd android
gradle assembleDebug
```

The APK is generated at `android/app/build/outputs/apk/debug/app-debug.apk`. Every push to `main` starts the **ARIX CALL Android Build** workflow.
