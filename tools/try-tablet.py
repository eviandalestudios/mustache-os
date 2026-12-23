"""Temporary: which way lets Android 13 turn on debugging while Mustache OS 0.2.1 is device owner?"""
import re, subprocess, time, base64, sys
import xml.etree.ElementTree as ET
OS = "com.uskali.spotkiosk"
def adb(*a, t=60):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=t); return r.stdout + r.stderr
def sh(c): return adb("shell", c)
def nodes():
    sh("uiautomator dump /data/local/tmp/u.xml"); x = adb("exec-out", "cat", "/data/local/tmp/u.xml")
    try: return list(ET.fromstring(x[x.index("<?xml"):x.rindex(">")+1]).iter("node"))
    except Exception: return []
said = lambda n: n.get("text") or n.get("content-desc") or ""
def seen(): return [said(n) for n in nodes() if said(n)]
def find(text=None, rid=None, t=30, scroll=False):
    end = time.time() + t
    while time.time() < end:
        for n in nodes():
            if (text is None or re.search(text, said(n), re.I)) and (rid is None or n.get("resource-id").endswith("/"+rid)): return n
        if scroll: sh("input swipe 300 900 300 500 300")
        time.sleep(.5)
    print("NOT FOUND", text, rid, seen()); return None
def tap(*a, **k):
    n = find(*a, **k)
    if n is None: return False
    a = list(map(int, re.findall(r"\d+", n.get("bounds")))); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); return True
def pin():
    for d in "123456": tap(rid="key_"+d)
    time.sleep(2)
def shot(n):
    p = subprocess.run(["adb","exec-out","screencap","-p"], capture_output=True).stdout
    open(f"shots/{n}.png","wb").write(p)
def state():
    return dict(lock=re.findall(r"mLockTaskModeState=(\w+)", sh("dumpsys activity activities"))[:1],
        adb=sh("settings get global adb_enabled").strip(), wifi=sh("settings get global adb_wifi_enabled").strip(),
        restricted="no_debugging_features" in sh("dumpsys user"),
        focus=re.findall(r"mCurrentFocus=.*", sh("dumpsys window"))[:1])
def maintenance():
    sh("input keyevent HOME"); time.sleep(2); n = find(rid="status")
    a = list(map(int, re.findall(r"\d+", n.get("bounds")))); x, y = (a[0]+a[2])//2, (a[1]+a[3])//2
    sh(f"input swipe {x} {y} {x} {y} 1200"); find("Maintenance", rid="pin_title"); pin()
def wireless(name):
    """Turns wireless debugging on, as the switch in Settings does, and says whether it stays."""
    adb("logcat", "-c"); print("==", name, "before", state())
    print("  put:", sh("settings put global adb_wifi_enabled 1").strip()[:300]); time.sleep(4)
    print("  after", state()); print("  screen", seen()[:12]); shot(name)
    print("  log", [l[:220] for l in adb("logcat","-d").splitlines() if re.search(r"AdbDebugging|WifiDebugging|LOCK_TASK|lock task|AdbService", l, re.I)][-10:])
    if tap("^Always allow", t=3): pass
    ok = tap("^Allow$", t=4); time.sleep(4); print("  allowed:", ok, state())
    sh("settings put global adb_wifi_enabled 0"); time.sleep(2)
import os; os.makedirs("shots", exist_ok=True)
sh("settings put global development_settings_enabled 1")
print(adb("install", "-r", sys.argv[1])[-200:])
for _ in range(30):
    o = sh(f"dpm set-device-owner {OS}/.AdminReceiver")
    if "Success" in o: break
    time.sleep(3)
print(o); print("wifi", sh("cmd wifi status")[:300])
sh(f"am start -n {OS}/.KioskActivity"); find("Pick 6 digits", t=90); pin(); find("Enter the same"); pin()
wireless("A-locked-home")
maintenance(); tap(rid="title_settings", scroll=True); time.sleep(4); wireless("B-android-settings")
maintenance(); tap(rid="title_unlock", scroll=True); time.sleep(2); wireless("C-unlock-10-minutes")
maintenance(); tap(rid="title_setup", scroll=True); time.sleep(2); print("play row", seen()[:6]); wireless("D-install-mode")
sh(f"am start -a android.settings.SETTINGS"); time.sleep(3); wireless("E-install-mode-settings")
# switch installing off, then PC connection off and on, as Eric did
maintenance(); tap(rid="title_setup", scroll=True); time.sleep(3); sh("svc usb getFunctions")
print("== PC connection off then on")
maintenance(); tap(rid="title_adb", scroll=True); time.sleep(1); print(seen()[:8]); tap("^Turn off$"); time.sleep(3)
print("  off:", sh("echo alive"), state()); wireless("F-restricted")
if "alive" in sh("echo alive"):
    sh(f"am start -n {OS}/.KioskActivity"); maintenance(); tap(rid="title_adb", scroll=True); time.sleep(3); print("  on again:", state())
    maintenance(); tap(rid="title_settings", scroll=True); time.sleep(4); wireless("G-after-off-on-settings")
    # The USB question, straight: can Android show it?
    adb("root"); time.sleep(4); sh("input keyevent HOME"); time.sleep(3)
    print("USB prompt while locked:", sh("am start -n com.android.systemui/.usb.UsbDebuggingActivity --es key AAAA --es fingerprints FF")[:400], state())
