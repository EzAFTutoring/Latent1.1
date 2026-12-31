"""Installs the old Lapse on an emulated phone, records, puts the new one over it, and records again with a break."""
import base64, json, os, re, subprocess, sys, time, xml.etree.ElementTree as ET
adb = os.environ["ANDROID_HOME"] + "/platform-tools/adb"
P = "com.pierre.lapse"
def sh(*a, check=False):
    r = subprocess.run([adb, *a], capture_output=True, timeout=120)
    if check and r.returncode: sys.exit(f"{a}: {r.stdout} {r.stderr}")
    return r.stdout.decode(errors="replace")
def shell(c): return sh("shell", c)
shots = 0
def shot(name):
    global shots
    shots += 1
    png = subprocess.run([adb, "exec-out", "screencap", "-p"], capture_output=True).stdout
    open("s.png", "wb").write(png)
    if subprocess.run("convert s.png -resize 600x -quality 72 s.jpg", shell=True).returncode: subprocess.run(["cp", "s.png", "s.jpg"])
    data = base64.b64encode(open("s.jpg", "rb").read()).decode()
    print(f"SHOT-BEGIN {shots:02d}-{name}.jpg")
    for i in range(0, len(data), 200): print(data[i:i + 200])
    print("SHOT-END")
def nodes():
    for _ in range(6):
        shell("rm -f /sdcard/w.xml; uiautomator dump /sdcard/w.xml")
        t = shell("cat /sdcard/w.xml")
        if "<hierarchy" in t:
            try: return [n for n in ET.fromstring(t[t.index("<hierarchy"):t.rindex(">") + 1]).iter("node")]
            except ET.ParseError: pass
        time.sleep(1)
    return []
def box(n): return tuple(map(int, re.findall(r"-?\d+", n.get("bounds"))))
def find(text):
    for n in nodes():
        if n.get("text") == text or n.get("content-desc") == text: return n
def tapn(n):
    a, b, c, d = box(n)
    shell(f"input tap {(a + c) // 2} {(b + d) // 2}")
    time.sleep(1.2)
def tap(text, wait=15):
    end = time.time() + wait
    while time.time() < end:
        n = find(text)
        if n is not None: return tapn(n)
        time.sleep(1)
    shot("missing-" + re.sub(r"\W", "", text)); fail(f"cannot find {text}")
def see(text, wait=15):
    end = time.time() + wait
    while time.time() < end:
        if find(text) is not None: return True
        time.sleep(1)
    return False
def fail(m):
    print("FAIL", m)
    print(shell("logcat -d -b crash")[-6000:]); print(shell("logcat -d -t 150"))
    sys.exit(1)
def record_button():
    """The red circle has no name: the lowest square thing that can be tapped, above the bar."""
    density = int(re.findall(r"\d+", shell("wm density"))[-1]) / 160
    found = []
    for n in nodes():
        a, b, c, d = box(n)
        w, h = (c - a) / density, (d - b) / density
        if n.get("clickable") == "true" and abs(w - h) < 3 and 60 < w < 85: found.append((d, n))
    if not found: shot("no-button"); fail("no record button")
    return max(found, key=lambda f: f[0])[1]
def sessions():
    # Not there before the first session.
    text = sh("exec-out", "run-as", P, "cat", "files/sessions.json")
    return json.loads(text) if text.startswith("[") else []
def start():
    shell("logcat -c; logcat -b crash -c")
    shell(f"am start -W -n {P}/.MainActivity"); time.sleep(5)
def alive(where):
    crash = shell("logcat -d -b crash")
    if P in crash or not shell(f"pidof {P}").strip(): shot("crash"); fail("it crashed: " + where)
def hold():
    """Pause. The buttons hide during a session: the first tap brings them back. The clock never rests, so nothing can be looked up then."""
    w, h = map(int, re.findall(r"\d+", shell("wm size"))[-2:])
    for _ in range(4):
        shell(f"input tap {w // 2} {h * 3 // 10}"); time.sleep(0.8)
        shell(f"input tap {w // 2} {int(h * 0.8995)}"); time.sleep(1)
        if find("Resume") is not None: return
    shot("not-paused"); fail("cannot pause")
def record(first, pause, second):
    before = len(sessions())
    tapn(record_button()); time.sleep(first)
    alive("while recording"); shot("recording")
    hold(); shot("paused"); time.sleep(pause); tap("Resume"); time.sleep(second)
    hold(); tap("Stop"); tap("Save")
    end = time.time() + 120
    while len(sessions()) == before:
        if time.time() > end: shot("not-saved"); fail("the session was not saved")
        time.sleep(2)
    time.sleep(2); alive("after saving"); shot("saved")
    return sessions()[0]
old, new = sys.argv[1:3]
sh("install", old, check=True)
for p in ("CAMERA", "BLUETOOTH_CONNECT", "POST_NOTIFICATIONS"): shell(f"pm grant {P} android.permission.{p}")
start(); shot("old")
s = record(12, 4, 6)
print("old session:", {k: (len(v) if isinstance(v, list) else v) for k, v in s.items()})
if not s.get("videoPath"): fail("the old one made no video, so there is nothing to compare")
size = shell(f"run-as {P} stat -c %s {s['videoPath']}").strip()
shell(f"am force-stop {P}")
print("installing the new one over it:", sh("install", "-r", new, check=True).strip())
print(shell(f"dumpsys package {P} | grep -E 'versionCode|versionName|firstInstall|lastUpdate'"))
start(); alive("at the start"); shot("new")
after = sessions()
if after != [s]: fail(f"the old session changed: {after}")
if shell(f"run-as {P} stat -c %s {s['videoPath']}").strip() != size: fail("the old video changed")
print("PASS the old session and its video are still there, unchanged")
n = record(12, 25, 12)
at = n.get("frameAtMs") or []
focus = n["frameFocusMs"]
gaps = [b - a for a, b in zip(at, at[1:])]
print("new session:", len(at), "times,", len(focus), "focus times, fps", n["videoFps"], "largest gap", max(gaps or [0]), "last", at[-1:], "ended", n["endedAt"] - n["startedAt"])
if len(at) != len(focus) or len(at) < 10: fail("not every picture has its time")
if min(gaps) < 0 or at[0] < 0 or at[-1] > n["endedAt"] - n["startedAt"]: fail("times out of order")
if not 22_000 < max(gaps) < 45_000: fail("the break does not show in the times")
print("PASS every picture has its time, with the break")
tap("Sessions"); time.sleep(1); shot("sessions"); alive("in the sessions")
tap("Settings"); time.sleep(1)
for _ in range(8):
    if find("Find each other through Google Drive") is not None: break
    shell("input swipe 500 1500 500 700 300"); time.sleep(1)
shell("input swipe 500 1300 500 900 300"); time.sleep(1); shot("settings-off")
def switch(label):
    y = box(find(label)); mid = (y[1] + y[3]) // 2
    row = [k for k in nodes() if k.get("checkable") == "true" and box(k)[1] <= mid <= box(k)[3]]
    if not row: fail("no switch beside " + label)
    return row[0]
tapn(switch("Connect to Unbound")); time.sleep(4); alive("with Connect to Unbound on"); shot("connect-on")
if switch("Connect to Unbound").get("checked") != "true": fail("Connect to Unbound did not turn on")
tapn(switch("Find each other through Google Drive")); time.sleep(12); alive("after asking Google"); shot("google")
print("PASS both switches, without a crash. On screen:", [k.get("text") for k in nodes() if k.get("text")][:30])
shell("input keyevent 4"); time.sleep(2); start(); alive("after coming back"); shot("again")
print("PASS it starts again")
print(shell("logcat -d | grep -E 'LapseDrive|AndroidRuntime' | tail -20"))
