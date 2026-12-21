# ARIX CALL

ARIX CALL is an Android application foundation with a small FastAPI WebSocket signaling prototype.

## Current status

- Android Kotlin + Jetpack Compose app shell
- GitHub Actions workflow to build and publish a debug APK artifact
- FastAPI WebSocket signaling prototype in `main.py`

**Important:** This is not yet a working calling or messaging app. The current Android screen is a UI foundation. WebRTC calling, chat persistence, authenticated ARIX ID accounts, LAN discovery, incoming-call notifications and verified end-to-end encryption have not been implemented or tested. Do not use this build for private conversations or real credentials.

## Build the Android app

Open the `android/` folder in Android Studio, or run:

```bash
cd android
gradle assembleDebug
```

The APK is generated at:

`android/app/build/outputs/apk/debug/app-debug.apk`

Every push to `main` also starts the **ARIX CALL Android Build** GitHub Actions workflow. Download the APK from the successful run's **Artifacts** section.

## Run the signaling prototype

From the repository root:

```bash
python -m venv .venv
# Activate the virtual environment, then:
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8000
```

The health endpoint is `/health`. The WebSocket endpoint is `/ws/{room}`. Use HTTPS/WSS and a properly configured TURN service before any internet deployment. The current server is an unauthenticated development prototype and must not be exposed publicly as a production service.

## Security notes

WebRTC's DTLS-SRTP protects media transport, but that alone does not establish a complete verified E2EE product. Identity authentication, key verification, secure chat encryption, multi-device key management and independent security review are still required.
