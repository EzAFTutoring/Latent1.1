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
def scroll_to(text, tries=14):
    for _ in range(tries):
        n = find(text)
        if n is not None and box(n)[3] < 2050: return n
        shell("input swipe 500 1500 500 900 300"); time.sleep(0.8)
    shot("missing-" + re.sub(r"\W", "", text)); fail("cannot find " + text)
tap("Settings"); time.sleep(1)
scroll_to("Find each other through Google Drive"); shot("settings-off")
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

# ---- A tablet on the same Wi-Fi puts his notes into a session ----
import hashlib, socket, struct
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
key = os.urandom(32)
tablets = json.dumps([{"address": "AA:BB:CC:DD:EE:FF", "name": "Test tablet", "key": base64.b64encode(key).decode(), "addedAt": 1}])
shell(f"am force-stop {P}")
open("t.json", "w").write(tablets)
sh("push", "t.json", "/data/local/tmp/t.json"); shell("chmod 644 /data/local/tmp/t.json")
shell(f"run-as {P} mkdir -p no_backup; cat /data/local/tmp/t.json | run-as {P} sh -c 'cat > no_backup/remote_tablets.json'")
start(); time.sleep(4); alive("with a tablet")
uid = re.search(r"(?:userId|appId)=(\d+)", shell(f"dumpsys package {P}")).group(1)
ports = set()
for line in shell("cat /proc/net/tcp /proc/net/tcp6").splitlines():
    f = line.split()
    if len(f) > 7 and f[3] == "0A" and f[7] == uid: ports.add(int(f[1].rsplit(":", 1)[1], 16))
print("listening on", ports)
if not ports: fail("Lapse does not listen on Wi-Fi")
sh("forward", "tcp:5599", f"tcp:{ports.pop()}", check=True)
class Tablet:
    def __init__(self):
        self.s = socket.create_connection(("127.0.0.1", 5599)); self.s.settimeout(30); self.out = 0; self.inn = 0
    def raw(self, b):
        n = os.urandom(12); f = n + AESGCM(key).encrypt(n, b, struct.pack(">q", self.out)); self.out += 1
        self.s.sendall(struct.pack(">I", len(f)) + f)
    def send(self, **m): self.raw(json.dumps(m).encode())
    def read(self, n):
        b = b""
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c: fail("the phone closed the connection")
            b += c
        return b
    def frame(self):
        f = self.read(struct.unpack(">I", self.read(4))[0]); p = AESGCM(key).decrypt(f[:12], f[12:], struct.pack(">q", self.inn)); self.inn += 1
        return p
    def until(self, kind):
        while True:
            m = json.loads(self.frame())
            if m["type"] == kind: return m
            if m["type"] == "refused": fail(str(m))
def pulled(path): return subprocess.run([adb, "exec-out", "run-as", P, "cat", path], capture_output=True).stdout
def kept(name):
    text = pulled("files/" + name).decode(errors="replace")
    return json.loads(text) if text[:1] in "[{" else None
def hashes():
    names = shell(f"run-as {P} ls files/sessions").split()
    return {x: hashlib.sha256(pulled("files/sessions/" + x)).hexdigest() for x in names}
tab = Tablet()
tab.send(type="hello", version=1, app="Unbound", device="Test tablet"); print("the phone is", tab.until("welcome")["device"])
tab.send(type="waiting"); waiting = tab.until("waiting")["list"]
if {w["sessionId"] for w in waiting} != {s["id"], n["id"]} or any(w["noteId"] for w in waiting): fail(f"waiting: {waiting}")
one = next(w for w in waiting if w["sessionId"] == n["id"])
if len(one["frameAt"]) != len(at): fail("the times of the pictures did not come")
tab.send(type="match", sessionId=n["id"], noteId="note-9", noteTitle="Waves"); tab.until("matched")
tab.send(type="video", sessionId=n["id"], **{"from": 0}); video = b""
while True:
    c = tab.until("chunk"); video += tab.frame()
    if c["last"]: break
if hashlib.sha256(video).hexdigest() != one["sha256"]: fail("the video did not arrive whole")
before = hashes()
notes = pulled(s["videoPath"])  # Any other real video will do.
tab.send(type="keep", sessionId=n["id"], noteId="note-9", noteTitle="Waves", bytes=len(notes), sha256=hashlib.sha256(notes).hexdigest(), window=[0.26, 0.62, 0.74, 0.98])
tab.until("go")
for a in range(0, len(notes), 262144):
    part = notes[a:a + 262144]
    tab.send(type="piece", sessionId=n["id"], last=a + len(part) == len(notes), **{"from": a}); tab.raw(part)
tab.until("kept")
tab.send(type="waiting")
if [w["sessionId"] for w in tab.until("waiting")["list"]] != [s["id"]]: fail("it still waits")
time.sleep(1); alive("after the notes came"); after = hashes(); fresh = {k: v for k, v in after.items() if k not in before}
print("new files:", sorted(fresh))
if any(after.get(k) != v for k, v in before.items()): fail("an original changed")
if sorted(x.rsplit(".", 1)[1] for x in fresh) != ["jpg", "mp4"] or hashlib.sha256(notes).hexdigest() not in fresh.values(): fail("the video with notes is not there")
mine = kept("remote_sessions.json")[n["id"]]
print("kept:", mine)
if mine["noteId"] != "note-9" or mine["corner"] != "TOP_LEFT" or mine["notesFrames"] < 5: fail("what is known about it is wrong")
tap("Sessions"); time.sleep(2); shot("sessions-with-notes")
if find("With your notes") is None: fail("the gallery does not show it")
tapn(find("With your notes")); time.sleep(4); alive("in the session"); shot("session-with-notes")
tap("Original"); time.sleep(2); shot("session-original")
if not kept("remote_sessions.json")[n["id"]]["showsOriginal"]: fail("he cannot go back to the original")
tap("With my notes"); time.sleep(1)
print("PASS a session started on the phone shows the video with his notes, and the original is unchanged")
shell("input keyevent 4"); time.sleep(1)

# ---- Everything onto a new phone ----
tap("Settings"); time.sleep(1)
tapn(scroll_to("Save all to a file")); time.sleep(3); shot("pick-a-place")
tap("SAVE" if find("SAVE") is not None else "Save"); time.sleep(4)
scroll_to("Save all to a file")
end = time.time() + 60
while not any("Saved and checked" in (k.get("text") or "") for k in nodes()):
    if time.time() > end: shot("not-moved"); fail("the file was not saved")
    time.sleep(1)
shot("moved-out"); print([k.get("text") for k in nodes() if "Saved and checked" in (k.get("text") or "")])
files, all_sessions, all_notes = hashes(), sessions(), kept("remote_sessions.json")
print("the file:", shell("ls -la /sdcard/Download /sdcard/Documents").strip())
sh("uninstall", P, check=True)
sh("install", new, check=True)
for p in ("CAMERA", "BLUETOOTH_CONNECT", "POST_NOTIFICATIONS"): shell(f"pm grant {P} android.permission.{p}")
start(); tap("Sessions"); time.sleep(1); shot("new-phone-empty")
if sessions(): fail("the new phone is not empty")
def bring():
    tap("Settings"); time.sleep(1)
    tapn(scroll_to("Bring sessions in")); time.sleep(4); shot("pick-the-file")
    row = next((k for k in nodes() if (k.get("text") or "").startswith("Lapse sessions")), None)
    if row is None: fail("the file is not in the list")
    tapn(row); time.sleep(5)
bring()
end = time.time() + 60
while len(sessions()) < 2:
    if time.time() > end: shot("not-brought"); fail("the sessions did not come")
    time.sleep(1)
time.sleep(2); alive("after bringing them in"); scroll_to("Bring sessions in"); shot("moved-in")
if sessions() != all_sessions: fail(f"not the same sessions: {sessions()}")
if hashes() != files: fail("not the same videos")
if kept("remote_sessions.json") != all_notes: fail("the notes got lost")
tap("Sessions"); time.sleep(2); shot("new-phone-full")
tapn(find("With your notes")); time.sleep(4); alive("in a moved session"); shot("new-phone-session"); shell("input keyevent 4"); time.sleep(1)
# Once more: nothing doubles.
bring(); time.sleep(3)
if len(sessions()) != 2 or hashes() != files: fail("bringing it in twice changed something")
start(); alive("at the end")
print("PASS the whole gallery is on a new phone, every video the same to the last byte")
print(shell("logcat -d | grep -E 'LapseDrive|AndroidRuntime' | tail -20"))
