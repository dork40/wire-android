# wire for Android

The Android app for [wire](https://github.com/dork40/wire), the encrypted peer-to-peer messenger.
Chat with people on desktop wire straight from your phone.

## What it does

- Pick a username and message other wire users, one-to-one or in groups
- Send files and images
- Compare safety numbers to make sure you're talking to the right person
- Watch a desktop screen share, or share your phone screen with a friend
- Messages go directly between devices over WebRTC, encrypted end to end

It speaks the same protocol as desktop wire 1.6 and newer (signed v3 handshake, AES-256-GCM
frames), so phones and computers can talk to each other.

## Install

On your phone, tap to download the APK and open it:

**[wire-android-1.0.2.apk](https://github.com/dork40/wire-android/releases/download/v1.0.2/wire-android-1.0.2.apk)**

(All versions are on the [releases page](https://github.com/dork40/wire-android/releases).) The first time, Android asks you to allow installs from your browser or file manager.
Android 10 or newer is required.

## Build it yourself

You need JDK 17 and the Android SDK.

```sh
./gradlew :app:testDebugUnitTest     # checks against vectors made by the desktop wire.py
./gradlew :app:assembleDebug
```

To regenerate the test vectors from a desktop wire checkout:

```sh
WIRE_SRC=../wire python tools/make_vectors.py > app/src/test/resources/vectors.json
```

## Privacy & security

Same design as desktop wire: messages are end-to-end encrypted between the two devices, keys
are made and kept on the device, and the directory server only helps people find each other.
See [what the server sees](https://github.com/dork40/wire#what-the-server-sees).

## License

MIT. See [LICENSE](LICENSE).

In short: free to use, change and fork, without any warranty, and at your own risk.
See the [disclaimer](DISCLAIMER.md).
