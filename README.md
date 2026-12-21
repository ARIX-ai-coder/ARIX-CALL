# ARIX CALL

ARIX CALL is an Android Kotlin + Jetpack Compose app foundation and a FastAPI WebSocket signaling service under development.

## Current status

- Android app shell and GitHub Actions debug-APK workflow.
- FastAPI signaling prototype with room-scoped HMAC ticket validation.
- Render Blueprint configuration in `render.yaml`.

**Not production-ready yet:** Android WebRTC audio/video, chat storage, authenticated ARIX ID accounts, ticket issuance, LAN discovery, incoming-call notifications, secure client-side chat, and verified end-to-end encryption are not yet implemented and tested. Do not use this build for private conversations or real credentials.

## Deploy the signaling service on Render

1. Connect the GitHub repository to Render and create a Blueprint from `render.yaml`.
2. Set `ARIX_SIGNALING_SECRET` to a randomly generated secret of at least 32 characters in the Render environment.
3. Deploy and check the `/health` endpoint.

The WebSocket endpoint is `/ws/{room}` and requires a short-lived room ticket in the `ticket` query parameter. Tickets use the format `room:expiry:signature`, where the signature is HMAC-SHA256 over `room:expiry` using `ARIX_SIGNALING_SECRET`. Ticket issuance must be added to the authenticated account service; do not expose the secret in the Android app or source repository.

The Render free plan may sleep after inactivity. Use a suitable paid service for dependable always-on calling infrastructure. A TURN service is also required for reliable calls across restrictive networks.

## Build Android

Open `android/` in Android Studio, or run:

```bash
cd android
gradle assembleDebug
```

The APK is generated at `android/app/build/outputs/apk/debug/app-debug.apk`. Every push to `main` starts the **ARIX CALL Android Build** GitHub Actions workflow. Download the APK from a successful run's Artifacts section.

## Security notes

WebRTC DTLS-SRTP protects media in transit, but does not by itself establish verified end-to-end encryption. ARIX CALL must implement authenticated identity/key verification, client-side chat encryption, secure key storage and recovery, multi-device handling, and independent security review before claiming verified E2EE.
