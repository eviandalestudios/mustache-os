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
def find(text=None, rid=None, t=30, scroll=False, must=False):
    end = time.time() + t
    while time.time() < end:
        for n in nodes():
            if (text is None or re.search(text, said(n), re.I)) and (rid is None or n.get("resource-id").endswith("/"+rid)): return n
        if scroll: sh("input swipe 300 900 300 500 300")
        time.sleep(.5)
    print("NOT FOUND", text, rid, seen())
    if must: sys.exit(1)
    return None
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
    sh(f"input swipe {x} {y} {x} {y} 1200"); find("Maintenance", rid="pin_title", must=True); pin()
def atm(n=25):
    return [l[6:230] for l in adb("logcat","-d").splitlines() if re.search(r"SpotKiosk|START u0|LockTask|Lock Task|lock task|AdbDebugging|WifiDebugging|AdbService|UsbDebugging|Displayed", l)][-n:]
def wireless(name):
    """Turns wireless debugging on, as the switch in Settings does, and answers Android's question."""
    print("==", name, "before", state()); adb("logcat", "-c")
    sh("settings put global adb_wifi_enabled 1"); time.sleep(4)
    print("  after", state()); print("  screen", seen()[:12]); shot(name)
    for l in atm(8): print("   ", l)
    print("  allowed:", tap("^Allow$", t=4)); time.sleep(4); print("  end", state())
    sh("settings put global adb_wifi_enabled 0"); time.sleep(2)
def row(rid):
    maintenance(); n = find(rid=rid, scroll=True, must=True); time.sleep(1.5); adb("logcat", "-c")
    print("== tap", rid, said(n) if n is not None else None, state()["lock"]); shot("before-" + rid); tap(rid=rid)
    for w in (0, 2, 4): time.sleep(w and 2); print("  +%ds" % w, state())
    for l in atm(): print("   ", l)
    shot("after-" + rid)
def usb(name):
    adb("logcat", "-c")
    sh("am start -n com.android.systemui/.usb.UsbDebuggingActivity --es key AAAA --es fingerprints FF"); time.sleep(3)
    print("== USB question,", name, state(), seen()[:6]); shot("usb-" + name.replace(" ", "-"))
    for l in atm(6): print("   ", l)
    tap("^(Cancel|Don.t allow)$", t=3)
import os; os.makedirs("shots", exist_ok=True)
sh("settings put global development_settings_enabled 1")
print(adb("install", "-r", sys.argv[1])[-200:])
for _ in range(30):
    o = sh(f"dpm set-device-owner {OS}/.AdminReceiver")
    if "Success" in o: break
    time.sleep(3)
print(o); print("wifi", sh("cmd wifi status")[:300])
sh(f"am start -n {OS}/.KioskActivity"); find("Pick 6 digits", t=90); time.sleep(20)
for _ in range(4):  # 0.2.1 loses the first question when the screen restarts
    sh("input keyevent HOME"); time.sleep(2)
    if find("Pick 6 digits", t=3) is None:
        n = find(rid="status", must=True); a = list(map(int, re.findall(r"\d+", n.get("bounds"))))
        x, y = (a[0]+a[2])//2, (a[1]+a[3])//2; sh(f"input swipe {x} {y} {x} {y} 1200")
    if find("Pick 6 digits", t=8) is None: continue
    pin()
    if find("Enter the same", t=8) is None: continue
    pin(); time.sleep(3); break
print("PIN set:", seen()[:12])
def tasks(): print("  own tasks:", [l.strip()[:60] for l in sh("dumpsys activity activities").splitlines() if re.search(r"\* Task\{.*spotkiosk|mLockTaskModeTasks|#\d+ taskId", l)])
def reboot():
    adb("reboot"); time.sleep(15); adb("wait-for-device", t=180)
    while sh("getprop sys.boot_completed").strip() != "1": time.sleep(2)
    time.sleep(25); print("== restarted", state())
fixed = sys.argv[2] == "new"
print(adb("root")); time.sleep(5); adb("wait-for-device")
sh("input keyevent HOME"); time.sleep(3); tasks()
if not fixed: reboot(); adb("root"); time.sleep(5); tasks()
row("title_settings"); tasks(); wireless("settings"); usb("settings")
row("title_unlock"); wireless("unlock"); usb("unlock")
sh("input keyevent HOME"); time.sleep(3); print("== after Home", state()); tasks()
usb("locked again")
# PC connection off, then on again: adb goes away, so a script on the player does the tapping.
maintenance(); find(rid="title_adb", scroll=True, must=True); time.sleep(1.5); n = find(rid="title_adb")
def c(n): a = list(map(int, re.findall(r"\d+", n.get("bounds")))); return f"{(a[0]+a[2])//2} {(a[1]+a[3])//2}"
at = c(n); tap(rid="title_adb"); off = c(find("^Turn off$", must=True))
open("pc.sh", "w").write(f"""
say() {{ echo "$1 adb=$(settings get global adb_enabled) blocked=$(dumpsys user | grep -c no_debugging_features)"; }}
row() {{ uiautomator dump /data/local/tmp/v.xml >/dev/null; echo "  row: $(tr '>' '\\n' < /data/local/tmp/v.xml | grep val_adb | grep -o ' text="[^"]*"')"; }}
sleep 3; say start; input tap {off}; sleep 4; say off; row
input tap {at}; sleep 4; say on-again; row
settings put global adb_enabled 1; sleep 4; say by-hand; row; echo finished; sync
""")
adb("push", "pc.sh", "/data/local/tmp/pc.sh"); sh("setsid sh /data/local/tmp/pc.sh > /data/local/tmp/pc.txt 2>&1 < /dev/null &")
time.sleep(60); print("adb after switching:", sh("echo alive").strip() if False else subprocess.run(["adb","devices"],capture_output=True,text=True).stdout.strip())
subprocess.run("pkill -INT -f qemu-system; sleep 15; pkill -9 -f qemu-system; adb kill-server; nohup $ANDROID_HOME/emulator/emulator -avd t -no-window -no-audio -no-boot-anim -no-snapshot -memory 4096 -gpu swiftshader_indirect > e2.log 2>&1 &", shell=True); time.sleep(40)
end = time.time() + 200
while time.time() < end:
    try:
        if adb("shell", "getprop sys.boot_completed", t=10).strip() == "1": break
    except subprocess.TimeoutExpired: pass
    time.sleep(4)
print("== PC connection off, on, by hand\n" + sh("cat /data/local/tmp/pc.txt"), adb("devices"))
