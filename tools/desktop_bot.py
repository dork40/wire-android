"""A real desktop wire 1.6 client (wire.Wire from wire.py) for end-to-end tests.

Usage: python tools/desktop_bot.py <name> <password> <host> <port> <command-file>

It signs up (first run) and logs in with the normal desktop code paths, then:
- accepts every room request, file offer and image offer automatically,
- prints everything wire prints (prefixed "WIRE:"),
- runs commands appended to <command-file>, one per line:
    open <user>          /open (asks the other side for a direct room)
    msg <user> <text>    send a chat message in the room with <user>
    send <user> <path>   send a file or image (desktop /send)
    group <name> <text>  send a group message (mesh fan-out)
    gcreate <name> <members...>
    gaccept <name>
    safety <user>        print the safety number
    quit
Downloads land in $HOME/Downloads/Wire of the (temporary) HOME you give it.
"""
import os
import sys
import threading
import time
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, os.environ.get("WIRE_SRC", "."))
import wire  # noqa: E402

if os.environ.get("WIRE_DEBUG_LOG"):
    import logging
    logging.basicConfig(filename=os.environ["WIRE_DEBUG_LOG"], level=logging.DEBUG,
                        format="%(asctime)s %(name)s %(message)s")
# A forkserver/spawn child (the viewer window process) re-imports __main__ from
# this file, which would sign in a second time and kick the bot offline.
if __name__ == "__main__":
    del sys.modules["__main__"].__file__

name, password, host, port, commands = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), Path(sys.argv[5])


def out(text: str) -> None:
    for line in str(text).splitlines() or [""]:
        print("WIRE:", line, flush=True)


wire.say = out
wire.toast = lambda text: out(f"[toast] {text}")
wire.redraw_prompt = lambda: None
wire.restart_blank_prompt_after_background_output = lambda *a, **k: None
def headless_viewer(frames, title, stop):
    """Stands in for the desktop viewer window: counts frames and saves the latest as a PNG."""
    import queue as q
    from PIL import Image
    count, start = 0, time.time()
    while not stop.is_set():
        try:
            frame = frames.get(timeout=0.5)
        except q.Empty:
            continue
        count += 1
        if count % 30 == 1:
            Image.fromarray(frame[:, :, :3][:, :, ::-1] if frame.shape[2] >= 3 else frame).save(os.environ.get("SHARE_PNG", "share.png"))
            print(f"WIRE: VIEWER frames={count} size={frame.shape[1]}x{frame.shape[0]} fps={count / max(1e-3, time.time() - start):.1f}", flush=True)


if os.environ.get("GRIM_CAPTURE"):
    # mss reads Xwayland, which is black on a Wayland desktop; grab the real screen with grim.
    import subprocess
    import numpy as np
    import wire_webrtc
    from PIL import Image
    import io

    class _Grim:
        monitors = [None, {"left": 0, "top": 0, "width": 1920, "height": 1200}]
        def __enter__(self): return self
        def __exit__(self, *a): return False
        def grab(self, mon):
            png = subprocess.run(["grim", "-t", "ppm", "-"], capture_output=True, check=True).stdout
            rgb = np.asarray(Image.open(io.BytesIO(png)).convert("RGB").resize((mon["width"], mon["height"])))
            return np.dstack([rgb[:, :, ::-1], np.full(rgb.shape[:2], 255, np.uint8)])

    wire_webrtc.mss.mss = _Grim

if os.environ.get("HEADLESS_VIEWER"):
    wire.screen_viewer_process = headless_viewer
    # Run the viewer in a thread: a forkserver child would re-run this script.
    import queue as _queue
    import types

    class _ThreadProcess(threading.Thread):
        def __init__(self, target, args=(), daemon=True):
            super().__init__(target=target, args=args, daemon=daemon)
        def terminate(self): pass

    _real_mp = wire.mp
    wire.mp = types.SimpleNamespace(Process=_ThreadProcess, Queue=lambda maxsize=0: _queue.Queue(maxsize), Event=threading.Event,
                                    __getattr__=None)
    for _name in dir(_real_mp):
        if not _name.startswith("_") and not hasattr(wire.mp, _name):
            setattr(wire.mp, _name, getattr(_real_mp, _name))
wire.save_directory_config("private", host, port)

app = wire.Wire()
with patch("getpass.getpass", return_value=password):
    if name.lower() not in wire.load_users():
        app.signup(name)
    app.login(name)

auto = threading.Event()


def auto_accept() -> None:
    while True:
        for requester in list(app.requests):
            app.requests.pop(requester, None)
            out(f"BOT accepting room from {requester}")
            app.server_send({"type": "accept", "from": requester})
        for code in list(app.pending_files):
            out(f"BOT accepting file {code[:6]}")
            try:
                app.answer_file_offer(code, True)
            except Exception as exc:
                out(f"BOT file accept failed: {exc}")
        for image_id in list(app.pending_images):
            peer = next(iter(app.peers.values()), None)
            if peer:
                out(f"BOT accepting image {image_id[:6]}")
                app.answer_image_offer(peer, image_id, True)
        for invite in list(app.group_invites):
            app.group_invites.pop(invite, None)
            app.server_send({"type": "group_accept_invite", "group": invite})
        time.sleep(0.3)


threading.Thread(target=auto_accept, daemon=True).start()
commands.touch()
done = 0
out("BOT ready")
while True:
    lines = commands.read_text().splitlines()
    for line in lines[done:]:
        done += 1
        parts = line.split(" ", 2)
        try:
            if parts[0] == "open":
                app.server_send({"type": "open", "to": parts[1]})
            elif parts[0] == "msg":
                app.send_message(app.peers[parts[1].lower()], parts[2])
                out(f"BOT sent message to {parts[1]}")
            elif parts[0] == "send":
                app.send_attachment(app.peers[parts[1].lower()], parts[2])
            elif parts[0] == "group":
                app.send_group_message(parts[1], parts[2])
                out("BOT sent group message")
            elif parts[0] == "gcreate":
                app.server_send({"type": "group_create", "name": parts[1], "members": parts[2].split()})
            elif parts[0] == "glist":
                app.server_send({"type": "group_list"})
            elif parts[0] == "safety":
                peer = app.peers[parts[1].lower()]
                out("SAFETY " + wire.safety_number(app.public, app.sign_public, peer.public_key, peer.sign_public))
            elif parts[0] == "history":
                for record in app.read_history(parts[1]):
                    out(f"HISTORY {record.get('from')}: {record.get('text')} delivered={record.get('delivered')} read={record.get('read')}")
            elif parts[0] == "share":
                opts = {"audio": True} if "audio" in parts[2:3] and "audio" in parts[2] else {}
                for tok in (parts[2].split() if len(parts) > 2 else []):
                    if tok.startswith("fps"):
                        opts["fps"] = int(tok[3:])
                    if tok == "audio":
                        opts["audio"] = True
                app.start_share(app.peers[parts[1].lower()], opts or None)
            elif parts[0] == "set":
                app.settings[parts[1]] = int(parts[2])
                out(f"BOT set {parts[1]}={parts[2]}")
            elif parts[0] == "shareaccept":
                for code in list(app.pending_shares):
                    app.answer_share_offer(code, True)
            elif parts[0] == "sharestats":
                app.show_share_stats()
            elif parts[0] == "sharestop":
                app.stop_screen_share()
            elif parts[0] == "srv":  # raw directory request, e.g. srv {"type": "friend_accept", "from": "x"}
                import json
                app.server_send(json.loads(line[4:]))
            elif parts[0] == "quit":
                app.close()
                sys.exit(0)
        except Exception as exc:
            out(f"BOT command failed: {line}: {type(exc).__name__}: {exc}")
    time.sleep(0.3)
