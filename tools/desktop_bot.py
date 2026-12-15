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

name, password, host, port, commands = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), Path(sys.argv[5])


def out(text: str) -> None:
    for line in str(text).splitlines() or [""]:
        print("WIRE:", line, flush=True)


wire.say = out
wire.toast = lambda text: out(f"[toast] {text}")
wire.redraw_prompt = lambda: None
wire.restart_blank_prompt_after_background_output = lambda *a, **k: None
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
            elif parts[0] == "quit":
                app.close()
                sys.exit(0)
        except Exception as exc:
            out(f"BOT command failed: {line}: {type(exc).__name__}: {exc}")
    time.sleep(0.3)
