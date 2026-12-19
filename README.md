# ARIX CALL — Full-stack development source (foundation build)

This repository is a development foundation, not a production-ready secure messenger.
It contains:
- Android native app shell (Kotlin)
- FastAPI WebSocket signaling service for 1:1 WebRTC call negotiation
- Configurable STUN/TURN settings
- Explicit security notes and deployment configuration

Not yet production-complete:
- authenticated ARIX ID accounts and persistent chat
- Signal Protocol / MLS integration and audited media E2EE identity binding
- production TURN deployment and TLS domain
- LAN discovery and LAN-only signaling
- background incoming-call service and push notifications
- two-device interoperability and security testing

Do not use real passwords or sensitive conversations with this development build.

## Backend quick start
```bash
cd server
python -m venv .venv
# activate the virtual environment
pip install -r requirements.txt
cp .env.example .env
uvicorn app.main:app --host 0.0.0.0 --port 8000
```
For internet use, put the backend behind HTTPS/WSS and configure a real TURN server.
Do not expose the development server directly to the public internet.

## Android
Open `android/` in Android Studio, sync Gradle and build the debug APK.
Set `CALL_SIGNALING_URL` in `android/app/build.gradle.kts` to your secure `wss://` endpoint.
The default development URL is intentionally localhost and will not work from another phone.

## Important encryption distinction
WebRTC uses DTLS-SRTP to protect media transport. In a direct peer-to-peer call this protects media between endpoints; a TURN server relays encrypted packets. This alone does not implement a complete verified E2EE product: signaling identity authentication, key verification, secure chat encryption, multi-device key management and independent security review are still required. Never label this source production E2EE.
