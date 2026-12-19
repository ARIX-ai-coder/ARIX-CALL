import asyncio
import json
import os
import re
from collections import defaultdict
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware

app = FastAPI(title="ARIX CALL Signaling", version="0.1.0")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],  # Restrict to the official ARIX CALL origins before deployment.
    allow_credentials=False,
    allow_methods=["GET"],
    allow_headers=["*"],
)

MAX_ROOM_PEERS = int(os.getenv("MAX_ROOM_PEERS", "2"))
rooms: dict[str, set[WebSocket]] = defaultdict(set)
locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)

@app.get("/health")
async def health():
    return {"service": "arix-call-signaling", "status": "ok", "version": "0.1.0"}

def valid_room(room: str) -> bool:
    return bool(re.fullmatch(r"[A-Za-z0-9_-]{8,64}", room))

@app.websocket("/ws/{room}")
async def signaling(websocket: WebSocket, room: str):
    if not valid_room(room):
        await websocket.close(code=1008, reason="Invalid room code")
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

            # Relay only the WebRTC signaling envelope. Never trust this unauthenticated
            # development endpoint for identity, authorization, or production E2EE.
            if payload.get("type") not in {"offer", "answer", "ice", "hangup", "ping"}:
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
