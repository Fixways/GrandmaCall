"""Real calls between both finished APKs on one emulator. Run by the "Emulator test" workflow.

Both apps share one emulator, so the sender dials the emulator's own Wi-Fi address. Everything
else is real: Android's permissions, services, sound, lock screen, Doze and restart.
"""
import os
import re
import sqlite3
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

import cv2
import numpy as np

ADB = os.path.join(os.environ["ANDROID_HOME"], "platform-tools", "adb")
NENEK, SENDER = "com.home.nenek", "com.home.panggilapi"
results = []
os.makedirs("shots", exist_ok=True)


def adb(*args, timeout=60, binary=False):
    out = subprocess.run([ADB, *args], capture_output=True, timeout=timeout)
    return out.stdout if binary else (out.stdout + out.stderr).decode(errors="replace")


def sh(command, timeout=60):
    return adb("shell", command, timeout=timeout)


def check(name, ok, detail=""):
    results.append((name, bool(ok)))
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {str(detail).strip()[:400]}", flush=True)
    return ok


def until(test, seconds=15, pause=0.5):
    end = time.time() + seconds
    while True:
        value = test()
        if value or time.time() > end:
            return value
        time.sleep(pause)


def nodes():
    for _ in range(4):
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", timeout=40)
        text = sh("cat /sdcard/ui.xml")
        if "<hierarchy" in text:
            found = list(ET.fromstring(text[text.index("<?xml"):] if "<?xml" in text else text).iter("node"))
            if any("isn't responding" in words(n) for n in found):
                print("   emulator is slow:", [words(n) for n in found if words(n)][:1], flush=True)
                sh("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; input keyevent 66")
                time.sleep(10)
                continue
            return found
    return []


def words(node):
    return node.get("text") or node.get("content-desc") or ""


def visible():
    return [words(n) for n in nodes() if words(n)]


def find(label, exact=False):
    for node in nodes():
        if (words(node) == label) if exact else (label.lower() in words(node).lower()):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            if x2 > x1 and y2 > y1:
                return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def tap(label, exact=False, scroll=8):
    for _ in range(scroll + 1):
        spot = find(label, exact)
        if spot:
            sh(f"input tap {spot[0]} {spot[1]}")
            time.sleep(1)
            return True
        w, h = size()
        sh(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 4 // 10} 300")
        time.sleep(0.6)
    print("   not on screen:", label, "| visible:", visible())
    return False


def size():
    return tuple(map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]))


def shot(name):
    data = adb("exec-out", "screencap", "-p", binary=True)
    with open(f"shots/{name}.png", "wb") as f:
        f.write(data)
    return cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)


def resumed():
    return "\n".join(l.strip() for l in sh("dumpsys activity activities").splitlines() if "ResumedActivity" in l)


def alarm_screen():
    return "AlarmActivity" in resumed()


def alarm_players():
    return [l.strip() for l in sh("dumpsys audio").splitlines() if "USAGE_ALARM" in l and "state:started" in l]


def alarm_volume(value=None):
    if value is not None:
        sh(f"cmd media_session volume --stream 4 --set {value}")
    found = re.search(r"volume is (\d+) in range \[(\d+)\.\.(\d+)\]", sh("cmd media_session volume --stream 4 --get"))
    return (int(found.group(1)), int(found.group(3))) if found else (None, None)


def events(count=12):
    return sh(f"tail -n {count} /data/user_de/0/{NENEK}/files/events.log")


def history():
    base = f"/data/user_de/0/{NENEK}/databases"
    for name in ("history.db", "history.db-wal", "history.db-shm", "history.db-journal"):
        if os.path.exists(name):
            os.remove(name)
        adb("pull", f"{base}/{name}", name)
    db = sqlite3.connect("history.db")
    try:
        return db.execute("SELECT status, duplicates, alarm_at - received_at, ack_at - alarm_at FROM calls ORDER BY received_at").fetchall()
    finally:
        db.close()


def tap_icon():
    return sh(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {SENDER}/.MainActivity")


def tap_screen():
    w, h = size()
    sh(f"input tap {w // 2} {h // 2}")


def sender_says(label, seconds=6):
    return until(lambda: find(label), seconds, 0.1) is not None


def crashes():
    log = adb("logcat", "-d", "-b", "crash")
    return [l for l in log.splitlines() if NENEK in l or SENDER in l or "FATAL" in l]


def call():
    """Grandma taps the icon after her phone has forgotten the app: a cold start, the usual case."""
    if alarm_players():
        tap_screen()
        until(lambda: not alarm_players(), 6)
    sh(f"am force-stop {SENDER}")
    time.sleep(1.5)
    return tap_icon()


def sketch(image, columns=27, rows=30):
    """The screen as letters, so that the text log shows what a picture would."""
    small = cv2.resize(image, (columns, rows), interpolation=cv2.INTER_AREA).astype(int)
    def letter(p):
        b, g, r = p
        if max(p) < 70: return "#"
        if min(p) > 200: return "W"
        if g > 170 and r < 130 and b < 130: return "g"
        if r > 170 and g < 120: return "r"
        if r > 170 and g > 170 and b < 120: return "y"
        return "."
    return "\n".join("      " + "".join(letter(p) for p in row) for row in small)


def answer(name):
    """Stops a running alarm by touch and checks both sides."""
    until(alarm_screen, 15)
    time.sleep(2)
    tap_screen()
    stopped = until(lambda: not alarm_players(), 6)
    if not check(f"{name}: one touch stops the sound", stopped):
        print(sketch(shot("problem")))
        print("  ", sh("dumpsys power | grep mWakefulness="), resumed(), "\n   visible:", visible())
        print("  ", [l.strip()[:110] for l in sh("dumpsys window windows").splitlines() if re.match(r"\s*Window #\d+", l)][:12])
        for _ in range(5):  # Leave a clean state for the next scenario.
            sh("input keyevent 224")
            tap_screen()
            if until(lambda: not alarm_players(), 4):
                break
    check(f"{name}: alarm screen closes", until(lambda: not alarm_screen(), 6))


def print_problem():
    print("--- events\n" + events(25))
    print("--- resumed\n" + resumed())
    print("--- crash log\n" + adb("logcat", "-d", "-b", "crash")[-3500:])


def main(folder):
    adb("root")
    time.sleep(2)
    adb("wait-for-device")
    print("Android", sh("getprop ro.build.version.release").strip(), "API", sh("getprop ro.build.version.sdk").strip())
    sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
    sh("settings put system screen_off_timeout 1800000; svc power stayon true; locksettings set-disabled false")
    # A fresh virtual phone is busy for a while. Its own frozen-app dialogs would cover the apps.
    sh("settings put global hide_error_dialogs 1; settings put secure show_ime_with_hard_keyboard 0")
    until(lambda: float(sh("cat /proc/loadavg").split()[0]) < 3.0, 240, 5)
    sh("input keyevent 224; wm dismiss-keyguard; input keyevent 3")
    time.sleep(3)
    print("settled, load", sh("cat /proc/loadavg").strip(), flush=True)
    for apk in ("Nenek-v1.0.apk", "PanggilApi-v1.0.apk"):
        path = next(os.path.join(d, f) for d, _, fs in os.walk(folder) for f in fs if f == apk)
        out = adb("install", "-g", path, timeout=180)
        check(f"install {apk}", "Success" in out, out)
    sh(f"appops set {NENEK} SYSTEM_ALERT_WINDOW allow; dumpsys deviceidle whitelist +{NENEK}")
    adb("logcat", "-c")

    # ---- Nenek starts and listens
    sh(f"am start -n {NENEK}/.ui.MainActivity")
    check("Nenek opens", until(lambda: find("Listen for calls"), 30), visible())
    listening = until(lambda: "28620" in sh("ss -ltn 2>/dev/null || netstat -ltn"), 20)
    check("Nenek listens on its port", listening, events(4))
    shot("nenek-home")
    check("exact alarms granted at install", "granted=true" in "".join(
        l for l in sh(f"dumpsys package {NENEK}").splitlines() if "USE_EXACT_ALARM" in l))

    # ---- allow maximum volume, through the real setup page
    tap("Setup and permissions")
    shot("nenek-setup")
    check("maximum volume can be authorised", tap("Allow maximum volume", scroll=14))
    sh("input keyevent 4")
    time.sleep(1)

    # ---- pairing: read the QR code from the screen, type its code on the sender
    tap("Pair device")
    time.sleep(2)
    text, _, _ = cv2.QRCodeDetector().detectAndDecode(shot("nenek-pairing"))
    fields = dict(p.split("=", 1) for p in text.partition("?")[2].split("&") if "=" in p)
    if not check("pairing QR code is readable from the screen", {"a", "p", "f", "c"} <= fields.keys(), text[:40]):
        print_problem()
        return
    sh(f"am start -n {SENDER}/.MainActivity")
    check("unpaired Panggil Api opens setup by itself", until(lambda: find("Type the code"), 20))
    shot("sender-setup")
    tap("Type the code")
    tap("Code", exact=True)
    sh(f"input text {fields['c']}")
    tap("Address, for example")
    sh(f"input text {fields['a']}")
    time.sleep(1)
    shot("sender-typed-code")
    tap("Pair", exact=True)
    if not check("pairing succeeds", until(lambda: find("Paired with"), 20), visible()):
        print_problem()
        return
    tap("Test connection")
    said = until(lambda: next((words(n) for n in nodes() if "answered in" in words(n)), None), 15)
    check("sender's connection test", said, said)

    # ---- phone in use, Nenek in the background
    before, maximum = alarm_volume(3)
    sh("input keyevent 3")
    time.sleep(1)
    start = time.time()
    call()
    appeared = until(alarm_screen, 12, 0.1)
    check("in use: fullscreen alarm opens over another app", appeared, f"{time.time() - start:.1f}s {resumed()}")
    players = until(alarm_players, 5)
    check("in use: alarm sound is playing", players, players)
    check("in use: volume went to maximum", alarm_volume()[0] == maximum, f"{before} -> {alarm_volume()}")
    check("in use: vibrating", "com.home.nenek" in sh("dumpsys vibrator_manager"))
    time.sleep(2)
    image = shot("alarm-in-use")
    print(sketch(image))
    print("   windows:", [l.strip()[:120] for l in sh("dumpsys window windows").splitlines() if re.match(r"\s*Window #\d+", l)][:12])
    dark = (image.max(axis=2) < 60).astype(np.uint8)
    corners = [image[int(image.shape[0] * y), int(image.shape[1] * x)].tolist() for y, x in ((.03, .5), (.5, .01), (.97, .1))]
    ys, xs = np.where(dark[: int(dark.shape[0] * 0.89)] > 0)
    area = (np.ptp(xs) * np.ptp(ys)) / dark.size if len(xs) else 0
    green = all(g > 200 and b < 90 and r < 120 for b, g, r in corners)
    check("alarm colours and size", green and area > 0.55, f"background BGR {corners}, lettering covers {area:.0%}")
    image = shot("alarm-after-banner")
    top = image[: image.shape[0] // 4]
    white = float(((top.min(axis=2) > 200).sum()) / (top.shape[0] * top.shape[1]))
    check("no banner on top of the fullscreen alarm", white < 0.02, f"{white:.1%} white")
    answer("in use")
    check("in use: volume restored", until(lambda: alarm_volume()[0] == before, 5), alarm_volume())
    time.sleep(6)
    if tap("Got it", exact=True, scroll=0):
        print("   pressed Got it on Grandma's screen, as the guide says")
    seen = visible()
    check("Grandma's screen returns to PANGGIL API", "PANGGIL API" in seen, seen)
    idle = shot("sender-idle")
    print(sketch(idle))

    # ---- what Grandma sees after the answer (nothing else is measured, because it shows for 5 seconds)
    call()
    until(alarm_screen, 12, 0.1)
    time.sleep(2)
    tap_screen()
    # Pictures, because reading the screen as text takes longer than the five seconds it shows.
    frames = [shot(f"sender-answered-{n}") for n in range(6)]
    def lettering(image):
        return (image[:, :, 1] > 150) & (image[:, :, 0] < 120) & (image[:, :, 2] < 140)
    def on_black(image):
        return image[int(image.shape[0] * 0.97), image.shape[1] // 2].max() < 40
    answered = [f for f in frames if on_black(f) and lettering(f).mean() > 0.08 and (lettering(f) != lettering(idle)).mean() > 0.08]
    check("Grandma sees a different green message after the answer", answered, f"{len(answered)} of {len(frames)} pictures")
    if answered:
        print(sketch(answered[0], 40, 30))
    time.sleep(6)

    # ---- someone tapping all the time, as in a game: nothing in the first second counts
    w, h = size()
    calls = len(history())
    sh(f"am force-stop {SENDER}")
    tap_icon()
    end = time.time() + 20
    while time.time() < end:
        sh(f"for i in 1 2 3 4 5 6; do input tap {w // 2} {h // 2}; done")
        now = history()
        if len(now) > calls and now[-1][0] == "ANSWERED":
            break
    rows = history()
    check("constant tapping cannot answer within the first second", len(rows) == calls + 1 and rows[-1][3] is not None and rows[-1][3] >= 1000, rows)
    time.sleep(8)

    # ---- rotation, going home and coming back make no new call
    count = len(history())
    sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1")
    time.sleep(3)
    print(sketch(shot("sender-landscape"), 40, 16))
    sh("settings put system user_rotation 0")
    time.sleep(2)
    check("rotation makes no call", len(history()) == count, history())
    sh("input keyevent 3")
    time.sleep(1)
    sh("input keyevent 187")
    time.sleep(3)
    tap_screen()
    time.sleep(3)
    check("returning through Recents makes no call", len(history()) == count and SENDER in resumed(), f"{len(history())} of {count}, {resumed()}")

    # ---- leaving the alarm screen without answering: it comes back
    call()
    until(alarm_screen, 12)
    time.sleep(2)
    sh("input keyevent 3")
    time.sleep(1)
    check("home button does not end the alarm", until(alarm_screen, 12) and alarm_players(), resumed())
    answer("after the home button")
    time.sleep(6)
    tap_icon()
    time.sleep(3)
    answer("restored call")
    time.sleep(7)
    count = len(history())

    # ---- the icon again while the app is still open in the background: that is a call
    sh("input keyevent 3")
    time.sleep(1)
    tap_icon()
    check("icon while still open: calls", until(alarm_players, 12), len(history()))
    until(alarm_screen, 6)
    sh("settings put system user_rotation 1")
    time.sleep(3)
    print(sketch(shot("alarm-landscape"), 40, 16))
    sh("settings put system user_rotation 0")
    time.sleep(1)
    answer("icon while still open")
    check("exactly one new call", len(history()) == count + 1, history())

    # ---- without "Appear on top": banner with a working STOP button
    sh(f"appops set {NENEK} SYSTEM_ALERT_WINDOW ignore; input keyevent 3")
    call()
    check("banner only: sound still plays", until(alarm_players, 12), resumed())
    time.sleep(2)
    print(sketch(shot("alarm-banner")))
    sh("cmd statusbar expand-notifications")
    time.sleep(2)
    check("banner only: STOP button works", tap("STOP", exact=True, scroll=0) and until(lambda: not alarm_players(), 8), visible())
    sh(f"cmd statusbar collapse; appops set {NENEK} SYSTEM_ALERT_WINDOW allow")
    time.sleep(6)

    # ---- locked with a PIN, screen off
    sh("locksettings set-pin 1234; svc power stayon false")
    sh("input keyevent 223")
    sh(f"am force-stop {SENDER}")
    time.sleep(3)
    asleep = "Asleep" in sh("dumpsys power | grep mWakefulness=") or "Dozing" in sh("dumpsys power | grep mWakefulness=")
    tap_icon()
    check("locked: alarm screen shows", until(alarm_screen, 15, 0.2), f"was asleep={asleep}")
    check("locked: screen turned on", until(lambda: "Awake" in sh("dumpsys power | grep mWakefulness="), 5))
    check("locked: sound", until(alarm_players, 5))
    time.sleep(1)
    shot("alarm-locked")
    answer("locked")

    # ---- deep Doze
    sh("input keyevent 223; dumpsys battery unplug")
    time.sleep(2)
    doze = sh("dumpsys deviceidle force-idle deep")
    sh(f"am force-stop {SENDER}")
    time.sleep(3)
    tap_icon()
    check("deep Doze: alarm", until(alarm_players, 25, 0.3), doze)
    answer("deep Doze")
    sh("dumpsys deviceidle unforce; dumpsys battery reset")

    # ---- process killed
    old = sh(f"pidof {NENEK}").strip()
    sh(f"kill -9 {old}")
    back = until(lambda: sh(f"pidof {NENEK}").strip() not in ("", old) and "28620" in sh("ss -ltn 2>/dev/null || netstat -ltn"), 60, 1)
    check("listener returns after its process is killed", back, events(3))

    # ---- killed while ringing: rings again, volume still restored in the end
    alarm_volume(3)
    sh("input keyevent 224")
    call()
    until(alarm_players, 12)
    time.sleep(2)
    sh(f"kill -9 $(pidof {NENEK})")
    check("killed while ringing: rings again", until(alarm_players, 60, 1), events(4))
    until(alarm_screen, 10)
    answer("killed while ringing")
    check("killed while ringing: volume restored", until(lambda: alarm_volume()[0] == 3, 5), alarm_volume())

    check("every call in the history was answered", all(row[0] == "ANSWERED" for row in history()))
    print("--- history (status, duplicates, ms to alarm, ms to answer)")
    for row in history():
        print("   ", row)

    # ---- restart, before the first unlock
    problems = crashes()
    adb("reboot")
    time.sleep(15)
    adb("wait-for-device", timeout=300)
    until(lambda: sh("getprop sys.boot_completed").strip() == "1", 240, 2)
    adb("root")
    time.sleep(3)
    adb("wait-for-device")
    ready = until(lambda: "28620" in sh("ss -ltn 2>/dev/null || netstat -ltn"), 90, 2)
    locked = "RUNNING_LOCKED" in sh("dumpsys activity users") or "RUNNING_LOCKED" in sh("am get-started-user-state 0")
    check("restart: listening before the first unlock", ready and locked, f"locked={locked} " + events(3))
    print("   unlock:", sh("locksettings verify --old 1234").strip())
    for _ in range(6):
        if "RUNNING_UNLOCKED" in sh("am get-started-user-state 0"):
            break
        sh(f"input keyevent 224; input swipe {w // 2} {h * 8 // 10} {w // 2} {h // 10} 250")
        time.sleep(2)
        sh("input text 1234; input keyevent 66")
        if until(lambda: "RUNNING_UNLOCKED" in sh("am get-started-user-state 0"), 15, 1):
            break
    until(lambda: float(sh("cat /proc/loadavg").split()[0]) < 4.0, 150, 5)
    if not check("test phone could be unlocked", "RUNNING_UNLOCKED" in sh("am get-started-user-state 0")):
        return
    sh("input keyevent 224; wm dismiss-keyguard; input text 1234; input keyevent 66")
    time.sleep(2)
    sh("input keyevent 3")
    time.sleep(2)
    print("   user:", sh("am get-started-user-state 0").strip(), "|", resumed(), "| Wi-Fi:", re.findall(r"inet [\d.]+", sh("ip -4 addr show wlan0")))
    adb("logcat", "-c")
    alarm_volume(3)
    # The listener was started by the restart and not by a person: the strictest case for Android 17's sound rules.
    print("   started:", tap_icon().strip()[:300])
    if not check("after restart: sound with nobody having opened Nenek", until(alarm_players, 40), alarm_players()):
        print("   sender shows:", visible(), resumed())
        print("   nenek:", events(8))
        print("\n".join(l for l in adb("logcat", "-d").splitlines() if SENDER in l or NENEK in l or "ardening" in l)[-5000:])
    time.sleep(1)
    check("after restart: volume went to maximum", alarm_volume()[0] == maximum, alarm_volume())
    players = alarm_players()
    check("after restart: Android 17 does not mute it", players and all("mutedState:none" in l for l in players), players)
    print("   Android's own notes:", [l[-230:] for l in sh("dumpsys audio").splitlines() if NENEK in l and "ardening" in l][-3:])
    check("after restart: alarm screen", until(alarm_screen, 6), resumed())
    answer("after restart")

    problems += crashes()
    check("no crash in either app", not problems, problems[:6])
    if problems:
        print_problem()


try:
    main(sys.argv[1])
except Exception as error:  # Report what is known instead of only a stack trace.
    check("test script finished", False, repr(error))
    print_problem()
finally:
    failed = [name for name, ok in results if not ok]
    print(f"\n{len(results) - len(failed)} passed, {len(failed)} failed")
    for name in failed:
        print("  FAILED:", name)
    sys.exit(1 if failed else 0)
