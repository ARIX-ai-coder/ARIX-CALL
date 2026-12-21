# ARIX CALL

## Android build 0.8.0

- Black/gold Calls, Chats, Contacts and OFFLINE SERVER dashboard.
- Bluetooth Low Energy nearby discovery and user-selected short display-name advertising while the screen is open.
- Runtime Bluetooth permission flow and Android Bluetooth-enable prompt.
- Local ARIX ID contact book and encrypted device-local contact/message storage.
- Android network diagnostics and local message persistence.

**Offline Server limitation:** this milestone discovers nearby app devices using BLE. It does not yet implement invite/accept requests, peer-to-peer data transfer, offline message delivery, audio/video calls, or verified network E2EE. Device-local AES-GCM protects saved data at rest only. Internet calling, authenticated accounts and verified E2EE are not implemented or tested.
