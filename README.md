# ARIX CALL API

FastAPI service for ARIX CALL account registration, authenticated room tickets, WebRTC signaling relay, and opaque encrypted-message transport.

## API
- `GET /health`
- `POST /auth/register` — `arix_id`, `display_name`, `password` (10+ chars)
- `POST /auth/login`
- `GET /auth/me` — Bearer token
- `POST /rooms/ticket` — Bearer token + `{"room":"..."}`
- `WS /ws/{room}?ticket=...` — offer/answer/ice/hangup signaling
- `WS /ws/chat/{room}?token=...` — opaque ciphertext transport
- `POST /messages` and `GET /messages/{room}`

Render generates independent authentication and signaling secrets. Do not commit secrets.

## Security status
Passwords use PBKDF2-HMAC-SHA256. Room tickets are short-lived HMAC tokens. The server treats chat ciphertext as opaque and does not decrypt it. This transport is **not by itself a verified end-to-end encryption protocol**: the Android clients still need an audited identity/key-verification protocol and encrypted media integration.

## Persistence
SQLite is suitable for local development only. For production, attach a persistent disk or migrate to managed PostgreSQL before relying on message history. Push notifications require a configured push provider and Android client token registration.
