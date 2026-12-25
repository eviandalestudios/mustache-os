#!/usr/bin/env python3
"""Tries the home screen, the volume limit and More apps on one running emulator.

Usage: screens-test.py APP.apk WIDTHxHEIGHT DENSITY SCREENSHOT_DIR
The emulator must be freshly wiped (no accounts), or Android refuses the device owner.
"""
import os, re, struct, subprocess, sys, time
import xml.etree.ElementTree as ET

PKG = "com.uskali.spotkiosk"
apk, size, density, shots = sys.argv[1:]
W, H = map(int, size.split("x"))
TABLET = W * 160 // int(density) >= 480
os.makedirs(shots, exist_ok=True)


def adb(*args, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout}{r.stderr}")
    return r.stdout + r.stderr


def sh(cmd):
    return adb("shell", cmd)


def nodes():
    sh("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml")
    xml = adb("exec-out", "cat", "/data/local/tmp/ui.xml")
    try:
        return list(ET.fromstring(xml[xml.index("<?xml"):xml.rindex(">") + 1]).iter("node"))
    except (ValueError, ET.ParseError):
        return []


def is_(n, rid):
    return n.get("resource-id").endswith("/" + rid)


def box(n):
    return tuple(map(int, re.findall(r"\d+", n.get("bounds"))))


def shot(name):
    with open(f"{shots}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def find(text=None, rid=None, timeout=60, scroll=False):
    end = time.time() + timeout
    seen = []
    while time.time() < end:
        seen = nodes()
        for n in seen:
            if (text is None or re.search(text, n.get("text"), re.I)) and (rid is None or is_(n, rid)):
                return n
        if scroll:
            sh("input swipe 200 600 200 350 400")
        time.sleep(0.5)
    shot("not-found")
    print(sh("dumpsys activity activities | grep -E 'ResumedActivity|mLockTaskModeState'"), adb("logcat", "-d", "-b", "crash"))
    raise AssertionError(f"not on screen: text={text} id={rid}; saw {[n.get('text') for n in seen if n.get('text')]}")


def tap(*args, **kw):
    x1, y1, x2, y2 = box(find(*args, **kw))
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")


def pin():
    for d in "123456":
        tap(rid="key_" + d)
    time.sleep(2)


def home():
    sh("input keyevent HOME")
    return find(rid="status")


def open_maintenance():
    x1, y1, x2, y2 = box(home())
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    sh(f"input swipe {x} {y} {x} {y} 1200")
    find("Maintenance", rid="pin_title")
    time.sleep(1); shot(f"pin-{side}")
    pin()
    # The note about old Android versions comes a moment after the page, and how long that is depends on the machine.
    for _ in range(20):
        find("^(Done|Got it)$"); time.sleep(2)
        seen = [(n.get("text") or "").lower() for n in nodes()]
        if "got it" in seen:
            tap("^Got it$"); time.sleep(1)
        elif "maintenance" in seen:
            break
    find("^Maintenance$")


def media(args):
    """Android 9 has it as "media", newer Android as "cmd media_session"."""
    return sh(f"if [ -e /system/bin/media ]; then media volume --stream 3 {args}; else cmd media_session volume --stream 3 {args}; fi")


def volume():
    out = media("--get")
    m = re.search(r"volume is (\d+)", out)
    assert m, out
    return int(m.group(1))


def loud():
    media("--set 15")


def until(what, check, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        if check():
            print("ok:", what, flush=True); return
        time.sleep(0.5)
    shot("failed")
    raise AssertionError("never happened: " + what)


def background():
    """Color of the screen's left edge, halfway down: (r, g, b)."""
    raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True).stdout
    w, h = struct.unpack("<II", raw[:8])
    at = len(raw) - w * h * 4 + (h // 2 * w + 3) * 4  # the header's size differs per Android version
    return tuple(raw[at:at + 3])


BLACK, WHITE = (0, 0, 0), (255, 255, 255)


def guard():
    return "GuardService" in sh(f"dumpsys activity services {PKG}")


def inside(button):
    """A dialog that runs off the edge is cut there, so its button ends exactly at the edge or is gone."""
    x2 = box(find(button, timeout=10))[2]
    assert x2 < (H if TABLET and side == "sideways" else W), f"{button} is cut off"


def turn(rotation):
    global side
    side = "sideways" if rotation else "upright"
    sh(f"settings put system accelerometer_rotation 0; settings put system user_rotation {rotation}")
    time.sleep(3)


def check_home(name):
    """Everything is on the screen and nothing lies on top of anything else."""
    find(rid="clock", timeout=10)
    time.sleep(1); shot(name)
    # Android 9 now and then answers with an empty screen; ask again then.
    all_ = nodes() or nodes() or nodes()
    w, h = (H, W) if TABLET and side == "sideways" else (W, H)
    got = {r: box(n) for r in ("clock", "date", "tile_spotify", "row_more", "btn_wifi", "btn_bluetooth", "status") for n in all_ if is_(n, r)}
    for r in ("clock", "date", "tile_spotify", "btn_wifi", "btn_bluetooth", "status"):
        assert r in got, f"{name}: no {r}"
    for r, (x1, y1, x2, y2) in got.items():
        assert 0 <= x1 < x2 <= w and 0 <= y1 < y2 <= h, f"{name}: {r} off the screen: {got[r]} in {w}x{h}"
    for a in got:
        for b in got:
            (ax1, ay1, ax2, ay2), (bx1, by1, bx2, by2) = got[a], got[b]
            assert a >= b or ax2 <= bx1 or bx2 <= ax1 or ay2 <= by1 or by2 <= ay1, f"{name}: {a} {got[a]} over {b} {got[b]}"
    print(f"ok: {name}", got, flush=True)


side = "upright"
sh(f"wm size {size}; wm density {density}")
turn(0)
adb("install", "-r", apk, check=True)
# Android 13 says "already some accounts" until it has counted them, a while after it starts.
until("device owner", lambda: "Success" in sh(f"dpm set-device-owner {PKG}/.AdminReceiver"), 90)
sh(f"am start -n {PKG}/.KioskActivity")
find("Pick 6 digits", timeout=90); shot("first-pin")
pin()
find("Enter the same 6 digits again")
pin()
check_home("home-upright")
assert not guard(), "something runs in the background without a reason"

# ---- A PC can't wipe the PIN: Android protects the data of the app that is in charge ----
print("pm clear says:", sh(f"pm clear {PKG}").strip(), flush=True)
time.sleep(3); home()
assert not any(re.search("Pick 6 digits", n.get("text") or "") for n in nodes()), "pm clear removed the PIN"
assert "Device Owner" in sh("dumpsys device_policy") or "device owner" in sh("dumpsys device_policy").lower(), "no longer in charge"
print("ok: the PIN is still there", flush=True)

# ---- Volume limit ----
open_maintenance(); shot("maintenance")
loud(); assert volume() == 15, volume()
tap(rid="row_volume", scroll=True); find("^60%$"); inside("^Cancel$"); time.sleep(1); shot("volume"); tap("^60%$")
until("60% turns the volume down at once", lambda: volume() == 9)
find("^60%$", rid="val_volume", scroll=True)  # the page is longer than a small screen
home()
loud(); until("it can't go over", lambda: volume() == 9)
for _ in range(4):
    sh("input keyevent VOLUME_UP")
time.sleep(2); assert volume() == 9, volume()
media("--set 4"); time.sleep(2)
assert volume() == 4, "a lower volume must stay"
print("ok: buttons can't go over, lower stays")
assert "47321" not in sh("cat /proc/net/tcp /proc/net/tcp6") and "B8D9" not in sh("cat /proc/net/tcp /proc/net/tcp6"), "listens on the network without a parent phone"

# ---- More apps ----
def add_apps(count):
    open_maintenance()
    tap(rid="row_extra", scroll=True); find("Apps on the home screen"); inside("^Done$"); time.sleep(1); shot("more-apps")
    names = []
    while len(names) < count:
        new = [n for n in nodes() if n.get("checkable") == "true" and n.get("checked") == "false" and n.get("text")]
        if not new:
            break
        names.append(new[0].get("text"))
        x1, y1, x2, y2 = box(new[0]); sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
        time.sleep(1)
    tap("^Done$"); home()
    return names

added = add_apps(5)
assert added, "no apps to add"
print("added", added)

# ---- What apps may use: nothing extra until a grown-up picks it, app by app ----
open_maintenance()
tap(rid="row_permissions", scroll=True); find("What may each app use"); inside("^Done$"); time.sleep(1); shot("may-use")
line = find("^" + re.escape(added[0]) + "\n")
if "Nothing more allowed" in line.get("text"):
    x1, y1, x2, y2 = box(line); sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    find("^" + re.escape(added[0]) + "$"); time.sleep(1); shot("may-use-app")
    boxes = [n for n in nodes() if n.get("checkable") == "true"]
    assert boxes and all(n.get("checked") == "false" for n in boxes), f"{added[0]} may use something nobody allowed"
    for n in boxes:  # everything it asks for, so it opens like before
        x1, y1, x2, y2 = box(n); sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(0.5)
    tap("^Done$")
    find("^1$", rid="val_permissions", scroll=True)
    tap(rid="row_permissions", scroll=True)
    find("^" + re.escape(added[0]) + "\n" + re.escape(boxes[0].get("text"))); tap("^Done$")
    print(f"ok: {added[0]} may now use", [n.get("text") for n in boxes], flush=True)
else:
    assert "Asks for nothing more" in line.get("text"), line.get("text")
    tap("^Done$"); print(f"{added[0]} asks for nothing")
home()
find("^" + re.escape(added[0]) + "$", rid="app_label")
check_home("home-apps-upright")
tap("^" + re.escape(added[0]) + "$", rid="app_label")
until("an added app opens", lambda: not any(is_(n, "tile_spotify") for n in nodes()))
assert "mLockTaskModeState=LOCKED" in sh("dumpsys activity activities"), "not locked in the added app"
shot("added-app"); home()

# ---- Sideways ----
turn(1)
check_home("home-apps-sideways")
if TABLET:
    find(rid="tile_spotify")
    open_maintenance(); time.sleep(1); shot("maintenance-sideways"); turn(0)
    find("^Maintenance$"); print("ok: Maintenance stays open when turned"); shot("maintenance-turned"); turn(1); home()
tap(rid="btn_wifi"); find("^Wi-Fi$"); time.sleep(2); shot(f"wifi-{side}"); home()
turn(0)
check_home("home-back-upright")

# ---- Light or dark ----
assert background() == BLACK, background()
open_maintenance()
find(rid="val_look", scroll=True)  # the whole row, not just its top edge at the bottom of the screen
tap(rid="row_look")
until("Maintenance turns light", lambda: background() == WHITE)
find("^LIGHT$", rid="val_look"); print("ok: and stays where it was scrolled"); shot("light-maintenance")
if TABLET:
    turn(1); until("still light when turned", lambda: background() == WHITE); turn(0)
home(); until("the home screen turns light", lambda: background() == WHITE)
check_home("light-home")
open_maintenance(); shot("light-maintenance-top")
tap(rid="row_volume", scroll=True); find("^60%$"); time.sleep(1); shot("light-volume"); tap("^Cancel$"); home()
assert "mLockTaskModeState=LOCKED" in sh("dumpsys activity activities"), "not locked after the change"
tap(rid="btn_wifi"); find("^Wi-Fi$"); time.sleep(2); shot("light-wifi"); assert background() == WHITE; home()

# ---- Maintenance left open closes by itself ----
open_maintenance()
time.sleep(150); assert any(n.get("text") == "Maintenance" for n in nodes()), "Maintenance closed too soon"
until("Maintenance closes when nobody touches it for 3 minutes", lambda: any(is_(n, "tile_spotify") for n in nodes()), 60)
assert "mLockTaskModeState=LOCKED" in sh("dumpsys activity activities")

# ---- After a restart, also one in the middle of installing ----
media("--set 4")
open_maintenance()
tap(rid="row_setup", scroll=True); find("^ON", rid="val_setup", scroll=True)
home(); find("SETUP MODE", rid="status")
adb("reboot"); time.sleep(8); adb("wait-for-device")
def booted():
    try:  # a shell opened while the player goes down can hang
        return subprocess.run(["adb", "shell", "getprop", "sys.boot_completed"], capture_output=True, text=True, timeout=10).stdout.strip() == "1"
    except subprocess.TimeoutExpired:
        return False
until("restarted", booted, 240)
find("^" + re.escape(added[0]) + "$", rid="app_label", timeout=120)
until("locked again after a restart in the middle of installing", lambda: "mLockTaskModeState=LOCKED" in sh("dumpsys activity activities"), 60)
assert "SETUP MODE" not in (home().get("text") or ""), "installing is still on after a restart"
until("the guard comes back", guard, 60)
loud(); until("the limit still holds", lambda: volume() == 9)

assert background() == WHITE, "the light look is gone after a restart"

# ---- Off again ----
open_maintenance()
tap(rid="row_volume", scroll=True); tap("^No limit$")
tap(rid="row_look", scroll=True); until("dark again", lambda: background() == BLACK)
until("nothing runs without a limit", lambda: not guard())
loud(); time.sleep(2); assert volume() == 15, volume()
crash = adb("logcat", "-d", "-b", "crash")
assert PKG not in crash, crash
print("ok: no crashes")
