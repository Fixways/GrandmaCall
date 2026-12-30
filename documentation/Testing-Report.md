# Testing report, version 1.0

Date: 30 December 2026

## Summary

- **No test was run on a phone or emulator.** Nothing below claims otherwise.
- **The APKs have not been compiled yet.** The environment had no Android SDK and no access to download one. The first real compile happens in your build.
- **The shared library passed all 40 automated tests.** It holds the protocol, pairing, encryption, discovery, retry and duplicate handling that both apps use.
- **You need to run the phone tests below** before you rely on the apps. Do numbers 4, 5, 6, 11, 21 and 25 first.

## What was checked here

| Check | Result |
|---|---|
| 40 automated tests, real TLS 1.3 connections between a sender and a receiver on one computer | Passed |
| 240 calls over a deliberately bad link that cut 168 of 395 connections | Every call rang exactly once and every answer arrived |
| Certificate and handshake tested against OpenSSL | Accepted. TLS 1.2 and clients without a certificate are refused |
| Android code of both apps compiled against hand-written stand-ins for the Android and Compose APIs | No errors. This finds typing and logic mistakes, not wrong assumptions about Android itself |
| Gradle scripts run with a stand-in Android plugin, in all three signing modes | Correct file names and signing choice |
| Manifest classes and resources | All references resolve |
| Alarm sounds measured | No clipping, clean loop points |
| Both apps use the same protocol | Yes. Both use the same `shared` module, protocol version 1 |

### Measured delivery time

From tap to "alarm confirmed". Both ends ran on one computer, so this is the software's own cost without Wi-Fi.

| Condition | Median | Worst |
|---|---|---|
| Direct connection, 15 calls | 11 ms | 16 ms |
| Bad link, 10 to 60 ms added to each packet, many cuts, 240 calls | 310 to 780 ms, depending on the pattern | 2.9 s |

Real Wi-Fi and a sleeping phone add time. Panggil Api's maintenance page shows the real figure after each **Test call**.

### Faults found and fixed by these tests

- The freshness check on a call started too late.
- A refused phone was sometimes reported as a network fault.
- The listener could not reopen its port straight after a Wi-Fi drop.

## Phone tests

**Checked here** shows what the automated tests already cover. "Design only" means the code exists but only a phone can prove it.

For each test, call from Grandma's phone. Unless stated otherwise, expect: green screen, loud sound, vibration, then API DAH TERIMA on her phone after you tap.

### Network

| # | Test | Do this | Expect | Checked here |
|---|---|---|---|---|
| 1 | Same router | Both phones on the main router | Alarm within about a second | Call logic |
| 2 | Different access points | One phone on the main router, one on the Mercury | Same as 1 | Call logic |
| 3 | No internet | Unplug the modem's internet line, keep Wi-Fi on, leave mobile data **on** | Same as 1 | Design only |
| 13 | Wi-Fi drops | Turn S24 Wi-Fi off, call, turn it on within 20 s | MEMANGGIL, then the alarm | Yes |
| 14 | Router restart | Restart the router, wait until both phones reconnect, call | Alarm | Reconnect logic |
| 15 | Address change | In the router, reserve a different address for the S24 and reconnect it | First call still works, perhaps a second slower | Yes, including the search of the whole subnet |

### Receiver state

| # | Test | Do this | Expect | Checked here |
|---|---|---|---|---|
| 4 | Locked | Lock the S24 | Screen lights up above the lock screen | Design only |
| 5 | Screen off | Leave it face up for 10 minutes | Same as 4 | Design only |
| 6 | Another app | Play YouTube, then a game | Fullscreen alarm. YouTube pauses | Design only |
| 7 | Silent mode | Set to silent | Full sound | Design only |
| 8 | Do Not Disturb | Turn it on with alarms allowed. Repeat with alarms blocked | Sound. Then no sound, and Setup shows a red warning | Design only |
| 9 | Bluetooth earbuds | Connect them, set alarm volume to half, call | Phone speaker at half volume. Never loud in the ears | Volume rules |
| 10 | Power saving | Turn it on | Alarm | Design only |
| 11 | Receiver restart | Restart, do **not** unlock, wait 2 minutes, call | Alarm. Repeat after unlocking | Design only |
| 21 | Overnight | Leave it unplugged and unused for 8 hours, then call | Alarm. Check Diagnostics for restarts | Design only |
| 24 | Removed from recents | Swipe Nenek away, wait a minute, call | Alarm | Design only |
| 25 | Deep Doze | Leave the S24 still, unplugged and dark for 2 hours, call | Alarm, perhaps a few seconds slower | Design only |

With a computer, test 25 can be forced: `adb shell dumpsys battery unplug`, then `adb shell dumpsys deviceidle force-idle`. Undo with `adb shell dumpsys deviceidle unforce` and `adb shell dumpsys battery reset`.

### Calls and security

| # | Test | Do this | Expect | Checked here |
|---|---|---|---|---|
| 12 | Sender restart | Restart Grandma's phone, tap the icon | Alarm, no new pairing | Stored data format |
| 16 | Rapid calls | Tap the icon or screen ten times quickly | One alarm | Yes |
| 17 | Duplicate messages | Automated only | One alarm | Yes |
| 18 | Unauthorised phone | Install Panggil Api on a third phone without pairing | It cannot call | Yes, also with stolen discovery data, a false receiver and a man in the middle |
| 19 | Fullscreen denied | Turn off fullscreen access and "Appear on top" | Sound, vibration and a banner with STOP | Design only |
| 20 | Local network denied | Remove the permission on the S24, then on the sender | Nenek: NOT READY. Sender: TAK BERJAYA with the reason | Sender logic |
| 22 | Volume restore | Set alarm volume to 5, call, stop, check it. Repeat and change the volume during the alarm | Back to 5. Then your new volume stays | Yes, also after a crash |
| 23 | Repeat calls | Call and answer five times | Five alarms, five history entries | Yes |

## Known limits

- If Nenek stops while ringing, it rings again when Android restarts it within 10 minutes. After that it reports a missed call.
- If the connection breaks at the very end of the 30 seconds, Grandma can see TAK BERJAYA although the alarm did start. The reverse, a false success, is not possible: the green screen needs the receiver's confirmation.
- `Force stop`, a Do Not Disturb mode that blocks alarms, and a phone that is off or out of Wi-Fi range cannot be overcome by any app.

## Run the automated tests yourself

```
./gradlew :shared:test
```

On macOS only `127.0.0.1` exists by default, so tests that move the receiver to another local address need Linux or Windows.
