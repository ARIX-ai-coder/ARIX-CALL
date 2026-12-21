import asyncio
import hashlib
import hmac
import json
import os
import re
import time
from collections import defaultdict
from fastapi import FastAPI, WebSocket, WebSocketDisconnect

app = FastAPI(title="ARIX CALL Signaling", version="0.2.0")

MAX_ROOM_PEERS = int(os.getenv("MAX_ROOM_PEERS", "2"))
TOKEN_TTL_SECONDS = int(os.getenv("TOKEN_TTL_SECONDS", "600"))
SIGNALING_SECRET = os.getenv("ARIX_SIGNALING_SECRET", "")
rooms: dict[str, set[WebSocket]] = defaultdict(set)
locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)


@app.get("/health")
async def health():
    # Do not expose secrets, room names, or connected-user details here.
    return {"service": "arix-call-signaling", "status": "ok", "version": "0.2.0"}


def valid_room(room: str) -> bool:
    return bool(re.fullmatch(r"[A-Za-z0-9_-]{8,64}", room))


def valid_ticket(room: str, ticket: str) -> bool:
    """Validate room:expiry:hex-HMAC tickets minted by a trusted auth service."""
    if not SIGNALING_SECRET or len(SIGNALING_SECRET) < 32:
        return False
    try:
        ticket_room, expiry_text, supplied_sig = ticket.split(":", 2)
        expiry = int(expiry_text)
    except (ValueError, TypeError):
        return False

    now = int(time.time())
    if ticket_room != room or expiry < now or expiry > now + TOKEN_TTL_SECONDS:
        return False
    message = f"{ticket_room}:{expiry}".encode("utf-8")
    expected_sig = hmac.new(
        SIGNALING_SECRET.encode("utf-8"), message, hashlib.sha256
    ).hexdigest()
    return hmac.compare_digest(expected_sig, supplied_sig)


@app.websocket("/ws/{room}")
async def signaling(websocket: WebSocket, room: str):
    if not valid_room(room):
        await websocket.close(code=1008, reason="Invalid room code")
        return
    if not valid_ticket(room, websocket.query_params.get("ticket", "")):
        await websocket.close(code=1008, reason="Authentication required")
        return

    await websocket.accept()
    async with locks[room]:
        if len(rooms[room]) >= MAX_ROOM_PEERS:
            await websocket.send_json({"type": "error", "message": "Room is full"})
            await websocket.close(code=1008)
            return
        rooms[room].add(websocket)
        peers = list(rooms[room])

    await websocket.send_json({"type": "joined", "peers": len(peers)})
    if len(peers) == 2:
        for peer in peers:
            if peer is not websocket:
                await peer.send_json({"type": "peer_joined"})

    try:
        while True:
            message = await websocket.receive_text()
            if len(message) > 64_000:
                await websocket.send_json({"type": "error", "message": "Message too large"})
                continue
            try:
                payload = json.loads(message)
            except json.JSONDecodeError:
                await websocket.send_json({"type": "error", "message": "Invalid JSON"})
                continue

            if not isinstance(payload, dict) or payload.get("type") not in {
                "offer", "answer", "ice", "hangup", "ping"
            }:
                await websocket.send_json({"type": "error", "message": "Unsupported message type"})
                continue

            async with locks[room]:
                recipients = [peer for peer in rooms[room] if peer is not websocket]
            for peer in recipients:
                await peer.send_text(json.dumps(payload))
    except WebSocketDisconnect:
        pass
    finally:
        async with locks[room]:
            rooms[room].discard(websocket)
            remaining = list(rooms[room])
            if not rooms[room]:
                rooms.pop(room, None)
                locks.pop(room, None)
        for peer in remaining:
            try:
                await peer.send_json({"type": "peer_left"})
            except Exception:
                pass
