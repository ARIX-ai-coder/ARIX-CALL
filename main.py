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
chat_socket_users: dict[WebSocket, str] = {}
group_rooms: dict[str, set[WebSocket]] = defaultdict(set)
group_locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)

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
        columns = {row["name"] for row in con.execute("PRAGMA table_info(users)").fetchall()}
        if "uid" not in columns:
            con.execute("ALTER TABLE users ADD COLUMN uid TEXT")
        con.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_uid ON users(uid)")
        if "dob" not in columns:
            con.execute("ALTER TABLE users ADD COLUMN dob TEXT NOT NULL DEFAULT ''")
        if "gender" not in columns:
            con.execute("ALTER TABLE users ADD COLUMN gender TEXT NOT NULL DEFAULT ''")
        for row in con.execute("SELECT id FROM users WHERE uid IS NULL OR uid=''").fetchall():
            while True:
                uid = f"{secrets.randbelow(10**10):010d}"
                try:
                    con.execute("UPDATE users SET uid=? WHERE id=?", (uid, row["id"]))
                    break
                except sqlite3.IntegrityError:
                    continue
        con.execute("""CREATE TABLE IF NOT EXISTS contact_requests(
          id TEXT PRIMARY KEY, requester_id TEXT NOT NULL, recipient_id TEXT NOT NULL,
          status TEXT NOT NULL DEFAULT 'pending', created_at INTEGER NOT NULL,
          UNIQUE(requester_id, recipient_id))""")
        con.execute("""CREATE TABLE IF NOT EXISTS messages(
          id TEXT PRIMARY KEY, room TEXT NOT NULL, sender TEXT NOT NULL,
          ciphertext TEXT NOT NULL, created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS conversations(
          room TEXT PRIMARY KEY, user_a TEXT NOT NULL, user_b TEXT NOT NULL,
          created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS chat_messages(
          id TEXT PRIMARY KEY, room TEXT NOT NULL, sender TEXT NOT NULL,
          body TEXT NOT NULL, created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS chat_message_receipts(
          message_id TEXT PRIMARY KEY, room TEXT NOT NULL, sender_id TEXT NOT NULL,
          recipient_id TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'sent',
          delivered_at INTEGER, read_at INTEGER)""")
        con.execute("""CREATE TABLE IF NOT EXISTS user_presence(
          user_id TEXT PRIMARY KEY, last_seen INTEGER NOT NULL)""")

        # Group tables are initialized here so fresh Render databases can use groups.
        con.execute("""CREATE TABLE IF NOT EXISTS arix_groups(
          id TEXT PRIMARY KEY, name TEXT NOT NULL, admin_id TEXT NOT NULL,
          created_at INTEGER NOT NULL)""")
        con.execute("""CREATE TABLE IF NOT EXISTS group_members(
          group_id TEXT NOT NULL, user_id TEXT NOT NULL, role TEXT NOT NULL DEFAULT 'member',
          joined_at INTEGER NOT NULL, PRIMARY KEY(group_id,user_id))""")
        con.execute("""CREATE TABLE IF NOT EXISTS group_messages(
          id TEXT PRIMARY KEY, group_id TEXT NOT NULL, sender_id TEXT NOT NULL,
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
        row = con.execute("SELECT id, uid, arix_id, display_name, dob, gender, created_at FROM users WHERE id=?", (user_id,)).fetchone()
    if row is None:
        raise HTTPException(401, "Account not found")
    return dict(row)

class Register(BaseModel):
    display_name: str = Field(min_length=2, max_length=32)
    dob: str = Field(min_length=10, max_length=10, pattern=r"^\d{4}-\d{2}-\d{2}$")
    gender: str = Field(pattern=r"^(Male|Female|Other|Prefer not to say)$")

class Login(BaseModel):
    arix_id: str = Field(min_length=3, max_length=40)
    password: str = Field(min_length=10, max_length=128)

class RoomRequest(BaseModel):
    room: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")

class EncryptedMessage(BaseModel):
    room: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    ciphertext: str = Field(min_length=16, max_length=12000)

class OpenChat(BaseModel):
    peer_uid: str = Field(min_length=10, max_length=10, pattern=r"^[0-9]{10}$")

class ContactRequestBody(BaseModel):
    uid: str = Field(min_length=10, max_length=10, pattern=r"^[0-9]{10}$")

class ContactDecision(BaseModel):
    request_id: str = Field(min_length=10, max_length=64)

class GroupCreate(BaseModel):
    name: str = Field(min_length=1, max_length=50)
    member_uids: list[str] = Field(default_factory=list, max_length=50)

class GroupMemberAdd(BaseModel):
    uid: str = Field(min_length=10, max_length=10, pattern=r"^[0-9]{10}$")

class GroupRename(BaseModel):
    name: str = Field(min_length=1, max_length=50)

class GroupAdminTransfer(BaseModel):
    uid: str = Field(min_length=10, max_length=10, pattern=r"^[0-9]{10}$")

@app.get("/health")
def health():
    return {"service": "arix-call-api", "status": "ok", "version": "0.3.0"}

@app.post("/auth/register")
def register(data: Register):
    from datetime import date
    try:
        birth_date = date.fromisoformat(data.dob)
        if birth_date > date.today():
            raise ValueError()
    except ValueError:
        raise HTTPException(400, "Enter a valid date of birth")
    display_name = data.display_name.strip()
    if not display_name:
        raise HTTPException(400, "Name is required")
    user_id = secrets.token_urlsafe(18)
    # Legacy login columns remain populated for existing database compatibility.
    # New accounts authenticate through the device-stored session token.
    salt = secrets.token_bytes(16)
    generated_password = secrets.token_urlsafe(48)
    with db() as con:
        for _ in range(10):
            uid = f"{secrets.randbelow(10**10):010d}"
            arix_id = "uid" + uid
            try:
                con.execute("INSERT INTO users(id,arix_id,display_name,salt,password_hash,created_at,uid,dob,gender) VALUES(?,?,?,?,?,?,?,?,?)",
                    (user_id, arix_id, display_name, b64e(salt),
                     password_hash(generated_password, salt), int(time.time()), uid, data.dob, data.gender))
                break
            except sqlite3.IntegrityError:
                continue
        else:
            raise HTTPException(503, "Could not generate a unique UID. Please try again.")
    return {"access_token": issue_token(user_id), "token_type": "bearer",
            "user": {"id": user_id, "uid": uid, "display_name": display_name,
                     "dob": data.dob, "gender": data.gender}}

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
            "user": {"id": row["id"], "uid": row["uid"], "arix_id": row["arix_id"], "display_name": row["display_name"],
                     "dob": row["dob"] if "dob" in row.keys() else "", "gender": row["gender"] if "gender" in row.keys() else ""}}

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

@app.get("/users/search/{uid}")
def search_user(uid: str, user=Depends(current_user)):
    if not re.fullmatch(r"[0-9]{10}", uid):
        raise HTTPException(400, "Enter a valid 10-digit UID")
    with db() as con:
        peer = con.execute("SELECT uid,display_name FROM users WHERE uid=?", (uid,)).fetchone()
    if peer is None:
        raise HTTPException(404, "No user found for this UID")
    if uid == user["uid"]:
        raise HTTPException(400, "This is your own UID")
    return {"user": dict(peer)}

@app.post("/presence/heartbeat")
def presence_heartbeat(user=Depends(current_user)):
    now = int(time.time())
    with db() as con:
        con.execute("INSERT INTO user_presence(user_id,last_seen) VALUES(?,?) ON CONFLICT(user_id) DO UPDATE SET last_seen=excluded.last_seen",
                    (user["id"], now))
    return {"status":"ok","last_seen":now}

@app.post("/contacts/request")
def send_contact_request(data: ContactRequestBody, user=Depends(current_user)):
    with db() as con:
        peer = con.execute("SELECT id,uid,display_name FROM users WHERE uid=?", (data.uid,)).fetchone()
        if peer is None: raise HTTPException(404, "UID not found")
        if peer["id"] == user["id"]: raise HTTPException(400, "You cannot add yourself")
        existing = con.execute("SELECT id,status FROM contact_requests WHERE requester_id=? AND recipient_id=?", (user["id"],peer["id"])).fetchone()
        reverse = con.execute("SELECT id,status FROM contact_requests WHERE requester_id=? AND recipient_id=?", (peer["id"],user["id"])).fetchone()
        if existing and existing["status"] == "pending": raise HTTPException(409, "Request already sent")
        if reverse and reverse["status"] == "pending": raise HTTPException(409, "This user has already sent you a request")
        if existing and existing["status"] == "accepted": raise HTTPException(409, "Already connected")
        request_id = secrets.token_urlsafe(18)
        con.execute("INSERT INTO contact_requests(id,requester_id,recipient_id,status,created_at) VALUES(?,?,?,'pending',?)", (request_id,user["id"],peer["id"],int(time.time())))
    return {"request_id":request_id,"status":"pending"}

@app.get("/contacts")
def get_contacts(user=Depends(current_user)):
    with db() as con:
        accepted = con.execute("""SELECT u.uid,u.display_name FROM contact_requests r JOIN users u
          ON u.id=CASE WHEN r.requester_id=? THEN r.recipient_id ELSE r.requester_id END
          WHERE r.status='accepted' AND (r.requester_id=? OR r.recipient_id=?)""", (user["id"],user["id"],user["id"])).fetchall()
        incoming = con.execute("""SELECT r.id,u.uid,u.display_name FROM contact_requests r JOIN users u ON u.id=r.requester_id
          WHERE r.recipient_id=? AND r.status='pending' ORDER BY r.created_at DESC""", (user["id"],)).fetchall()
        outgoing = con.execute("""SELECT r.id,u.uid,u.display_name FROM contact_requests r JOIN users u ON u.id=r.recipient_id
          WHERE r.requester_id=? AND r.status='pending' ORDER BY r.created_at DESC""", (user["id"],)).fetchall()
    now = int(time.time())
    accepted_with_presence = []
    with db() as con:
        for item in accepted:
            presence = con.execute("SELECT last_seen FROM user_presence WHERE user_id=(SELECT id FROM users WHERE uid=?)", (item["uid"],)).fetchone()
            last_seen = int(presence["last_seen"]) if presence else 0
            accepted_with_presence.append({**dict(item), "online": bool(last_seen and now-last_seen <= 90), "last_seen": last_seen or None})
    return {"accepted":accepted_with_presence,"incoming":[dict(x) for x in incoming],"outgoing":[dict(x) for x in outgoing]}

@app.post("/contacts/accept")
def accept_contact(data: ContactDecision, user=Depends(current_user)):
    with db() as con:
        cur=con.execute("UPDATE contact_requests SET status='accepted' WHERE id=? AND recipient_id=? AND status='pending'", (data.request_id,user["id"]))
        if cur.rowcount != 1: raise HTTPException(404,"Pending request not found")
    return {"status":"accepted"}

@app.post("/contacts/reject")
def reject_contact(data: ContactDecision, user=Depends(current_user)):
    with db() as con:
        cur=con.execute("UPDATE contact_requests SET status='rejected' WHERE id=? AND recipient_id=? AND status='pending'", (data.request_id,user["id"]))
        if cur.rowcount != 1: raise HTTPException(404,"Pending request not found")
    return {"status":"rejected"}


def require_group_member(group_id: str, user_id: str):
    with db() as con:
        row = con.execute("SELECT role FROM group_members WHERE group_id=? AND user_id=?", (group_id, user_id)).fetchone()
    if row is None:
        raise HTTPException(403, "You are not a member of this group")
    return row["role"]

@app.post("/groups")
def create_group(data: GroupCreate, user=Depends(current_user)):
    name = data.name.strip()
    if not name:
        raise HTTPException(400, "Group name is required")
    uids = list(dict.fromkeys(uid.strip() for uid in data.member_uids))
    if len(uids) > 50 or any(not re.fullmatch(r"[0-9]{10}", uid) for uid in uids):
        raise HTTPException(400, "Each member must have a valid 10-digit UID")
    if user["uid"] in uids:
        uids.remove(user["uid"])
    group_id = secrets.token_urlsafe(18)
    now = int(time.time())
    with db() as con:
        invitees = []
        for uid in uids:
            peer = con.execute("SELECT id,uid,display_name FROM users WHERE uid=?", (uid,)).fetchone()
            if peer is None:
                raise HTTPException(404, f"UID {uid} was not found")
            accepted = con.execute("""SELECT 1 FROM contact_requests WHERE status='accepted' AND
              ((requester_id=? AND recipient_id=?) OR (requester_id=? AND recipient_id=?))""",
              (user["id"], peer["id"], peer["id"], user["id"])).fetchone()
            if accepted is None:
                raise HTTPException(403, f"Contact request must be accepted before adding UID {uid}")
            invitees.append(peer)
        con.execute("INSERT INTO arix_groups(id,name,admin_id,created_at) VALUES(?,?,?,?)",
                    (group_id, name, user["id"], now))
        con.execute("INSERT INTO group_members(group_id,user_id,role,joined_at) VALUES(?,?,'admin',?)",
                    (group_id, user["id"], now))
        for peer in invitees:
            con.execute("INSERT INTO group_members(group_id,user_id,role,joined_at) VALUES(?,?,'member',?)",
                        (group_id, peer["id"], now))
    return {"group_id": group_id, "name": name, "member_count": len(invitees) + 1, "role": "admin"}

@app.get("/groups")
def list_groups(user=Depends(current_user)):
    with db() as con:
        rows = con.execute("""SELECT g.id,g.name,g.admin_id,gm.role,g.created_at,
          (SELECT COUNT(*) FROM group_members x WHERE x.group_id=g.id) AS member_count
          FROM arix_groups g JOIN group_members gm ON gm.group_id=g.id
          WHERE gm.user_id=? ORDER BY g.created_at DESC""", (user["id"],)).fetchall()
    return {"groups": [dict(row) for row in rows]}

@app.get("/groups/{group_id}/members")
def list_group_members(group_id: str, user=Depends(current_user)):
    require_group_member(group_id, user["id"])
    with db() as con:
        rows = con.execute("""SELECT u.uid,u.display_name,gm.role,gm.joined_at
          FROM group_members gm JOIN users u ON u.id=gm.user_id
          WHERE gm.group_id=? ORDER BY CASE gm.role WHEN 'admin' THEN 0 ELSE 1 END,gm.joined_at""",
          (group_id,)).fetchall()
    return {"members": [dict(row) for row in rows]}

@app.post("/groups/{group_id}/members")
def add_group_member(group_id: str, data: GroupMemberAdd, user=Depends(current_user)):
    role = require_group_member(group_id, user["id"])
    if role != "admin":
        raise HTTPException(403, "Only the group admin can add members")
    with db() as con:
        group = con.execute("SELECT admin_id FROM arix_groups WHERE id=?", (group_id,)).fetchone()
        peer = con.execute("SELECT id,uid,display_name FROM users WHERE uid=?", (data.uid,)).fetchone()
        if group is None:
            raise HTTPException(404, "Group not found")
        if peer is None:
            raise HTTPException(404, "UID not found")
        if peer["id"] == user["id"]:
            raise HTTPException(400, "You are already in this group")
        accepted = con.execute("""SELECT 1 FROM contact_requests WHERE status='accepted' AND
          ((requester_id=? AND recipient_id=?) OR (requester_id=? AND recipient_id=?))""",
          (user["id"], peer["id"], peer["id"], user["id"])).fetchone()
        if accepted is None:
            raise HTTPException(403, "Accept the contact request before adding this member")
        try:
            con.execute("INSERT INTO group_members(group_id,user_id,role,joined_at) VALUES(?,?,'member',?)",
                        (group_id, peer["id"], int(time.time())))
        except sqlite3.IntegrityError:
            raise HTTPException(409, "User is already a group member")
    return {"status": "added", "uid": peer["uid"], "display_name": peer["display_name"]}

@app.delete("/groups/{group_id}/members/{uid}")
async def remove_group_member(group_id: str, uid: str, user=Depends(current_user)):
    role = require_group_member(group_id, user["id"])
    with db() as con:
        target = con.execute("SELECT id FROM users WHERE uid=?", (uid,)).fetchone()
        group = con.execute("SELECT admin_id FROM arix_groups WHERE id=?", (group_id,)).fetchone()
        if target is None:
            raise HTTPException(404, "UID not found")
        if group is None:
            raise HTTPException(404, "Group not found")
        if role != "admin" and target["id"] != user["id"]:
            raise HTTPException(403, "Only the admin can remove another member")
        if target["id"] == user["id"]:
            raise HTTPException(400, "The group admin cannot leave until admin transfer is supported")
        if target["id"] == group["admin_id"]:
            raise HTTPException(400, "The group admin cannot be removed")
        cur = con.execute("DELETE FROM group_members WHERE group_id=? AND user_id=?", (group_id, target["id"]))
        if cur.rowcount != 1:
            raise HTTPException(404, "Group member not found")
    # Immediately disconnect a removed member's live group socket.
    async with group_locks[group_id]:
        active = list(group_rooms.get(group_id, set()))
        for peer in active:
            try:
                auth = peer.headers.get("authorization", "")
                peer_user = verify_token(auth[7:]) if auth.startswith("Bearer ") else ""
                if peer_user == target["id"]:
                    await peer.close(code=1008, reason="Removed from group")
                    group_rooms[group_id].discard(peer)
            except Exception:
                group_rooms[group_id].discard(peer)
    return {"status": "removed"}

@app.post("/groups/{group_id}/admin")
def transfer_group_admin(group_id: str, data: GroupAdminTransfer, user=Depends(current_user)):
    if require_group_member(group_id, user["id"]) != "admin":
        raise HTTPException(403, "Only the current admin can transfer admin rights")
    with db() as con:
        target = con.execute("""SELECT u.id,u.uid,u.display_name FROM users u
                                JOIN group_members gm ON gm.user_id=u.id
                                WHERE gm.group_id=? AND u.uid=?""", (group_id, data.uid)).fetchone()
        if target is None:
            raise HTTPException(404, "The new admin must already be a group member")
        con.execute("UPDATE group_members SET role='member' WHERE group_id=? AND user_id=?",
                    (group_id, user["id"]))
        con.execute("UPDATE group_members SET role='admin' WHERE group_id=? AND user_id=?",
                    (group_id, target["id"]))
        con.execute("UPDATE arix_groups SET admin_id=? WHERE id=?", (target["id"], group_id))
    return {"status":"transferred","new_admin_uid":target["uid"],"new_admin_name":target["display_name"]}


@app.patch("/groups/{group_id}")
def rename_group(group_id: str, data: GroupRename, user=Depends(current_user)):
    if require_group_member(group_id, user["id"]) != "admin":
        raise HTTPException(403, "Only the group admin can rename this group")
    name = data.name.strip()
    if not name:
        raise HTTPException(400, "Group name is required")
    with db() as con:
        con.execute("UPDATE arix_groups SET name=? WHERE id=?", (name, group_id))
    return {"status": "renamed", "name": name}

@app.get("/groups/{group_id}/messages")
def group_message_history(group_id: str, user=Depends(current_user), limit: int = 100):
    require_group_member(group_id, user["id"])
    with db() as con:
        rows = con.execute("""SELECT gm.id,u.uid AS sender_uid,u.display_name AS sender_name,
          gm.body AS text,gm.created_at FROM group_messages gm
          JOIN users u ON u.id=gm.sender_id WHERE gm.group_id=?
          ORDER BY gm.created_at ASC LIMIT ?""", (group_id, max(1, min(limit, 200)))).fetchall()
    return {"messages": [dict(row) for row in rows]}


@app.post("/chats/open")
def open_chat(data: OpenChat, user=Depends(current_user)):
    with db() as con:
        peer=con.execute("SELECT id,uid,display_name FROM users WHERE uid=?", (data.peer_uid,)).fetchone()
        if peer is None: raise HTTPException(404,"UID not found")
        if peer["id"] == user["id"]: raise HTTPException(400,"You cannot chat with yourself")
        accepted=con.execute("""SELECT 1 FROM contact_requests WHERE status='accepted' AND
          ((requester_id=? AND recipient_id=?) OR (requester_id=? AND recipient_id=?))""",
          (user["id"],peer["id"],peer["id"],user["id"])).fetchone()
        if accepted is None: raise HTTPException(403,"Contact request must be accepted before chatting")
        members=sorted([user["id"],peer["id"]])
        room="dm_"+hashlib.sha256("|".join(members).encode()).hexdigest()[:40]
        con.execute("INSERT OR IGNORE INTO conversations(room,user_a,user_b,created_at) VALUES(?,?,?,?)", (room,members[0],members[1],int(time.time())))
    return {"room":room,"peer":{"uid":peer["uid"],"display_name":peer["display_name"]}}

def require_chat_member(room: str, user_id: str):
    with db() as con:
        row = con.execute("SELECT room FROM conversations WHERE room=? AND (user_a=? OR user_b=?)",
                          (room, user_id, user_id)).fetchone()
    if row is None:
        raise HTTPException(403, "You are not a member of this conversation")

@app.get("/chats/{room}/messages")
def chat_history(room: str, user=Depends(current_user), limit: int = 100):
    require_chat_member(room, user["id"])
    now = int(time.time())
    with db() as con:
        # Opening/re-syncing a conversation acknowledges all incoming messages,
        # including messages that arrived while this device was offline.
        con.execute("""UPDATE chat_message_receipts
                       SET status='read', delivered_at=COALESCE(delivered_at,?), read_at=?
                       WHERE room=? AND recipient_id=? AND status!='read'""",
                    (now, now, room, user["id"]))
        rows = con.execute("""SELECT m.id,u.arix_id AS sender,m.body AS text,m.created_at,
                              CASE WHEN m.sender=? THEN COALESCE(r.status,'sent') ELSE 'read' END AS status
                              FROM chat_messages m JOIN users u ON u.id=m.sender
                              LEFT JOIN chat_message_receipts r ON r.message_id=m.id
                              WHERE m.room=? ORDER BY m.created_at ASC LIMIT ?""",
                           (user["id"], room, max(1, min(limit, 200)))).fetchall()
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


@app.websocket("/ws/group/{group_id}")
async def group_chat_socket(websocket: WebSocket, group_id: str):
    authorization = websocket.headers.get("authorization", "")
    token = authorization[7:] if authorization.startswith("Bearer ") else ""
    try:
        user_id = verify_token(token)
        require_group_member(group_id, user_id)
    except HTTPException:
        await websocket.close(code=1008, reason="Authentication or group membership required")
        return
    with db() as con:
        sender = con.execute("SELECT uid,display_name FROM users WHERE id=?", (user_id,)).fetchone()
    if sender is None:
        await websocket.close(code=1008, reason="Account unavailable")
        return
    await websocket.accept()
    async with group_locks[group_id]:
        group_rooms[group_id].add(websocket)
    try:
        while True:
            raw = await websocket.receive_text()
            if len(raw) > 12000:
                continue
            try:
                packet = json.loads(raw)
            except Exception:
                continue
            if not isinstance(packet, dict) or packet.get("type", "message") != "message":
                continue
            body = packet.get("text", "")
            if not isinstance(body, str) or not body.strip() or len(body) > 4000:
                continue
            body = body.strip()
            message_id = secrets.token_urlsafe(16)
            now = int(time.time())
            with db() as con:
                member = con.execute("SELECT 1 FROM group_members WHERE group_id=? AND user_id=?",
                                     (group_id, user_id)).fetchone()
                if member is None:
                    await websocket.close(code=1008, reason="Group membership revoked")
                    return
                con.execute("INSERT INTO group_messages(id,group_id,sender_id,body,created_at) VALUES(?,?,?,?,?)",
                            (message_id, group_id, user_id, body, now))
            outgoing = json.dumps({"type":"message","id":message_id,"sender_uid":sender["uid"],
                                   "sender_name":sender["display_name"],"text":body,"created_at":now})
            async with group_locks[group_id]:
                peers = list(group_rooms[group_id])
            for peer in peers:
                try:
                    await peer.send_text(outgoing)
                except Exception:
                    pass
    except WebSocketDisconnect:
        pass
    finally:
        async with group_locks[group_id]:
            group_rooms[group_id].discard(websocket)
            if not group_rooms[group_id]:
                group_rooms.pop(group_id, None)
                group_locks.pop(group_id, None)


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
        conversation = con.execute("SELECT user_a,user_b FROM conversations WHERE room=?", (room,)).fetchone()
    if not account or not conversation:
        await websocket.close(code=1008, reason="Account or conversation unavailable")
        return
    sender_arix_id = account["arix_id"]
    recipient_id = conversation["user_b"] if conversation["user_a"] == user_id else conversation["user_a"]
    await websocket.accept()
    chat_socket_users[websocket] = user_id
    async with chat_locks[room]:
        chat_rooms[room].add(websocket)
    try:
        while True:
            raw = await websocket.receive_text()
            if len(raw) > 12000:
                continue
            try:
                data = json.loads(raw)
                packet_type = data.get("type", "message") if isinstance(data, dict) else ""
            except Exception:
                continue

            if packet_type == "ack":
                message_id = str(data.get("id", ""))
                receipt_status = data.get("status", "delivered")
                if receipt_status not in {"delivered", "read"} or not message_id:
                    continue
                now = int(time.time())
                with db() as con:
                    receipt = con.execute(
                        "SELECT sender_id FROM chat_message_receipts WHERE message_id=? AND room=? AND recipient_id=?",
                        (message_id, room, user_id)
                    ).fetchone()
                    if receipt is None:
                        continue
                    if receipt_status == "read":
                        con.execute("UPDATE chat_message_receipts SET status='read', delivered_at=COALESCE(delivered_at,?), read_at=? WHERE message_id=?",
                                    (now, now, message_id))
                    else:
                        con.execute("UPDATE chat_message_receipts SET status=CASE WHEN status='read' THEN 'read' ELSE 'delivered' END, delivered_at=COALESCE(delivered_at,?) WHERE message_id=?",
                                    (now, message_id))
                    sender_id = receipt["sender_id"]
                async with chat_locks[room]:
                    senders = [peer for peer in chat_rooms[room]
                               if peer is not websocket and chat_socket_users.get(peer) == sender_id]
                status_packet = json.dumps({"type": "delivery", "id": message_id, "status": receipt_status})
                for sender_socket in senders:
                    try:
                        await sender_socket.send_text(status_packet)
                    except Exception:
                        pass
                continue

            if packet_type != "message":
                continue
            body = data.get("text", "")
            if not isinstance(body, str) or not body.strip() or len(body) > 4000:
                continue
            body = body.strip()
            msg_id = secrets.token_urlsafe(16)
            now = int(time.time())
            with db() as con:
                con.execute("INSERT INTO chat_messages VALUES(?,?,?,?,?)", (msg_id, room, user_id, body, now))
                con.execute("INSERT INTO chat_message_receipts(message_id,room,sender_id,recipient_id,status) VALUES(?,?,?,?, 'sent')",
                            (msg_id, room, user_id, recipient_id))
            async with chat_locks[room]:
                peers = [peer for peer in chat_rooms[room]
                         if peer is not websocket and chat_socket_users.get(peer) == recipient_id]
            packet = json.dumps({"type":"message","id":msg_id,"sender":sender_arix_id,
                                 "text":body,"created_at":now,"status":"sent"})
            for peer in peers:
                try:
                    await peer.send_text(packet)
                except Exception:
                    pass
            await websocket.send_text(json.dumps({"type":"message","id":msg_id,"sender":sender_arix_id,
                "text":body,"created_at":now,"status":"sent"}))
    except WebSocketDisconnect:
        pass
    finally:
        async with chat_locks[room]:
            chat_rooms[room].discard(websocket)
            chat_socket_users.pop(websocket, None)
            if not chat_rooms[room]:
                chat_rooms.pop(room, None)
                chat_locks.pop(room, None)


# Register the public-key directory after core auth/database helpers are defined.
from e2ee_routes import router as e2ee_router
from e2ee_message_routes import router as e2ee_message_router
app.include_router(e2ee_router)
app.include_router(e2ee_message_router)


from e2ee_group_routes import router as e2ee_group_router
app.include_router(e2ee_group_router)
