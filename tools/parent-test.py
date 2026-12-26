#!/usr/bin/env python3
"""Tries Mustache OS Parent Controls and Mustache OS together, tapping through both like a grown-up would.

Usage: parent-test.py PLAYER_SERIAL PHONE_SERIAL APP.apk PARENT.apk MUSIC.apk SCREENSHOT_DIR [bluetooth]
Two running emulators. The player must be freshly wiped (no accounts), or Android refuses the
device owner. The phone reaches the player through the computer: 10.0.2.2 -> adb forward -> player.
Needs opencv-python-headless and zxing-cpp, to read the QR code off the player's screen.
"""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET
import cv2
import zxingcpp

PLAYER, PHONE, app, parent, music, shots = sys.argv[1:7]
BLUETOOTH = "bluetooth" in sys.argv[7:]
OS, PARENT, MUSIC = "com.uskali.spotkiosk", "com.eviandalestudios.mustacheosparentcontrols", "com.yotoplay.yoto"
PORT = 47321
os.makedirs(shots, exist_ok=True)


def adb(dev, *args, check=True):
    r = subprocess.run(["adb", "-s", dev, *args], capture_output=True, text=True, timeout=180)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout}{r.stderr}")
    return r.stdout + r.stderr


def sh(dev, *args, check=False):
    return adb(dev, "shell", *args, check=check)


dump_said = ""


def nodes(dev):
    global dump_said
    path = "/data/local/tmp/ui.xml"
    dump_said = sh(dev, f"rm -f {path}; uiautomator dump {path}")
    xml = adb(dev, "exec-out", "cat", path, check=False)
    try:
        return list(ET.fromstring(xml[xml.index("<?xml"):xml.rindex(">") + 1]).iter("node"))
    except (ValueError, ET.ParseError) as e:
        dump_said += f" / {e} / {xml[:300]}"
        return []


def said(n):
    return n.get("text") or n.get("content-desc") or ""


def find(dev, text=None, rid=None, timeout=40, scroll=False, last=False):
    end = time.time() + timeout
    seen = []
    while time.time() < end:
        seen = nodes(dev)
        for n in reversed(seen) if last else seen:
            if (text is None or re.search(text, said(n), re.I)) and (rid is None or n.get("resource-id").endswith("/" + rid)):
                return n
        if scroll:
            sh(dev, "input", "swipe", "300", "900", "300", "500", "300")
        time.sleep(0.5)
    shot(dev, "not-found")
    raise AssertionError(f"not on {dev}: text={text} id={rid}; saw {[said(n) for n in seen if said(n)]}; {dump_said}")


def tap(dev, *args, **kw):
    n = find(dev, *args, **kw)
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    sh(dev, "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def shot(dev, name):
    path = f"{shots}/{'player' if dev == PLAYER else 'phone'}-{name}.png"
    with open(path, "wb") as f:
        f.write(subprocess.run(["adb", "-s", dev, "exec-out", "screencap", "-p"], capture_output=True).stdout)
    return path


def until(what, check, timeout=40):
    end = time.time() + timeout
    while time.time() < end:
        if check():
            print("ok:", what, flush=True)
            return
        time.sleep(0.5)
    shot(PLAYER, "failed"); shot(PHONE, "failed")
    print("on the phone:", [(said(n), n.get("bounds"), n.get("checked")) for n in nodes(PHONE) if said(n)])
    print([l.strip() for l in sh(PLAYER, "dumpsys", "audio").splitlines() if "state:" in l][:30])
    print(sh(PLAYER, "dumpsys", "package", MUSIC)[-1500:])
    raise AssertionError("never happened: " + what)


def pin(digits="123456"):
    for d in digits:
        tap(PLAYER, rid="key_" + d)
    time.sleep(1.5)


def playing():
    # The list of players now, not the log of earlier ones further down.
    return bool(re.search(r"u/pid.*state:started.*USAGE_MEDIA", sh(PLAYER, "dumpsys", "audio")))


def suspended(pkg):
    return "suspended=true" in sh(PLAYER, "dumpsys", "package", pkg)


def awake(dev, on=True):
    sh(dev, "input", "keyevent", "WAKEUP" if on else "SLEEP")


def granted(permission):
    m = re.search(rf"android\.permission\.{permission}: granted=(\w+)", sh(PLAYER, "dumpsys", "package", MUSIC))
    return bool(m) and m.group(1) == "true"


def on_top():
    """The screen in front on the player, as package/activity."""
    m = re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=]\s*ActivityRecord\{\S+ \S+ (\S+)",
                  sh(PLAYER, "dumpsys", "activity", "activities"))
    return m.group(1) if m else ""


def guard_running():
    return "GuardService" in sh(PLAYER, "dumpsys", "activity", "services", OS)


def parent_page():
    sh(PLAYER, "input", "keyevent", "HOME")
    n = find(PLAYER, rid="status")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    x, y = str((x1 + x2) // 2), str((y1 + y2) // 2)
    sh(PLAYER, "input", "swipe", x, y, x, y, "1200")
    find(PLAYER, "Maintenance", rid="pin_title")
    pin()
    find(PLAYER, "^(Done|Got it)$"); time.sleep(1)  # checking the PIN takes a moment, and the note comes on top
    if any(said(n).lower() == "got it" for n in nodes(PLAYER)):  # the note about old Android versions
        tap(PLAYER, "^Got it$")
    tap(PLAYER, "^Parent phone$", rid="title_parent", scroll=True)
    find(PLAYER, "Pairing code", rid="qr")
    time.sleep(1)


def online(on):
    """Newer emulators share a Wi-Fi, so without the forward the phone can still reach the player."""
    if on:
        forward()
    else:
        adb(PLAYER, "forward", "--remove-all")
    for net in ("wifi", "data"):
        sh(PLAYER, "svc", net, "enable" if on else "disable")


def forward():
    adb(PLAYER, "forward", f"tcp:{PORT}", f"tcp:{PORT}")


def to_home():
    for _ in range(3):
        if any("Rules" == said(n).title() for n in nodes(PHONE)):
            break
        sh(PHONE, "input", "keyevent", "BACK"); time.sleep(1)
    sh(PHONE, "input", "swipe", "300", "500", "300", "1100", "200")


def locked():
    return "mLockTaskModeState=LOCKED" in sh(PLAYER, "dumpsys", "activity", "activities")


def prove():
    """This phone's own screen lock, asked for before something that opens the player up."""
    find(PHONE, "Is it you|To (unlock|open|set|let)"); time.sleep(1); shot(PHONE, "19-is-it-you")
    sh(PHONE, "input", "text", "1234"); sh(PHONE, "input", "keyevent", "ENTER"); time.sleep(2)


# ---- Set up both ----
adb(PLAYER, "install", "-r", app); adb(PLAYER, "install", "-r", music)
adb(PHONE, "install", "-r", parent)
# Android 14 says "already some accounts" until it has counted them, a while after it starts.
until("Mustache OS is device owner", lambda: "Success" in sh(PLAYER, "dpm", "set-device-owner", f"{OS}/.AdminReceiver"), 90)
sh(PLAYER, "am", "start", "-n", f"{OS}/.KioskActivity")
find(PLAYER, "Pick 6 digits", timeout=90)
pin()
find(PLAYER, "Enter the same 6 digits again")  # not the first dialog on its way out
pin()
find(PLAYER, rid="status"); assert not any(n.get("resource-id").endswith("/pin_title") for n in nodes(PLAYER)), "PIN not accepted"
assert not guard_running(), "the guard runs without a parent phone"
print("ok: nothing extra runs without a parent phone")

# ---- Pair, with the code read off the screen ----
awake(PHONE); sh(PHONE, "wm", "dismiss-keyguard")
sh(PHONE, "am", "start", "-n", f"{PARENT}/com.eviandalestudios.mustache.parent.MainActivity")
find(PHONE, "Scan the code", timeout=90); shot(PHONE, "1-welcome")
find(PHONE, "^Privacy policy$", scroll=True)
asked = sh(PHONE, "dumpsys", "package", PARENT)
assert "ACCESS_FINE_LOCATION" not in asked, "the phone app asks for location"

# ---- The sample player: every page works without a real one (Google's reviewers have none) ----
tap(PHONE, "^Try a sample player$", scroll=True); find(PHONE, "This is a sample player"); time.sleep(1); shot(PHONE, "sample-1-home")
tap(PHONE, "^Pause the player now$"); find(PHONE, "^Paused$"); tap(PHONE, "^Let it play again$"); find(PHONE, "^Pause the player now$")
tap(PHONE, "^30 min$", scroll=True); find(PHONE, "No limits or bedtime until"); tap(PHONE, "^End extra time$"); find(PHONE, "^30 min$")
tap(PHONE, "^Apps$", scroll=True); time.sleep(1); shot(PHONE, "sample-2-apps")
tap(PHONE, "^Allow Calculator$", scroll=True); to_home(); find(PHONE, "^4 of 6 allowed$", scroll=True)
tap(PHONE, "^Time limits and bedtime$", scroll=True); find(PHONE, "Nothing plays from", scroll=True); time.sleep(1); shot(PHONE, "sample-3-time"); to_home()
tap(PHONE, "^Activity$", scroll=True); find(PHONE, "Rules changed from", scroll=True)
sh(PHONE, "input", "swipe", "300", "500", "300", "1500", "200"); time.sleep(1); shot(PHONE, "sample-4-activity"); to_home()
tap(PHONE, "^Maintenance$", scroll=True); time.sleep(1); shot(PHONE, "sample-5-maintenance")
tap(PHONE, "^Unlock the player$", last=True); find(PHONE, "Unlocked for 10 more min")
tap(PHONE, "^Networks$", scroll=True); find(PHONE, "Grandma's house"); time.sleep(1); shot(PHONE, "sample-6-wifi"); tap(PHONE, "^Cancel$"); to_home()
tap(PHONE, "^This player$", scroll=True); find(PHONE, "^Up to 70%$", scroll=True); shot(PHONE, "sample-7-player")
find(PHONE, "^Privacy policy$", scroll=True)
tap(PHONE, "^Remove this player$", scroll=True); tap(PHONE, "^Remove$"); find(PHONE, "Scan the code")
print("ok: the sample player works on every page, and goes away")
sh(PHONE, "pm", "grant", PARENT, "android.permission.CAMERA")
tap(PHONE, "Scan the code"); find(PHONE, "Point the camera"); shot(PHONE, "1-scanner"); print("ok: the scanner opens")
sh(PHONE, "input", "keyevent", "BACK"); find(PHONE, "Scan the code")
parent_page()
time.sleep(2)  # let the screen settle
# Not OpenCV's own reader: it misses about 1 in 10 perfect codes.
code = next((r.text for r in zxingcpp.read_barcodes(cv2.imread(shot(PLAYER, "1-pairing")))), "")
assert code.startswith("MUSTACHEOS1:"), f"QR code not readable: {code!r}"
print("ok: QR code reads")
forward()
sh(PHONE, "am", "start", "-n", f"{PARENT}/com.eviandalestudios.mustache.parent.MainActivity", "--es", "pair", code, "--es", "host", "10.0.2.2")
find(PHONE, "Extra time"); time.sleep(1); shot(PHONE, "2-home")
find(PLAYER, "Tap to remove"); shot(PLAYER, "2-paired")
until("the guard runs once a phone is paired", guard_running)
sh(PLAYER, "input", "keyevent", "HOME")

# ---- Allow another app: it shows up on the player and opens ----
tap(PHONE, "^Apps$", scroll=True)
apps = [m.group(1) for n in nodes(PHONE) if (m := re.match("Allow (.+)", said(n)))]
extra = next(a for a in apps if a not in ("Test music", "Spotify", "Yoto"))
tap(PHONE, f"^Allow {re.escape(extra)}$")
find(PLAYER, f"^{re.escape(extra)}$", rid="app_label")
print("ok: allowed", extra); time.sleep(1); shot(PHONE, "3-apps"); shot(PLAYER, "3-extra-app")
# A new app starts with nothing extra. Give this one all it asks for, so it opens like any app.
# (An app that asks for nothing, like a calculator, has no such choice: then nothing opens here.)
time.sleep(3); tap(PHONE, f"^{re.escape(extra)}$"); time.sleep(2)
switches = [n for n in nodes(PHONE) if said(n).endswith(f" for {extra}")]
for n in switches:
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    sh(PHONE, "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(0.5)
if switches:
    tap(PHONE, "^Save$"); find(PHONE, "May use: ", scroll=True); time.sleep(2)
print("ok:", extra, "asked for", [said(n) for n in switches])
tap(PLAYER, f"^{re.escape(extra)}$", rid="app_label")
until("the added app opens", lambda: not any(n.get("resource-id").endswith("/tile_yoto") for n in nodes(PLAYER)))
tap(PHONE, f"^Allow {re.escape(extra)}$")
find(PLAYER, rid="tile_yoto")
print("ok: taking the app away again closes it")

# ---- What an app may use: nothing extra until a grown-up says so ----
assert not granted("RECORD_AUDIO") and not granted("CAMERA"), "an app has the microphone or the camera and nobody allowed it"
tap(PHONE, "^Test music$", scroll=True); find(PHONE, "Everything is off until you turn it on"); time.sleep(1); shot(PHONE, "3-may-use")
tap(PHONE, "^Microphone for Test music$"); tap(PHONE, "^Save$")
until("the phone lets the app use the microphone", lambda: granted("RECORD_AUDIO"))
assert not granted("CAMERA"), "the camera came along with the microphone"
find(PHONE, "May use: microphone", scroll=True); shot(PHONE, "3-apps-may-use")
tap(PHONE, "^Test music$"); find(PHONE, "Everything is off until you turn it on")
tap(PHONE, "^Microphone for Test music$"); tap(PHONE, "^Save$")
until("and takes it away again", lambda: not granted("RECORD_AUDIO"))
to_home()

# ---- Music with the screen off counts, and pause stops it ----
tap(PLAYER, rid="tile_yoto")
until("music plays", playing)
find(PHONE, "Using Test music")
# The app asked for the microphone when it opened. Nobody was asked, and it didn't get it.
find(PLAYER, "Test music playing"); assert not granted("RECORD_AUDIO"), "an app got the microphone by asking the child"
print("ok: an app that asks for more gets no question and no microphone")

# ---- An allowed app can't show another app's screens inside itself (Android 11 and newer can stop that) ----
API = int(sh(PLAYER, "getprop", "ro.build.version.sdk").strip())
for how in ("share", "settings"):
    sh(PLAYER, "am", "start", "-n", f"{MUSIC}/.LeaveActivity", "--es", "how", how); time.sleep(4)
    top = on_top(); shot(PLAYER, f"4-leave-{how}")
    print(f"an allowed app tried to open '{how}' inside itself; in front now: {top}", flush=True)
    if API >= 30:
        # Android puts its own "App is not available" message there instead.
        assert top.startswith(MUSIC + "/") or top.endswith("BlockedAppActivity"), f"an allowed app got out through '{how}': {top}"
    sh(PLAYER, "input", "keyevent", "HOME"); find(PLAYER, rid="status")
assert "mLockTaskModeState=LOCKED" in sh(PLAYER, "dumpsys", "activity", "activities"), "not locked any more"
assert playing(), "the music stopped"
awake(PLAYER, False); time.sleep(65)
find(PHONE, r"^[1-9]\d* min$"); print("ok: listening with the screen off counts")
shot(PHONE, "4-playing")
tap(PHONE, "Pause the player now")
until("pause stops the music", lambda: not playing())
until("the app is suspended", lambda: suspended(MUSIC))
awake(PLAYER); find(PLAYER, rid="tile_yoto"); shot(PLAYER, "4-paused"); shot(PHONE, "5-paused")
tap(PLAYER, rid="tile_yoto"); time.sleep(3)
assert not playing(); find(PLAYER, rid="tile_yoto"); print("ok: a paused app doesn't open")

# ---- The player follows the rules after a restart, without the phone ----
addresses = re.findall(r"inet (10\.[\d.]+|192\.[\d.]+)", sh(PLAYER, "ip", "-4", "addr"))
print("player addresses:", addresses, "straight from the phone:",
      [sh(PHONE, f"nc -w 2 {a} {PORT} < /dev/null; echo {a} $?").strip() for a in addresses])
# Android saves a suspension 10 seconds late, so restart at once: the pause must hold anyway.
tap(PHONE, "Let it play again"); until("it plays again", lambda: not suspended(MUSIC)); time.sleep(12)
tap(PHONE, "Pause the player now"); until("paused just before the restart", lambda: suspended(MUSIC))
online(False)
sh(PLAYER, "reboot"); time.sleep(8)
adb(PLAYER, "wait-for-device")
def booted():
    try:  # a shell opened while the player goes down can hang
        return "1" == subprocess.run(["adb", "-s", PLAYER, "shell", "getprop", "sys.boot_completed"],
                                     capture_output=True, text=True, timeout=10).stdout.strip()
    except subprocess.TimeoutExpired:
        return False
until("player restarted", booted, 240)
find(PLAYER, rid="tile_yoto", timeout=120)
until("the guard comes back by itself", guard_running, 60)
until("still paused after a restart", lambda: suspended(MUSIC), 20)

# ---- Changes made while out of reach arrive later ----
find(PHONE, "Out of reach")
tap(PHONE, "Let it play again"); find(PHONE, "changes are kept here"); shot(PHONE, "6-waiting")
online(True)
until("the waiting change arrives", lambda: not suspended(MUSIC), 60)

# ---- Bedtime, with the screen off ----
tap(PHONE, "^Time limits and bedtime$", scroll=True)
tap(PHONE, "^Monday to Friday$"); shot(PHONE, "7-limit"); tap(PHONE, "^1 h$")
tap(PHONE, "^Bedtime$", scroll=True, last=True); find(PHONE, "Nothing plays from"); time.sleep(1); shot(PHONE, "8-time")
adb(PLAYER, "root"); time.sleep(3); adb(PLAYER, "wait-for-device"); forward()
sh(PLAYER, "settings", "put", "global", "auto_time", "0")

# ---- The player's clock in another time zone: the phone says so, and can put it right ----
sh(PLAYER, "settings", "put", "global", "auto_time_zone", "0")
sh(PLAYER, "cmd alarm set-timezone Pacific/Honolulu; setprop persist.sys.timezone Pacific/Honolulu; am broadcast -a android.intent.action.TIMEZONE_CHANGED")
sh(PHONE, "input", "swipe", "300", "500", "300", "1100", "200")
find(PHONE, "The player's clock is .* (behind|ahead of) this phone", timeout=60); time.sleep(1); shot(PHONE, "8-other-time-zone")
tap(PHONE, "^Use this phone's time zone$")
until("the phone put the player's clock in its own time zone",
      lambda: "Honolulu" not in sh(PLAYER, "getprop", "persist.sys.timezone") and not any("The player's clock is" in said(n) for n in nodes(PHONE)), 60)
day = time.strftime("%m%d", time.gmtime())
sh(PLAYER, f"date {day}1200$(date +%Y).00"); time.sleep(2)
sh(PLAYER, "input", "keyevent", "HOME"); tap(PLAYER, rid="tile_yoto")
until("music plays before bedtime", playing)
awake(PLAYER, False)
sh(PLAYER, f"date {day}1959$(date +%Y).30"); time.sleep(12)
assert playing(), "stopped before bedtime"
until("bedtime stops the music at 8:00", lambda: not playing(), 60)
awake(PLAYER); find(PLAYER, rid="tile_yoto"); shot(PLAYER, "8-bedtime")
to_home(); find(PHONE, "^Bedtime$", timeout=20); shot(PHONE, "9-bedtime")
tap(PHONE, "^15 min$", scroll=True)
until("extra time opens the apps again", lambda: not suspended(MUSIC))

# ---- Volume limit ----
def media(args):
    """Android 9 has it as "media", newer Android as "cmd media_session"."""
    return sh(PLAYER, f"if [ -e /system/bin/media ]; then media volume --stream 3 {args}; else cmd media_session volume --stream 3 {args}; fi")
def volume():
    return int(re.search(r"volume is (\d+)", media("--get")).group(1))
to_home(); tap(PHONE, "^This player$", scroll=True); tap(PHONE, "^Volume limit$", scroll=True)
find(PHONE, "^40%$"); shot(PHONE, "9-volume"); tap(PHONE, "^40%$"); find(PHONE, "^Up to 40%$")
media("--set 15")
until("the volume limit from the phone holds", lambda: volume() == 6)
tap(PHONE, "^Volume limit$"); tap(PHONE, "^No limit$", last=True); time.sleep(3)
to_home()

# ---- Activity ----
tap(PHONE, "^Activity$", scroll=True)
find(PHONE, "stopped: (bedtime|paused)", scroll=True); shot(PHONE, "10-activity")
print("ok: activity log")
to_home()

# ---- Maintenance from the phone ----
awake(PLAYER); sh(PLAYER, "input", "keyevent", "HOME"); find(PLAYER, rid="status")
until("the player is locked", locked)
tap(PHONE, "^Maintenance$", scroll=True); time.sleep(1); shot(PHONE, "18-maintenance")
find(PHONE, "To update it, open Maintenance on the player")
assert not any("Check for an update" in said(n) for n in nodes(PHONE)), "Google Play doesn't let the phone app update the player"
# A phone without a screen lock can't open the player up.
tap(PHONE, "^Unlock the player$", scroll=True, last=True)
find(PHONE, "Give this phone a screen lock first"); time.sleep(2)
assert locked(), "unlocked from a phone that has no screen lock"
print(sh(PHONE, "locksettings", "set-pin", "1234")); time.sleep(8)
tap(PHONE, "^Unlock the player$", scroll=True, last=True); prove()
until("the phone unlocks the player", lambda: not locked())
find(PHONE, "Unlocked for"); shot(PHONE, "20-unlocked"); shot(PLAYER, "20-unlocked")
sh(PLAYER, "input", "keyevent", "HOME")
until("Home locks it again", locked)
find(PHONE, "or until someone presses Home. For sign-ins", timeout=30)
tap(PHONE, "^Unlock the player$", last=True); prove(); until("unlocked once more", lambda: not locked())
find(PHONE, "Unlocked for"); tap(PHONE, "^Unlock the player$", last=True); until("the phone locks it", locked)
# These emulators have no Play Store to open, but the rest of installing is the same.
tap(PHONE, "^Install apps$", last=True); prove()
until("the phone turns installing on", lambda: "SETUP MODE" in " ".join(said(n) for n in nodes(PLAYER)) and not locked())
find(PHONE, "On for (29|30) more min"); tap(PHONE, "^Install apps$", last=True)
until("and off, which locks the player", locked)
tap(PHONE, "^New PIN$", scroll=True); prove()
find(PHONE, "The old PIN stops working")
edit = next(n for n in nodes(PHONE) if n.get("class") == "android.widget.EditText")
x1, y1, x2, y2 = map(int, re.findall(r"\d+", edit.get("bounds")))
sh(PHONE, "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(1)
sh(PHONE, "input", "text", "246802"); time.sleep(1); shot(PHONE, "21-new-pin"); tap(PHONE, "^Set PIN$")
find(PHONE, "The new PIN works now")
n = find(PLAYER, rid="status"); x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
sh(PLAYER, "input", "swipe", *[str(v) for v in ((x1 + x2) // 2, (y1 + y2) // 2) * 2], "1200")
find(PLAYER, "Maintenance", rid="pin_title"); pin("246802"); find(PLAYER, "^(Done|Got it)$"); print("ok: the new PIN opens Maintenance")
sh(PLAYER, "input", "keyevent", "HOME"); find(PLAYER, rid="status")
sh(PHONE, "locksettings", "clear", "--old", "1234")
tap(PHONE, "^Networks$", scroll=True); find(PHONE, "^(AndroidWifi|The player sees no networks.*)$"); shot(PHONE, "22-wifi")
find(PHONE, "^AndroidWifi$", timeout=5); print("ok: the phone sees the networks around the player")
tap(PHONE, "^Cancel$")
def player_color():
    b, g, r = cv2.imread(shot(PLAYER, "23-look"))[700, 5]
    return int(r) + int(g) + int(b)
dark = player_color()
# The title comes on screen before its switch does, and only the switch can be tapped: bring the whole row up.
find(PHONE, "^Light look$", scroll=True); sh(PHONE, "input", "swipe", "300", "900", "300", "700", "300"); time.sleep(1)
tap(PHONE, "^Light look$", last=True)
until("the phone makes the player light", lambda: player_color() > dark + 300)
shot(PHONE, "23-home-screen"); find(PHONE, "^Light look$"); time.sleep(3); tap(PHONE, "^Light look$", last=True)
until("and dark again", lambda: player_color() == dark)
to_home(); tap(PHONE, "^Activity$", scroll=True); find(PHONE, "^New PIN set from", scroll=True); shot(PHONE, "24-log"); to_home()

# ---- Bluetooth instead of Wi-Fi ----
if BLUETOOTH:
    sh(PLAYER, "svc", "bluetooth", "enable"); sh(PHONE, "svc", "bluetooth", "enable")
    for p in ("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT"):
        sh(PHONE, "pm", "grant", PARENT, "android.permission." + p)
    tap(PHONE, "^This player$", scroll=True); tap(PHONE, "^Bluetooth$", last=True)
    time.sleep(8); shot(PHONE, "11-bluetooth"); to_home()
    online(False)
    find(PHONE, "Connected with Bluetooth", timeout=90); shot(PHONE, "12-over-bluetooth")
    tap(PHONE, "Pause the player now")
    until("pause over Bluetooth", lambda: suspended(MUSIC), 60)
    tap(PHONE, "Let it play again")
    until("and play again", lambda: not suspended(MUSIC), 60)
    tap(PHONE, "^Maintenance$", scroll=True); tap(PHONE, "^Networks$", scroll=True)
    # The player's Wi-Fi was switched off above; asking for its networks turns it on.
    # A slow computer can need longer than the player waits; then the page says so, and a grown-up taps Look again.
    for _ in range(4):
        if said(find(PHONE, "^(AndroidWifi|The player sees no networks.)$", timeout=60)) == "AndroidWifi": break
        print("no networks yet, looking again", flush=True); tap(PHONE, "^Look again$"); time.sleep(3)
    find(PHONE, "^AndroidWifi$"); shot(PHONE, "25-wifi-over-bluetooth"); time.sleep(3)
    joined = lambda: bool(re.search(r"inet ", sh(PLAYER, "ip", "-4", "addr", "show", "wlan0")))
    if any("Saved" in said(n) or "Open" in said(n) for n in nodes(PHONE)): tap(PHONE, "^AndroidWifi$")
    else: tap(PHONE, "^Cancel$")
    until("the phone puts the player on a Wi-Fi network over Bluetooth", joined, 90); to_home()
    online(True)

# ---- Dark, like the phone ----
def corner():
    b, g, r = cv2.imread(shot(PHONE, "13-dark-home"))[600, 5]
    return int(r), int(g), int(b)
assert corner() == (255, 255, 255), corner()
sh(PHONE, "cmd", "uimode", "night", "yes")
until("Parent Controls turns dark with the phone", lambda: corner() == (0x0F, 0x14, 0x19))
find(PHONE, "Extra time")
tap(PHONE, "^Apps$", scroll=True); time.sleep(1); shot(PHONE, "14-dark-apps"); to_home()
tap(PHONE, "^Time limits and bedtime$", scroll=True); tap(PHONE, "^Monday to Friday$"); time.sleep(1); shot(PHONE, "15-dark-limit")
tap(PHONE, "^Cancel$"); time.sleep(1); shot(PHONE, "16-dark-time")
tap(PHONE, "^Starts$", scroll=True); time.sleep(1); shot(PHONE, "17-dark-clock"); sh(PHONE, "input", "keyevent", "BACK"); to_home()
tap(PHONE, "^Activity$", scroll=True); time.sleep(2); shot(PHONE, "18-dark-activity"); to_home()

# ---- Another main app, and a restart, from the phone ----
tap(PHONE, "^Maintenance$", scroll=True); tap(PHONE, "^Choose$", scroll=True); time.sleep(2)
for _ in range(3):  # to the very end: a tap on a row that is half out of sight misses
    sh(PHONE, "input", "swipe", "500", "1300", "500", "900", "300")
time.sleep(2); shot(PHONE, "26-main-app")
tap(PHONE, "^Test music$", last=True); find(PHONE, "^Test music. The big button opens it"); print("ok: another main app from the phone")
to_home(); boot = lambda: sh(PLAYER, "cat", "/proc/sys/kernel/random/boot_id").strip()
first = boot(); tap(PHONE, "^Maintenance$", scroll=True)
tap(PHONE, "^Restart$"); find(PHONE, "comes back locked"); tap(PHONE, "^Restart$", last=True)
time.sleep(10); adb(PLAYER, "wait-for-device"); until("the phone restarts the player", booted, 240)
assert boot() != first, "it never restarted"
find(PLAYER, rid="status", timeout=120); until("it comes back locked", locked, 60)
until("the guard comes back", guard_running, 60); forward()
to_home(); find(PHONE, "Extra time"); find(PHONE, "^(Not in use|Using .*|Bedtime)$", timeout=60)

# ---- Remove ----
tap(PHONE, "^This player$", scroll=True); tap(PHONE, "Remove this player", scroll=True); tap(PHONE, "^Remove$")
find(PHONE, "Scan the code")
until("removing the phone ends the guard", lambda: not guard_running())
assert not suspended(MUSIC)
for dev, pkg in ((PLAYER, OS), (PHONE, PARENT)):
    crash = adb(dev, "logcat", "-d", "-b", "crash", check=False)
    assert pkg not in crash, crash
print("ok: no crashes")
