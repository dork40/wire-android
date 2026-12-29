# wire's sounds

`make_sounds.py` computes them from scratch: a plucked steel wire, no samples and nobody else's music. They have the
same licence as the app (MIT). It writes several candidates; the app ships two of them, in `app/src/main/res/raw`:

- `ring_morse.ogg`, the ringtone: W-I-R-E in Morse code, loops without a seam
- `ping_w.ogg`, the message sound: the letter W

    python3 make_sounds.py out      needs numpy and ffmpeg
