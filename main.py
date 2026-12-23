import asyncio
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import time
from collections import defaultdict
from typing import Any

from fastapi import FastAPI, HTTPException, WebSocket, WebSocketDisconnect, Depends, Header
from pydantic import BaseModel, Field

app = FastAPI(title="ARIX CALL API", version="0.3.0")
DB_PATH = os.getenv("ARIX_DB_PATH", "/var/data/arix_call.db")
JWT_SECRET = os.getenv("ARIX_AUTH_SECRET", "")
SIGNALING_SECRET = os.getenv("ARIX_SIGNALING_SECRET", "")
TOKEN_TTL = int(os.getenv("TOKEN_TTL_SECONDS", "600"))
MAX_ROOM_PEERS = 2
rooms: dict[str, set[WebSocket]] = defaultdict(set)
locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)
chat_rooms: dict[str, set[WebSocket]] = defaultdict(set)
chat_locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)

def db():
    os.makedirs(os.path.dirname(DB_PATH) or ".", exist_ok=True)
    con = sqlite3.connect(DB_PATH)
    con.row_factory = sqlite3.Row
    return con

@app.on_event("startup")
def init_db():
    with db() as con:
        con.execute("""CREATE TABLE IF NOT EXISTS users(
          id TEXT PRIMARY KEY, arix_id TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL,
          salt TEXT NOT NULL, password_hash TEXT NOT NULL, created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS messages(
          id TEXT PRIMARY KEY, room TEXT NOT NULL, sender TEXT NOT NULL,
          ciphertext TEXT NOT NULL, created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS conversations(
          room TEXT PRIMARY KEY, user_a TEXT NOT NULL, user_b TEXT NOT NULL,
          created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS chat_messages(
          id TEXT PRIMARY KEY, room TEXT NOT NULL, sender TEXT NOT NULL,
          body TEXT NOT NULL, created_at INTEGER NOT NULL)""")

def b64e(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()

def b64d(value: str) -> bytes:
    return base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))

def password_hash(password: str, salt: bytes) -> str:
    return b64e(hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 310000))

def issue_token(user_id: str) -> str:
    if len(JWT_SECRET) < 32:
        raise HTTPException(503, "Authentication service is not configured")
    now = int(time.time())
    head = b64e(b'{"alg":"HS256","typ":"JWT"}')
    body = b64e(json.dumps({"sub": user_id, "iat": now, "exp": now + 86400}, separators=(",", ":")).encode())
    msg = f"{head}.{body}".encode()
    sig = b64e(hmac.new(JWT_SECRET.encode(), msg, hashlib.sha256).digest())
    return f"{head}.{body}.{sig}"

def verify_token(token: str) -> str:
    try:
        head, body, sig = token.split(".")
        expected = b64e(hmac.new(JWT_SECRET.encode(), f"{head}.{body}".encode(), hashlib.sha256).digest())
        if not hmac.compare_digest(expected, sig):
            raise ValueError()
        data = json.loads(b64d(body))
        if int(data["exp"]) < int(time.time()):
            raise ValueError()
        return str(data["sub"])
    except Exception:
        raise HTTPException(401, "Invalid or expired access token")

def current_user(authorization: str | None = Header(default=None)) -> dict[str, Any]:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(401, "Bearer token required")
    user_id = verify_token(authorization[7:])
    with db() as con:
        row = con.execute("SELECT id, arix_id, display_name, created_at FROM users WHERE id=?", (user_id,)).fetchone()
    if row is None:
        raise HTTPException(401, "Account not found")
    return dict(row)

class Register(BaseModel):
    arix_id: str = Field(min_length=3, max_length=40, pattern=r"^[A-Za-z0-9._-]+$")
    display_name: str = Field(min_length=1, max_length=32)
    password: str = Field(min_length=10, max_length=128)

class Login(BaseModel):
    arix_id: str = Field(min_length=3, max_length=40)
    password: str = Field(min_length=10, max_length=128)

class RoomRequest(BaseModel):
    room: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")

class EncryptedMessage(BaseModel):
    room: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    ciphertext: str = Field(min_length=16, max_length=12000)

class OpenChat(BaseModel):
    peer_arix_id: str = Field(min_length=3, max_length=40, pattern=r"^[A-Za-z0-9._-]+$")

@app.get("/health")
def health():
    return {"service": "arix-call-api", "status": "ok", "version": "0.3.0"}

@app.post("/auth/register")
def register(data: Register):
    salt = secrets.token_bytes(16)
    user_id = secrets.token_urlsafe(18)
    arix_id = data.arix_id.lower()
    with db() as con:
        try:
            con.execute("INSERT INTO users VALUES(?,?,?,?,?,?)",
                (user_id, arix_id, data.display_name.strip(), b64e(salt),
                 password_hash(data.password, salt), int(time.time())))
        except sqlite3.IntegrityError:
            raise HTTPException(409, "ARIX ID already registered")
    return {"access_token": issue_token(user_id), "token_type": "bearer",
            "user": {"id": user_id, "arix_id": arix_id, "display_name": data.display_name.strip()}}

@app.post("/auth/login")
def login(data: Login):
    with db() as con:
        row = con.execute("SELECT * FROM users WHERE arix_id=?", (data.arix_id.lower(),)).fetchone()
    if row is None:
        raise HTTPException(401, "Invalid ARIX ID or password")
    salt = b64d(row["salt"])
    if not hmac.compare_digest(password_hash(data.password, salt), row["password_hash"]):
        raise HTTPException(401, "Invalid ARIX ID or password")
    return {"access_token": issue_token(row["id"]), "token_type": "bearer",
            "user": {"id": row["id"], "arix_id": row["arix_id"], "display_name": row["display_name"]}}

@app.get("/auth/me")
def me(user=Depends(current_user)):
    return {"user": user}

def make_ticket(room: str, user_id: str) -> str:
    if len(SIGNALING_SECRET) < 32:
        raise HTTPException(503, "Signaling service is not configured")
    expiry = int(time.time()) + TOKEN_TTL
    raw = f"{room}:{user_id}:{expiry}"
    sig = hmac.new(SIGNALING_SECRET.encode(), raw.encode(), hashlib.sha256).hexdigest()
    return f"{user_id}:{expiry}:{sig}"

def valid_ticket(room: str, ticket: str) -> str | None:
    try:
        user_id, exp_text, supplied = ticket.split(":", 2)
        expiry = int(exp_text)
        if expiry < int(time.time()) or expiry > int(time.time()) + TOKEN_TTL + 5:
            return None
        raw = f"{room}:{user_id}:{expiry}"
        expected = hmac.new(SIGNALING_SECRET.encode(), raw.encode(), hashlib.sha256).hexdigest()
        return user_id if hmac.compare_digest(expected, supplied) else None
    except Exception:
        return None

@app.post("/rooms/ticket")
def room_ticket(data: RoomRequest, user=Depends(current_user)):
    return {"room": data.room, "ticket": make_ticket(data.room, user["id"]), "expires_in": TOKEN_TTL}

@app.post("/chats/open")
def open_chat(data: OpenChat, user=Depends(current_user)):
    peer_id = data.peer_arix_id.lower()
    with db() as con:
        peer = con.execute("SELECT id, arix_id, display_name FROM users WHERE arix_id=?", (peer_id,)).fetchone()
        if peer is None:
            raise HTTPException(404, "ARIX ID not found")
        if peer["id"] == user["id"]:
            raise HTTPException(400, "You cannot start a chat with your own ARIX ID")
        members = sorted([user["id"], peer["id"]])
        room = "dm_" + hashlib.sha256("|".join(members).encode()).hexdigest()[:40]
        con.execute("INSERT OR IGNORE INTO conversations(room,user_a,user_b,created_at) VALUES(?,?,?,?)",
                    (room, members[0], members[1], int(time.time())))
    return {"room": room, "peer": {"arix_id": peer["arix_id"], "display_name": peer["display_name"]}}

def require_chat_member(room: str, user_id: str):
    with db() as con:
        row = con.execute("SELECT room FROM conversations WHERE room=? AND (user_a=? OR user_b=?)",
                          (room, user_id, user_id)).fetchone()
    if row is None:
        raise HTTPException(403, "You are not a member of this conversation")

@app.get("/chats/{room}/messages")
def chat_history(room: str, user=Depends(current_user), limit: int = 100):
    require_chat_member(room, user["id"])
    with db() as con:
        rows = con.execute("""SELECT m.id,u.arix_id AS sender,m.body AS text,m.created_at
                              FROM chat_messages m JOIN users u ON u.id=m.sender
                              WHERE m.room=? ORDER BY m.created_at ASC LIMIT ?""",
                           (room, max(1, min(limit, 200)))).fetchall()
    return {"messages": [dict(row) for row in rows]}

@app.post("/messages")
def send_message(data: EncryptedMessage, user=Depends(current_user)):
    msg_id = secrets.token_urlsafe(16)
    now = int(time.time())
    with db() as con:
        con.execute("INSERT INTO messages VALUES(?,?,?,?,?)",
                    (msg_id, data.room, user["id"], data.ciphertext, now))
    return {"id": msg_id, "room": data.room, "sender": user["arix_id"], "created_at": now, "status": "stored"}

@app.get("/messages/{room}")
def get_messages(room: str, user=Depends(current_user), limit: int = 50):
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,64}", room):
        raise HTTPException(400, "Invalid room")
    with db() as con:
        rows = con.execute("SELECT id,sender,ciphertext,created_at FROM messages WHERE room=? ORDER BY created_at DESC LIMIT ?",
                           (room, max(1, min(limit, 100)))).fetchall()
    return {"messages": [dict(x) for x in reversed(rows)]}

async def relay(websocket: WebSocket, room: str, allowed: set[str], members: dict, lockmap: dict):
    await websocket.accept()
    async with lockmap[room]:
        if len(members[room]) >= MAX_ROOM_PEERS:
            await websocket.send_json({"type":"error","message":"Room is full"})
            await websocket.close(code=1008)
            return
        members[room].add(websocket)
        peers = list(members[room])
    await websocket.send_json({"type":"joined","peers":len(peers)})
    for peer in peers:
        if peer is not websocket:
            await peer.send_json({"type":"peer_joined"})
    try:
        while True:
            raw = await websocket.receive_text()
            if len(raw) > 64000:
                await websocket.send_json({"type":"error","message":"Payload too large"})
                continue
            try:
                payload = json.loads(raw)
            except json.JSONDecodeError:
                await websocket.send_json({"type":"error","message":"Invalid JSON"})
                continue
            if not isinstance(payload, dict) or payload.get("type") not in allowed:
                await websocket.send_json({"type":"error","message":"Unsupported message type"})
                continue
            async with lockmap[room]:
                targets = [p for p in members[room] if p is not websocket]
            for peer in targets:
                await peer.send_text(json.dumps(payload))
    except WebSocketDisconnect:
        pass
    finally:
        async with lockmap[room]:
            members[room].discard(websocket)
            remaining = list(members[room])
            if not members[room]:
                members.pop(room, None)
                lockmap.pop(room, None)
        for peer in remaining:
            try:
                await peer.send_json({"type":"peer_left"})
            except Exception:
                pass

@app.websocket("/ws/{room}")
async def signaling(websocket: WebSocket, room: str):
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,64}", room) or len(SIGNALING_SECRET) < 32:
        await websocket.close(code=1008)
        return
    # Keep short-lived tickets out of URLs and access logs.
    user_id = valid_ticket(room, websocket.headers.get("x-arix-call-ticket", ""))
    if not user_id:
        await websocket.close(code=1008, reason="Authentication required")
        return
    await relay(websocket, room, {"offer","answer","ice","hangup","ping"}, rooms, locks)

@app.websocket("/ws/chat/{room}")
async def chat_socket(websocket: WebSocket, room: str):
    authorization = websocket.headers.get("authorization", "")
    token = authorization[7:] if authorization.startswith("Bearer ") else ""
    try:
        user_id = verify_token(token)
    except HTTPException:
        await websocket.close(code=1008, reason="Authentication required")
        return
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,64}", room):
        await websocket.close(code=1008)
        return
    try:
        require_chat_member(room, user_id)
    except HTTPException:
        await websocket.close(code=1008, reason="Not a conversation member")
        return
    with db() as con:
        account = con.execute("SELECT arix_id FROM users WHERE id=?", (user_id,)).fetchone()
    sender_arix_id = account["arix_id"] if account else user_id
    await websocket.accept()
    async with chat_locks[room]:
        chat_rooms[room].add(websocket)
    try:
        while True:
            raw = await websocket.receive_text()
            if len(raw) > 12000:
                continue
            try:
                data = json.loads(raw)
                body = data["text"]
                if not isinstance(body, str) or not body.strip() or len(body) > 4000:
                    continue
                body = body.strip()
            except Exception:
                continue
            msg_id = secrets.token_urlsafe(16)
            now = int(time.time())
            with db() as con:
                con.execute("INSERT INTO chat_messages VALUES(?,?,?,?,?)", (msg_id, room, user_id, body, now))
            async with chat_locks[room]:
                peers = [p for p in chat_rooms[room] if p is not websocket]
            delivered = False
            packet = json.dumps({"type":"message","id":msg_id,"sender":sender_arix_id,
                                 "text":body,"created_at":now,"status":"delivered"})
            for peer in peers:
                try:
                    await peer.send_text(packet)
                    delivered = True
                except Exception:
                    pass
            await websocket.send_text(json.dumps({"type":"message","id":msg_id,"sender":sender_arix_id,
                "text":body,"created_at":now,"status":"delivered" if delivered else "sent"}))
    except WebSocketDisconnect:
        pass
    finally:
        async with chat_locks[room]:
            chat_rooms[room].discard(websocket)
            if not chat_rooms[room]:
                chat_rooms.pop(room, None)
                chat_locks.pop(room, None)
