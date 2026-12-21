"""Desktop side of the JVM interop test: a real wire.Wire identity speaking over TCP.

Usage: python tools/peer_harness.py <port>
Listens once, runs Wire.p2p_handshake (the exact desktop code), then answers
each "msg" with the upper-cased text and finally a control frame, using the
desktop Peer methods. Prints READY when listening.
"""
import os
import socket
import sys
import tempfile

os.environ["XDG_DATA_HOME"] = tempfile.mkdtemp(prefix="wire-harness-")
sys.path.insert(0, os.environ.get("WIRE_SRC", "."))
import wire  # noqa: E402
from cryptography.fernet import Fernet  # noqa: E402
from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ed25519, x25519  # noqa: E402
from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # noqa: E402

RAW = serialization.Encoding.Raw, serialization.PublicFormat.Raw
app = wire.Wire()
app.name = "Desk"
app.private = x25519.X25519PrivateKey.generate()
app.public = app.private.public_key().public_bytes(*RAW)
app.sign_private = ed25519.Ed25519PrivateKey.generate()
app.sign_public = app.sign_private.public_key().public_bytes(*RAW)
app.history_key = Fernet.generate_key()

listener = socket.socket()
listener.bind(("127.0.0.1", int(sys.argv[1])))
listener.listen(1)
print("READY", flush=True)
sock, _ = listener.accept()
peer = app.p2p_handshake("Droid", sock)
print("SAFETY", wire.safety_number(app.public, app.sign_public, peer.public_key, peer.sign_public), flush=True)
while True:
    try:
        packet = wire.recv_frame(sock)
    except ConnectionError:
        break
    if not peer.accept_nonce(packet):
        print("REPLAY", flush=True)
        continue
    if packet["type"] == "msg":
        text = AESGCM(peer.key).decrypt(wire.unb64(packet["nonce"]), wire.unb64(packet["data"]), b"wire-v1-message").decode()
        print("GOT", text, flush=True)
        peer.send(text.upper(), packet["id"])
        peer.send_control({"kind": "message_read", "id": packet["id"]})
    elif packet["type"] == "file_relay":
        frame = AESGCM(peer.key).decrypt(wire.unb64(packet["nonce"]), wire.unb64(packet["data"]), b"wire-v1-file-relay")
        print("FILE", frame[:60].decode(), flush=True)
    elif packet["type"] == "file_bin":
        def got(_peer, _packet, frame, chunk):
            print("BIN", frame["kind"], bytes(chunk).decode(), flush=True)
        app.handle_file_relay = got
        app.handle_file_bin(peer, packet)
