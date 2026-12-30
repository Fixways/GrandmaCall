# Installation guide

**APKs are not included.** The apps were written in an environment that has no Android SDK and cannot download one. This project builds both APKs with one command, or on GitHub without a computer.

## 1. Build the APKs

### Option A: GitHub Actions (no Android Studio)

1. Put this project in a **private** GitHub repository, on a branch called `main`.
2. Open **Actions > Create signing key (run once) > Run workflow**.
3. Open the finished run and download `signing-key-KEEP-PRIVATE`. It is deleted after one day.
4. Open `PASTE-INTO-GITHUB-SECRETS.txt`. In **Settings > Secrets and variables > Actions**, create two secrets with the names and values in that file.
5. Store `grandmacall-release.jks` and the password somewhere safe, then delete the download from GitHub.
6. Open **Actions > Build APKs > Run workflow**. Download `GrandmaCall-APKs` when it finishes.

`SIGNING-INFO.txt` in that download states which key was used.

### Option B: Android Studio

1. Install a current Android Studio (it must support Android Gradle Plugin 9.3).
2. **File > Open**, choose the `GrandmaCall` folder and wait for the sync. Accept the Android 17 (API 37) SDK if asked.
3. In the Terminal tab, run the commands from option C.

### Option C: Command line

Needs JDK 17 or newer and the Android SDK, with `ANDROID_HOME` set.

```
./scripts/create-signing-key.sh               # once only
./gradlew :shared:test collectReleases        # Windows: gradlew.bat
```

The APKs appear in `releases/`.

To check them:

```
$ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs releases/Nenek-v1.0.apk
```

## 2. Signing

| Build | Key used | Can update an installed app? |
|---|---|---|
| With `signing.properties` or the GitHub secrets | **Release** key, yours | Yes, always |
| Without them | **Development** key of that computer | Only from the same computer. On GitHub, never |

- Create the key before the first real installation.
- Use the same key for every version of both apps.
- Keep two copies of `grandmacall-release.jks` and its password. If you lose them, you must uninstall both apps and pair again.
- Never commit either file. `.gitignore` already blocks them.
- For an update, raise `versionCode` in `sender/build.gradle.kts` and `receiver/build.gradle.kts`, then build and install over the old app. Pairing and history stay.

## 3. Install

Do this on both phones: `Nenek-v1.0.apk` on your S24 Ultra, `PanggilApi-v1.0.apk` on Grandma's phone.

1. On a Samsung phone, switch off **Settings > Security and privacy > Auto Blocker**. Switch it on again afterwards.
2. Open the APK in My Files, allow installing from that source, and install.
3. If Play Protect warns about an unknown app, choose **More details > Install anyway**.

**Google's developer verification.** Google plans to extend this check to every country in 2027. Apps from unregistered developers then need its "advanced flow", which has extra warnings and a waiting time, or installation by USB with `adb install`. Install both apps before that reaches you, and expect it for later updates.

## 4. Set up

1. **S24 Ultra:** open Nenek, then **Setup and permissions**. Follow `Samsung-Setup-Guide.md`.
2. **Grandma's phone:** open Panggil Api. The maintenance page opens by itself. On Android 17, press **Allow local network**.
3. **S24 Ultra:** press **Pair device**. A QR code appears for five minutes.
4. **Grandma's phone:** press **Scan QR code** and point it at the S24.
5. **Grandma's phone:** press **Test call**. The S24 rings loudly. Tap its screen, and check that Grandma's phone says it was answered.
6. **Grandma's phone:** choose what the icon does, then press **Finish**. If Android says "Viewing full screen", press **Got it** once. Until then that box covers her screen and blocks her taps.
7. **Grandma's phone:** put the Panggil Api icon alone on the first home screen.

**If the camera does not work:** press **Type the code** and enter the code shown under the QR code. The address is optional.

## 5. The hidden maintenance page

Either of these opens it on Grandma's phone:

- Hold **two fingers** on the big PANGGIL API screen for **5 seconds**.
- **Settings > Apps > Panggil Api > Additional settings in the app** (the wording varies). This way does not place a call first.

## 6. If it does not work

| Grandma's phone says | Do this |
|---|---|
| Wi-Fi telefon ini tutup | Turn on Wi-Fi on her phone |
| Telefon Api tak dapat dihubungi | Open Nenek. It must say LISTENING. Then check the network, below |
| Telefon belum dipasangkan | Pair again |
| Tiada kebenaran rangkaian | Allow "Nearby devices" or "Local network" for Panggil Api |
| Penggera telefon Api tak berbunyi | Nenek could not sound, vibrate or notify. Open its Setup page |

**Network checks**

- Both phones must have an address with the same beginning, for example `192.168.1.x`. If the Mercury router gives out a different range, it is not in Access Point mode.
- Switch off "AP isolation", "client isolation" or "guest network" on both routers. These stop phones from reaching each other.
- In Nenek, press **Test connection**. This checks the S24 alone. In Panggil Api's maintenance page, **Test connection** checks both phones.
