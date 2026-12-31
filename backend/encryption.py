"""Field-level encryption for Orbit.

Implements AES-256-GCM authenticated encryption with per-user keys derived via
HKDF-SHA256 from the ``ENCRYPTION_MASTER_KEY`` environment variable. If the
master key is not configured (for example in local dev/tests), a process-local
ephemeral key is generated so nothing is ever written to disk in plaintext.

Ciphertext format::

    enc:v1:<urlsafe-base64(nonce || ciphertext || tag)>

Values that do not carry the ``enc:v1:`` prefix are treated as legacy
plaintext and returned unchanged so existing databases remain readable.
"""

from __future__ import annotations

import base64
import logging
import os
import secrets
import threading
from typing import Any

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

logger = logging.getLogger(__name__)

PREFIX = "enc:v1:"
NONCE_SIZE = 12
KEY_SIZE = 32
_SALT = b"orbit-field-encryption-salt-v1"

_EPHEMERAL_MASTER_KEY: bytes | None = None
_EPHEMERAL_LOCK = threading.Lock()
_DEFAULT_ENCRYPTOR: "FieldEncryptor | None" = None
_DEFAULT_LOCK = threading.Lock()


class EncryptionError(ValueError):
    """Raised when ciphertext cannot be decrypted or is malformed."""


def _parse_master_key(raw: str) -> bytes:
    """Accepts either a base64-encoded 32-byte key or an arbitrary secret string."""
    value = raw.strip()
    if not value:
        raise ValueError("Empty encryption master key")
    try:
        padded = value + "=" * (-len(value) % 4)
        decoded = base64.urlsafe_b64decode(padded.encode("ascii"))
        if len(decoded) == KEY_SIZE:
            return decoded
    except Exception:
        pass
    try:
        decoded = base64.b64decode(value, validate=True)
        if len(decoded) == KEY_SIZE:
            return decoded
    except Exception:
        pass
    return value.encode("utf-8")


def _ephemeral_master_key() -> bytes:
    global _EPHEMERAL_MASTER_KEY
    if _EPHEMERAL_MASTER_KEY is None:
        with _EPHEMERAL_LOCK:
            if _EPHEMERAL_MASTER_KEY is None:
                _EPHEMERAL_MASTER_KEY = secrets.token_bytes(KEY_SIZE)
                logger.warning(
                    "ENCRYPTION_MASTER_KEY is not set; using an ephemeral in-memory "
                    "development key. Encrypted data will not survive a restart."
                )
    return _EPHEMERAL_MASTER_KEY


def _resolve_master_key(master_key: str | bytes | None = None) -> bytes:
    if isinstance(master_key, bytes):
        return master_key if len(master_key) == KEY_SIZE else _parse_master_key(
            master_key.decode("utf-8", errors="ignore")
        )
    if isinstance(master_key, str) and master_key.strip():
        return _parse_master_key(master_key)
    env_value = os.environ.get("ENCRYPTION_MASTER_KEY", "")
    if env_value.strip():
        return _parse_master_key(env_value)
    return _ephemeral_master_key()


class FieldEncryptor:
    """AES-256-GCM field encryptor with HKDF-SHA256 per-user key derivation."""

    def __init__(self, master_key: str | bytes | None = None) -> None:
        self._master_key = _resolve_master_key(master_key)
        self._key_cache: dict[tuple[str, str], bytes] = {}
        self._lock = threading.Lock()

    def derive_key(self, user_id: Any, purpose: str = "field") -> bytes:
        cache_key = (str(user_id), purpose)
        cached = self._key_cache.get(cache_key)
        if cached is not None:
            return cached
        derived = HKDF(
            algorithm=hashes.SHA256(),
            length=KEY_SIZE,
            salt=_SALT,
            info=f"orbit:{purpose}:user:{user_id}".encode("utf-8"),
        ).derive(self._master_key)
        with self._lock:
            self._key_cache.setdefault(cache_key, derived)
            return self._key_cache[cache_key]

    def _aad(self, user_id: Any, purpose: str) -> bytes:
        return f"{PREFIX}|{purpose}|user:{user_id}".encode("utf-8")

    def encrypt(self, value: str | None, user_id: Any, purpose: str = "field") -> str:
        if value is None:
            return ""
        if not isinstance(value, str):
            value = str(value)
        if value == "" or value.startswith(PREFIX):
            return value
        key = self.derive_key(user_id, purpose)
        nonce = secrets.token_bytes(NONCE_SIZE)
        ciphertext = AESGCM(key).encrypt(nonce, value.encode("utf-8"), self._aad(user_id, purpose))
        token = base64.urlsafe_b64encode(nonce + ciphertext).decode("ascii")
        return f"{PREFIX}{token}"

    def decrypt(self, value: str | None, user_id: Any, purpose: str = "field") -> str:
        if value is None:
            return ""
        if not isinstance(value, str):
            value = str(value)
        if not value.startswith(PREFIX):
            return value
        raw = value[len(PREFIX) :]
        try:
            blob = base64.urlsafe_b64decode(raw.encode("ascii"))
        except Exception as exc:
            raise EncryptionError("Malformed encrypted value.") from exc
        if len(blob) <= NONCE_SIZE:
            raise EncryptionError("Encrypted value is too short.")
        nonce, ciphertext = blob[:NONCE_SIZE], blob[NONCE_SIZE:]
        key = self.derive_key(user_id, purpose)
        try:
            plaintext = AESGCM(key).decrypt(nonce, ciphertext, self._aad(user_id, purpose))
        except InvalidTag as exc:
            raise EncryptionError("Encrypted value failed authentication.") from exc
        return plaintext.decode("utf-8")

    def encrypt_message(self, content: str | None, user_id: Any) -> str:
        return self.encrypt(content, user_id, purpose="message")

    def decrypt_message(self, content: str | None, user_id: Any) -> str:
        return self.decrypt(content, user_id, purpose="message")

    def encrypt_conversation_field(self, value: str | None, user_id: Any, field: str) -> str:
        return self.encrypt(value, user_id, purpose=f"conversation:{field}")

    def decrypt_conversation_field(self, value: str | None, user_id: Any, field: str) -> str:
        return self.decrypt(value, user_id, purpose=f"conversation:{field}")

    def encrypt_api_key(self, api_key: str | None, user_id: Any) -> str:
        return self.encrypt(api_key, user_id, purpose="api-key")

    def decrypt_api_key(self, ciphertext: str | None, user_id: Any) -> str:
        return self.decrypt(ciphertext, user_id, purpose="api-key")


def get_encryptor() -> FieldEncryptor:
    global _DEFAULT_ENCRYPTOR
    if _DEFAULT_ENCRYPTOR is None:
        with _DEFAULT_LOCK:
            if _DEFAULT_ENCRYPTOR is None:
                _DEFAULT_ENCRYPTOR = FieldEncryptor()
    return _DEFAULT_ENCRYPTOR


def encrypt_field(value: str | None, user_id: Any, purpose: str = "field") -> str:
    return get_encryptor().encrypt(value, user_id, purpose)


def decrypt_field(value: str | None, user_id: Any, purpose: str = "field") -> str:
    return get_encryptor().decrypt(value, user_id, purpose)


def encrypt_message(content: str | None, user_id: Any) -> str:
    return get_encryptor().encrypt_message(content, user_id)


def decrypt_message(content: str | None, user_id: Any) -> str:
    return get_encryptor().decrypt_message(content, user_id)


def encrypt_api_key(api_key: str | None, user_id: Any) -> str:
    return get_encryptor().encrypt_api_key(api_key, user_id)


def decrypt_api_key(ciphertext: str | None, user_id: Any) -> str:
    return get_encryptor().decrypt_api_key(ciphertext, user_id)
