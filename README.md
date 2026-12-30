# GrandmaCall

Two Android apps for one household. Grandma taps **Panggil Api**. The other phone, running **Nenek**, sounds a fullscreen alarm. A tap on that screen stops the alarm and tells Grandma it was seen.

- Works over home Wi-Fi only. No internet, accounts, cloud or Google Play Services.
- Android 10 to Android 17 (minSdk 29, targetSdk 37).

## Build

```
./gradlew :shared:test collectReleases        # Windows: gradlew.bat
```

Result: `releases/PanggilApi-v1.0.apk` and `releases/Nenek-v1.0.apk`. See `documentation/Installation-Guide.md` for the build without a computer, signing, installing and pairing.

## Modules

| Folder | Content |
|---|---|
| `shared/` | Protocol, pairing, encryption, discovery, call logic. Plain Kotlin with tests that run on any computer. |
| `androidkit/` | Android pieces both apps need: Wi-Fi binding, Keystore storage, mDNS, big lettering. |
| `sender/` | Panggil Api, `com.home.panggilapi` |
| `receiver/` | Nenek, `com.home.nenek` |

## How a call works

1. The sender dials the last address where Nenek proved its identity. After half a second it also searches: mDNS, a UDP broadcast, and one small packet to every address on the subnet.
2. Both phones authenticate with TLS 1.3 and accept only the certificate stored at pairing.
3. Nenek greets with a random number. The call must repeat it, so an old or recorded call is worthless.
4. Nenek starts the alarm and only then replies "ringing". That reply is what turns Grandma's screen green.
5. The connection stays open. A tap on the alarm sends "acknowledged".
6. If the connection drops, the sender asks again about the same call ID. The same ID never rings twice.

## Decisions worth knowing

- **Sockets are tied to the Wi-Fi network.** Otherwise Android sends traffic to mobile data when the router has no internet.
- **The age of a call is measured with a stopwatch, not a clock.** Two phones without internet can disagree about the time.
- **`USE_EXACT_ALARM` is required.** Without it, Android 17 silently mutes alarm sound and volume changes from a background app.
- **The alarm ignores touches for its first second.** Someone playing a game would otherwise "answer" it by accident.
- **Not requested:** `ACCESS_WIFI_STATE` and `MODIFY_AUDIO_SETTINGS`. Nothing here needs them.
- **Third-party code:** ZXing (QR codes). Everything else is Kotlin and AndroidX.
