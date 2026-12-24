"""Opaque encrypted direct-message transport.

The API accepts only base64 ciphertext envelopes. It never receives message
plaintext or Signal private/session keys. Clients must encrypt/decrypt locally.
"""
import base64
import re
import secrets
import time

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field, field_validator

from main import current_user, db

router = APIRouter(prefix="/e2ee", tags=["end-to-end-encryption"])
_B64 = re.compile(r"^[A-Za-z0-9_-]+$")


def _ensure_tables(con):
    con.execute(
        """CREATE TABLE IF NOT EXISTS e2ee_messages(
          id TEXT PRIMARY KEY, client_message_id TEXT NOT NULL,
          room TEXT NOT NULL, sender_id TEXT NOT NULL, recipient_id TEXT NOT NULL,
          ciphertext TEXT NOT NULL, created_at INTEGER NOT NULL,
          delivered_at INTEGER, read_at INTEGER,
          UNIQUE(sender_id,client_message_id))"""
    )
    con.execute(
        "CREATE INDEX IF NOT EXISTS idx_e2ee_inbox ON e2ee_messages(recipient_id,delivered_at,created_at)"
    )


def _decode_ciphertext(value: str) -> str:
    if not _B64.fullmatch(value):
        raise ValueError("Ciphertext must be URL-safe base64")
    try:
        raw = base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))
    except Exception as exc:
        raise ValueError("Invalid ciphertext encoding") from exc
    if len(raw) < 16 or len(raw) > 16384:
        raise ValueError("Encrypted envelope must be between 16 bytes and 16 KB")
    return value


class EncryptedDirectMessage(BaseModel):
    recipient_uid: str = Field(pattern=r"^[0-9]{10}$")
    client_message_id: str = Field(min_length=12, max_length=80, pattern=r"^[A-Za-z0-9_-]+$")
    ciphertext: str = Field(min_length=24, max_length=22000)

    @field_validator("ciphertext")
    @classmethod
    def validate_ciphertext(cls, value: str) -> str:
        return _decode_ciphertext(value)


class EncryptedReceipt(BaseModel):
    status: str = Field(pattern=r"^(delivered|read)$")


def _accepted_room(con, own_id: str, peer_id: str):
    accepted = con.execute(
        """SELECT 1 FROM contact_requests WHERE status='accepted' AND
           ((requester_id=? AND recipient_id=?) OR
            (requester_id=? AND recipient_id=?))""",
        (own_id, peer_id, peer_id, own_id),
    ).fetchone()
    if accepted is None:
        raise HTTPException(403, "Accepted contact required")
    members = sorted((own_id, peer_id))
    room = "dm_" + __import__("hashlib").sha256("|".join(members).encode()).hexdigest()[:40]
    row = con.execute(
        "SELECT room FROM conversations WHERE room=? AND user_a=? AND user_b=?",
        (room, members[0], members[1]),
    ).fetchone()
    if row is None:
        raise HTTPException(409, "Open the accepted conversation before sending encrypted messages")
    return room


@router.post("/messages")
def store_encrypted_message(data: EncryptedDirectMessage, user=Depends(current_user)):
    now = int(time.time())
    message_id = secrets.token_urlsafe(18)
    with db() as con:
        _ensure_tables(con)
        peer = con.execute("SELECT id,arix_id FROM users WHERE uid=?", (data.recipient_uid,)).fetchone()
        if peer is None:
            raise HTTPException(404, "Recipient UID not found")
        if peer["id"] == user["id"]:
            raise HTTPException(400, "Cannot message your own account")
        room = _accepted_room(con, user["id"], peer["id"])
        existing = con.execute(
            "SELECT id,created_at FROM e2ee_messages WHERE sender_id=? AND client_message_id=?",
            (user["id"], data.client_message_id),
        ).fetchone()
        if existing:
            return {"id": existing["id"], "client_message_id": data.client_message_id,
                    "created_at": existing["created_at"], "status": "stored"}
        con.execute(
            """INSERT INTO e2ee_messages(
              id,client_message_id,room,sender_id,recipient_id,ciphertext,created_at)
              VALUES(?,?,?,?,?,?,?)""",
            (message_id, data.client_message_id, room, user["id"], peer["id"], data.ciphertext, now),
        )
    return {"id": message_id, "client_message_id": data.client_message_id,
            "created_at": now, "status": "stored"}


@router.get("/messages/inbox")
def encrypted_inbox(user=Depends(current_user), limit: int = 100):
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        rows = con.execute(
            """SELECT m.id,m.client_message_id,u.uid AS sender_uid,m.ciphertext,
                      m.created_at,m.delivered_at,m.read_at
               FROM e2ee_messages m JOIN users u ON u.id=m.sender_id
               WHERE m.recipient_id=? ORDER BY m.created_at ASC LIMIT ?""",
            (user["id"], max(1, min(limit, 200))),
        ).fetchall()
        ids = [row["id"] for row in rows]
        if ids:
            con.executemany(
                "UPDATE e2ee_messages SET delivered_at=COALESCE(delivered_at,?) WHERE id=? AND recipient_id=?",
                [(now, message_id, user["id"]) for message_id in ids],
            )
    return {"messages": [dict(row) for row in rows]}


@router.get("/messages/with/{peer_uid}")
def encrypted_history(peer_uid: str, user=Depends(current_user), limit: int = 100):
    if not re.fullmatch(r"[0-9]{10}", peer_uid):
        raise HTTPException(400, "Enter a valid 10-digit UID")
    with db() as con:
        _ensure_tables(con)
        peer = con.execute("SELECT id FROM users WHERE uid=?", (peer_uid,)).fetchone()
        if peer is None:
            raise HTTPException(404, "UID not found")
        room = _accepted_room(con, user["id"], peer["id"])
        rows = con.execute(
            """SELECT m.id,m.client_message_id,m.sender_id,u.uid AS sender_uid,
                      m.ciphertext,m.created_at,m.delivered_at,m.read_at
               FROM e2ee_messages m JOIN users u ON u.id=m.sender_id
               WHERE m.room=? ORDER BY m.created_at ASC LIMIT ?""",
            (room, max(1, min(limit, 200))),
        ).fetchall()
    return {"messages": [dict(row) for row in rows]}


@router.post("/messages/{message_id}/receipt")
def encrypted_message_receipt(message_id: str, data: EncryptedReceipt, user=Depends(current_user)):
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        row = con.execute(
            "SELECT id,recipient_id FROM e2ee_messages WHERE id=?",
            (message_id,),
        ).fetchone()
        if row is None:
            raise HTTPException(404, "Encrypted message not found")
        if row["recipient_id"] != user["id"]:
            raise HTTPException(403, "Only the recipient can acknowledge this message")
        if data.status == "read":
            con.execute(
                "UPDATE e2ee_messages SET delivered_at=COALESCE(delivered_at,?),read_at=COALESCE(read_at,?) WHERE id=?",
                (now, now, message_id),
            )
        else:
            con.execute(
                "UPDATE e2ee_messages SET delivered_at=COALESCE(delivered_at,?) WHERE id=?",
                (now, message_id),
            )
    return {"id": message_id, "status": data.status}
