"""Record voice packets from the desktop code for VoiceVectorsTest.

Usage: WIRE_SRC=/path/to/wire python tools/make_voice_vectors.py > app/src/test/resources/voice.json

A made-up voice (syllables of 220 Hz with two harmonics, see VoiceVectorsTest.voice) runs through the real
VoiceEngine of wire_voice.py; every plaintext it hands to the transport is written down, then the call signals
as wire.py seals them. No sound device is opened.
"""
import json
import math
import os
import sys

import numpy as np

sys.path.insert(0, os.environ.get("WIRE_SRC", "."))
os.environ.setdefault("XDG_DATA_HOME", "/tmp/wire-vectors-data")
import wire  # noqa: E402
import wire_voice as v  # noqa: E402


def voice(frames: int) -> np.ndarray:
    n = np.arange(frames * v.FRAME)
    t = n / v.RATE
    loud = np.where((n // 9600) % 3 == 2, 0.0, 6000.0)
    w = 2 * math.pi * 220 * t
    return (loud * (np.sin(w) + 0.5 * np.sin(2 * w) + 0.3 * np.sin(3 * w))).astype(np.int16)


class Plain:
    def process(self, near, far):
        return near


sent: list = []
engine = v.VoiceEngine({"voice_mode": "open"}, Plain)
engine.add("bob", sent.append, True)
engine.add("old", lambda data: None, False)
sound = voice(100)
for i in range(100):
    engine.process_capture(sound[i * v.FRAME:(i + 1) * v.FRAME])
engine.muted = True
engine.process_capture(sound[:v.FRAME])
engine.close()

key = bytes(range(32))


class Socket:
    """Collects what wire.py would write to the data channel."""
    def __init__(self):
        self.data = b""

    def sendall(self, data):
        self.data += data


def packet(call) -> dict:
    peer = wire.Peer("bob", Socket(), key, b"")
    call(peer)
    return json.loads(peer.sock.data[4:])


signals = [{"kind": "offer", "codecs": ["opus"]}, {"kind": "offer", "codecs": ["opus"], "mesh": True},
           {"kind": "accept", "codecs": ["opus"]}, {"kind": "end"}, {"kind": "roster", "names": ["anna", "bob", "carl"]},
           {"kind": "ping", "t": 12.5}, {"kind": "pong", "t": 12.5}, {"kind": "report", "loss": 1.25, "jitter": 3.5}]
print(json.dumps({
    "from": "wire " + open(os.path.join(os.environ.get("WIRE_SRC", "."), "VERSION.txt")).readline().strip(),
    "key": wire.b64(key),
    "packets": [wire.b64(p) for p in sent],
    "signals": [{"frame": s, "packet": packet(lambda p, s=s: p.send_voice_frame(s))} for s in signals],
    "audio": packet(lambda p: p.send_audio(sent[0])),
}, indent=1))
