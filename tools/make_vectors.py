"""Generate interop test vectors from the desktop Wire implementation.

Usage: WIRE_SRC=/path/to/wire python tools/make_vectors.py > app/src/test/resources/vectors.json

Everything is derived from fixed seeds, so the Kotlin side can recompute each
value and compare byte for byte. The names below are placeholders.
"""
import base64
import hashlib
import json
import os
import sys

sys.path.insert(0, os.environ.get("WIRE_SRC", "."))
os.environ.setdefault("XDG_DATA_HOME", "/tmp/wire-vectors-data")

import wire  # noqa: E402
from cryptography.fernet import Fernet  # noqa: E402
from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ed25519, x25519  # noqa: E402
from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # noqa: E402

b64 = wire.b64
RAW = serialization.Encoding.Raw, serialization.PublicFormat.Raw


def seed(label: str) -> bytes:
    return hashlib.sha256(label.encode()).digest()


def keys(label: str):
    xp = x25519.X25519PrivateKey.from_private_bytes(seed(label + "-x"))
    ep = ed25519.Ed25519PrivateKey.from_private_bytes(seed(label + "-ed"))
    return xp, xp.public_key().public_bytes(*RAW), ep, ep.public_key().public_bytes(*RAW)


ax, apub, aed, asig = keys("alice")
bx, bpub, bed, bsig = keys("bob")
ae = x25519.X25519PrivateKey.from_private_bytes(seed("alice-eph"))
be = x25519.X25519PrivateKey.from_private_bytes(seed("bob-eph"))
aep, bep = ae.public_key().public_bytes(*RAW), be.public_key().public_bytes(*RAW)
an, bn = seed("alice-nonce")[:16], seed("bob-nonce")[:16]
ts = 1765700000

hello_bytes = wire.peer_hello_v3_bytes("Alice", apub, asig, aep, an, ts)
static = ax.exchange(x25519.X25519PublicKey.from_public_bytes(bpub))
eph = ae.exchange(x25519.X25519PublicKey.from_public_bytes(bep))
key = wire.session_key(static, eph, [an, bn], [aep, bep])
key_b = wire.session_key(bx.exchange(x25519.X25519PublicKey.from_public_bytes(apub)),
                         be.exchange(x25519.X25519PublicKey.from_public_bytes(aep)), [bn, an], [bep, aep])
assert key == key_b

gcm_nonce = seed("gcm")[:12]
frames = {}
for aad, plain in [("wire-v1-message", "hello from the desktop"),
                   ("wire-v1-control", json.dumps({"kind": "typing"}, separators=(",", ":"))),
                   ("wire-v1-file-relay", json.dumps({"kind": "end", "id": "0" * 32, "size": 3}, separators=(",", ":"))),
                   ("wire-v1-image", json.dumps({"kind": "accept", "id": "1" * 32}, separators=(",", ":")))]:
    frames[aad] = {"plain": plain, "ct": b64(AESGCM(key).encrypt(gcm_nonce, plain.encode(), aad.encode()))}

chunk = bytes(range(256)) * 512 + b"tail"  # 128 KiB + 4 bytes: two P2P chunks
pieces = [chunk[i:i + wire.P2P_FILE_CHUNK_BYTES] for i in range(0, len(chunk), wire.P2P_FILE_CHUNK_BYTES)]

secret = wire.derive("correct horse", seed("salt")[:16], wire.CURRENT_KDF)
fernet_key = base64.urlsafe_b64encode(secret)
fernet_token = Fernet(fernet_key)._encrypt_from_parts(b"identity json", ts, seed("iv")[:16]).decode()

out = {
    "alice": {"x_priv": b64(seed("alice-x")), "x_pub": b64(apub), "ed_priv": b64(seed("alice-ed")), "ed_pub": b64(asig),
              "eph_priv": b64(seed("alice-eph")), "eph_pub": b64(aep), "nonce": b64(an)},
    "bob": {"x_priv": b64(seed("bob-x")), "x_pub": b64(bpub), "ed_priv": b64(seed("bob-ed")), "ed_pub": b64(bsig),
            "eph_priv": b64(seed("bob-eph")), "eph_pub": b64(bep), "nonce": b64(bn)},
    "timestamp": ts,
    "hello_bytes": b64(hello_bytes),
    "hello_signature": b64(aed.sign(hello_bytes)),
    "session_key": b64(key),
    "gcm_nonce": b64(gcm_nonce),
    "frames": frames,
    "safety_number": wire.safety_number(apub, asig, bpub, bsig),
    "fingerprint": wire.fingerprint(apub),
    "login_proof": b64(wire.login_proof_bytes("Alice", an)),
    "directory_proof": b64(wire.directory_proof_bytes("Alice", apub, asig, an)),
    "directory_identity": b64(wire.directory_identity_bytes("Alice", apub, asig)),
    "file": {"sha256": hashlib.sha256(chunk).hexdigest(), "chunk_bytes": wire.P2P_FILE_CHUNK_BYTES,
             "chunks": [hashlib.sha256(p).hexdigest() for p in pieces], "pattern": "range256x512+tail"},
    "scrypt": {"password": "correct horse", "salt": b64(seed("salt")[:16]), "kdf": wire.CURRENT_KDF, "secret": b64(secret)},
    "fernet": {"plain": "identity json", "time": ts, "iv": b64(seed("iv")[:16]), "token": fernet_token},
    "recovery_verifier": __import__("hmac").new(secret, b"wire-v2-identity-recovery", hashlib.sha256).hexdigest(),
}
print(json.dumps(out, indent=1))
