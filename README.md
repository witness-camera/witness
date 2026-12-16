# Witness Camera: source code

This is the source code of Witness Camera for iPhone and Android, published so
that anyone can check what the app does with their footage: that recordings
upload only to the cloud account you connect, how the SHA-256 fingerprints and
crew encryption work, and that Witness Realtime streams are end-to-end encrypted
before they leave the phone.

**It is source-available, not open source.** You can read, build and run it to
verify it. You cannot republish it, ship it to any app store, or base another app
on it. See [LICENSE.md](LICENSE.md), [NOTICE](NOTICE) and [TRADEMARK.md](TRADEMARK.md).
Copies published in breach of the licence will be reported to Apple, Google and
hosting providers for removal.

Get the official app: [App Store](https://apps.apple.com/us/app/witness-camera-beyond-reach/id6800375426) ·
[Google Play](https://play.google.com/store/apps/details?id=com.witnessrecord.app) ·
[witnesscamera.com](https://witnesscamera.com)

## What's in here

| Feature | Where to look |
|---|---|
| Recording, chunked upload to your own Google Drive, Dropbox or WebDAV | `ios/WitnessRecord/Capture`, `ios/WitnessRecord/Services` (`ChunkStore`, `*Provider`); `android/.../capture`, `android/.../service/storage` |
| SHA-256 fingerprints; the video watermark and its verifier | `Hashing` on both platforms; `ios/WatermarkKit` |
| Crew: shared, encrypted recordings | `Crew*` files in `ios/WitnessRecord/Services` and `android/.../service` |
| **Witness Realtime**: live streaming to a private watch link | `ios/WitnessRecord/Services/Live`, `android/.../live` |
| Emergency contacts, added with one QR scan, and instant alerts | `ContactExchange` and `ContactInvite` on both, `ios/WitnessNotificationService`, `ios/Shared/PushBox.swift`, `android/.../live/PushBox.kt`, `LiveAlertService.kt` |
| Transcripts of recordings, on the phone (iOS asks before using Apple's servers for a language it can't do on the device; Android never does) | `Transcriber` on both platforms |

(`android/...` is `android/app/src/main/java/com/witnessrecord/app`.)

## Witness Realtime and the relay

Realtime is the one feature that uses a Witness-run server, a relay that passes
the stream to the people you share it with. The relay never sees your video:

- Each stream is sealed on the phone with AES-256-GCM under a key made for that
  stream (`LiveCrypto`). The key travels only in the watch link's `#fragment`,
  which browsers never send to a server, or wrapped for a contact's own key.
  The relay stores ciphertext it cannot read.
- Each segment's hash is chained to the previous one and signed with a key on
  the device, so a dropped, reordered or altered segment shows.
- Each contact gets their own link, so a forwarded link can be traced.
- Streams are deleted from the relay after 30 days. Keep a permanent copy with
  Evidence export or in your own cloud.
- Alerts to contacts are sealed for the receiving phone before they go through
  Apple's or Google's push service (`PushBox`).

The relay's code is not in this repository. Everything above happens in the app
code here, so the encryption can be checked without trusting the server.

## Building to verify

- iOS: install XcodeGen, in `ios/`, copy `Config/Secrets.example.xcconfig` to
  `Config/Secrets.xcconfig`, run `xcodegen generate`, open the project.
- Android: in `android/`, copy `local.properties.example` to `local.properties`, then
  `./gradlew assembleDebug` with JDK 17.

Without your own Google and Dropbox client IDs, those two sign-ins are disabled.
Without a relay URL and Firebase values, Realtime and instant alerts are hidden.
Recording, WebDAV and the rest of the app work. Unit tests for the Realtime
crypto, segmenter, uploader and contact exchange run with
`./gradlew testDebugUnitTest` in `android/`.

## Security

Found a vulnerability? See [SECURITY.md](SECURITY.md). Please report privately.
