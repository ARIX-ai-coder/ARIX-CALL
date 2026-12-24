"""Authenticated public pre-key directory for ARIX CALL.

Private identity/session keys must remain on user devices. This module only
stores public Signal Protocol key material and atomically hands out one-time
prekeys. Clients must verify signed-prekey signatures and identity fingerprints.
"""
import base64
import re
import time
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field, field_validator

from main import current_user, db

router = APIRouter(prefix="/e2ee", tags=["end-to-end-encryption"])
_B64_RE = re.compile(r"^[A-Za-z0-9_+/=-]+$")


def _validate_public_blob(value: str) -> str:
    if not _B64_RE.fullmatch(value):
        raise ValueError("Key material must be base64 encoded")
    try:
        base64.b64decode(value + "=" * (-len(value) % 4), altchars=b"-_", validate=True)
    except Exception as exc:
        raise ValueError("Invalid base64 key material") from exc
    return value


class OneTimePreKey(BaseModel):
    key_id: int = Field(ge=0, le=2147483647)
    public_key: str = Field(min_length=40, max_length=256)

    @field_validator("public_key")
    @classmethod
    def validate_public_key(cls, value: str) -> str:
        return _validate_public_blob(value)


class PublishPreKeys(BaseModel):
    device_id: str = Field(min_length=16, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    registration_id: int = Field(ge=1, le=16380)
    identity_key: str = Field(min_length=40, max_length=256)
    signed_prekey_id: int = Field(ge=0, le=2147483647)
    signed_prekey: str = Field(min_length=40, max_length=256)
    signed_prekey_signature: str = Field(min_length=40, max_length=256)
    kyber_prekey_id: Optional[int] = Field(default=None, ge=0, le=2147483647)
    kyber_prekey: Optional[str] = Field(default=None, min_length=40, max_length=2048)
    kyber_prekey_signature: Optional[str] = Field(default=None, min_length=40, max_length=256)
    one_time_prekeys: list[OneTimePreKey] = Field(default_factory=list, max_length=100)

    @field_validator("identity_key", "signed_prekey", "signed_prekey_signature", "kyber_prekey", "kyber_prekey_signature")
    @classmethod
    def validate_key_blobs(cls, value: Optional[str]) -> Optional[str]:
        return _validate_public_blob(value) if value is not None else None


class RevokeDevice(BaseModel):
    device_id: str = Field(min_length=16, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")


def _require_accepted_contact(con, owner_id: str, peer_id: str) -> None:
    accepted = con.execute(
        """SELECT 1 FROM contact_requests WHERE status='accepted' AND
           ((requester_id=? AND recipient_id=?) OR
            (requester_id=? AND recipient_id=?))""",
        (owner_id, peer_id, peer_id, owner_id),
    ).fetchone()
    if accepted is None:
        raise HTTPException(403, "Accept the contact request before accessing E2EE keys")


def _ensure_tables(con) -> None:
    con.execute(
        """CREATE TABLE IF NOT EXISTS e2ee_devices(
          user_id TEXT NOT NULL, device_id TEXT NOT NULL, registration_id INTEGER NOT NULL,
          identity_key TEXT NOT NULL, signed_prekey_id INTEGER NOT NULL,
          signed_prekey TEXT NOT NULL, signed_prekey_signature TEXT NOT NULL,
          kyber_prekey_id INTEGER, kyber_prekey TEXT, kyber_prekey_signature TEXT,
          updated_at INTEGER NOT NULL, PRIMARY KEY(user_id,device_id))"""
    )
    columns = {row["name"] for row in con.execute("PRAGMA table_info(e2ee_devices)").fetchall()}
    for name, sql_type in (("kyber_prekey_id", "INTEGER"), ("kyber_prekey", "TEXT"), ("kyber_prekey_signature", "TEXT")):
        if name not in columns:
            con.execute(f"ALTER TABLE e2ee_devices ADD COLUMN {name} {sql_type}")
    con.execute(
        """CREATE TABLE IF NOT EXISTS e2ee_one_time_prekeys(
          user_id TEXT NOT NULL, device_id TEXT NOT NULL, key_id INTEGER NOT NULL,
          public_key TEXT NOT NULL, created_at INTEGER NOT NULL,
          PRIMARY KEY(user_id,device_id,key_id))"""
    )


@router.post("/prekeys/publish")
def publish_prekeys(data: PublishPreKeys, user=Depends(current_user)):
    """Publish public keys for this signed-in device; private keys never leave it."""
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        existing = con.execute(
            "SELECT identity_key FROM e2ee_devices WHERE user_id=? AND device_id=?",
            (user["id"], data.device_id),
        ).fetchone()
        if existing and existing["identity_key"] != data.identity_key:
            raise HTTPException(
                409,
                "This device ID is already bound to another identity key. Revoke it before rotating identity.",
            )
        con.execute(
            """INSERT INTO e2ee_devices(
              user_id,device_id,registration_id,identity_key,signed_prekey_id,
              signed_prekey,signed_prekey_signature,kyber_prekey_id,kyber_prekey,
              kyber_prekey_signature,updated_at)
              VALUES(?,?,?,?,?,?,?,?,?,?,?)
              ON CONFLICT(user_id,device_id) DO UPDATE SET
                registration_id=excluded.registration_id,
                signed_prekey_id=excluded.signed_prekey_id,
                signed_prekey=excluded.signed_prekey,
                signed_prekey_signature=excluded.signed_prekey_signature,
                kyber_prekey_id=excluded.kyber_prekey_id,
                kyber_prekey=excluded.kyber_prekey,
                kyber_prekey_signature=excluded.kyber_prekey_signature,
                updated_at=excluded.updated_at""",
            (user["id"], data.device_id, data.registration_id, data.identity_key,
             data.signed_prekey_id, data.signed_prekey, data.signed_prekey_signature,
             data.kyber_prekey_id, data.kyber_prekey, data.kyber_prekey_signature, now),
        )
        for item in data.one_time_prekeys:
            con.execute(
                """INSERT OR IGNORE INTO e2ee_one_time_prekeys(
                   user_id,device_id,key_id,public_key,created_at) VALUES(?,?,?,?,?)""",
                (user["id"], data.device_id, item.key_id, item.public_key, now),
            )
        count = con.execute(
            "SELECT COUNT(*) AS n FROM e2ee_one_time_prekeys WHERE user_id=? AND device_id=?",
            (user["id"], data.device_id),
        ).fetchone()["n"]
    return {"status": "published", "device_id": data.device_id, "one_time_prekeys_available": count}


@router.get("/devices/{uid}")
def list_identity_devices(uid: str, user=Depends(current_user)):
    """List public identity keys so clients can show/verify safety fingerprints."""
    if not re.fullmatch(r"[0-9]{10}", uid):
        raise HTTPException(400, "Enter a valid 10-digit UID")
    with db() as con:
        peer = con.execute("SELECT id FROM users WHERE uid=?", (uid,)).fetchone()
        if peer is None:
            raise HTTPException(404, "UID not found")
        if peer["id"] == user["id"]:
            peer_id = user["id"]
        else:
            _require_accepted_contact(con, user["id"], peer["id"])
            peer_id = peer["id"]
        _ensure_tables(con)
        rows = con.execute(
            """SELECT device_id,registration_id,identity_key,updated_at
               FROM e2ee_devices WHERE user_id=? ORDER BY updated_at DESC""",
            (peer_id,),
        ).fetchall()
    return {"uid": uid, "devices": [dict(row) for row in rows]}


@router.get("/prekeys/{uid}")
def claim_prekey_bundle(uid: str, user=Depends(current_user)):
    """Return public prekey bundles and consume at most one OTP per device."""
    if not re.fullmatch(r"[0-9]{10}", uid):
        raise HTTPException(400, "Enter a valid 10-digit UID")
    now = int(time.time())
    with db() as con:
        _ensure_tables(con)
        peer = con.execute("SELECT id FROM users WHERE uid=?", (uid,)).fetchone()
        if peer is None:
            raise HTTPException(404, "UID not found")
        if peer["id"] == user["id"]:
            raise HTTPException(400, "Cannot establish a session with your own account")
        _require_accepted_contact(con, user["id"], peer["id"])
        con.execute("BEGIN IMMEDIATE")
        devices = con.execute(
            """SELECT device_id,registration_id,identity_key,signed_prekey_id,
                      signed_prekey,signed_prekey_signature,kyber_prekey_id,
                      kyber_prekey,kyber_prekey_signature
               FROM e2ee_devices WHERE user_id=? ORDER BY updated_at DESC""",
            (peer["id"],),
        ).fetchall()
        bundles = []
        for device in devices:
            otp = con.execute(
                """SELECT key_id,public_key FROM e2ee_one_time_prekeys
                   WHERE user_id=? AND device_id=? ORDER BY created_at,key_id LIMIT 1""",
                (peer["id"], device["device_id"]),
            ).fetchone()
            if otp:
                con.execute(
                    "DELETE FROM e2ee_one_time_prekeys WHERE user_id=? AND device_id=? AND key_id=?",
                    (peer["id"], device["device_id"], otp["key_id"]),
                )
            bundles.append({
                **dict(device),
                "one_time_prekey": dict(otp) if otp else None,
            })
    return {"uid": uid, "devices": bundles, "issued_at": now}


@router.post("/devices/revoke")
def revoke_own_device(data: RevokeDevice, user=Depends(current_user)):
    with db() as con:
        _ensure_tables(con)
        cur = con.execute(
            "DELETE FROM e2ee_devices WHERE user_id=? AND device_id=?",
            (user["id"], data.device_id),
        )
        con.execute(
            "DELETE FROM e2ee_one_time_prekeys WHERE user_id=? AND device_id=?",
            (user["id"], data.device_id),
        )
        if cur.rowcount != 1:
            raise HTTPException(404, "Device not found")
    return {"status": "revoked", "device_id": data.device_id}
