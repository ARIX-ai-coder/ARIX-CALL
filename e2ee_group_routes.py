"""Ciphertext-only group message transport for ARIX CALL.

This router is transport/storage only. It does not encrypt messages or provide
Signal Sender Keys/MLS. Clients must encrypt and authenticate group payloads
locally before calling these endpoints.
"""
import base64
import re
import secrets
import time

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field, field_validator

from main import current_user, db

router = APIRouter(prefix="/e2ee/groups", tags=["end-to-end-encryption"])
_B64 = re.compile(r"^[A-Za-z0-9_-]+$")


def _ensure_tables(con):
    con.execute(
        """CREATE TABLE IF NOT EXISTS e2ee_group_messages(
          id TEXT PRIMARY KEY, client_message_id TEXT NOT NULL,
          group_id TEXT NOT NULL, sender_id TEXT NOT NULL,
          ciphertext TEXT NOT NULL, created_at INTEGER NOT NULL,
          UNIQUE(sender_id,client_message_id))"""
    )
    con.execute(
        """CREATE INDEX IF NOT EXISTS idx_e2ee_group_history
           ON e2ee_group_messages(group_id,created_at)"""
    )
    con.execute(
        """CREATE TABLE IF NOT EXISTS e2ee_group_receipts(
          message_id TEXT NOT NULL, user_id TEXT NOT NULL,
          delivered_at INTEGER, read_at INTEGER,
          PRIMARY KEY(message_id,user_id))"""
    )


def _require_member(con, group_id: str, user_id: str):
    row = con.execute(
        "SELECT 1 FROM group_members WHERE group_id=? AND user_id=?",
        (group_id, user_id),
    ).fetchone()
    if row is None:
        raise HTTPException(403, "Active group membership required")


def _validate_ciphertext(value: str) -> str:
    if not _B64.fullmatch(value):
        raise ValueError("Ciphertext must use URL-safe base64")
    try:
        raw = base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))
    except Exception as exc:
        raise ValueError("Invalid ciphertext encoding") from exc
    if len(raw) < 16 or len(raw) > 16384:
        raise ValueError("Encrypted envelope must be between 16 bytes and 16 KB")
    return value


class EncryptedGroupMessage(BaseModel):
    client_message_id: str = Field(min_length=12, max_length=80, pattern=r"^[A-Za-z0-9_-]+$")
    ciphertext: str = Field(min_length=24, max_length=22000)

    @field_validator("ciphertext")
    @classmethod
    def validate_payload(cls, value: str) -> str:
        return _validate_ciphertext(value)


class GroupReceipt(BaseModel):
    status: str = Field(pattern=r"^(delivered|read)$")


@router.post("/{group_id}/messages")
def store_group_ciphertext(group_id: str, data: EncryptedGroupMessage, user=Depends(current_user)):
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,80}", group_id):
        raise HTTPException(400, "Invalid group ID")
    now = int(time.time())
    message_id = secrets.token_urlsafe(18)
    with db() as con:
        _ensure_tables(con)
        _require_member(con, group_id, user["id"])
        existing = con.execute(
            "SELECT id,created_at FROM e2ee_group_messages WHERE sender_id=? AND client_message_id=?",
            (user["id"], data.client_message_id),
        ).fetchone()
        if existing:
            return {"id": existing["id"], "client_message_id": data.client_message_id,
                    "created_at": existing["created_at"], "status": "stored"}
        con.execute(
            """INSERT INTO e2ee_group_messages(
               id,client_message_id,group_id,sender_id,ciphertext,created_at)
               VALUES(?,?,?,?,?,?)""",
            (message_id, data.client_message_id, group_id, user["id"], data.ciphertext, now),
        )
        members = con.execute(
            "SELECT user_id FROM group_members WHERE group_id=? AND user_id!=?",
            (group_id, user["id"]),
        ).fetchall()
        con.executemany(
            "INSERT OR IGNORE INTO e2ee_group_receipts(message_id,user_id) VALUES(?,?)",
            [(message_id, row["user_id"]) for row in members],
        )
    return {"id": message_id, "client_message_id": data.client_message_id,
            "created_at": now, "status": "stored"}


@router.get("/{group_id}/messages")
def encrypted_group_history(group_id: str, user=Depends(current_user), limit: int = 100):
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,80}", group_id):
        raise HTTPException(400, "Invalid group ID")
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        _require_member(con, group_id, user["id"])
        rows = con.execute(
            """SELECT m.id,m.client_message_id,u.uid AS sender_uid,m.ciphertext,
                      m.created_at,r.delivered_at,r.read_at
               FROM e2ee_group_messages m
               JOIN users u ON u.id=m.sender_id
               LEFT JOIN e2ee_group_receipts r
                 ON r.message_id=m.id AND r.user_id=?
               WHERE m.group_id=? ORDER BY m.created_at ASC LIMIT ?""",
            (user["id"], group_id, max(1, min(limit, 200))),
        ).fetchall()
        con.execute(
            """UPDATE e2ee_group_receipts SET delivered_at=COALESCE(delivered_at,?)
               WHERE user_id=? AND message_id IN
                 (SELECT id FROM e2ee_group_messages WHERE group_id=?)""",
            (now, user["id"], group_id),
        )
    return {"messages": [dict(row) for row in rows]}


@router.post("/messages/{message_id}/receipt")
def encrypted_group_receipt(message_id: str, data: GroupReceipt, user=Depends(current_user)):
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        row = con.execute(
            """SELECT m.id,m.group_id FROM e2ee_group_messages m
               JOIN group_members gm ON gm.group_id=m.group_id
               WHERE m.id=? AND gm.user_id=?""",
            (message_id, user["id"]),
        ).fetchone()
        if row is None:
            raise HTTPException(404, "Group message or active membership not found")
        if data.status == "read":
            con.execute(
                """UPDATE e2ee_group_receipts
                   SET delivered_at=COALESCE(delivered_at,?),read_at=COALESCE(read_at,?)
                   WHERE message_id=? AND user_id=?""",
                (now, now, message_id, user["id"]),
            )
        else:
            con.execute(
                """UPDATE e2ee_group_receipts SET delivered_at=COALESCE(delivered_at,?)
                   WHERE message_id=? AND user_id=?""",
                (now, message_id, user["id"]),
            )
    return {"id": message_id, "status": data.status}
