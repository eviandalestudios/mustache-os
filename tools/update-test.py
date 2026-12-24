#!/usr/bin/env python3
"""Checks "Update Mustache OS" on a running emulator, tapping through it like a grown-up would.

Usage: update-test.py OLD.apk NEW.apk OTHERKEY.apk SCREENSHOT_DIR
  OLD       a build with -PupdateUrl=http://10.0.2.2:8099/latest
  NEW       a higher version, same key
  OTHERKEY  a higher version, signed with a different key
The emulator must be freshly wiped (no accounts), or Android refuses the device owner.
"""
import base64, hashlib, http.server, json, os, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

PKG = "com.uskali.spotkiosk"
old, new, other, shots = sys.argv[1:]
os.makedirs(shots, exist_ok=True)
serving = {}


def adb(*args, check=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout}{r.stderr}")
    return r.stdout + r.stderr


class Feed(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/latest":
            apk = serving["apk"]
            body = json.dumps({"tag_name": "v" + serving["version"], "assets": [{
                "name": "MustacheOS.apk", "size": len(apk), "digest": "sha256:" + serving["sha"],
                "browser_download_url": "http://10.0.2.2:8099/MustacheOS.apk"}]}).encode()
        else:
            body = serving["apk"]
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        print("feed:", self.path)


def serve(path, version, sha=None):
    data = open(path, "rb").read()
    serving.update(apk=data, version=version, sha=sha or hashlib.sha256(data).hexdigest())


def nodes():
    adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml", check=False)
    xml = adb("exec-out", "cat", "/data/local/tmp/ui.xml", check=False)
    try:
        return list(ET.fromstring(xml[xml.index("<?xml"):]).iter("node"))
    except (ValueError, ET.ParseError):
        return []


def find(text=None, rid=None, timeout=60, scroll=False):
    end = time.time() + timeout
    while time.time() < end:
        for n in nodes():
            if (text is None or re.search(text, n.get("text"), re.I)) and (rid is None or n.get("resource-id").endswith("/" + rid)):
                return n
        if scroll:
            adb("shell", "input", "swipe", "200", "500", "200", "350", "400")
        time.sleep(1)
    diagnose()
    raise AssertionError(f"not on screen: text={text} id={rid}; saw {[n.get('text') for n in nodes() if n.get('text')]}")


def diagnose():
    """Everything needed to see what went wrong from the CI log alone."""
    shot("not-found")
    print("dump:", adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml", check=False).strip())
    print(adb("exec-out", "cat", "/data/local/tmp/ui.xml", check=False)[:3000])
    print(adb("shell", "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|isKeyguardShowing|mAwake'; dumpsys activity activities | grep -E 'ResumedActivity|mLockTaskModeState'", check=False))
    log = adb("logcat", "-d", check=False).splitlines()
    print("\n".join([l for l in log if re.search(r"SpotKiosk|AndroidRuntime|FATAL|ANR in|UiAuto|AccessibilityNodeInfoDumper", l)][-60:]))
    with open(f"{shots}/not-found.png", "rb") as f:
        print("screenshot (base64 png):", base64.b64encode(f.read()).decode())


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def shot(name):
    with open(f"{shots}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def pin():
    for d in "123456":
        tap(find(rid="key_" + d))
    time.sleep(2)


def version():
    return re.search(r"versionName=(\S+)", adb("shell", "dumpsys", "package", PKG)).group(1)


def locked():
    out = adb("shell", "dumpsys", "activity", "activities")
    return "mLockTaskModeState=LOCKED" in out


def open_maintenance():
    adb("shell", "input", "keyevent", "HOME")
    status = find(rid="status")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", status.get("bounds")))
    x, y = str((x1 + x2) // 2), str((y1 + y2) // 2)
    adb("shell", "input", "swipe", x, y, x, y, "1200")
    find("Maintenance", rid="pin_title")
    pin()
    # Android 9 players get "About this player" once.
    find("^(Done|Got it)$"); time.sleep(2)  # the note comes a moment after the page
    if any(n.get("text").lower() == "got it" for n in nodes()):
        tap(find("^Got it$"))
    find(rid="row_update", scroll=True)


def update():
    tap(find(rid="row_update", scroll=True))
    find("^Update to")
    shot("offer-" + serving["version"])
    tap(find("^Update$"))


threading.Thread(target=http.server.ThreadingHTTPServer(("", 8099), Feed).serve_forever, daemon=True).start()

adb("shell", "wm", "size", "480x800")  # the G7's screen
adb("shell", "wm", "density", "240")
adb("install", "-r", old)
# Android 14 says "already some accounts" until it has counted them, a while after it starts.
for left in range(30, -1, -1):
    out = adb("shell", "dpm", "set-device-owner", f"{PKG}/.AdminReceiver", check=False)
    if "Success" in out:
        break
    if left == 0 or "already some accounts" not in out:
        raise RuntimeError(out)
    time.sleep(3)
adb("shell", "am", "start", "-n", f"{PKG}/.KioskActivity")
find("Pick 6 digits", timeout=90)
pin()
find("Enter the same 6 digits again")  # not the first dialog on its way out
pin()
find(rid="status"); assert not any(n.get("resource-id").endswith("/pin_title") for n in nodes()), "PIN not accepted"
before = version()

serve(old, before)
open_maintenance()
tap(find(rid="row_update", scroll=True))
find("This is the latest version", rid="hint_update", scroll=True)
shot("up-to-date")
print("ok: nothing newer")

serve(new, "9.0.0", sha="0" * 64)
update()
find("download stopped", rid="hint_update", scroll=True)
assert version() == before
print("ok: damaged download refused")

serve(other, "9.0.0")
update()
find("different signing key", rid="hint_update", scroll=True)
shot("other-key")
assert version() == before
print("ok: other key refused")

serve(new, "9.0.0")
update()
end = time.time() + 120
while version() == before and time.time() < end:
    time.sleep(2)
assert version() == "9.0.0", version()
find(rid="tile_spotify")
end = time.time() + 30
while not locked() and time.time() < end:
    time.sleep(1)
shot("after-update")
assert locked(), "player is not locked after the update"
assert "Device Owner" in adb("shell", "dumpsys", "device_policy")
open_maintenance()  # the old PIN still works
find("9\\.0\\.0", rid="val_update", scroll=True)
shot("maintenance-after")
print("ok: updated to 9.0.0, still locked, same PIN")
